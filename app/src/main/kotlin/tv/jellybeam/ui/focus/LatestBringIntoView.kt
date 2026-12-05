package tv.jellybeam.ui.focus

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import kotlin.coroutines.cancellation.CancellationException

/**
 * Pure helper: clamps [targetTop]..[targetBottom] to [viewportHeight] from its top edge and
 * returns the minimal scroll delta to bring it inside `scrollOffset..(scrollOffset + viewportHeight)`.
 */
internal fun latestBringIntoViewDelta(
    targetTop: Float,
    targetBottom: Float,
    viewportHeight: Float,
    scrollOffset: Float = 0f,
): Float {
    if (viewportHeight <= 0f) return 0f
    val relTop = targetTop - scrollOffset
    val relBottom = targetBottom - scrollOffset
    val clampedBottom = if (relBottom - relTop > viewportHeight) {
        relTop + viewportHeight
    } else {
        relBottom
    }
    return when {
        relTop < 0f && clampedBottom > viewportHeight -> 0f
        relTop < 0f -> relTop
        clampedBottom > viewportHeight -> clampedBottom - viewportHeight
        else -> 0f
    }
}

/**
 * Intercepts descendant bring-into-view requests right after `.verticalScroll(scrollState)` so rapid
 * D-pad repeats cancel any stale scroll animation and forward the clamped target rect straight to
 * `verticalScroll`'s own bring-into-view responder (preserving `LocalBringIntoViewSpec` and scroll
 * coordinates in both Up and Down directions).
 */
internal fun Modifier.latestBringIntoView(scrollState: ScrollState): Modifier =
    this then LatestBringIntoViewElement(scrollState)

private data class LatestBringIntoViewElement(
    private val scrollState: ScrollState,
) : ModifierNodeElement<LatestBringIntoViewNode>() {
    override fun create() = LatestBringIntoViewNode(scrollState)

    override fun update(node: LatestBringIntoViewNode) {
        node.scrollState = scrollState
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "latestBringIntoView"
        properties["scrollState"] = scrollState
    }
}

private class LatestBringIntoViewNode(
    var scrollState: ScrollState,
) : Modifier.Node(), BringIntoViewModifierNode, LayoutAwareModifierNode {

    private var hasBeenPlaced = false
    private val mutex = MutatorMutex()
    private var pendingRequests = 0

    override fun onPlaced(coordinates: LayoutCoordinates) {
        hasBeenPlaced = true
    }

    override fun onDetach() {
        hasBeenPlaced = false
        pendingRequests = 0
    }

    override suspend fun bringIntoView(
        childCoordinates: LayoutCoordinates,
        boundsProvider: () -> Rect?,
    ) {
        val replacing = pendingRequests > 0
        pendingRequests++
        try {
            mutex.mutate {
                // Cancel any in-flight Default-priority animation so stale frames cannot fight the
                // replacement target before forwarding to verticalScroll's responder.
                if (replacing) {
                    scrollState.scroll(MutatePriority.UserInput) {}
                }
                bringIntoView {
                    if (!isAttached || !hasBeenPlaced || !childCoordinates.isAttached) {
                        throw CancellationException("BringIntoView node or child is detached")
                    }
                    val coordinates = requireLayoutCoordinates()
                    val childRect = boundsProvider()
                        ?: throw CancellationException("BringIntoView bounds unavailable")
                    val rect = childRect.translate(
                        coordinates.localBoundingBoxOf(childCoordinates, clipBounds = false).topLeft,
                    )
                    val viewport = scrollState.viewportSize
                    if (viewport > 0 && rect.height > viewport) {
                        rect.copy(bottom = rect.top + viewport)
                    } else {
                        rect
                    }
                }
            }
        } finally {
            pendingRequests--
        }
    }
}
