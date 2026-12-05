package tv.jellybeam.player.iso

import java.io.ByteArrayOutputStream
import java.io.EOFException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UdfAndMplsParserTest {
    @Test fun pagedIsoReaderCachesPagesAndHandlesCrossPageAndClampedTailReads() {
        val total = 100
        val raw = ByteArray(total) { ((it * 7 + 3) and 0xFF).toByte() }
        var readCalls = 0
        val backing = object : IsoRandomAccess {
            override val totalLength: Long = total.toLong()
            override fun readFully(offset: Long, length: Int): ByteArray {
                readCalls++
                return raw.copyOfRange(offset.toInt(), offset.toInt() + length)
            }
        }

        val paged = PagedIsoReader(backing, pageSize = 32, maxPages = 2)
        // Multiple reads within page 0 hit backing only once.
        assertArrayEquals(raw.copyOfRange(0, 10), paged.readFully(0, 10))
        assertArrayEquals(raw.copyOfRange(10, 20), paged.readFully(10, 10))
        assertEquals(1, readCalls)

        // Cross-page read spanning page 0 and page 1 fetches only page 1.
        assertArrayEquals(raw.copyOfRange(24, 48), paged.readFully(24, 24))
        assertEquals(2, readCalls)

        // Final partial page (offset 96..100, clamped to 4 bytes).
        assertArrayEquals(raw.copyOfRange(92, 100), paged.readFully(92, 8))
        assertEquals(4, readCalls)

        // Out-of-bounds read fails with EOFException.
        assertThrows(EOFException::class.java) { paged.readFully(96, 5) }
    }

    @Test fun isUdfVolumeDetectsBeaAndNsrIdentifiers() {
        val sectors = ByteArray(5 * SECTOR_SIZE)
        writeAscii(sectors, 0 * SECTOR_SIZE + 1, "BEA01")
        writeAscii(sectors, 1 * SECTOR_SIZE + 1, "NSR03")
        writeAscii(sectors, 2 * SECTOR_SIZE + 1, "TEA01")
        assertTrue(isUdfVolume(sectors))

        val nonUdf = ByteArray(5 * SECTOR_SIZE)
        writeAscii(nonUdf, 0 * SECTOR_SIZE + 1, "CD001")
        assertFalse(isUdfVolume(nonUdf))
    }

    @Test fun udf250MetadataPartitionWithExtendedFileEntriesAedContinuationAnd64BitOffsets() {
        val syntheticMpls = buildSyntheticMpls(
            version = "0300",
            items = listOf(
                SyntheticPlayItem("00001", 45_000L, 45_000L + 3600L * 45_000L, listOf(Triple(0x1100, 0x81, "eng")), listOf(Triple(0x1200, 0x90, "fra"))),
            ),
            marks = listOf(0 to 45_000L),
        )
        // 3000 bytes split across 2 extents (2048 + 952) via an Allocation Extent Descriptor (tag 258)
        // placed at a sector past 4 GiB to verify 64-bit sector arithmetic never overflows Int.
        val m2tsPayload = ByteArray(3000) { ((it * 13 + 5) and 0xFF).toByte() }
        val highSectorBlock = 3_000_000L // > 2_097_152 sectors (> 4 GiB byte offset)
        val partitionStart = 300L
        val image = SparseSectorImage(totalSectors = partitionStart + highSectorBlock + 20L)

        // VRS at sectors 16..18
        image.writeSector(16) { writeAscii(it, 1, "BEA01") }
        image.writeSector(17) { writeAscii(it, 1, "NSR03") }
        image.writeSector(18) { writeAscii(it, 1, "TEA01") }

        // AVDP at sector 256 -> MVDS at sector 32 (length 16 sectors)
        image.writeSector(256) {
            writeU16Le(it, 0, 2)
            writeU32Le(it, 16, 16L * SECTOR_SIZE)
            writeU32Le(it, 20, 32L)
        }

        // Partition Descriptor (tag 5) at sector 32: partition 0 starts at sector 300
        image.writeSector(32) {
            writeU16Le(it, 0, 5)
            writeU16Le(it, 22, 0)
            writeU32Le(it, 188, partitionStart)
            writeU32Le(it, 192, highSectorBlock + 16L)
        }

        // Logical Volume Descriptor (tag 6) at sector 33:
        // Map 0 = Type 1 Physical (part 0), Map 1 = Type 2 Metadata (part 0, metadataFileLoc = block 0)
        image.writeSector(33) {
            writeU16Le(it, 0, 6)
            writeU32Le(it, 212, SECTOR_SIZE.toLong())
            // FSD LongAd at 248: block 0 in partitionRef 1 (Metadata partition)
            writeLongAd(it, 248, SECTOR_SIZE.toLong(), block = 0L, partRef = 1)
            writeU32Le(it, 264, 70L) // 6 + 64 bytes
            writeU32Le(it, 268, 2L)
            // Map 0: Type 1 Physical
            it[440] = 1
            it[441] = 6
            writeU16Le(it, 444, 0)
            // Map 1: Type 2 Metadata (EntityID: flags @ +4, identifier @ +5..+27, partNum @ +38)
            val m = 446
            it[m] = 2
            it[m + 1] = 64
            writeAscii(it, m + 5, "*UDF Metadata Partition")
            writeU16Le(it, m + 38, 0) // partitionNumber
            writeU32Le(it, m + 40, 0L) // metadataFileLocation (block 0 in physical partition)
            writeU32Le(it, m + 44, 0xFFFFFFFFL) // no mirror
            writeU32Le(it, m + 52, 32L) // allocationUnitSize
        }

        // Terminating Descriptor (tag 8) at sector 34
        image.writeSector(34) { writeU16Le(it, 0, 8) }

        // Metadata File EFE (tag 266) at physical block 0 (sector 300):
        // Metadata partition blocks 0..15 live at physical blocks 10..25 (sectors 310..325).
        image.writeSector(partitionStart + 0L) {
            writeExtendedFileEntry(
                block = it,
                fileType = 250,
                allocType = 0, // ShortAD
                infoLength = 16L * SECTOR_SIZE,
                allocDescriptors = shortAd(length = 16L * SECTOR_SIZE, position = 10L),
            )
        }

        // Metadata partition layout (metaBlock N -> physical sector partitionStart + 10 + N):
        fun metaSector(metaBlock: Long): Long = partitionStart + 10L + metaBlock

        // metaBlock 0: File Set Descriptor (tag 256) -> root dir ICB at metaBlock 1, partRef 1
        image.writeSector(metaSector(0)) {
            writeU16Le(it, 0, 256)
            writeLongAd(it, 400, SECTOR_SIZE.toLong(), block = 1L, partRef = 1)
        }

        // metaBlock 1: Root dir EFE (inline FIDs: parent + deleted + BDMV dir at metaBlock 2)
        val rootFids = concatBytes(
            buildFid(characteristics = 0x08 or 0x02, name = "", icbBlock = 1L, icbPartRef = 1),
            buildFid(characteristics = 0x04, name = "DELETED.TMP", icbBlock = 99L, icbPartRef = 1),
            buildFid(characteristics = 0x02, name = "BDMV", icbBlock = 2L, icbPartRef = 1),
        )
        image.writeSector(metaSector(1)) {
            writeExtendedFileEntry(it, fileType = 4, allocType = 3, infoLength = rootFids.size.toLong(), allocDescriptors = rootFids)
        }

        // metaBlock 2: BDMV dir EFE (inline FIDs: PLAYLIST at metaBlock 3, STREAM at metaBlock 4)
        val bdmvFids = concatBytes(
            buildFid(characteristics = 0x02, name = "PLAYLIST", icbBlock = 3L, icbPartRef = 1, utf16 = true),
            buildFid(characteristics = 0x02, name = "STREAM", icbBlock = 4L, icbPartRef = 1),
        )
        image.writeSector(metaSector(2)) {
            writeExtendedFileEntry(it, fileType = 4, allocType = 3, infoLength = bdmvFids.size.toLong(), allocDescriptors = bdmvFids)
        }

        // metaBlock 3: PLAYLIST dir EFE -> 00800.mpls at metaBlock 5
        val playlistFids = buildFid(characteristics = 0x00, name = "00800.mpls", icbBlock = 5L, icbPartRef = 1)
        image.writeSector(metaSector(3)) {
            writeExtendedFileEntry(it, fileType = 4, allocType = 3, infoLength = playlistFids.size.toLong(), allocDescriptors = playlistFids)
        }

        // metaBlock 4: STREAM dir EFE -> 00001.m2ts at metaBlock 6
        val streamFids = buildFid(characteristics = 0x00, name = "00001.m2ts", icbBlock = 6L, icbPartRef = 1)
        image.writeSector(metaSector(4)) {
            writeExtendedFileEntry(it, fileType = 4, allocType = 3, infoLength = streamFids.size.toLong(), allocDescriptors = streamFids)
        }

        // metaBlock 5: 00800.mpls EFE using LongAD pointing to physical block 50 (partRef 0)
        image.writeSector(metaSector(5)) {
            writeExtendedFileEntry(
                block = it,
                fileType = 5,
                allocType = 1, // LongAD
                infoLength = syntheticMpls.size.toLong(),
                allocDescriptors = longAd(length = SECTOR_SIZE.toLong(), block = 50L, partRef = 0),
            )
        }
        image.writeSector(partitionStart + 50L) {
            syntheticMpls.copyInto(it, destinationOffset = 0, startIndex = 0, endIndex = syntheticMpls.size)
        }

        // metaBlock 6: 00001.m2ts EFE using LongAD:
        //   Extent 1: 2048 bytes at highSectorBlock (in physical partition 0, byte offset > 4 GiB)
        //   Type-3 Continuation pointing to Allocation Extent Descriptor (tag 258) at metaBlock 7 (partRef 1)
        val m2tsAds = concatBytes(
            longAd(length = SECTOR_SIZE.toLong(), block = highSectorBlock, partRef = 0, extentType = 0),
            longAd(length = SECTOR_SIZE.toLong(), block = 7L, partRef = 1, extentType = 3),
        )
        image.writeSector(metaSector(6)) {
            writeExtendedFileEntry(
                block = it,
                fileType = 5,
                allocType = 1, // LongAD
                infoLength = m2tsPayload.size.toLong(),
                allocDescriptors = m2tsAds,
            )
        }

        // metaBlock 7: Allocation Extent Descriptor (tag 258) holding Extent 2 at highSectorBlock + 5
        // (padded to full 2048 sector in AD; infoLength=3000 must clamp second extent to 952 bytes)
        val ext2Ad = longAd(length = SECTOR_SIZE.toLong(), block = highSectorBlock + 5L, partRef = 0, extentType = 0)
        image.writeSector(metaSector(7)) {
            writeU16Le(it, 0, 258)
            writeU32Le(it, 20, ext2Ad.size.toLong())
            ext2Ad.copyInto(it, destinationOffset = 24)
        }

        // Write m2ts payload across the two high-offset physical sectors (> 4 GiB)
        image.writeSector(partitionStart + highSectorBlock) {
            m2tsPayload.copyInto(it, destinationOffset = 0, startIndex = 0, endIndex = SECTOR_SIZE)
        }
        image.writeSector(partitionStart + highSectorBlock + 5L) {
            m2tsPayload.copyInto(it, destinationOffset = 0, startIndex = SECTOR_SIZE, endIndex = m2tsPayload.size)
        }

        val volume = UdfVolume(PagedIsoReader(image))

        // Root skips deleted and parent FIDs
        val rootEntries = volume.listDirectory("")
        assertEquals(listOf("BDMV"), rootEntries.map { it.name })

        // Case-insensitive lookup and UTF-16 directory name decoding ("PLAYLIST")
        val mplsEntry = volume.findFile("bdmv/playlist/00800.MPLS")
        assertNotNull(mplsEntry)
        val mplsBytes = volume.readFile(mplsEntry!!)
        assertArrayEquals(syntheticMpls, mplsBytes)

        // Multi-extent file across AED continuation with 64-bit offsets > 4 GiB and exact clamping
        val streamEntry = volume.findFile("BDMV/STREAM/00001.m2ts")
        assertNotNull(streamEntry)
        assertEquals(3000L, streamEntry!!.fileSize)
        val expectedOffset1 = (partitionStart + highSectorBlock) * SECTOR_SIZE.toLong()
        val expectedOffset2 = (partitionStart + highSectorBlock + 5L) * SECTOR_SIZE.toLong()
        assertTrue(expectedOffset1 > Int.MAX_VALUE.toLong() * 2L)
        assertEquals(
            listOf(
                UdfExtent(expectedOffset1, 2048L),
                UdfExtent(expectedOffset2, 952L),
            ),
            streamEntry.extents,
        )
        assertArrayEquals(m2tsPayload, volume.readFile(streamEntry))
    }

    @Test fun mpls0300ParsesPlayItemsStreamsChaptersAndSelectsMainPlaylist() {
        val mainBytes = buildSyntheticMpls(
            version = "0300",
            items = listOf(
                SyntheticPlayItem(
                    clipName = "00001",
                    inTime45k = 45_000L, // 1.0 s
                    outTime45k = 45_000L + 3600L * 45_000L, // +3600 s = 60 min
                    audio = listOf(
                        Triple(0x1100, 0x83, "eng"),
                        Triple(0x1101, 0x81, "jpn"),
                    ),
                    pg = listOf(
                        Triple(0x1200, 0x90, "eng"),
                        Triple(0x1201, 0x90, "zho"),
                    ),
                ),
                SyntheticPlayItem(
                    clipName = "00002",
                    inTime45k = 90_000L, // 2.0 s
                    outTime45k = 90_000L + 1800L * 45_000L, // +1800 s = 30 min
                    audio = listOf(Triple(0x1100, 0x83, "eng")),
                    pg = listOf(Triple(0x1200, 0x90, "eng")),
                ),
            ),
            marks = listOf(
                0 to 45_000L, // 0 ms
                0 to 45_000L + 600L * 45_000L, // 600_000 ms (10 min)
                1 to 90_000L + 300L * 45_000L, // 3_900_000 ms (65 min)
            ),
        )

        val parsed = MplsParser.parse("00800.mpls", mainBytes)
        assertNotNull(parsed)
        parsed!!
        assertEquals(2, parsed.playItems.size)
        assertEquals(5_400_000L, parsed.totalDurationMs) // 90 min
        assertEquals("00001", parsed.playItems[0].clipName)
        assertEquals(
            listOf(
                MplsStreamEntry(0x1100, 0x83, "eng"),
                MplsStreamEntry(0x1101, 0x81, "jpn"),
            ),
            parsed.playItems[0].audioStreams,
        )
        assertEquals(
            listOf(
                MplsStreamEntry(0x1200, 0x90, "eng"),
                MplsStreamEntry(0x1201, 0x90, "zho"),
            ),
            parsed.playItems[0].pgStreams,
        )
        assertEquals(
            listOf(
                MplsChapter(0, 0L),
                MplsChapter(1, 600_000L),
                MplsChapter(2, 3_900_000L),
            ),
            parsed.chapters,
        )

        // Invalid magic returns null
        assertNull(MplsParser.parse("bad.mpls", ByteArray(64)))

        // Main playlist selection: ignores missing stream, ignores short menu loop, breaks ties by chapters & playlist number
        val shortMenu = parsed.copy(name = "00001.mpls", totalDurationMs = 15_000L)
        val missingClip = parsed.copy(
            name = "00010.mpls",
            totalDurationMs = 7_200_000L,
            playItems = listOf(parsed.playItems[0].copy(clipName = "99999")),
        )
        val duplicateFewerChapters = parsed.copy(name = "00050.mpls", chapters = listOf(MplsChapter(0, 0L)))
        val duplicateHigherNumber = parsed.copy(name = "00801.mpls")
        val selected = MplsParser.selectMainPlaylist(
            playlists = listOf(shortMenu, missingClip, duplicateFewerChapters, duplicateHigherNumber, parsed),
            existingStreams = setOf("00001.M2TS", "00002.m2ts"),
        )
        assertEquals("00800.mpls", selected?.name)

        // Resolve and merge contiguous extents across PlayItems
        val streamMap = mapOf(
            "00001.m2ts" to UdfEntry(
                name = "00001.m2ts",
                isDirectory = false,
                fileSize = 3000L,
                extents = listOf(UdfExtent(10_000L, 2000L), UdfExtent(20_000L, 1000L)),
                icbLocation = UdfLbAddr(1L, 0),
            ),
            "00002.m2ts" to UdfEntry(
                name = "00002.m2ts",
                isDirectory = false,
                fileSize = 1500L,
                // Contiguous with end of 00001.m2ts (20_000 + 1000 == 21_000) -> should merge
                extents = listOf(UdfExtent(21_000L, 1500L)),
                icbLocation = UdfLbAddr(2L, 0),
            ),
        )
        val resolved = resolvePlaylistByteExtents(parsed, streamMap)
        assertEquals(
            listOf(
                UdfExtent(10_000L, 2000L),
                UdfExtent(20_000L, 2500L),
            ),
            resolved,
        )
    }

    // --- Synthetic binary fixture helpers ---

    private class SparseSectorImage(totalSectors: Long) : IsoRandomAccess {
        override val totalLength: Long = totalSectors * SECTOR_SIZE.toLong()
        private val sectors = HashMap<Long, ByteArray>()

        fun writeSector(sector: Long, init: (ByteArray) -> Unit) {
            val buf = sectors.getOrPut(sector) { ByteArray(SECTOR_SIZE) }
            init(buf)
        }

        override fun readFully(offset: Long, length: Int): ByteArray {
            if (offset < 0L || offset + length.toLong() > totalLength) {
                throw EOFException("Out of range read at $offset len $length")
            }
            val out = ByteArray(length)
            var written = 0
            var cursor = offset
            while (written < length) {
                val sec = cursor / SECTOR_SIZE.toLong()
                val inSec = (cursor % SECTOR_SIZE.toLong()).toInt()
                val take = minOf(length - written, SECTOR_SIZE - inSec)
                val data = sectors[sec]
                if (data != null) {
                    data.copyInto(out, destinationOffset = written, startIndex = inSec, endIndex = inSec + take)
                }
                written += take
                cursor += take.toLong()
            }
            return out
        }
    }

    private data class SyntheticPlayItem(
        val clipName: String,
        val inTime45k: Long,
        val outTime45k: Long,
        val audio: List<Triple<Int, Int, String>>,
        val pg: List<Triple<Int, Int, String>>,
    )

    private fun buildSyntheticMpls(
        version: String,
        items: List<SyntheticPlayItem>,
        marks: List<Pair<Int, Long>>,
    ): ByteArray {
        val playListBody = ByteArrayOutputStream()
        // reserved(2) + numPlayItems(2) + numSubPaths(2)
        playListBody.writeU16Be(0)
        playListBody.writeU16Be(items.size)
        playListBody.writeU16Be(0)
        for (item in items) {
            val itemBytes = buildPlayItemBytes(item)
            playListBody.writeU16Be(itemBytes.size)
            playListBody.write(itemBytes)
        }
        val playListSection = ByteArrayOutputStream().apply {
            val body = playListBody.toByteArray()
            writeU32Be(body.size.toLong())
            write(body)
        }.toByteArray()

        val markBody = ByteArrayOutputStream()
        markBody.writeU16Be(marks.size)
        for ((playItemId, timestamp45k) in marks) {
            markBody.write(0) // mark_id
            markBody.write(1) // mark_type = entry-mark
            markBody.writeU16Be(playItemId)
            markBody.writeU32Be(timestamp45k)
            markBody.writeU16Be(0xFFFF) // entry_es_pid
            markBody.writeU32Be(0L) // duration
        }
        val markSection = ByteArrayOutputStream().apply {
            val body = markBody.toByteArray()
            writeU32Be(body.size.toLong())
            write(body)
        }.toByteArray()

        val playListStart = 40
        val markStart = playListStart + playListSection.size
        val out = ByteArrayOutputStream()
        out.write("MPLS".toByteArray(Charsets.US_ASCII))
        out.write(version.toByteArray(Charsets.US_ASCII))
        out.writeU32Be(playListStart.toLong())
        out.writeU32Be(markStart.toLong())
        out.writeU32Be(0L) // extension_data_start
        out.write(ByteArray(20)) // reserved to byte 40
        out.write(playListSection)
        out.write(markSection)
        return out.toByteArray()
    }

    private fun buildPlayItemBytes(item: SyntheticPlayItem): ByteArray {
        val stnBody = ByteArrayOutputStream()
        stnBody.writeU16Be(0) // reserved
        stnBody.write(1) // numVideo
        stnBody.write(item.audio.size) // numPrimaryAudio
        stnBody.write(item.pg.size) // numPg
        stnBody.write(ByteArray(9)) // remaining stream counts

        // 1 dummy video stream entry + attributes
        stnBody.write(9) // entryLen
        stnBody.write(byteArrayOf(1, 0x10, 0x11, 0, 0, 0, 0, 0, 0))
        stnBody.write(5) // attrLen
        stnBody.write(byteArrayOf(0x24, 0, 0, 0, 0))

        for ((pid, codingType, lang) in item.audio) {
            stnBody.write(9) // stream_entry length
            stnBody.write(1) // stream_type = PlayItem
            stnBody.writeU16Be(pid)
            stnBody.write(ByteArray(6))
            stnBody.write(5) // stream_attributes length
            stnBody.write(codingType)
            stnBody.write(0x61) // format + sample rate
            stnBody.write(lang.toByteArray(Charsets.US_ASCII))
        }

        for ((pid, codingType, lang) in item.pg) {
            stnBody.write(9)
            stnBody.write(1)
            stnBody.writeU16Be(pid)
            stnBody.write(ByteArray(6))
            stnBody.write(5)
            stnBody.write(codingType)
            stnBody.write(lang.toByteArray(Charsets.US_ASCII))
            stnBody.write(0)
        }
        val stnBytes = stnBody.toByteArray()

        val payload = ByteArrayOutputStream()
        payload.write(item.clipName.toByteArray(Charsets.US_ASCII)) // +0..+4 clipInfoFileName
        payload.write("M2TS".toByteArray(Charsets.US_ASCII)) // +5..+8 clipCodecId
        payload.writeU16Be(0) // +9..+10 reserved(11b) + isMultiAngle(1b) + connectionCondition(4b)
        payload.write(0) // +11 refToStcId
        payload.writeU32Be(item.inTime45k) // +12..+15 inTime
        payload.writeU32Be(item.outTime45k) // +16..+19 outTime
        payload.write(ByteArray(8)) // +20..+27 UO_mask_table
        payload.write(0) // +28 randomAccessFlag + reserved
        payload.write(0) // +29 stillMode
        payload.writeU16Be(0) // +30..+31 stillTime
        payload.writeU16Be(stnBytes.size) // +32..+33 STN_table length
        payload.write(stnBytes)
        return payload.toByteArray()
    }

    private fun writeExtendedFileEntry(
        block: ByteArray,
        fileType: Int,
        allocType: Int,
        infoLength: Long,
        allocDescriptors: ByteArray,
    ) {
        writeU16Le(block, 0, 266)
        block[27] = fileType.toByte()
        writeU16Le(block, 34, allocType and 0x07)
        writeU64Le(block, 56, infoLength)
        writeU32Le(block, 208, 0L) // lengthOfExtendedAttributes
        writeU32Le(block, 212, allocDescriptors.size.toLong())
        allocDescriptors.copyInto(block, destinationOffset = 216)
    }

    private fun buildFid(
        characteristics: Int,
        name: String,
        icbBlock: Long,
        icbPartRef: Int,
        utf16: Boolean = false,
    ): ByteArray {
        val encodedName = if (name.isEmpty()) {
            ByteArray(0)
        } else if (utf16) {
            ByteArray(1 + name.length * 2).apply {
                this[0] = 16
                name.forEachIndexed { i, ch ->
                    this[1 + i * 2] = ((ch.code ushr 8) and 0xFF).toByte()
                    this[2 + i * 2] = (ch.code and 0xFF).toByte()
                }
            }
        } else {
            ByteArray(1 + name.length).apply {
                this[0] = 8
                name.forEachIndexed { i, ch -> this[1 + i] = (ch.code and 0xFF).toByte() }
            }
        }
        val fidSize = ((38 + encodedName.size + 3) / 4) * 4
        val buf = ByteArray(fidSize)
        writeU16Le(buf, 0, 257)
        buf[18] = characteristics.toByte()
        buf[19] = encodedName.size.toByte()
        writeLongAd(buf, 20, SECTOR_SIZE.toLong(), icbBlock, icbPartRef)
        writeU16Le(buf, 36, 0)
        encodedName.copyInto(buf, destinationOffset = 38)
        return buf
    }

    private fun shortAd(length: Long, position: Long, extentType: Int = 0): ByteArray {
        val buf = ByteArray(8)
        writeU32Le(buf, 0, ((extentType.toLong() and 0x3L) shl 30) or (length and 0x3FFFFFFFL))
        writeU32Le(buf, 4, position)
        return buf
    }

    private fun longAd(length: Long, block: Long, partRef: Int, extentType: Int = 0): ByteArray {
        val buf = ByteArray(16)
        writeLongAd(buf, 0, length, block, partRef, extentType)
        return buf
    }

    private fun writeLongAd(
        buf: ByteArray,
        offset: Int,
        length: Long,
        block: Long,
        partRef: Int,
        extentType: Int = 0,
    ) {
        writeU32Le(buf, offset, ((extentType.toLong() and 0x3L) shl 30) or (length and 0x3FFFFFFFL))
        writeU32Le(buf, offset + 4, block)
        writeU16Le(buf, offset + 8, partRef)
    }

    private fun concatBytes(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (c in chunks) out.write(c)
        return out.toByteArray()
    }

    private fun writeAscii(buf: ByteArray, offset: Int, text: String) {
        text.forEachIndexed { idx, ch -> buf[offset + idx] = ch.code.toByte() }
    }

    private fun writeU16Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeU32Le(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun writeU64Le(buf: ByteArray, offset: Int, value: Long) {
        writeU32Le(buf, offset, value and 0xFFFFFFFFL)
        writeU32Le(buf, offset + 4, value ushr 32)
    }

    private fun ByteArrayOutputStream.writeU16Be(value: Int) {
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.writeU32Be(value: Long) {
        write(((value ushr 24) and 0xFFL).toInt())
        write(((value ushr 16) and 0xFFL).toInt())
        write(((value ushr 8) and 0xFFL).toInt())
        write((value and 0xFFL).toInt())
    }

    companion object {
        private const val SECTOR_SIZE = 2048
    }
}
