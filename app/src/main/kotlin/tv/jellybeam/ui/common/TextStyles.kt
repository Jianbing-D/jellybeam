package tv.jellybeam.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import tv.jellybeam.JellybeamTheme

/** System sans at [size] with comfortable leading; [weight] defaults to bold. */
internal fun archivo(color: Color, size: TextUnit, weight: FontWeight = FontWeight.Bold, letterSpacing: TextUnit = (-0.01).em) =
    TextStyle(
        fontFamily = JellybeamTheme.Archivo,
        fontWeight = weight,
        color = color,
        fontSize = size,
        letterSpacing = letterSpacing,
        lineHeight = 1.28.em,
    )

/** System mono for times and technical labels, where fixed-width digits keep values steady. */
internal fun monoStyle(color: Color, size: TextUnit, weight: FontWeight = FontWeight.Normal) =
    TextStyle(
        fontFamily = JellybeamTheme.MartianMono,
        fontWeight = weight,
        color = color,
        fontSize = size,
        letterSpacing = (-0.02).em,
        lineHeight = 1.25.em,
    )

internal fun monoStyle(color: Color, sizeSp: Int, weight: FontWeight = FontWeight.Normal) = monoStyle(color, sizeSp.sp, weight)
