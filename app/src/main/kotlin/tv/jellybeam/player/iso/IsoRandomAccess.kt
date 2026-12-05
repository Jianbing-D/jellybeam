package tv.jellybeam.player.iso

import java.io.EOFException
import java.io.IOException

/** Random-access byte source over a remote or local ISO image. */
internal interface IsoRandomAccess {
    val totalLength: Long

    /** Reads exactly [length] bytes starting at [offset], throwing [IOException] or [EOFException] if out of range or truncated. */
    @Throws(IOException::class)
    fun readFully(offset: Long, length: Int): ByteArray
}

/**
 * Aligned LRU page cache over an [IsoRandomAccess] so small sector reads coalesce into a few
 * larger range requests.
 */
internal class PagedIsoReader(
    private val backing: IsoRandomAccess,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val maxPages: Int = DEFAULT_MAX_PAGES,
) : IsoRandomAccess {
    init {
        require(pageSize > 0) { "pageSize must be positive" }
        require(maxPages > 0) { "maxPages must be positive" }
    }

    override val totalLength: Long
        get() = backing.totalLength

    private val pageCache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > maxPages
    }

    @Throws(IOException::class)
    override fun readFully(offset: Long, length: Int): ByteArray {
        if (length < 0) throw IOException("Negative read length: $length")
        if (offset < 0L) throw IOException("Negative read offset: $offset")
        if (length == 0) return ByteArray(0)
        val total = backing.totalLength
        if (offset > total || length.toLong() > total - offset) {
            throw EOFException("Read [$offset, ${offset + length.toLong()}) exceeds ISO length $total")
        }

        val out = ByteArray(length)
        var written = 0
        var cursor = offset
        val pageSizeLong = pageSize.toLong()

        while (written < length) {
            val pageIndex = cursor / pageSizeLong
            val pageStart = pageIndex * pageSizeLong
            val inPageOffset = (cursor - pageStart).toInt()
            val page = loadPage(pageIndex, pageStart, total)
            val available = page.size - inPageOffset
            if (available <= 0) {
                throw EOFException("Short page read at offset $cursor (page $pageIndex)")
            }
            val copyLen = minOf(length - written, available)
            page.copyInto(out, destinationOffset = written, startIndex = inPageOffset, endIndex = inPageOffset + copyLen)
            written += copyLen
            cursor += copyLen.toLong()
        }
        return out
    }

    @Throws(IOException::class)
    private fun loadPage(pageIndex: Long, pageStart: Long, total: Long): ByteArray {
        synchronized(pageCache) {
            pageCache[pageIndex]?.let { return it }
        }
        val expectedLength = minOf(pageSize.toLong(), total - pageStart).toInt()
        val fetched = backing.readFully(pageStart, expectedLength)
        if (fetched.size < expectedLength) {
            throw EOFException("Short backing read at $pageStart: got ${fetched.size}, expected $expectedLength")
        }
        synchronized(pageCache) {
            pageCache[pageIndex] = fetched
        }
        return fetched
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 65536
        const val DEFAULT_MAX_PAGES = 64
    }
}
