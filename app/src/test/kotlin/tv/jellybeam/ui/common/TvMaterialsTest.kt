package tv.jellybeam.ui.common

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.jellybeam.ui.cards.snappedFocusScale
import tv.jellybeam.ui.theme.DEFAULT_HORIZONTAL_SCRIM_STOPS
import tv.jellybeam.ui.theme.DEFAULT_VERTICAL_SCRIM_STOPS
import tv.jellybeam.ui.theme.combinedScrimAlpha
import tv.jellybeam.ui.theme.sampleStopsAlpha

/** Pure JVM tests pinning dithering bounds, pixel-snapped focus scale, and baked scrim alpha math. */
class TvMaterialsTest {

    @Test
    fun `ditherOffset stays within -2 to 2 and varies across coordinates`() {
        val seen = mutableSetOf<Int>()
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                val offset = ditherOffset(x, y)
                assertTrue("offset $offset out of [-2, 2] at ($x, $y)", offset in -2..2)
                seen.add(offset)
            }
        }
        assertEquals(setOf(-2, -1, 0, 1, 2), seen)
        assertEquals(ditherOffset(17, 42), ditherOffset(17, 42))
    }

    @Test
    fun `snappedFocusScale rounds expansion to even integer pixel delta`() {
        for (base in listOf(120f, 150f, 185f, 240f, 320f, 413f)) {
            val scale = snappedFocusScale(base, 1.05f)
            val expanded = base * scale
            val delta = expanded - base
            val roundedDelta = delta.roundToInt()
            assertEquals("expanded delta should be integer for base=$base", roundedDelta.toFloat(), delta, 0.001f)
            assertEquals("expanded delta should be even for base=$base", 0, roundedDelta % 2)
        }
        // Concrete check: 200 * 0.05 = 10 -> halfDelta = 5 -> delta = 10 -> 1.05f
        assertEquals(1.05f, snappedFocusScale(200f, 1.05f), 0.0001f)
        // Concrete check: 150 * 0.05 = 7.5 -> halfDelta = round(3.75) = 4 -> delta = 8 -> 158 / 150
        assertEquals(158f / 150f, snappedFocusScale(150f, 1.05f), 0.0001f)
    }

    @Test
    fun `snappedFocusScale handles non-positive base and non-expanding scale`() {
        assertEquals(1.05f, snappedFocusScale(0f, 1.05f), 0f)
        assertEquals(1.05f, snappedFocusScale(-100f, 1.05f), 0f)
        assertEquals(1f, snappedFocusScale(200f, 1f), 0f)
        assertEquals(0.95f, snappedFocusScale(200f, 0.95f), 0f)
    }

    @Test
    fun `sampleStopsAlpha interpolates linearly and clamps endpoints`() {
        val stops = listOf(0.2f to 1.0f, 0.6f to 0.2f)
        assertEquals(1.0f, sampleStopsAlpha(stops, 0.0f), 0.0001f)
        assertEquals(1.0f, sampleStopsAlpha(stops, 0.2f), 0.0001f)
        assertEquals(0.6f, sampleStopsAlpha(stops, 0.4f), 0.0001f)
        assertEquals(0.2f, sampleStopsAlpha(stops, 0.6f), 0.0001f)
        assertEquals(0.2f, sampleStopsAlpha(stops, 1.0f), 0.0001f)
        // Unsorted stops still sample identically.
        assertEquals(0.6f, sampleStopsAlpha(stops.reversed(), 0.4f), 0.0001f)
        assertEquals(0f, sampleStopsAlpha(emptyList(), 0.5f), 0f)
    }

    @Test
    fun `combinedScrimAlpha matches Porter-Duff SrcOver and stays bounded`() {
        assertEquals(0f, combinedScrimAlpha(0f, 0f), 0.0001f)
        assertEquals(1f, combinedScrimAlpha(1f, 0f), 0.0001f)
        assertEquals(1f, combinedScrimAlpha(0f, 1f), 0.0001f)
        assertEquals(0.75f, combinedScrimAlpha(0.5f, 0.5f), 0.0001f)
        assertEquals(0.84f, combinedScrimAlpha(0.6f, 0.6f), 0.0001f)

        // Check default Home scrim corners: text edge (x=0, y=bottom) is fully opaque 1.0,
        // and every point stays within [0, 1] and >= max(hAlpha, vAlpha).
        val textEdgeBottom = combinedScrimAlpha(
            sampleStopsAlpha(DEFAULT_HORIZONTAL_SCRIM_STOPS, 0f),
            sampleStopsAlpha(DEFAULT_VERTICAL_SCRIM_STOPS, 0f),
        )
        assertEquals(1f, textEdgeBottom, 0.0001f)

        val textEdgeTop = combinedScrimAlpha(
            sampleStopsAlpha(DEFAULT_HORIZONTAL_SCRIM_STOPS, 0f),
            sampleStopsAlpha(DEFAULT_VERTICAL_SCRIM_STOPS, 1f),
        )
        assertEquals(1f, textEdgeTop, 0.0001f)

        val farCornerTop = combinedScrimAlpha(
            sampleStopsAlpha(DEFAULT_HORIZONTAL_SCRIM_STOPS, 1f),
            sampleStopsAlpha(DEFAULT_VERTICAL_SCRIM_STOPS, 1f),
        )
        assertEquals(0.04f, farCornerTop, 0.0001f)

        for (stepX in 0..10) {
            val fx = stepX / 10f
            val h = sampleStopsAlpha(DEFAULT_HORIZONTAL_SCRIM_STOPS, fx)
            for (stepY in 0..10) {
                val fy = stepY / 10f
                val v = sampleStopsAlpha(DEFAULT_VERTICAL_SCRIM_STOPS, fy)
                val c = combinedScrimAlpha(h, v)
                assertTrue("combined alpha $c out of [0, 1]", c in 0f..1f)
                assertTrue("combined alpha $c < max($h, $v)", c + 1e-6f >= maxOf(h, v))
            }
        }
    }
}
