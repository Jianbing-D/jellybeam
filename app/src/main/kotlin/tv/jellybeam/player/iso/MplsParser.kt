package tv.jellybeam.player.iso

/** Audio or Presentation Graphics stream declared in a PlayItem STN_table. */
internal data class MplsStreamEntry(
    val pid: Int,
    val codingType: Int,
    val language: String?,
)

/** Single PlayItem entry within a Blu-ray MPLS playlist. */
internal data class MplsPlayItem(
    val clipName: String,
    val inTime45k: Long,
    val outTime45k: Long,
    val durationMs: Long,
    val audioStreams: List<MplsStreamEntry>,
    val pgStreams: List<MplsStreamEntry>,
)

/** Chapter mark resolved to cumulative milliseconds from playlist start. */
internal data class MplsChapter(
    val index: Int,
    val startMs: Long,
)

/** Parsed Blu-ray MPLS (`MPLS0100` / `MPLS0200` / `MPLS0300`) playlist. */
internal data class MplsPlaylist(
    val name: String,
    val playItems: List<MplsPlayItem>,
    val chapters: List<MplsChapter>,
    val totalDurationMs: Long,
)

/** Parser and main-feature selector for Blu-ray MPLS playlist files. */
internal object MplsParser {
    private const val CLOCK_45KHZ = 45_000L
    private const val MIN_MAIN_FEATURE_MS = 20L * 60L * 1000L
    private const val MAX_MAIN_FEATURE_MS = 6L * 60L * 60L * 1000L
    private const val SHORT_CLIP_THRESHOLD_MS = 60L * 1000L
    private const val MAX_FEATURE_CLIPS = 40

    /** Parses a Blu-ray MPLS binary payload, returning `null` if the header or structure is invalid. */
    fun parse(name: String, bytes: ByteArray): MplsPlaylist? {
        if (bytes.size < 40) return null
        val magic = readAscii(bytes, 0, 4)
        val version = readAscii(bytes, 4, 4)
        if (magic != "MPLS") return null
        if (version != "0100" && version != "0200" && version != "0300") return null

        val playListStart = readU32Be(bytes, 8).toInt()
        val playListMarkStart = readU32Be(bytes, 12).toInt()
        if (playListStart <= 0 || playListStart + 10 > bytes.size) return null

        val playListLength = readU32Be(bytes, playListStart).toInt()
        val playListEnd = minOf(bytes.size, playListStart + 4 + playListLength)
        val numPlayItems = readU16Be(bytes, playListStart + 6)
        var pos = playListStart + 10

        val playItems = ArrayList<MplsPlayItem>(numPlayItems)
        for (i in 0 until numPlayItems) {
            if (pos + 2 > playListEnd) break
            val itemLength = readU16Be(bytes, pos)
            val payloadStart = pos + 2
            val itemEnd = payloadStart + itemLength
            if (itemLength < 20 || itemEnd > bytes.size) break

            val clipName = readAscii(bytes, payloadStart, 5).trim()
            // PlayItem payload layout (BDMV spec):
            // +0..+4 clipInfoFileName(5), +5..+8 clipCodecId(4), +9..+10 reserved(11b)+isMultiAngle(1b)+connCond(4b),
            // +11 refToStcId(1), +12..+15 inTime(4), +16..+19 outTime(4), +20..+27 UO_mask(8),
            // +28 randomAccess/reserved(1), +29 stillMode(1), +30..+31 stillTime(2).
            val flags = readU16Be(bytes, payloadStart + 9)
            val isMultiAngle = (flags and 0x0010) != 0
            val inTime45k = readU32Be(bytes, payloadStart + 12)
            val outTime45k = readU32Be(bytes, payloadStart + 16)
            val durationMs = ((outTime45k - inTime45k).coerceAtLeast(0L) * 1000L) / CLOCK_45KHZ

            val (audioStreams, pgStreams) = parseStnTableSafe(bytes, payloadStart, itemEnd, isMultiAngle)

            playItems.add(
                MplsPlayItem(
                    clipName = clipName,
                    inTime45k = inTime45k,
                    outTime45k = outTime45k,
                    durationMs = durationMs,
                    audioStreams = audioStreams,
                    pgStreams = pgStreams,
                )
            )
            pos = itemEnd
        }

        if (playItems.isEmpty()) return null
        val totalDurationMs = playItems.sumOf { it.durationMs }
        val chapters = parseChapters(bytes, playListMarkStart, playItems)
        return MplsPlaylist(
            name = name,
            playItems = playItems,
            chapters = chapters,
            totalDurationMs = totalDurationMs,
        )
    }

    /**
     * Selects the primary main-feature playlist whose referenced `.m2ts` streams all exist in
     * [existingStreams], preferring a plausible feature runtime (20 min to 6 hours) and breaking
     * ties by chapter count, audio/PG stream count, and lowest playlist number.
     */
    fun selectMainPlaylist(playlists: List<MplsPlaylist>, existingStreams: Set<String>): MplsPlaylist? {
        val normalizedStreams = existingStreams.map { it.lowercase() }.toSet()
        val valid = playlists.filter { pl ->
            pl.playItems.isNotEmpty() && pl.playItems.all { item ->
                "${item.clipName}.m2ts".lowercase() in normalizedStreams
            }
        }
        if (valid.isEmpty()) return null

        val nonMenu = valid.filter { it.totalDurationMs >= SHORT_CLIP_THRESHOLD_MS }
            .ifEmpty { valid }

        // Deduplicate playlists with identical ordered clips and total duration, keeping the
        // best-ranked representative.
        val deduped = nonMenu
            .groupBy { pl -> pl.playItems.map { it.clipName.lowercase() } to pl.totalDurationMs }
            .values
            .map { group -> group.minWith(PLAYLIST_TIE_COMPARATOR) }

        val plausible = deduped.filter {
            it.totalDurationMs in MIN_MAIN_FEATURE_MS..MAX_MAIN_FEATURE_MS
        }.ifEmpty { deduped }

        // Commercial Blu-ray discs often include a "Play All" extras reel (dozens/hundreds of
        // bonus clips) or obfuscated fake playlists with excessive clips/repeated clips, while
        // the main movie has a cohesive clip list (or standard 00800/00001 numbering) with rich
        // audio & PGS subtitle tracks. Penalize extreme clip counts (> 40) or repeated clips when
        // cleaner feature-length playlists exist.
        val featureCandidates = plausible.filter { pl ->
            pl.playItems.size <= MAX_FEATURE_CLIPS && !hasExcessiveRepeatedClips(pl)
        }.ifEmpty { plausible }

        // Among clean feature candidates, prefer playlists with multi-track audio/PGS (main movies
        // carry PGS subtitles and/or multiple audio tracks, whereas bare bonus reels often carry 1
        // AC-3 track and 0 PGS).
        val richFeatures = featureCandidates.filter { pl ->
            val first = pl.playItems.firstOrNull()
            first != null && (first.pgStreams.isNotEmpty() || first.audioStreams.size >= 2)
        }.ifEmpty { featureCandidates }

        return richFeatures.minWithOrNull(MAIN_PLAYLIST_COMPARATOR)
    }

    private fun hasExcessiveRepeatedClips(pl: MplsPlaylist): Boolean {
        if (pl.playItems.size <= 3) return false
        val uniqueCount = pl.playItems.map { it.clipName.lowercase() }.toSet().size
        return uniqueCount * 2 < pl.playItems.size
    }

    private fun parseStnTableSafe(
        bytes: ByteArray,
        payloadStart: Int,
        itemEnd: Int,
        isMultiAngle: Boolean,
    ): Pair<List<MplsStreamEntry>, List<MplsStreamEntry>> {
        try {
            // After inTime(4) and outTime(4) ending at +20: UO_mask(8) + randomAccess/reserved(1) + stillMode(1) + stillTime(2) = 12 bytes -> +32.
            var cursor = payloadStart + 20 + 8 + 1 + 1 + 2
            if (isMultiAngle) {
                if (cursor + 2 > itemEnd) return emptyList<MplsStreamEntry>() to emptyList()
                val numAngles = bytes[cursor].toInt() and 0xFF
                // number_of_angles(1) + angle_flags(1) + (numAngles - 1) * 10-byte angle entries.
                cursor += 2 + (numAngles - 1).coerceAtLeast(0) * 10
            }
            if (cursor + 16 > itemEnd) return emptyList<MplsStreamEntry>() to emptyList()

            val stnLength = readU16Be(bytes, cursor)
            val stnEnd = minOf(itemEnd, cursor + 2 + stnLength)
            if (stnLength < 14 || cursor + 16 > stnEnd) return emptyList<MplsStreamEntry>() to emptyList()

            // STN_table header: length(2), reserved(2), then 12 single-byte stream counts.
            val numVideo = bytes[cursor + 4].toInt() and 0xFF
            val numPrimaryAudio = bytes[cursor + 5].toInt() and 0xFF
            val numPg = bytes[cursor + 6].toInt() and 0xFF
            var streamPos = cursor + 16

            // Skip primary video stream entries.
            repeat(numVideo) {
                streamPos = skipStnStream(bytes, streamPos, stnEnd) ?: return emptyList<MplsStreamEntry>() to emptyList()
            }

            val audioStreams = ArrayList<MplsStreamEntry>(numPrimaryAudio)
            repeat(numPrimaryAudio) {
                val parsed = readStnStream(bytes, streamPos, stnEnd) ?: return audioStreams to emptyList()
                parsed.first?.let { audioStreams.add(it) }
                streamPos = parsed.second
            }

            val pgStreams = ArrayList<MplsStreamEntry>(numPg)
            repeat(numPg) {
                val parsed = readStnStream(bytes, streamPos, stnEnd) ?: return audioStreams to pgStreams
                parsed.first?.let { pgStreams.add(it) }
                streamPos = parsed.second
            }

            return audioStreams to pgStreams
        } catch (_: IndexOutOfBoundsException) {
            return emptyList<MplsStreamEntry>() to emptyList()
        }
    }

    private fun skipStnStream(bytes: ByteArray, pos: Int, end: Int): Int? {
        if (pos + 1 > end) return null
        val entryLen = bytes[pos].toInt() and 0xFF
        val attrPos = pos + 1 + entryLen
        if (attrPos + 1 > end) return null
        val attrLen = bytes[attrPos].toInt() and 0xFF
        val next = attrPos + 1 + attrLen
        return if (next <= end) next else null
    }

    private fun readStnStream(bytes: ByteArray, pos: Int, end: Int): Pair<MplsStreamEntry?, Int>? {
        if (pos + 1 > end) return null
        val entryLen = bytes[pos].toInt() and 0xFF
        val entryStart = pos + 1
        val attrPos = entryStart + entryLen
        if (attrPos + 1 > end) return null
        val attrLen = bytes[attrPos].toInt() and 0xFF
        val attrStart = attrPos + 1
        val next = attrStart + attrLen
        if (next > end) return null

        val pid = if (entryLen >= 3) {
            val streamType = bytes[entryStart].toInt() and 0xFF
            when (streamType) {
                1 -> readU16Be(bytes, entryStart + 1)
                2, 4 -> if (entryLen >= 5) readU16Be(bytes, entryStart + 3) else 0
                3 -> if (entryLen >= 4) readU16Be(bytes, entryStart + 2) else 0
                else -> 0
            }
        } else {
            0
        }

        val codingType = if (attrLen >= 1) bytes[attrStart].toInt() and 0xFF else 0
        val language = extractStreamLanguage(bytes, attrStart, attrLen, codingType)
        val stream = if (pid != 0 || codingType != 0) {
            MplsStreamEntry(pid = pid, codingType = codingType, language = language)
        } else {
            null
        }
        return stream to next
    }

    private fun extractStreamLanguage(bytes: ByteArray, attrStart: Int, attrLen: Int, codingType: Int): String? {
        val langOffset = when (codingType) {
            // Primary audio coding types: codingType(1) + format/rate(1) + lang(3).
            0x80, 0x81, 0x82, 0x83, 0x84, 0x85, 0x86, 0xA1, 0xA2 -> attrStart + 2
            // PG (0x90) / IG (0x91): codingType(1) + lang(3).
            0x90, 0x91 -> attrStart + 1
            // Text subtitle (0x92): codingType(1) + charCode(1) + lang(3).
            0x92 -> attrStart + 2
            else -> return null
        }
        if (langOffset + 3 > attrStart + attrLen) return null
        val code = readAscii(bytes, langOffset, 3)
        return code.takeIf { it.length == 3 && it.all { ch -> ch in 'a'..'z' || ch in 'A'..'Z' } }?.lowercase()
    }

    private fun parseChapters(
        bytes: ByteArray,
        markSectionStart: Int,
        playItems: List<MplsPlayItem>,
    ): List<MplsChapter> {
        if (markSectionStart <= 0 || markSectionStart + 6 > bytes.size) return emptyList()
        val sectionLen = readU32Be(bytes, markSectionStart).toInt()
        val sectionEnd = minOf(bytes.size, markSectionStart + 4 + sectionLen)
        val numMarks = readU16Be(bytes, markSectionStart + 4)

        val itemCumulativeStartMs = LongArray(playItems.size)
        var accMs = 0L
        for (i in playItems.indices) {
            itemCumulativeStartMs[i] = accMs
            accMs += playItems[i].durationMs
        }

        val chapters = mutableListOf<MplsChapter>()
        var pos = markSectionStart + 6
        var chapterIdx = 0
        for (i in 0 until numMarks) {
            if (pos + 14 > sectionEnd) break
            val markType = bytes[pos + 1].toInt() and 0xFF
            val refToPlayItemId = readU16Be(bytes, pos + 2)
            val markTime45k = readU32Be(bytes, pos + 4)
            if (markType == 1 && refToPlayItemId in playItems.indices) {
                val item = playItems[refToPlayItemId]
                val offset45k = (markTime45k - item.inTime45k).coerceAtLeast(0L)
                val startMs = itemCumulativeStartMs[refToPlayItemId] + (offset45k * 1000L) / CLOCK_45KHZ
                chapters.add(MplsChapter(index = chapterIdx++, startMs = startMs))
            }
            pos += 14
        }
        return chapters
    }

    private val PLAYLIST_TIE_COMPARATOR = Comparator<MplsPlaylist> { a, b ->
        compareByDescending<MplsPlaylist> { it.chapters.size }
            .thenByDescending { pl -> pl.playItems.sumOf { it.audioStreams.size + it.pgStreams.size } }
            .thenBy { playlistNumber(it.name) }
            .thenBy { it.name.lowercase() }
            .compare(a, b)
    }

    private val MAIN_PLAYLIST_COMPARATOR = Comparator<MplsPlaylist> { a, b ->
        compareByDescending<MplsPlaylist> { it.totalDurationMs }
            .then(PLAYLIST_TIE_COMPARATOR)
            .compare(a, b)
    }

    private fun playlistNumber(name: String): Int =
        name.substringBeforeLast('.').toIntOrNull() ?: Int.MAX_VALUE
}

/**
 * Concatenates the physical [UdfExtent] lists for every PlayItem `.m2ts` clip in [playlist] order
 * and merges adjacent contiguous extents.
 */
internal fun resolvePlaylistByteExtents(
    playlist: MplsPlaylist,
    streamFiles: Map<String, UdfEntry>,
): List<UdfExtent> {
    val byLowerName = HashMap<String, UdfEntry>(streamFiles.size * 2)
    for ((key, entry) in streamFiles) {
        byLowerName[key.lowercase()] = entry
        byLowerName[entry.name.lowercase()] = entry
    }

    val merged = mutableListOf<UdfExtent>()
    for (item in playlist.playItems) {
        val key = "${item.clipName}.m2ts".lowercase()
        val entry = byLowerName[key] ?: continue
        for (ext in entry.extents) {
            if (ext.length <= 0L) continue
            val prev = merged.lastOrNull()
            if (prev != null && prev.isoOffset + prev.length == ext.isoOffset) {
                merged[merged.lastIndex] = UdfExtent(prev.isoOffset, prev.length + ext.length)
            } else {
                merged.add(ext)
            }
        }
    }
    return merged
}

private fun readAscii(bytes: ByteArray, offset: Int, length: Int): String {
    val end = minOf(bytes.size, offset + length)
    if (offset >= end) return ""
    return String(CharArray(end - offset) { idx -> (bytes[offset + idx].toInt() and 0xFF).toChar() })
}

private fun readU16Be(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 8) or
        (bytes[offset + 1].toInt() and 0xFF)

private fun readU32Be(bytes: ByteArray, offset: Int): Long =
    ((bytes[offset].toLong() and 0xFFL) shl 24) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
        (bytes[offset + 3].toLong() and 0xFFL)
