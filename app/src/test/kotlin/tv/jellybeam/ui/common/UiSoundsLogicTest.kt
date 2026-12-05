package tv.jellybeam.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.jellybeam.ui.focus.latestBringIntoViewDelta

/** Pure-logic coverage for [DpadSoundGate] and [latestBringIntoViewDelta]. */
class UiSoundsLogicTest {

    @Test
    fun `programmatic focus move with no prior dpad press is silent`() {
        val gate = DpadSoundGate(windowMs = 250L)
        assertNull(gate.consumeFocusMove(uptimeMs = 1_000L))
    }

    @Test
    fun `focus move within window returns direction once then deduplicates`() {
        val gate = DpadSoundGate(windowMs = 250L)
        gate.onDpadDown(uptimeMs = 1_000L, direction = DpadSoundGate.DIR_LEFT)

        assertEquals(DpadSoundGate.DIR_LEFT, gate.consumeFocusMove(uptimeMs = 1_120L))
        assertNull(gate.consumeFocusMove(uptimeMs = 1_130L))
    }

    @Test
    fun `focus move at exact window boundary still fires and past window is silent`() {
        val atEdge = DpadSoundGate(windowMs = 250L)
        atEdge.onDpadDown(uptimeMs = 1_000L, direction = DpadSoundGate.DIR_UP)
        assertEquals(DpadSoundGate.DIR_UP, atEdge.consumeFocusMove(uptimeMs = 1_250L))

        val expired = DpadSoundGate(windowMs = 250L)
        expired.onDpadDown(uptimeMs = 1_000L, direction = DpadSoundGate.DIR_DOWN)
        assertNull(expired.consumeFocusMove(uptimeMs = 1_251L))
    }

    @Test
    fun `new dpad press re-arms gate with updated direction`() {
        val gate = DpadSoundGate(windowMs = 250L)
        gate.onDpadDown(uptimeMs = 1_000L, direction = DpadSoundGate.DIR_RIGHT)
        assertEquals(DpadSoundGate.DIR_RIGHT, gate.consumeFocusMove(uptimeMs = 1_050L))
        assertNull(gate.consumeFocusMove(uptimeMs = 1_080L))

        gate.onDpadDown(uptimeMs = 1_300L, direction = DpadSoundGate.DIR_DOWN)
        assertEquals(DpadSoundGate.DIR_DOWN, gate.consumeFocusMove(uptimeMs = 1_340L))
    }

    @Test
    fun `latestBringIntoViewDelta scrolls minimally and clamps tall targets to viewport from top`() {
        assertEquals(0f, latestBringIntoViewDelta(targetTop = 40f, targetBottom = 200f, viewportHeight = 600f), 0f)
        assertEquals(-50f, latestBringIntoViewDelta(targetTop = -50f, targetBottom = 100f, viewportHeight = 600f), 0f)
        assertEquals(120f, latestBringIntoViewDelta(targetTop = 500f, targetBottom = 720f, viewportHeight = 600f), 0f)
        // Tall target (900px in 600px viewport) starting at y=100 clamps bottom to 700 -> delta = +100.
        assertEquals(100f, latestBringIntoViewDelta(targetTop = 100f, targetBottom = 1_000f, viewportHeight = 600f), 0f)
        // Tall target starting above viewport aligns its top edge to 0.
        assertEquals(-80f, latestBringIntoViewDelta(targetTop = -80f, targetBottom = 820f, viewportHeight = 600f), 0f)
        // Content-space target above a scrolled viewport must scroll back up.
        assertEquals(-380f, latestBringIntoViewDelta(targetTop = 120f, targetBottom = 220f, viewportHeight = 600f, scrollOffset = 500f), 0f)
    }
}
