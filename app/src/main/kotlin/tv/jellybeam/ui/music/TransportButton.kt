package tv.jellybeam.ui.music

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.ui.common.Glyph
import tv.jellybeam.ui.common.monoStyle
import tv.jellybeam.ui.common.tvControlLift

/**
 * docs/29 §8.5: a round transport control. Focused fills opaque Panna with Notte ink and lifts;
 * [on] (shuffle, repeat) and [primary] (Play/Pause) use GlassSelected with a border and Panna ink;
 * default uses GlassSurface + GlassBorder + Panna ink. [loading] swaps the glyph for [LoadingDots]
 * at the same footprint and makes the button inert, still focusable. [badge] is repeat-one's "1".
 */
@Composable
internal fun TransportButton(
    glyph: Glyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    glyphSize: Dp = 18.dp,
    primary: Boolean = false,
    on: Boolean = false,
    loading: Boolean = false,
    badge: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val tint = if (focused) JellybeamTheme.Notte else JellybeamTheme.Panna
    val fill = when {
        focused -> JellybeamTheme.Panna
        on || primary -> JellybeamTheme.GlassSelected
        else -> JellybeamTheme.GlassSurface
    }
    val border = if (primary && !on) JellybeamTheme.HairlineStrong else JellybeamTheme.GlassBorder
    val look = Modifier
        .background(fill, CircleShape)
        .then(if (focused) Modifier else Modifier.border(1.dp, border, CircleShape))
    Box(
        modifier = modifier
            .size(size)
            .tvControlLift(focused, CircleShape)
            .then(look)
            .clickable(interactionSource = interaction, indication = null) { if (!loading) onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            LoadingDots(color = tint)
        } else {
            Canvas(Modifier.size(glyphSize)) { glyph(tint) }
        }
        if (badge != null) {
            BasicText(
                text = badge,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = (-6).dp, y = 3.dp),
                style = monoStyle(tint, 10, FontWeight.Bold),
            )
        }
    }
}
