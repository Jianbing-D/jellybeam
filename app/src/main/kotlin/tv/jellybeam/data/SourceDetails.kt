package tv.jellybeam.data

import java.util.Locale

/** Reported stream information and separately attributed original filename hints for the same item. */
data class SourceDetails(val streams: List<String>, val filename: String?, val filenameTags: List<String>)

internal fun originalBasename(path: String?): String? {
    val value = path?.trim()?.replace('\\', '/') ?: return null
    if (value.contains("://") || value.any { it.isISOControl() || it == '?' || it == '#' || it == '=' }) return null
    return value.substringAfterLast('/').takeIf { it.isNotBlank() && it.length <= 255 && !it.endsWith(".strm", true) }
}

private fun token(pattern: String) = Regex("(?<![A-Za-z0-9])(?:$pattern)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
private val filenameQualities = listOf(
    token("8K|4320p") to "8K", token("4K|2160p") to "4K", token("1080[pi]") to null, token("720p") to "720p",
    token("UHD") to "UHD", token("ISO") to "ISO", token("Blu[ .-]?Ray") to "Blu-ray",
    token("REMUX") to "REMUX", token("WEB[ .-]?DL") to "WEB-DL", token("WEB[ .-]?Rip") to "WEBRip",
    token("Dolby[ .-]?Vision|DoVi|DV") to "Dolby Vision", token("HDR10\\+|HDR10Plus|HDR10|HDR|HLG") to null,
    token("HEVC|[hx][ .-]?265") to "HEVC", token("AVC|[hx][ .-]?264") to "H.264",
    token("AV1|VP9") to null, token("DTS[ .-]?HD[ .-]?MA") to "DTS-HD MA",
    token("TrueHD|AAC|FLAC|Atmos|DDP|EAC3|AC3") to null,
)

internal fun filenameTags(filename: String?): List<String> {
    if (filename == null) return emptyList()
    return filenameQualities.mapNotNull { (regex, normalized) ->
        regex.find(filename)?.let { normalized ?: it.value.uppercase(Locale.ROOT) }
    }.distinct()
}
