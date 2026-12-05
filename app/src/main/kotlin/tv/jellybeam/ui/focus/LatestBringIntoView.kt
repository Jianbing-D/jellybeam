package tv.jellybeam.ui.focus

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

/**
 * Scroll-target distance that brings [targetTop]..[targetBottom] inside 0..[viewportHeight] with
 * minimal movement, clamping tall rects to [viewportHeight] from their top edge.
 */
internal fun latestBringIntoViewDelta(
    targetTop: Float,
    targetBottom: Float,
    viewportHeight: Float,
): Float {
    if (viewportHeight <= 0f) return 0f
    val clampedBottom = if (targetBottom - targetTop > viewportHeight) {
        targetTop + viewportHeight
    } else {
        targetBottom
    }
    return when {
        targetTop < 0f && clampedBottom > viewportHeight -> 0f
        targetTop < 0f -> targetTop
        clampedBottom > viewportHeight -> clampedBottom - viewportHeight
        else -> 0f
    }
}

/**
 * Intercepts descendant bring-into-view requests right after `.verticalScroll(scrollState)` so rapid
 * D-pad repeats cancel any stale scroll animation before animating straight to the latest target.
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

private val BRING_INTO_VIEW_SPEC = tween<Float>(
    durationMillis = 180,
    easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f),
)

private class LatestBringIntoViewNode(
    var scrollState: ScrollState,
) : Modifier.Node(), BringIntoViewModifierNode, LayoutAwareModifierNode {

    private var coordinates: LayoutCoordinates? = null
    private val mutex = MutatorMutex()
    private var pendingRequests = 0

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    override fun onDetach() {
        coordinates = null
        pendingRequests = 0
    }

    override suspend fun bringIntoView(
        childCoordinates: LayoutCoordinates,
        boundsProvider: () -> Rect?,
    ) {
        val myCoordinates = coordinates
        if (!isAttached || myCoordinates == null || !myCoordinates.isAttached || !childCoordinates.isAttached) {
            throw CancellationException("BringIntoView node or child is detached")
        }
        val childBounds = boundsProvider() ?: throw CancellationException("BringIntoView bounds unavailable")

        val localOrigin = myCoordinates.localPositionOf(childCoordinates, childBounds.topLeft)
        val rawRect = Rect(localOrigin, childBounds.size)
        val viewport = scrollState.viewportSize.toFloat().let { if (it > 0f) it else myCoordinates.size.height.toFloat() }
        val clampedRect = if (viewport > 0f && rawRect.height > viewport) {
            rawRect.copy(bottom = rawRect.top + viewport)
        } else {
            rawRect
        }

        pendingRequests++
        try {
            // Cancel any in-flight Default-priority animation so stale frames cannot fight the new target.
            if (pendingRequests > 1) {
                scrollState.scroll(MutatePriority.UserInput) {}
            }
            mutex.mutate {
                val delta = latestBringIntoViewDelta(
                    targetTop = clampedRect.top,
                    targetBottom = clampedRect.bottom,
                    viewportHeight = viewport,
                )
                if (delta != 0f) {
                    val target = (scrollState.value + delta).roundToInt().coerceIn(0, scrollState.maxValue)
                    if (target != scrollState.value) {
                        scrollState.animateScrollTo(target, animationSpec = BRING_INTO_VIEW_SPEC)
                    }
                }
            }
        } finally {
            pendingRequests--
        }
    }
}
