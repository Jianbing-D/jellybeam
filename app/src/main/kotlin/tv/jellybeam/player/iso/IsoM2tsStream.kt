package tv.jellybeam.player.iso

import android.net.Uri
import java.io.ByteArrayOutputStream

internal const val M2TS_PACKET_SIZE = 192
internal const val TS_PACKET_SIZE = 188
internal const val M2TS_HEADER_BYTES = 4

/**
 * Pure summary of one physical M2TS extent projected onto the virtual 188-byte TS stream.
 * Because UDF extents are 2048-byte sector aligned (2048 % 192 != 0), byte-level reads use
 * [tsPositionToM2tsByteOffset], [mapLogicalRangeToIsoSpans], and [stripM2tsToTs] over the
 * concatenated M2TS stream rather than assuming per-extent 192-byte alignment.
 */
internal data class VirtualTsExtent(
    val tsStart: Long,
    val tsLength: Long,
    val m2tsIsoOffset: Long,
    val m2tsLength: Long,
)

/**
 * Projects [m2tsExtents] onto their approximate virtual TS offsets, tracking cumulative complete
 * packets across the concatenated logical M2TS stream.
 */
internal fun buildVirtualTsExtents(m2tsExtents: List<UdfExtent>): List<VirtualTsExtent> {
    if (m2tsExtents.isEmpty()) return emptyList()
    val result = ArrayList<VirtualTsExtent>(m2tsExtents.size)
    var logicalM2ts = 0L
    var previousTsEnd = 0L
    for (extent in m2tsExtents) {
        if (extent.length <= 0L) continue
        logicalM2ts += extent.length
        val newTsEnd = m2tsLogicalOffsetToTsPosition(logicalM2ts)
        val tsLen = (newTsEnd - previousTsEnd).coerceAtLeast(0L)
        result.add(
            VirtualTsExtent(
                tsStart = previousTsEnd,
                tsLength = tsLen,
                m2tsIsoOffset = extent.isoOffset,
                m2tsLength = extent.length,
            ),
        )
        previousTsEnd = newTsEnd
    }
    return result
}

/** Total virtual 188-byte TS stream size for a concatenated M2TS byte stream of [totalM2tsBytes]. */
internal fun totalVirtualTsBytes(totalM2tsBytes: Long): Long {
    if (totalM2tsBytes <= 0L) return 0L
    return (totalM2tsBytes / M2TS_PACKET_SIZE.toLong()) * TS_PACKET_SIZE.toLong()
}

/** Maps a logical byte offset inside the concatenated M2TS stream to how many 188-byte TS payload bytes precede it. */
internal fun m2tsLogicalOffsetToTsPosition(m2tsLogicalPos: Long): Long {
    if (m2tsLogicalPos <= 0L) return 0L
    val packetIndex = m2tsLogicalPos / M2TS_PACKET_SIZE.toLong()
    val inPacket = m2tsLogicalPos % M2TS_PACKET_SIZE.toLong()
    val payloadInPacket = (inPacket - M2TS_HEADER_BYTES.toLong()).coerceAtLeast(0L)
    return packetIndex * TS_PACKET_SIZE.toLong() + payloadInPacket
}

/**
 * Maps a byte position in the virtual 188-byte TS stream to the corresponding logical byte offset
 * inside the concatenated 192-byte M2TS byte stream (always landing past the 4-byte BDAV header).
 */
internal fun tsPositionToM2tsByteOffset(tsPosition: Long): Long {
    require(tsPosition >= 0L) { "tsPosition must be non-negative: $tsPosition" }
    val packetIndex = tsPosition / TS_PACKET_SIZE.toLong()
    val inPacket = tsPosition % TS_PACKET_SIZE.toLong()
    return packetIndex * M2TS_PACKET_SIZE.toLong() + M2TS_HEADER_BYTES.toLong() + inPacket
}

/**
 * Maps a logical range `[logicalOffset, logicalOffset + length)` in the concatenated M2TS stream
 * to physical `(isoOffset, spanLength)` slices across [extents] using binary search.
 */
internal fun mapLogicalRangeToIsoSpans(
    extents: List<UdfExtent>,
    logicalOffset: Long,
    length: Long,
): List<UdfExtent> {
    if (extents.isEmpty() || length <= 0L || logicalOffset < 0L) return emptyList()

    val starts = LongArray(extents.size)
    var cumulative = 0L
    for (i in extents.indices) {
        starts[i] = cumulative
        cumulative += extents[i].length.coerceAtLeast(0L)
    }
    if (logicalOffset >= cumulative) return emptyList()

    val clampedLength = minOf(length, cumulative - logicalOffset)
    var index = binarySearchExtentIndex(starts, logicalOffset)
    val spans = ArrayList<UdfExtent>()
    var remaining = clampedLength
    var cursor = logicalOffset

    while (remaining > 0L && index < extents.size) {
        val ext = extents[index]
        if (ext.length > 0L) {
            val offsetInExtent = cursor - starts[index]
            val available = ext.length - offsetInExtent
            if (available > 0L) {
                val take = minOf(remaining, available)
                spans.add(UdfExtent(isoOffset = ext.isoOffset + offsetInExtent, length = take))
                cursor += take
                remaining -= take
            }
        }
        index++
    }
    return spans
}

private fun binarySearchExtentIndex(starts: LongArray, target: Long): Int {
    var lo = 0
    var hi = starts.size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val midVal = starts[mid]
        if (midVal <= target) {
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return (lo - 1).coerceAtLeast(0)
}

/**
 * Copies 188-byte TS payload bytes from an arbitrary slice of a 192-byte M2TS stream starting at
 * [startM2tsLogicalPos] into [out], skipping every 4-byte BDAV header (`logicalPos % 192 < 4`).
 * Returns the number of TS bytes written to [out], bounded by [maxOutLen].
 */
internal fun stripM2tsToTs(
    m2ts: ByteArray,
    m2tsOffset: Int,
    m2tsLen: Int,
    startM2tsLogicalPos: Long,
    out: ByteArray,
    outOffset: Int,
    maxOutLen: Int,
): Int {
    if (m2tsLen <= 0 || maxOutLen <= 0) return 0
    var src = m2tsOffset
    val srcEnd = m2tsOffset + m2tsLen
    var dst = outOffset
    var outRemaining = maxOutLen
    var logicalPos = startM2tsLogicalPos

    while (src < srcEnd && outRemaining > 0) {
        val inPacket = (logicalPos % M2TS_PACKET_SIZE.toLong()).toInt()
        if (inPacket < M2TS_HEADER_BYTES) {
            val skip = minOf(M2TS_HEADER_BYTES - inPacket, srcEnd - src)
            src += skip
            logicalPos += skip.toLong()
        } else {
            val payloadLeftInPacket = M2TS_PACKET_SIZE - inPacket
            val copy = minOf(payloadLeftInPacket, srcEnd - src, outRemaining)
            System.arraycopy(m2ts, src, out, dst, copy)
            src += copy
            dst += copy
            outRemaining -= copy
            logicalPos += copy.toLong()
        }
    }
    return dst - outOffset
}

/**
 * Computes how many M2TS logical bytes are consumed when [stripM2tsToTs] produces [tsBytesWritten]
 * payload bytes starting from [startM2tsLogicalPos].
 */
internal fun m2tsBytesConsumedForTsOutput(startM2tsLogicalPos: Long, tsBytesWritten: Int): Long {
    if (tsBytesWritten <= 0) return 0L
    var logicalPos = startM2tsLogicalPos
    var remaining = tsBytesWritten.toLong()
    while (remaining > 0L) {
        val inPacket = logicalPos % M2TS_PACKET_SIZE.toLong()
        if (inPacket < M2TS_HEADER_BYTES.toLong()) {
            logicalPos += M2TS_HEADER_BYTES.toLong() - inPacket
        } else {
            val payloadLeft = M2TS_PACKET_SIZE.toLong() - inPacket
            val take = minOf(payloadLeft, remaining)
            logicalPos += take
            remaining -= take
        }
    }
    return logicalPos - startM2tsLogicalPos
}

/**
 * Pure check for whether a resolved URL or HTTP response headers indicate an `.iso` disk image.
 * Checks the URL path (ignoring query/fragment) and `Content-Disposition` filename parameters.
 */
internal fun isIsoUrlOrHeaders(uri: Uri?, responseHeaders: Map<String, List<String>>): Boolean =
    isIsoPathOrHeaders(uri?.path ?: uri?.toString(), responseHeaders)

/**
 * Pure JVM-testable variant of [isIsoUrlOrHeaders] that does not depend on Android [Uri.parse].
 */
internal fun isIsoPathOrHeaders(urlOrPath: String?, responseHeaders: Map<String, List<String>>): Boolean {
    if (hasIsoExtension(urlOrPath)) return true
    for ((key, values) in responseHeaders) {
        if (!key.equals("Content-Disposition", ignoreCase = true)) continue
        for (value in values) {
            if (contentDispositionHasIsoFilename(value)) return true
        }
    }
    return false
}

internal fun hasIsoExtension(urlOrPath: String?): Boolean {
    if (urlOrPath.isNullOrBlank()) return false
    val withoutFragment = urlOrPath.substringBefore('#')
    val withoutQuery = withoutFragment.substringBefore('?')
    val decoded = percentDecodeUtf8(withoutQuery).trimEnd('/')
    return decoded.endsWith(".iso", ignoreCase = true)
}

private fun contentDispositionHasIsoFilename(headerValue: String): Boolean {
    val parts = headerValue.split(';')
    for (part in parts) {
        val trimmed = part.trim()
        val eq = trimmed.indexOf('=')
        if (eq <= 0) continue
        val paramName = trimmed.substring(0, eq).trim()
        if (!paramName.equals("filename", ignoreCase = true) &&
            !paramName.equals("filename*", ignoreCase = true)
        ) {
            continue
        }
        var raw = trimmed.substring(eq + 1).trim().trim('"', '\'')
        if (paramName.equals("filename*", ignoreCase = true)) {
            val secondQuote = raw.indexOf("''")
            if (secondQuote >= 0) raw = raw.substring(secondQuote + 2)
        }
        if (percentDecodeUtf8(raw).endsWith(".iso", ignoreCase = true)) return true
    }
    return false
}

private fun percentDecodeUtf8(value: String): String {
    if ('%' !in value) return value
    val out = ByteArrayOutputStream(value.length)
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        if (ch == '%' && i + 2 < value.length) {
            val hi = Character.digit(value[i + 1], 16)
            val lo = Character.digit(value[i + 2], 16)
            if (hi >= 0 && lo >= 0) {
                out.write((hi shl 4) or lo)
                i += 3
                continue
            }
        }
        val bytes = ch.toString().toByteArray(Charsets.UTF_8)
        out.write(bytes)
        i++
    }
    return out.toString(Charsets.UTF_8.name())
}
