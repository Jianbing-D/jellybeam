package tv.jellybeam.player.iso

import java.io.EOFException
import java.io.IOException

/** Ordered physical byte extent within an ISO image. */
internal data class UdfExtent(val isoOffset: Long, val length: Long)

/** Logical block address within a UDF partition map entry. */
internal data class UdfLbAddr(val block: Long, val partitionRef: Int)

/** Parsed UDF directory or file entry with resolved physical extents. */
internal data class UdfEntry(
    val name: String,
    val isDirectory: Boolean,
    val fileSize: Long,
    val extents: List<UdfExtent>,
    internal val icbLocation: UdfLbAddr,
)

/**
 * Checks whether sectors starting at sector 16 (`0x8000`) contain a UDF Volume Recognition
 * Sequence (`BEA01` plus `NSR02` or `NSR03`).
 */
internal fun isUdfVolume(sector16to20: ByteArray): Boolean {
    var sawBea = false
    var sawNsr = false
    var offset = 0
    while (offset + UDF_SECTOR_SIZE <= sector16to20.size) {
        val id = asciiString(sector16to20, offset + 1, 5)
        when (id) {
            "BEA01" -> sawBea = true
            "NSR02", "NSR03" -> sawNsr = true
            "TEA01" -> break
        }
        offset += UDF_SECTOR_SIZE
    }
    return sawBea && sawNsr
}

/**
 * Read-only UDF 2.50 / 2.60 (ECMA-167) filesystem reader supporting Type 1 physical partitions and
 * Type 2 metadata partitions used by Blu-ray / UHD Blu-ray ISOs.
 */
internal class UdfVolume(private val reader: IsoRandomAccess) {
    private val logicalBlockSize: Int
    private val logicalBlockSizeLong: Long
    private val physicalPartitions: Map<Int, PhysicalPartition>
    private val partitionMaps: List<PartitionMap>
    private val metadataExtents: Map<Int, List<UdfExtent>>
    private val rootIcb: UdfLbAddr

    init {
        val avdp = locateAvdp()
        val vds = parseVolumeDescriptorSequence(avdp.mainExtent)
            ?: parseVolumeDescriptorSequence(avdp.reserveExtent)
            ?: throw IOException("UDF volume descriptor sequence missing Partition or Logical Volume Descriptor")

        logicalBlockSize = vds.logicalBlockSize
        logicalBlockSizeLong = logicalBlockSize.toLong()
        physicalPartitions = vds.partitions
        partitionMaps = vds.partitionMaps

        // Resolve Type 2 metadata partition backing files so logical blocks in metadata partitions
        // translate directly to physical ISO byte offsets.
        val resolvedMetadata = mutableMapOf<Int, List<UdfExtent>>()
        partitionMaps.forEachIndexed { index, map ->
            if (map is PartitionMap.Metadata) {
                resolvedMetadata[index] = resolveMetadataPartitionExtents(map)
            }
        }
        metadataExtents = resolvedMetadata

        val fsdBytes = readLogicalBytes(vds.fsdLocation, maxOf(vds.fsdLength, logicalBlockSize))
        if (readU16Le(fsdBytes, 0) != TAG_FILE_SET_DESCRIPTOR) {
            throw IOException("Expected File Set Descriptor (tag 256), got ${readU16Le(fsdBytes, 0)}")
        }
        rootIcb = readLongAdLocation(fsdBytes, 400)
    }

    /** Lists entries inside [path] (e.g. `"BDMV/PLAYLIST"` or `""` for root) using case-insensitive segment matching. */
    @Throws(IOException::class)
    fun listDirectory(path: String): List<UdfEntry> {
        val segments = splitPath(path)
        var dirIcb = rootIcb
        for (segment in segments) {
            val child = readDirectoryEntries(dirIcb).firstOrNull {
                it.isDirectory && it.name.equals(segment, ignoreCase = true)
            } ?: return emptyList()
            dirIcb = child.icbLocation
        }
        return readDirectoryEntries(dirIcb)
    }

    /** Finds a file or directory at [path] using case-insensitive segment matching, or `null` if absent. */
    @Throws(IOException::class)
    fun findFile(path: String): UdfEntry? {
        val segments = splitPath(path)
        if (segments.isEmpty()) {
            val parsed = parseFileEntry(rootIcb)
            return UdfEntry(
                name = "",
                isDirectory = parsed.isDirectory,
                fileSize = parsed.fileSize,
                extents = parsed.extents,
                icbLocation = rootIcb,
            )
        }
        var dirIcb = rootIcb
        for (i in 0 until segments.size - 1) {
            val child = readDirectoryEntries(dirIcb).firstOrNull {
                it.isDirectory && it.name.equals(segments[i], ignoreCase = true)
            } ?: return null
            dirIcb = child.icbLocation
        }
        val target = segments.last()
        return readDirectoryEntries(dirIcb).firstOrNull {
            it.name.equals(target, ignoreCase = true)
        }
    }

    /** Reads up to [maxBytes] of [entry] (supports both inline ICB data and multi-extent files). */
    @Throws(IOException::class)
    fun readFile(entry: UdfEntry, maxBytes: Int = DEFAULT_MAX_READ_BYTES): ByteArray {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        val limit = minOf(entry.fileSize, maxBytes.toLong()).toInt()
        if (limit <= 0) return ByteArray(0)
        if (entry.extents.isEmpty()) {
            val parsed = parseFileEntry(entry.icbLocation)
            val inline = parsed.inlineData ?: return ByteArray(0)
            return inline.copyOf(minOf(inline.size, limit))
        }
        return readFromExtents(entry.extents, limit)
    }

    private fun readDirectoryEntries(dirIcb: UdfLbAddr): List<UdfEntry> {
        val dirFile = parseFileEntry(dirIcb)
        if (!dirFile.isDirectory) return emptyList()
        val data = readParsedFileBytes(dirFile, MAX_DIRECTORY_BYTES)
        val entries = mutableListOf<UdfEntry>()
        var pos = 0
        while (pos + 38 <= data.size) {
            val tagId = readU16Le(data, pos)
            if (tagId != TAG_FILE_IDENTIFIER_DESCRIPTOR) break
            val characteristics = data[pos + 18].toInt() and 0xFF
            val fileIdLen = data[pos + 19].toInt() and 0xFF
            val childIcb = readLongAdLocation(data, pos + 20)
            val impUseLen = readU16Le(data, pos + 36)
            val fidSize = ((38 + impUseLen + fileIdLen + 3) / 4) * 4
            if (fidSize <= 0 || pos + fidSize > data.size) break

            val isDeleted = (characteristics and FID_DELETED) != 0
            val isParent = (characteristics and FID_PARENT) != 0
            if (!isDeleted && !isParent) {
                val name = decodeDString(data, pos + 38 + impUseLen, fileIdLen)
                val parsed = parseFileEntry(childIcb)
                entries.add(
                    UdfEntry(
                        name = name,
                        isDirectory = parsed.isDirectory || (characteristics and FID_DIRECTORY) != 0,
                        fileSize = parsed.fileSize,
                        extents = parsed.extents,
                        icbLocation = childIcb,
                    )
                )
            }
            pos += fidSize
        }
        return entries
    }

    private fun locateAvdp(): Avdp {
        val lastSector = (reader.totalLength / UDF_SECTOR_SIZE.toLong()) - 1L
        val candidates = buildList {
            add(256L)
            if (lastSector >= 256L) add(lastSector - 256L)
            if (lastSector >= 0L) add(lastSector)
        }.distinct()

        for (sector in candidates) {
            val offset = sector * UDF_SECTOR_SIZE.toLong()
            if (offset + UDF_SECTOR_SIZE > reader.totalLength) continue
            val block = try {
                reader.readFully(offset, UDF_SECTOR_SIZE)
            } catch (_: IOException) {
                continue
            }
            if (readU16Le(block, 0) == TAG_AVDP) {
                val mainLen = readU32Le(block, 16)
                val mainLoc = readU32Le(block, 20)
                val resLen = readU32Le(block, 24)
                val resLoc = readU32Le(block, 28)
                return Avdp(
                    mainExtent = SectorExtent(location = mainLoc, lengthBytes = mainLen),
                    reserveExtent = SectorExtent(location = resLoc, lengthBytes = resLen),
                )
            }
        }
        throw IOException("UDF Anchor Volume Descriptor Pointer (tag 2) not found")
    }

    private fun parseVolumeDescriptorSequence(extent: SectorExtent): ParsedVds? {
        if (extent.lengthBytes <= 0L) return null
        val sectorCount = ((extent.lengthBytes + UDF_SECTOR_SIZE - 1L) / UDF_SECTOR_SIZE.toLong())
            .coerceAtMost(MAX_VDS_SECTORS)
        val partitions = mutableMapOf<Int, PhysicalPartition>()
        var logicalBlockSize = 0
        var fsdLocation: UdfLbAddr? = null
        var fsdLength = 0
        var maps: List<PartitionMap>? = null

        var i = 0L
        while (i < sectorCount) {
            val sectorOffset = (extent.location + i) * UDF_SECTOR_SIZE.toLong()
            if (sectorOffset + UDF_SECTOR_SIZE > reader.totalLength) break
            val block = reader.readFully(sectorOffset, UDF_SECTOR_SIZE)
            when (readU16Le(block, 0)) {
                TAG_TERMINATING_DESCRIPTOR -> break
                TAG_VOLUME_DESCRIPTOR_POINTER -> {
                    val nextLen = readU32Le(block, 16)
                    val nextLoc = readU32Le(block, 20)
                    if (nextLen > 0L) {
                        val chained = parseVolumeDescriptorSequence(SectorExtent(nextLoc, nextLen))
                        if (chained != null) return chained
                    }
                    break
                }
                TAG_PARTITION_DESCRIPTOR -> {
                    val partNumber = readU16Le(block, 22)
                    val startSector = readU32Le(block, 188)
                    val lengthSectors = readU32Le(block, 192)
                    partitions[partNumber] = PhysicalPartition(startSector, lengthSectors)
                }
                TAG_LOGICAL_VOLUME_DESCRIPTOR -> {
                    logicalBlockSize = readU32Le(block, 212).toInt()
                    val fsdLenRaw = readU32Le(block, 248) and EXTENT_LENGTH_MASK
                    fsdLength = fsdLenRaw.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    fsdLocation = readLongAdLocation(block, 248)
                    val mapTableLength = readU32Le(block, 264).toInt()
                    val numMaps = readU32Le(block, 268).toInt()
                    maps = parsePartitionMaps(block, 440, mapTableLength, numMaps)
                }
            }
            i++
        }

        val resolvedFsd = fsdLocation ?: return null
        val resolvedMaps = maps ?: return null
        if (logicalBlockSize <= 0 || partitions.isEmpty()) return null
        return ParsedVds(
            logicalBlockSize = logicalBlockSize,
            partitions = partitions,
            partitionMaps = resolvedMaps,
            fsdLocation = resolvedFsd,
            fsdLength = fsdLength,
        )
    }

    private fun parsePartitionMaps(
        block: ByteArray,
        startOffset: Int,
        mapTableLength: Int,
        expectedCount: Int,
    ): List<PartitionMap> {
        val result = mutableListOf<PartitionMap>()
        val endOffset = minOf(block.size, startOffset + mapTableLength)
        var pos = startOffset
        while (result.size < expectedCount && pos + 2 <= endOffset) {
            val mapType = block[pos].toInt() and 0xFF
            val mapLength = block[pos + 1].toInt() and 0xFF
            if (mapLength <= 0 || pos + mapLength > endOffset) break
            when (mapType) {
                1 -> if (mapLength >= 6) {
                    val partitionNumber = readU16Le(block, pos + 4)
                    result.add(PartitionMap.Physical(partitionNumber))
                }
                2 -> if (mapLength >= 64) {
                    // ECMA-167 EntityID sits at offset +4 (flags 1B + identifier 23B at +5..+27).
                    val identifier = asciiString(block, pos + 5, 23).trimEnd('\u0000')
                    if (identifier == UDF_METADATA_PARTITION_ID) {
                        result.add(
                            PartitionMap.Metadata(
                                partitionNumber = readU16Le(block, pos + 38),
                                metadataFileLocation = readU32Le(block, pos + 40),
                                metadataMirrorFileLocation = readU32Le(block, pos + 44),
                                allocationUnitSize = readU32Le(block, pos + 52),
                            )
                        )
                    } else {
                        result.add(PartitionMap.Unsupported)
                    }
                }
                else -> result.add(PartitionMap.Unsupported)
            }
            pos += mapLength
        }
        return result
    }

    private fun resolveMetadataPartitionExtents(map: PartitionMap.Metadata): List<UdfExtent> {
        val phys = physicalPartitions[map.partitionNumber]
            ?: throw IOException("Metadata partition references unknown physical partition ${map.partitionNumber}")
        val physicalMapRef = partitionMaps.indexOfFirst {
            it is PartitionMap.Physical && it.partitionNumber == map.partitionNumber
        }.takeIf { it >= 0 } ?: 0

        val candidates = listOf(map.metadataFileLocation, map.metadataMirrorFileLocation)
            .filter { it != 0xFFFFFFFFL }
            .distinct()

        var lastError: IOException? = null
        for (blockInPhys in candidates) {
            try {
                val isoOffset = (phys.startSector + blockInPhys) * logicalBlockSizeLong
                val feBlock = reader.readFully(isoOffset, logicalBlockSize)
                val parsed = parseFileEntryBlock(feBlock, defaultPartitionRef = physicalMapRef)
                if (parsed.extents.isNotEmpty()) return parsed.extents
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw IOException("Failed to resolve UDF Metadata File for partition ${map.partitionNumber}", lastError)
    }

    private fun parseFileEntry(icb: UdfLbAddr): ParsedFileEntry {
        val block = readLogicalBytes(icb, logicalBlockSize)
        return parseFileEntryBlock(block, defaultPartitionRef = icb.partitionRef)
    }

    private fun parseFileEntryBlock(block: ByteArray, defaultPartitionRef: Int): ParsedFileEntry {
        val tagId = readU16Le(block, 0)
        val eaLenOffset: Int
        val adLenOffset: Int
        val adBaseOffset: Int
        when (tagId) {
            TAG_FILE_ENTRY -> {
                eaLenOffset = 168
                adLenOffset = 172
                adBaseOffset = 176
            }
            TAG_EXTENDED_FILE_ENTRY -> {
                eaLenOffset = 208
                adLenOffset = 212
                adBaseOffset = 216
            }
            else -> throw IOException("Expected File Entry (261) or Extended File Entry (266), got tag $tagId")
        }

        val fileType = block[27].toInt() and 0xFF
        val icbFlags = readU16Le(block, 34)
        val allocType = icbFlags and 0x07
        val infoLength = readU64Le(block, 56)
        val eaLength = readU32Le(block, eaLenOffset).toInt()
        val adLength = readU32Le(block, adLenOffset).toInt()
        val adStart = adBaseOffset + eaLength
        if (adStart < 0 || adLength < 0 || adStart + adLength > block.size) {
            throw IOException("Invalid allocation descriptor bounds: start=$adStart len=$adLength block=${block.size}")
        }

        val isDirectory = fileType == ICB_FILE_TYPE_DIRECTORY
        if (allocType == ALLOC_TYPE_INLINE) {
            val inlineLen = minOf(adLength.toLong(), infoLength).toInt()
            val inline = block.copyOfRange(adStart, adStart + inlineLen)
            return ParsedFileEntry(
                isDirectory = isDirectory,
                fileSize = infoLength,
                extents = emptyList(),
                inlineData = inline,
            )
        }

        val rawExtents = mutableListOf<UdfExtent>()
        collectAllocationDescriptors(
            data = block,
            offset = adStart,
            length = adLength,
            allocType = allocType,
            defaultPartitionRef = defaultPartitionRef,
            out = rawExtents,
            depth = 0,
        )
        val clamped = clampExtentsToLength(rawExtents, infoLength)
        return ParsedFileEntry(
            isDirectory = isDirectory,
            fileSize = infoLength,
            extents = clamped,
            inlineData = null,
        )
    }

    private fun collectAllocationDescriptors(
        data: ByteArray,
        offset: Int,
        length: Int,
        allocType: Int,
        defaultPartitionRef: Int,
        out: MutableList<UdfExtent>,
        depth: Int,
    ) {
        if (depth > MAX_CONTINUATION_DEPTH) {
            throw IOException("UDF allocation extent continuation depth exceeded $MAX_CONTINUATION_DEPTH")
        }
        val entrySize = when (allocType) {
            ALLOC_TYPE_SHORT -> 8
            ALLOC_TYPE_LONG -> 16
            ALLOC_TYPE_EXTENDED -> 20
            else -> throw IOException("Unsupported UDF allocation descriptor type: $allocType")
        }

        val end = minOf(data.size, offset + length)
        var pos = offset
        while (pos + entrySize <= end) {
            val rawLength = readU32Le(data, pos)
            val extentType = ((rawLength ushr 30) and 0x03L).toInt()
            val extentBytes = rawLength and EXTENT_LENGTH_MASK
            if (extentBytes == 0L) {
                pos += entrySize
                continue
            }

            val loc: UdfLbAddr = when (allocType) {
                ALLOC_TYPE_SHORT -> UdfLbAddr(
                    block = readU32Le(data, pos + 4),
                    partitionRef = defaultPartitionRef,
                )
                ALLOC_TYPE_LONG -> UdfLbAddr(
                    block = readU32Le(data, pos + 4),
                    partitionRef = readU16Le(data, pos + 8),
                )
                ALLOC_TYPE_EXTENDED -> UdfLbAddr(
                    block = readU32Le(data, pos + 12),
                    partitionRef = readU16Le(data, pos + 16),
                )
                else -> throw IOException("Unsupported UDF allocation descriptor type: $allocType")
            }

            when (extentType) {
                EXTENT_RECORDED -> appendLogicalExtent(loc, extentBytes, out)
                EXTENT_CONTINUATION -> {
                    val aedSize = extentBytes.coerceAtMost(MAX_AED_BYTES.toLong()).toInt()
                    val aedBlock = readLogicalBytes(loc, aedSize)
                    val aedTag = readU16Le(aedBlock, 0)
                    if (aedTag != TAG_ALLOCATION_EXTENT_DESCRIPTOR) {
                        throw IOException("Expected Allocation Extent Descriptor (tag 258), got $aedTag")
                    }
                    val nextAdLen = readU32Le(aedBlock, 20).toInt()
                    collectAllocationDescriptors(
                        data = aedBlock,
                        offset = 24,
                        length = nextAdLen,
                        allocType = allocType,
                        defaultPartitionRef = loc.partitionRef,
                        out = out,
                        depth = depth + 1,
                    )
                    // A type-3 continuation descriptor terminates the current AD list.
                    return
                }
                EXTENT_NOT_RECORDED_ALLOCATED, EXTENT_NOT_ALLOCATED -> {
                    // Unrecorded / sparse regions have no recorded stream bytes to append.
                }
            }
            pos += entrySize
        }
    }

    private fun appendLogicalExtent(loc: UdfLbAddr, lengthBytes: Long, out: MutableList<UdfExtent>) {
        val map = partitionMaps.getOrNull(loc.partitionRef)
            ?: throw IOException("Invalid partition map index ${loc.partitionRef}")
        when (map) {
            is PartitionMap.Physical -> {
                val phys = physicalPartitions[map.partitionNumber]
                    ?: throw IOException("Unknown physical partition ${map.partitionNumber}")
                val isoOffset = (phys.startSector + loc.block) * logicalBlockSizeLong
                addMergedExtent(out, UdfExtent(isoOffset, lengthBytes))
            }
            is PartitionMap.Metadata -> {
                val metaExtents = metadataExtents[loc.partitionRef]
                    ?: throw IOException("Metadata partition ${loc.partitionRef} was not resolved")
                val metaByteOffset = loc.block * logicalBlockSizeLong
                sliceMetadataExtents(metaExtents, metaByteOffset, lengthBytes, out)
            }
            PartitionMap.Unsupported -> throw IOException("Unsupported UDF partition map at index ${loc.partitionRef}")
        }
    }

    private fun sliceMetadataExtents(
        metaExtents: List<UdfExtent>,
        startOffsetInMeta: Long,
        lengthBytes: Long,
        out: MutableList<UdfExtent>,
    ) {
        var remaining = lengthBytes
        var cursor = startOffsetInMeta
        var filePos = 0L
        for (ext in metaExtents) {
            val extEnd = filePos + ext.length
            if (cursor < extEnd && remaining > 0L) {
                val delta = cursor - filePos
                val take = minOf(remaining, ext.length - delta)
                addMergedExtent(out, UdfExtent(ext.isoOffset + delta, take))
                cursor += take
                remaining -= take
            }
            filePos = extEnd
            if (remaining <= 0L) break
        }
        if (remaining > 0L) {
            throw EOFException("Metadata block offset $startOffsetInMeta len $lengthBytes exceeds metadata file extents")
        }
    }

    private fun readLogicalBytes(loc: UdfLbAddr, lengthBytes: Int): ByteArray {
        val extents = mutableListOf<UdfExtent>()
        appendLogicalExtent(loc, lengthBytes.toLong(), extents)
        return readFromExtents(extents, lengthBytes)
    }

    private fun readParsedFileBytes(parsed: ParsedFileEntry, maxBytes: Int): ByteArray {
        val limit = minOf(parsed.fileSize, maxBytes.toLong()).toInt()
        if (limit <= 0) return ByteArray(0)
        parsed.inlineData?.let { return it.copyOf(minOf(it.size, limit)) }
        return readFromExtents(parsed.extents, limit)
    }

    private fun readFromExtents(extents: List<UdfExtent>, byteCount: Int): ByteArray {
        val out = ByteArray(byteCount)
        var written = 0
        for (ext in extents) {
            if (written >= byteCount) break
            val toRead = minOf(ext.length, (byteCount - written).toLong()).toInt()
            val chunk = reader.readFully(ext.isoOffset, toRead)
            chunk.copyInto(out, destinationOffset = written, startIndex = 0, endIndex = toRead)
            written += toRead
        }
        if (written < byteCount) {
            throw EOFException("Extent list shorter than requested $byteCount bytes (got $written)")
        }
        return out
    }

    private data class SectorExtent(val location: Long, val lengthBytes: Long)
    private data class Avdp(val mainExtent: SectorExtent, val reserveExtent: SectorExtent)
    private data class PhysicalPartition(val startSector: Long, val lengthSectors: Long)

    private sealed interface PartitionMap {
        data class Physical(val partitionNumber: Int) : PartitionMap
        data class Metadata(
            val partitionNumber: Int,
            val metadataFileLocation: Long,
            val metadataMirrorFileLocation: Long,
            val allocationUnitSize: Long,
        ) : PartitionMap
        data object Unsupported : PartitionMap
    }

    private data class ParsedVds(
        val logicalBlockSize: Int,
        val partitions: Map<Int, PhysicalPartition>,
        val partitionMaps: List<PartitionMap>,
        val fsdLocation: UdfLbAddr,
        val fsdLength: Int,
    )

    private data class ParsedFileEntry(
        val isDirectory: Boolean,
        val fileSize: Long,
        val extents: List<UdfExtent>,
        val inlineData: ByteArray?,
    )

    companion object {
        private const val TAG_AVDP = 2
        private const val TAG_VOLUME_DESCRIPTOR_POINTER = 3
        private const val TAG_PARTITION_DESCRIPTOR = 5
        private const val TAG_LOGICAL_VOLUME_DESCRIPTOR = 6
        private const val TAG_TERMINATING_DESCRIPTOR = 8
        private const val TAG_FILE_SET_DESCRIPTOR = 256
        private const val TAG_FILE_IDENTIFIER_DESCRIPTOR = 257
        private const val TAG_ALLOCATION_EXTENT_DESCRIPTOR = 258
        private const val TAG_FILE_ENTRY = 261
        private const val TAG_EXTENDED_FILE_ENTRY = 266

        private const val FID_DIRECTORY = 0x02
        private const val FID_DELETED = 0x04
        private const val FID_PARENT = 0x08

        private const val ICB_FILE_TYPE_DIRECTORY = 4

        private const val ALLOC_TYPE_SHORT = 0
        private const val ALLOC_TYPE_LONG = 1
        private const val ALLOC_TYPE_EXTENDED = 2
        private const val ALLOC_TYPE_INLINE = 3

        private const val EXTENT_RECORDED = 0
        private const val EXTENT_NOT_RECORDED_ALLOCATED = 1
        private const val EXTENT_NOT_ALLOCATED = 2
        private const val EXTENT_CONTINUATION = 3

        private const val EXTENT_LENGTH_MASK = 0x3FFFFFFFL
        private const val UDF_METADATA_PARTITION_ID = "*UDF Metadata Partition"
        private const val DEFAULT_MAX_READ_BYTES = 4 * 1024 * 1024
        private const val MAX_DIRECTORY_BYTES = 16 * 1024 * 1024
        private const val MAX_AED_BYTES = 2 * 1024 * 1024
        private const val MAX_VDS_SECTORS = 256L
        private const val MAX_CONTINUATION_DEPTH = 1024
    }
}

private const val UDF_SECTOR_SIZE = 2048

private fun splitPath(path: String): List<String> =
    path.trim('/').split('/').filter { it.isNotEmpty() }

private fun addMergedExtent(list: MutableList<UdfExtent>, next: UdfExtent) {
    if (next.length <= 0L) return
    val last = list.lastOrNull()
    if (last != null && last.isoOffset + last.length == next.isoOffset) {
        list[list.lastIndex] = UdfExtent(last.isoOffset, last.length + next.length)
    } else {
        list.add(next)
    }
}

private fun clampExtentsToLength(extents: List<UdfExtent>, targetLength: Long): List<UdfExtent> {
    if (targetLength <= 0L) return emptyList()
    val result = mutableListOf<UdfExtent>()
    var remaining = targetLength
    for (ext in extents) {
        if (remaining <= 0L) break
        val take = minOf(ext.length, remaining)
        addMergedExtent(result, UdfExtent(ext.isoOffset, take))
        remaining -= take
    }
    return result
}

private fun decodeDString(bytes: ByteArray, offset: Int, length: Int): String {
    if (length <= 0 || offset + length > bytes.size) return ""
    val compressionId = bytes[offset].toInt() and 0xFF
    return when (compressionId) {
        8 -> {
            val chars = CharArray(length - 1) { idx ->
                (bytes[offset + 1 + idx].toInt() and 0xFF).toChar()
            }
            String(chars)
        }
        16 -> {
            val charCount = (length - 1) / 2
            val chars = CharArray(charCount) { idx ->
                val hi = bytes[offset + 1 + idx * 2].toInt() and 0xFF
                val lo = bytes[offset + 2 + idx * 2].toInt() and 0xFF
                ((hi shl 8) or lo).toChar()
            }
            String(chars)
        }
        else -> asciiString(bytes, offset, length)
    }
}

private fun asciiString(bytes: ByteArray, offset: Int, length: Int): String {
    val end = minOf(bytes.size, offset + length)
    if (offset >= end) return ""
    val chars = CharArray(end - offset) { idx -> (bytes[offset + idx].toInt() and 0xFF).toChar() }
    return String(chars)
}

private fun readLongAdLocation(bytes: ByteArray, offset: Int): UdfLbAddr = UdfLbAddr(
    block = readU32Le(bytes, offset + 4),
    partitionRef = readU16Le(bytes, offset + 8),
)

private fun readU16Le(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun readU32Le(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFFL) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

private fun readU64Le(bytes: ByteArray, offset: Int): Long =
    readU32Le(bytes, offset) or (readU32Le(bytes, offset + 4) shl 32)
