package tv.jellybeam.player.iso

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IsoM2tsStreamTest {

    @Test
    fun tsPositionToM2tsByteOffset_packetZeroAndMidPacket() {
        assertEquals(4L, tsPositionToM2tsByteOffset(0L))
        assertEquals(5L, tsPositionToM2tsByteOffset(1L))
        assertEquals(191L, tsPositionToM2tsByteOffset(187L))
        assertEquals(196L, tsPositionToM2tsByteOffset(188L))
        assertEquals(206L, tsPositionToM2tsByteOffset(198L))
    }

    @Test
    fun tsPositionToM2tsByteOffset_multiGigabyte64BitOffset() {
        // 50_000_000 packets -> ~9.4 GB TS / ~9.6 GB M2TS (exceeds 32-bit signed int).
        val packets = 50_000_000L
        val tsPos = packets * TS_PACKET_SIZE.toLong() + 123L
        val expected = packets * M2TS_PACKET_SIZE.toLong() + M2TS_HEADER_BYTES.toLong() + 123L
        assertEquals(expected, tsPositionToM2tsByteOffset(tsPos))
        assertTrue(expected > Int.MAX_VALUE.toLong())
    }

    @Test
    fun mapLogicalRangeToIsoSpans_singleAndMultiExtentNon192Aligned() {
        // UDF sectors are 2048 bytes (2048 % 192 == 128), so individual extents are not 192-aligned.
        val extents = listOf(
            UdfExtent(isoOffset = 100_000L, length = 2048L),
            UdfExtent(isoOffset = 500_000L, length = 4096L),
            UdfExtent(isoOffset = 900_000L, length = 2048L),
        )

        // Entirely inside first extent.
        assertEquals(
            listOf(UdfExtent(isoOffset = 100_512L, length = 500L)),
            mapLogicalRangeToIsoSpans(extents, logicalOffset = 512L, length = 500L),
        )

        // Spans across all three extents.
        assertEquals(
            listOf(
                UdfExtent(isoOffset = 101_048L, length = 1000L),
                UdfExtent(isoOffset = 500_000L, length = 4096L),
                UdfExtent(isoOffset = 900_000L, length = 500L),
            ),
            mapLogicalRangeToIsoSpans(extents, logicalOffset = 1048L, length = 5596L),
        )

        // Clamped cleanly at end of logical stream.
        assertEquals(
            listOf(UdfExtent(isoOffset = 901_048L, length = 1000L)),
            mapLogicalRangeToIsoSpans(extents, logicalOffset = 2048L + 4096L + 1048L, length = 5000L),
        )

        // Past end returns empty.
        assertEquals(
            emptyList<UdfExtent>(),
            mapLogicalRangeToIsoSpans(extents, logicalOffset = 8192L, length = 192L),
        )
    }

    @Test
    fun stripM2tsToTs_fullPacketsUnalignedStartsAndPartialReads() {
        val packetCount = 12
        val rawM2ts = ByteArray(packetCount * M2TS_PACKET_SIZE)
        val expectedTs = ByteArray(packetCount * TS_PACKET_SIZE)

        for (p in 0 until packetCount) {
            val mBase = p * M2TS_PACKET_SIZE
            // 4-byte synthetic BDAV arrival timestamp header.
            rawM2ts[mBase] = 0xAA.toByte()
            rawM2ts[mBase + 1] = 0xBB.toByte()
            rawM2ts[mBase + 2] = p.toByte()
            rawM2ts[mBase + 3] = 0xCC.toByte()

            val tBase = p * TS_PACKET_SIZE
            for (j in 0 until TS_PACKET_SIZE) {
                val b = if (j == 0) 0x47.toByte() else ((p * 31 + j) and 0xFF).toByte()
                rawM2ts[mBase + M2TS_HEADER_BYTES + j] = b
                expectedTs[tBase + j] = b
            }
        }

        // 1. Full buffer conversion from logical offset 0.
        val fullOut = ByteArray(expectedTs.size)
        val fullWritten = stripM2tsToTs(
            m2ts = rawM2ts,
            m2tsOffset = 0,
            m2tsLen = rawM2ts.size,
            startM2tsLogicalPos = 0L,
            out = fullOut,
            outOffset = 0,
            maxOutLen = fullOut.size,
        )
        assertEquals(expectedTs.size, fullWritten)
        assertArrayEquals(expectedTs, fullOut)

        // 2. Unaligned start in the middle of packet 2, crossing multiple packet boundaries.
        val startTs = 2 * TS_PACKET_SIZE + 53
        val startM2ts = tsPositionToM2tsByteOffset(startTs.toLong()).toInt()
        val unalignedLen = 3 * TS_PACKET_SIZE + 17
        val unalignedOut = ByteArray(unalignedLen)
        val unalignedWritten = stripM2tsToTs(
            m2ts = rawM2ts,
            m2tsOffset = startM2ts,
            m2tsLen = rawM2ts.size - startM2ts,
            startM2tsLogicalPos = startM2ts.toLong(),
            out = unalignedOut,
            outOffset = 0,
            maxOutLen = unalignedLen,
        )
        assertEquals(unalignedLen, unalignedWritten)
        assertArrayEquals(
            expectedTs.copyOfRange(startTs, startTs + unalignedLen),
            unalignedOut,
        )

        // 3. Chunked incremental reads (e.g. 2048-byte UDF sector chunks -> arbitrary small out reads).
        val chunkedOut = ByteArray(expectedTs.size)
        var logicalPos = 0L
        var outPos = 0
        val step = 137 // prime step crossing both 4-byte headers and 192-byte boundaries
        while (logicalPos < rawM2ts.size) {
            val sliceLen = minOf(step, rawM2ts.size - logicalPos.toInt())
            val n = stripM2tsToTs(
                m2ts = rawM2ts,
                m2tsOffset = logicalPos.toInt(),
                m2tsLen = sliceLen,
                startM2tsLogicalPos = logicalPos,
                out = chunkedOut,
                outOffset = outPos,
                maxOutLen = chunkedOut.size - outPos,
            )
            outPos += n
            logicalPos += sliceLen.toLong()
        }
        assertEquals(expectedTs.size, outPos)
        assertArrayEquals(expectedTs, chunkedOut)
    }

    @Test
    fun stripM2tsToTs_tracksExactM2tsBytesConsumedForSmallOutLimit() {
        val rawM2ts = ByteArray(3 * M2TS_PACKET_SIZE) { it.toByte() }
        val out = ByteArray(100)
        // Start at byte 2 (inside the 4-byte header of packet 0).
        val startLogical = 2L
        val produced = stripM2tsToTs(
            m2ts = rawM2ts,
            m2tsOffset = 2,
            m2tsLen = rawM2ts.size - 2,
            startM2tsLogicalPos = startLogical,
            out = out,
            outOffset = 0,
            maxOutLen = 100,
        )
        assertEquals(100, produced)
        // Should skip 2 remaining header bytes (bytes 2..3) then copy 100 payload bytes (bytes 4..103).
        assertEquals(102L, m2tsBytesConsumedForTsOutput(startLogical, produced))
    }

    @Test
    fun buildVirtualTsExtents_andTotalVirtualTsBytes_handleNon192AlignedExtents() {
        // Two 2048-byte extents = 4096 M2TS bytes -> 21 full 192-byte packets (4032 bytes) + 64 remainder.
        val extents = listOf(
            UdfExtent(isoOffset = 10_000L, length = 2048L),
            UdfExtent(isoOffset = 20_000L, length = 2048L),
        )
        assertEquals(21L * TS_PACKET_SIZE.toLong(), totalVirtualTsBytes(4096L))
        val virtual = buildVirtualTsExtents(extents)
        assertEquals(2, virtual.size)
        assertEquals(0L, virtual[0].tsStart)
        assertEquals(virtual[0].tsLength, virtual[1].tsStart)
        // Cumulative TS length covers complete packets plus partial payload of the final incomplete packet.
        assertEquals(m2tsLogicalOffsetToTsPosition(4096L), virtual[1].tsStart + virtual[1].tsLength)
    }

    @Test
    fun isIsoPathOrHeaders_detectsIsoUrlsAndContentDisposition() {
        assertTrue(
            isIsoPathOrHeaders(
                "https://cdn.example.invalid/files/sample_disc.iso?token=abc&expires=123",
                emptyMap(),
            ),
        )
        assertTrue(
            isIsoPathOrHeaders(
                "https://cdn.example.invalid/files/SAMPLE%20DISC.ISO#frag",
                emptyMap(),
            ),
        )
        assertTrue(
            isIsoPathOrHeaders(
                "https://media.example.invalid/Videos/12345/stream?static=true",
                mapOf("Content-Disposition" to listOf("attachment; filename=\"disc_image.iso\"")),
            ),
        )
        assertTrue(
            isIsoPathOrHeaders(
                "https://media.example.invalid/Videos/12345/stream?static=true",
                mapOf("content-disposition" to listOf("inline; filename*=UTF-8''sample%20film.ISO")),
            ),
        )
        assertFalse(
            isIsoPathOrHeaders(
                "https://cdn.example.invalid/files/sample_video.mkv?iso=1",
                emptyMap(),
            ),
        )
        assertFalse(
            isIsoPathOrHeaders(
                "https://cdn.example.invalid/files/sample_video.mp4",
                mapOf("Content-Disposition" to listOf("attachment; filename=\"sample_video.mp4\"")),
            ),
        )
    }
}
