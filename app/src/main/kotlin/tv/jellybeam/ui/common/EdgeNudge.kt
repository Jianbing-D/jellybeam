package tv.jellybeam.ui.common

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal enum class NudgeDirection { Left, Right, Up, Down }

private const val NUDGE_OFFSET_PX = 12f
private const val NUDGE_TILT_DEG = 4.5f
private val NUDGE_PUSH_SPEC = tween<Float>(
    durationMillis = 85,
    easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f),
)
private val NUDGE_REBOUND_SPEC = spring<Float>(
    dampingRatio = 0.65f,
    stiffness = 480f,
)

/**
 * Tactile edge-boundary feedback: pushes 12 px and tilts 4.5 deg into a blocked D-pad direction,
 * then rebounds with an under-damped spring; reduced motion plays only the audio limit cue.
 */
@Stable
internal class EdgeNudgeState(
    private val scope: CoroutineScope,
    private val reducedMotion: () -> Boolean,
) {
    internal val offsetX = Animatable(0f)
    internal val offsetY = Animatable(0f)
    internal val tiltX = Animatable(0f)
    internal val tiltY = Animatable(0f)

    private var activeJob: Job? = null

    fun trigger(direction: NudgeDirection) {
        UiSounds.limit()
        if (reducedMotion()) return

        val targetOffsetX = when (direction) {
            NudgeDirection.Left -> -NUDGE_OFFSET_PX
            NudgeDirection.Right -> NUDGE_OFFSET_PX
            else -> 0f
        }
        val targetOffsetY = when (direction) {
            NudgeDirection.Up -> -NUDGE_OFFSET_PX
            NudgeDirection.Down -> NUDGE_OFFSET_PX
            else -> 0f
        }
        val targetTiltX = when (direction) {
            NudgeDirection.Up -> NUDGE_TILT_DEG
            NudgeDirection.Down -> -NUDGE_TILT_DEG
            else -> 0f
        }
        val targetTiltY = when (direction) {
            NudgeDirection.Left -> -NUDGE_TILT_DEG
            NudgeDirection.Right -> NUDGE_TILT_DEG
            else -> 0f
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            coroutineScope {
                launch { offsetX.animateTo(targetOffsetX, NUDGE_PUSH_SPEC) }
                launch { offsetY.animateTo(targetOffsetY, NUDGE_PUSH_SPEC) }
                launch { tiltX.animateTo(targetTiltX, NUDGE_PUSH_SPEC) }
                launch { tiltY.animateTo(targetTiltY, NUDGE_PUSH_SPEC) }
            }
            coroutineScope {
                launch { offsetX.animateTo(0f, NUDGE_REBOUND_SPEC) }
                launch { offsetY.animateTo(0f, NUDGE_REBOUND_SPEC) }
                launch { tiltX.animateTo(0f, NUDGE_REBOUND_SPEC) }
                launch { tiltY.animateTo(0f, NUDGE_REBOUND_SPEC) }
            }
        }
    }
}

@Composable
internal fun rememberEdgeNudgeState(): EdgeNudgeState {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    return remember(scope, context) {
        EdgeNudgeState(
            scope = scope,
            reducedMotion = {
                try {
                    Settings.Global.getFloat(
                        context.contentResolver,
                        Settings.Global.ANIMATOR_DURATION_SCALE,
                        1f,
                    ) == 0f
                } catch (_: RuntimeException) {
                    false
                }
            },
        )
    }
}

/** Reads [EdgeNudgeState] strictly in the draw layer so nudges cause zero recompositions. */
internal fun Modifier.tvEdgeNudge(state: EdgeNudgeState): Modifier = graphicsLayer {
    val ox = state.offsetX.value
    val oy = state.offsetY.value
    val tx = state.tiltX.value
    val ty = state.tiltY.value
    translationX = ox
    translationY = oy
    rotationX = tx
    rotationY = ty
    if (ox != 0f || oy != 0f || tx != 0f || ty != 0f) {
        cameraDistance = 14f * density
    }
}
