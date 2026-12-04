package tv.jellybeam.ui.detail

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.jellybeam.ui.cards.testCard

class PhysicalSourcesTest {
    private val entry = testCard(id = "copy-a", positionTicks = 20)
    private val alternate = testCard(id = "copy-b", positionTicks = 50)
    private val choices = listOf(PhysicalSource(entry, "A", true), PhysicalSource(alternate, "B", false))

    @Test
    fun unavailableRepresentativeDefaultsToPlayableCopyWithItsOwnPosition() {
        assertEquals(alternate, preferredPhysicalCard(entry, null, choices))
    }

    @Test
    fun failingExplicitSelectionDoesNotSwitchDuringTheSession() {
        assertEquals(entry, preferredPhysicalCard(entry, entry, choices))
    }

    @Test
    fun undiscoveredOrUnavailableAlternativesRetainCurrentItem() {
        assertEquals(entry, preferredPhysicalCard(entry, null, emptyList()))
        assertEquals(entry, preferredPhysicalCard(entry, null, choices.map { it.copy(unavailable = true) }))
    }
}
