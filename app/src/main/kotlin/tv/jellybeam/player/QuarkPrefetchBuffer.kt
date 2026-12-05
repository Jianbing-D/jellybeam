package tv.jellybeam.player

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException

/** A single producer and a sequential reader share a bounded window into one HTTP range. */
internal class QuarkPrefetchBuffer(private val size: Int, capacity: Int = MAX_WINDOW_BYTES) {
    private val bytes = ByteArray(minOf(size, capacity).also { require(it > 0) })
    private val monitor = Object()
    private var published = 0
    private var consumed = 0
    private var failure: IOException? = null

    fun fill(read: (ByteArray, Int, Int) -> Int) {
        var written = 0
        while (written < size) {
            val offset = written % bytes.size
            val available = synchronized(monitor) {
                while (written - consumed == bytes.size && failure == null) awaitChange()
                failure?.let { throw it }
                val free = bytes.size - (written - consumed)
                minOf(free, bytes.size - offset, size - written, 64 * 1024)
            }
            // The reader can free more space while network I/O fills this unpublished region.
            val count = read(bytes, offset, available)
            if (count <= 0) throw EOFException("Incomplete Quark byte range")
            check(count <= available)
            written += count
            synchronized(monitor) {
                failure?.let { throw it }
                published = written
                monitor.notifyAll()
            }
        }
    }

    fun fail(error: IOException) {
        synchronized(monitor) {
            if (failure == null) failure = error
            monitor.notifyAll()
        }
    }

    fun readAt(position: Int, into: ByteArray, offset: Int, length: Int): Int = synchronized(monitor) {
        check(position == consumed)
        while (published == consumed) {
            failure?.let { throw it }
            awaitChange()
        }
        val start = consumed % bytes.size
        val count = minOf(length, published - consumed, bytes.size - start)
        bytes.copyInto(into, offset, start, start + count)
        consumed += count
        monitor.notifyAll()
        count
    }

    private fun awaitChange() {
        try {
            monitor.wait()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Quark read interrupted")
        }
    }

    companion object {
        // Preserve a full 2 MiB ahead per slot even on low-memory TVs with a 256 MiB HTTP range.
        private const val MAX_WINDOW_BYTES = 2 * 1024 * 1024
    }
}
