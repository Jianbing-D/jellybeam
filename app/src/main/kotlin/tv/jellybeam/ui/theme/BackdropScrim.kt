package tv.jellybeam.ui.theme

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.ui.common.ditherOffset
import tv.jellybeam.ui.common.frozen

private const val SCRIM_TEX_WIDTH = 128
private const val SCRIM_TEX_HEIGHT = 72

private data class BackdropScrimKey(
    val textOnLeft: Boolean,
    val horizontalStops: List<Pair<Float, Float>>,
    val verticalStops: List<Pair<Float, Float>>,
)

private val backdropScrimCache = LruCache<BackdropScrimKey, ImageBitmap>(16)

/**
 * Cross-screen backdrop scrim (design spec §0.1): the two-layer wash every full-bleed backdrop
 * (Home's hero, the detail screens) draws over its art, replacing a flat/uniform dim.
 *
 * Both directional washes are CPU-baked once per stop combination into a dithered, GPU-frozen
 * `128x72` [ImageBitmap] using Porter-Duff SrcOver composition, so each frame blits a single
 * texture instead of evaluating two full-screen gradient shaders.
 *
 * Both stop lists are `(fraction, alpha)` pairs against [JellybeamTheme.Notte]. [horizontalStops]'
 * fraction is measured from [textColumnSide] so a caller never has to flip the list when the text
 * column moves sides; [verticalStops]' fraction is measured from the bottom edge. Defaults are
 * Home hero's numbers; a taller/shorter backdrop can pass its own tuned lists.
 *
 * Usage: draw as the last child inside the same [Box] as the backdrop image, sized to match it.
 */
@Composable
fun BackdropScrim(
    modifier: Modifier = Modifier,
    textColumnSide: Alignment.Horizontal = Alignment.Start,
    horizontalStops: List<Pair<Float, Float>> = DEFAULT_HORIZONTAL_SCRIM_STOPS,
    verticalStops: List<Pair<Float, Float>> = DEFAULT_VERTICAL_SCRIM_STOPS,
) {
    val textOnLeft = textColumnSide.align(size = 0, space = 2, layoutDirection = LocalLayoutDirection.current) == 0
    val scrimBitmap = remember(textOnLeft, horizontalStops, verticalStops) {
        bakedBackdropScrim(textOnLeft, horizontalStops, verticalStops)
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val w = size.width.roundToInt()
                val h = size.height.roundToInt()
                if (w > 0 && h > 0) {
                    drawImage(
                        image = scrimBitmap,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(w, h),
                        filterQuality = FilterQuality.Low,
                    )
                }
            },
    )
}

/** Home protects the full title column before tapering across the artwork. */
val DEFAULT_HORIZONTAL_SCRIM_STOPS: List<Pair<Float, Float>> = listOf(
    0f to 1.00f,
    0.22f to 0.98f,
    0.38f to 0.92f,
    0.53f to 0.81f,
    0.59f to 0.71f,
    0.70f to 0.44f,
    0.83f to 0.16f,
    1.00f to 0.04f,
)

/** Home fades into the canvas without darkening the upper half of the art. */
val DEFAULT_VERTICAL_SCRIM_STOPS: List<Pair<Float, Float>> = listOf(
    0.00f to 1.00f,
    0.08f to 0.96f,
    0.21f to 0.66f,
    0.36f to 0.21f,
    0.52f to 0.00f,
)

/** Detail protects the wider title column beside the poster, then opens up the far edge. */
val DETAIL_HORIZONTAL_SCRIM_STOPS: List<Pair<Float, Float>> = listOf(
    0f to 1.00f,
    0.20f to 0.98f,
    0.47f to 0.93f,
    0.61f to 0.87f,
    0.70f to 0.80f,
    0.76f to 0.72f,
    0.84f to 0.45f,
    0.92f to 0.16f,
    1.00f to 0.02f,
)

/** Detail keeps a slightly stronger base where metadata and actions cross the art. */
val DETAIL_VERTICAL_SCRIM_STOPS: List<Pair<Float, Float>> = listOf(
    0.00f to 1.00f,
    0.10f to 0.96f,
    0.23f to 0.68f,
    0.39f to 0.22f,
    0.55f to 0.00f,
)

/**
 * Pure piecewise-linear alpha sample at [fraction] in `[0, 1]` over `(fraction, alpha)` [stops].
 * Handles unsorted stop lists and clamps outside the defined stop range.
 */
internal fun sampleStopsAlpha(stops: List<Pair<Float, Float>>, fraction: Float): Float {
    if (stops.isEmpty()) return 0f
    val sorted = if (isSortedByFraction(stops)) stops else stops.sortedBy { it.first }
    if (sorted.size == 1) return sorted[0].second.coerceIn(0f, 1f)
    val f = fraction.coerceIn(0f, 1f)
    if (f <= sorted.first().first) return sorted.first().second.coerceIn(0f, 1f)
    if (f >= sorted.last().first) return sorted.last().second.coerceIn(0f, 1f)
    for (i in 0 until sorted.lastIndex) {
        val (f0, a0) = sorted[i]
        val (f1, a1) = sorted[i + 1]
        if (f <= f1) {
            val span = f1 - f0
            val t = if (span <= 0f) 0f else ((f - f0) / span).coerceIn(0f, 1f)
            return (a0 + (a1 - a0) * t).coerceIn(0f, 1f)
        }
    }
    return sorted.last().second.coerceIn(0f, 1f)
}

/** Standard Porter-Duff SrcOver alpha for two stacked same-color scrim layers. */
internal fun combinedScrimAlpha(hAlpha: Float, vAlpha: Float): Float =
    (1f - (1f - hAlpha.coerceIn(0f, 1f)) * (1f - vAlpha.coerceIn(0f, 1f))).coerceIn(0f, 1f)

private fun isSortedByFraction(stops: List<Pair<Float, Float>>): Boolean {
    for (i in 0 until stops.lastIndex) {
        if (stops[i].first > stops[i + 1].first) return false
    }
    return true
}

private fun bakedBackdropScrim(
    textOnLeft: Boolean,
    horizontalStops: List<Pair<Float, Float>>,
    verticalStops: List<Pair<Float, Float>>,
): ImageBitmap {
    val key = BackdropScrimKey(textOnLeft, horizontalStops, verticalStops)
    backdropScrimCache.get(key)?.let { return it }

    val sortedH = if (isSortedByFraction(horizontalStops)) horizontalStops else horizontalStops.sortedBy { it.first }
    val sortedV = if (isSortedByFraction(verticalStops)) verticalStops else verticalStops.sortedBy { it.first }

    val r = (JellybeamTheme.Notte.red * 255f).roundToInt().coerceIn(0, 255)
    val g = (JellybeamTheme.Notte.green * 255f).roundToInt().coerceIn(0, 255)
    val b = (JellybeamTheme.Notte.blue * 255f).roundToInt().coerceIn(0, 255)

    val hAlphas = FloatArray(SCRIM_TEX_WIDTH) { x ->
        val physicalX = x.toFloat() / (SCRIM_TEX_WIDTH - 1)
        val fracFromTextSide = if (textOnLeft) physicalX else 1f - physicalX
        sampleStopsAlpha(sortedH, fracFromTextSide)
    }
    val vAlphas = FloatArray(SCRIM_TEX_HEIGHT) { y ->
        val physicalY = y.toFloat() / (SCRIM_TEX_HEIGHT - 1)
        val fracFromBottom = 1f - physicalY
        sampleStopsAlpha(sortedV, fracFromBottom)
    }

    val pixels = IntArray(SCRIM_TEX_WIDTH * SCRIM_TEX_HEIGHT)
    var idx = 0
    for (y in 0 until SCRIM_TEX_HEIGHT) {
        val va = vAlphas[y]
        for (x in 0 until SCRIM_TEX_WIDTH) {
            val alpha = combinedScrimAlpha(hAlphas[x], va)
            val alphaByte = if (alpha > 0f && alpha < 1f) {
                (alpha * 255f + ditherOffset(x, y)).roundToInt().coerceIn(0, 255)
            } else {
                (alpha * 255f).roundToInt().coerceIn(0, 255)
            }
            pixels[idx++] = android.graphics.Color.argb(alphaByte, r, g, b)
        }
    }

    val bitmap = Bitmap.createBitmap(SCRIM_TEX_WIDTH, SCRIM_TEX_HEIGHT, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, SCRIM_TEX_WIDTH, 0, 0, SCRIM_TEX_WIDTH, SCRIM_TEX_HEIGHT)
    return bitmap.frozen().asImageBitmap().also { backdropScrimCache.put(key, it) }
}
