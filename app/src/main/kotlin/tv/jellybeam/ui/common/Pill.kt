package tv.jellybeam.ui.common

import android.view.KeyEvent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.TvDesign

/** One pill family's measurements: [text] sizes the label and detail, [trailing] the mono trailing label. */
internal data class PillMetrics(
    val height: Dp,
    val padding: Dp,
    val gap: Dp,
    val glyph: Dp,
    val text: TextUnit,
    val tracking: TextUnit = TextUnit.Unspecified,
    val trailing: TextUnit = TextUnit.Unspecified,
    val border: Dp = 1.dp,
)

internal val PILL_SHAPE = RoundedCornerShape(50)

private val CONTROL_FOCUS_SPRING = spring<Float>(dampingRatio = 1f, stiffness = 520f)
private val CONTROL_PRESS_TWEEN = tween<Float>(
    durationMillis = 90,
    easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f),
)
private const val CONTROL_PRESS_DIP = 0.045f

private fun isPressSelectKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_BUTTON_A,
    -> true
    else -> false
}

/**
 * Tracks D-pad OK/Enter/A press state without consuming the event, so controls get a tactile dip
 * and optional select sound alongside existing `clickable` modifiers.
 */
internal fun Modifier.tvPressTracker(
    onPressedChange: (Boolean) -> Unit,
    onSelectSound: Boolean = true,
): Modifier = this
    .onFocusChanged { if (!it.hasFocus) onPressedChange(false) }
    .onPreviewKeyEvent { keyEvent ->
        val native = keyEvent.nativeKeyEvent
        if (isPressSelectKey(native.keyCode)) {
            when (native.action) {
                KeyEvent.ACTION_DOWN -> if (native.repeatCount == 0) onPressedChange(true)
                KeyEvent.ACTION_UP -> {
                    onPressedChange(false)
                    if (onSelectSound) UiSounds.select()
                }
            }
        }
        false
    }

/**
 * Lift the painted surface with critically-damped spring physics without changing its measured size;
 * [pressed] adds a brief tactile dip while OK is held, and gaining focus fires D-pad-gated sound.
 */
@Composable
internal fun Modifier.tvControlLift(
    focused: Boolean,
    controlShape: Shape,
    pressed: Boolean = false,
): Modifier {
    LaunchedEffect(focused) {
        if (focused) UiSounds.focusMoved()
    }
    val focusProgress = animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = CONTROL_FOCUS_SPRING,
        label = "TV control focus",
    )
    val pressProgress = animateFloatAsState(
        targetValue = if (pressed && focused) 1f else 0f,
        animationSpec = CONTROL_PRESS_TWEEN,
        label = "TV control press",
    )
    return this
        .zIndex(if (focused) 1f else 0f)
        .graphicsLayer {
            val progress = focusProgress.value
            val scale = 1f + (TvDesign.ControlFocusScale - 1f) * progress - CONTROL_PRESS_DIP * pressProgress.value
            scaleX = scale
            scaleY = scale
            shape = controlShape
            shadowElevation = TvDesign.ControlFocusElevation.toPx() * progress
        }
}

/**
 * Focus lifts the pill and inverts its ink; selection strengthens the glass fill without lifting.
 * [action] covers the whole pill, [detail] yields to [label] at [maxWidth], and [leading] shares [glyph]'s slot.
 */
@Composable
internal fun Pill(
    label: String,
    focused: Boolean,
    metrics: PillMetrics,
    modifier: Modifier = Modifier,
    action: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    dim: Boolean = false,
    glyph: Glyph? = null,
    leading: (@Composable (ink: Color) -> Unit)? = null,
    weight: FontWeight = FontWeight.SemiBold,
    detail: String? = null,
    trailing: String? = null,
    maxWidth: Dp = Dp.Unspecified,
) {
    var pressed by remember { mutableStateOf(false) }
    if (!focused && pressed) pressed = false

    val ink = when {
        focused -> JellybeamTheme.Notte
        selected || primary -> JellybeamTheme.Panna
        dim -> JellybeamTheme.Grigio
        else -> JellybeamTheme.Panna2
    }
    val fill = when {
        focused -> JellybeamTheme.Panna
        selected -> JellybeamTheme.GlassSelected
        else -> JellybeamTheme.GlassSurface
    }
    val border = if (primary && !selected) JellybeamTheme.HairlineStrong else JellybeamTheme.GlassBorder
    val look = Modifier.background(fill, PILL_SHAPE).then(
        if (focused) Modifier else Modifier.border(metrics.border, border, PILL_SHAPE),
    )
    val textStyle = archivo(ink, metrics.text, weight, metrics.tracking)
    Row(
        modifier = modifier
            .height(metrics.height)
            .widthIn(max = maxWidth)
            .tvPressTracker(onPressedChange = { pressed = it })
            .then(action)
            .tvControlLift(focused, PILL_SHAPE, pressed = pressed)
            .then(look)
            .padding(horizontal = metrics.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(metrics.gap),
    ) {
        if (leading != null) {
            Box(Modifier.size(metrics.glyph), contentAlignment = Alignment.Center) { leading(ink) }
        } else if (glyph != null) {
            GlyphIcon(glyph, ink, metrics.glyph)
        }
        if (label.isNotEmpty()) BasicText(label, style = textStyle, maxLines = 1, softWrap = false)
        if (detail != null) {
            BasicText("· $detail", style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        }
        if (trailing != null) {
            BasicText(
                trailing,
                style = monoStyle(if (focused || selected || primary) ink else JellybeamTheme.Grigio, metrics.trailing),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Visible,
            )
        }
    }
}
