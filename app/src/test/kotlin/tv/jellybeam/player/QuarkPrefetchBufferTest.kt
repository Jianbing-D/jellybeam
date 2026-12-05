package tv.jellybeam.player

import java.io.EOFException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QuarkPrefetchBufferTest {
    @Test fun readerCanConsumePrefixWhileProducerWaitsForRest() {
        val buffer = QuarkPrefetchBuffer(4)
        val pool = Executors.newSingleThreadExecutor()
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val fill = pool.submit {
                buffer.fill { bytes, offset, _ ->
                    if (offset == 2) {
                        waiting.countDown()
                        check(release.await(2, TimeUnit.SECONDS))
                    }
                    bytes[offset] = offset.toByte()
                    bytes[offset + 1] = (offset + 1).toByte()
                    2
                }
            }
            check(waiting.await(2, TimeUnit.SECONDS))
            val out = ByteArray(4)
            assertEquals(2, buffer.readAt(0, out, 0, 4))
            release.countDown()
            fill.get(2, TimeUnit.SECONDS)
            assertEquals(2, buffer.readAt(2, out, 2, 2))
            assertArrayEquals(byteArrayOf(0, 1, 2, 3), out)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun cancellationReleasesBlockedReader() {
        val buffer = QuarkPrefetchBuffer(2)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val read = pool.submit<Throwable> {
                assertThrows(InterruptedIOException::class.java) { buffer.readAt(0, ByteArray(2), 0, 2) }
            }
            buffer.fail(InterruptedIOException("cancelled"))
            assertEquals("cancelled", read.get(2, TimeUnit.SECONDS).message)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun truncatedBodyFailsWithoutExposingZeroFilledTail() {
        val buffer = QuarkPrefetchBuffer(4)
        val error = assertThrows(EOFException::class.java) {
            buffer.fill { bytes, offset, _ -> if (offset == 0) { bytes[0] = 8; 1 } else -1 }
        }
        buffer.fail(error)
        val out = ByteArray(4)
        assertEquals(1, buffer.readAt(0, out, 0, 4))
        assertEquals(8, out[0].toInt())
        assertThrows(EOFException::class.java) { buffer.readAt(1, out, 1, 3) }
    }
}
