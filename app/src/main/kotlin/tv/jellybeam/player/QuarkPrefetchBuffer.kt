package tv.jellybeam.player

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException

/** One producer writes unpublished bytes; readers only see the prefix published under the monitor. */
internal class QuarkPrefetchBuffer(size: Int) {
    private val bytes = ByteArray(size)
    private val monitor = Object()
    private var published = 0
    private var failure: IOException? = null

    fun fill(read: (ByteArray, Int, Int) -> Int) {
        var written = 0
        while (written < bytes.size) {
            synchronized(monitor) { failure?.let { throw it } }
            val count = read(bytes, written, minOf(bytes.size - written, 64 * 1024))
            if (count <= 0) throw EOFException("Incomplete Quark byte range")
            written += count
            synchronized(monitor) {
                published = written
                monitor.notifyAll()
            }
        }
    }

    fun fail(error: IOException) {
        synchronized(monitor) {
            failure = error
            monitor.notifyAll()
        }
    }

    fun readAt(position: Int, into: ByteArray, offset: Int, length: Int): Int = synchronized(monitor) {
        while (published <= position) {
            failure?.let { throw it }
            try {
                monitor.wait()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Quark read interrupted")
            }
        }
        val count = minOf(length, published - position)
        bytes.copyInto(into, offset, position, position + count)
        count
    }
}
