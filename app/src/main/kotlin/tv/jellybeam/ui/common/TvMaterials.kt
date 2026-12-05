package tv.jellybeam.ui.common

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.provider.Settings
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.TvDesign

/** Shared TV motion curves and system reduced-motion check. */
internal object TvMotion {
    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val EaseInOut = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)
    val Drawer = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    @Composable
    fun isReducedMotion(): Boolean {
        val context = LocalContext.current
        return remember(context) {
            try {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                ) == 0f
            } catch (_: Throwable) {
                false
            }
        }
    }
}

/**
 * Freeze a CPU-drawn bitmap into an immutable copy so Android HWUI uploads it to the GPU texture
 * cache once instead of re-uploading mutable pixel data on subsequent frames.
 */
internal fun Bitmap.frozen(): Bitmap =
    if (isMutable) copy(Bitmap.Config.ARGB_8888, false).also { recycle() } else this

/** Deterministic ±2 LSB spatial hash to suppress 8-bit gradient banding on TV panels. */
internal fun ditherOffset(x: Int, y: Int): Int {
    var h = x * 374761393 + y * 668265263
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    val mod = h % 5
    return (if (mod < 0) mod + 5 else mod) - 2
}

/** Translucent smoke-glass fill for HUD and playback film-mode panels. */
internal val FilmGlassColor = Color(
    red = 62f / 255f,
    green = 63f / 255f,
    blue = 69f / 255f,
    alpha = 189f / 255f,
)

private data class GlassEdgeKey(
    val widthPx: Int,
    val heightPx: Int,
    val radiusPx: Int,
    val rimWidthTenthsPx: Int,
)

private val glassEdgeCache = LruCache<GlassEdgeKey, ImageBitmap>(48)

private fun bakedGlassEdge(
    widthPx: Int,
    heightPx: Int,
    radiusPx: Float,
    rimWidthPx: Float,
): ImageBitmap {
    val clampedRadius = radiusPx.coerceIn(0f, min(widthPx, heightPx) / 2f)
    val key = GlassEdgeKey(
        widthPx = widthPx,
        heightPx = heightPx,
        radiusPx = clampedRadius.roundToInt(),
        rimWidthTenthsPx = (rimWidthPx * 10f).roundToInt(),
    )
    glassEdgeCache.get(key)?.let { return it }

    val w = widthPx.toFloat()
    val h = heightPx.toFloat()
    val r = clampedRadius
    val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    val clipPath = Path().apply {
        addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW)
    }
    canvas.save()
    canvas.clipPath(clipPath)

    // Subtle top inner sheen across the upper half of the surface.
    val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            h * 0.5f,
            android.graphics.Color.argb(26, 255, 255, 255),
            0,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, w, h * 0.5f, sheenPaint)

    // Directional diagonal glass specular rim.
    if (rimWidthPx > 0f) {
        val halfRim = rimWidthPx / 2f
        val rimRadius = (r - halfRim).coerceAtLeast(0f)
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = rimWidthPx
            shader = LinearGradient(
                0f,
                0f,
                w,
                h,
                intArrayOf(
                    android.graphics.Color.argb(135, 255, 255, 255),
                    android.graphics.Color.argb(26, 255, 255, 255),
                    android.graphics.Color.argb(16, 255, 255, 255),
                    android.graphics.Color.argb(76, 255, 255, 255),
                ),
                floatArrayOf(0f, 0.35f, 0.70f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(
            RectF(halfRim, halfRim, w - halfRim, h - halfRim),
            rimRadius,
            rimRadius,
            rimPaint,
        )
    }
    canvas.restore()

    return bitmap.frozen().asImageBitmap().also { glassEdgeCache.put(key, it) }
}

private const val FILM_SHEEN_HEIGHT = 96

private val filmSheenBitmap: ImageBitmap by lazy {
    val pixels = IntArray(FILM_SHEEN_HEIGHT)
    val cutoff = FILM_SHEEN_HEIGHT * 0.45f
    for (y in 0 until FILM_SHEEN_HEIGHT) {
        val t = (y.toFloat() / cutoff).coerceIn(0f, 1f)
        val inv = 1f - t
        val alpha = (inv * inv * 0.10f * 255f).roundToInt().coerceIn(0, 255)
        pixels[y] = android.graphics.Color.argb(alpha, 255, 255, 255)
    }
    val bitmap = Bitmap.createBitmap(1, FILM_SHEEN_HEIGHT, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, 1, 0, 0, 1, FILM_SHEEN_HEIGHT)
    bitmap.frozen().asImageBitmap()
}

/**
 * Liquid-glass surface: tinted rounded fill plus a CPU-baked, GPU-frozen specular rim and top
 * sheen, keeping steady-state draws free of per-frame shader or path allocations.
 */
@Composable
internal fun Modifier.tvLiquidGlass(
    cornerRadius: Dp = TvDesign.PanelRadius,
    tint: Color = JellybeamTheme.Surface.copy(alpha = 0.84f),
    filmMode: Boolean = false,
    rimWidth: Dp = 1.2.dp,
): Modifier {
    val fillColor = if (filmMode) FilmGlassColor else tint
    return this.drawWithCache {
        val widthPx = size.width.roundToInt()
        val heightPx = size.height.roundToInt()
        if (widthPx <= 0 || heightPx <= 0) {
            return@drawWithCache onDrawBehind { }
        }
        val radiusPx = cornerRadius.toPx().coerceIn(0f, min(size.width, size.height) / 2f)
        val corner = CornerRadius(radiusPx, radiusPx)
        val edgeBitmap = bakedGlassEdge(
            widthPx = widthPx,
            heightPx = heightPx,
            radiusPx = radiusPx,
            rimWidthPx = rimWidth.toPx(),
        )
        val dstSize = IntSize(widthPx, heightPx)
        val sheen = if (filmMode) filmSheenBitmap else null
        val sheenClipPath = if (filmMode) {
            androidx.compose.ui.graphics.Path().apply {
                addRoundRect(RoundRect(Rect(0f, 0f, size.width, size.height), corner))
            }
        } else {
            null
        }

        onDrawBehind {
            drawRoundRect(
                color = fillColor,
                cornerRadius = corner,
            )
            if (sheen != null && sheenClipPath != null) {
                clipPath(sheenClipPath) {
                    drawImage(
                        image = sheen,
                        dstOffset = IntOffset.Zero,
                        dstSize = dstSize,
                        filterQuality = FilterQuality.Low,
                    )
                }
            }
            drawImage(
                image = edgeBitmap,
                dstOffset = IntOffset.Zero,
                dstSize = dstSize,
                filterQuality = FilterQuality.Low,
            )
        }
    }
}

private data class VerticalScrimKey(
    val colorRgb: Int,
    val stops: List<Pair<Float, Float>>,
    val heightPx: Int,
)

private val verticalScrimCache = LruCache<VerticalScrimKey, ImageBitmap>(24)

/**
 * Pure stop-alpha linear interpolation for `(fraction, alpha)` gradient stops.
 * Fractions outside the defined range clamp to the nearest endpoint alpha.
 */
internal fun interpolateStopAlpha(stops: List<Pair<Float, Float>>, fraction: Float): Float {
    if (stops.isEmpty()) return 0f
    if (stops.size == 1) return stops[0].second.coerceIn(0f, 1f)
    val f = fraction.coerceIn(0f, 1f)
    if (f <= stops.first().first) return stops.first().second.coerceIn(0f, 1f)
    if (f >= stops.last().first) return stops.last().second.coerceIn(0f, 1f)
    for (i in 0 until stops.lastIndex) {
        val (f0, a0) = stops[i]
        val (f1, a1) = stops[i + 1]
        if (f <= f1) {
            val span = f1 - f0
            val t = if (span <= 0f) 0f else ((f - f0) / span).coerceIn(0f, 1f)
            return (a0 + (a1 - a0) * t).coerceIn(0f, 1f)
        }
    }
    return stops.last().second.coerceIn(0f, 1f)
}

/**
 * CPU-baked `1 x heightPx` vertical gradient scrim with ±2 LSB spatial dithering, cached in an
 * LRU and frozen into an immutable texture so full-screen OSD/hero scrims draw as one texture blit.
 */
internal fun bakedVerticalScrimBitmap(
    baseColor: Color,
    stops: List<Pair<Float, Float>>,
    heightPx: Int = 128,
): ImageBitmap {
    val safeHeight = heightPx.coerceAtLeast(1)
    val r = (baseColor.red * 255f).roundToInt().coerceIn(0, 255)
    val g = (baseColor.green * 255f).roundToInt().coerceIn(0, 255)
    val b = (baseColor.blue * 255f).roundToInt().coerceIn(0, 255)
    val rgb = (r shl 16) or (g shl 8) or b
    val sortedStops = stops.sortedBy { it.first }
    val key = VerticalScrimKey(rgb, sortedStops, safeHeight)
    verticalScrimCache.get(key)?.let { return it }

    val pixels = IntArray(safeHeight)
    val denom = (safeHeight - 1).coerceAtLeast(1).toFloat()
    for (y in 0 until safeHeight) {
        val frac = if (safeHeight == 1) 0f else y / denom
        val alpha = interpolateStopAlpha(sortedStops, frac)
        val alphaByte = if (alpha > 0f && alpha < 1f) {
            (alpha * 255f + ditherOffset(0, y)).roundToInt().coerceIn(0, 255)
        } else {
            (alpha * 255f).roundToInt().coerceIn(0, 255)
        }
        pixels[y] = android.graphics.Color.argb(alphaByte, r, g, b)
    }
    val bitmap = Bitmap.createBitmap(1, safeHeight, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, 1, 0, 0, 1, safeHeight)
    return bitmap.frozen().asImageBitmap().also { verticalScrimCache.put(key, it) }
}

/**
 * Opaque-friendly crossfade: keeps the outgoing frame visible underneath while the incoming frame
 * fades in on top, avoiding the ~25% mid-transition luminance dip of symmetric alpha crossfades.
 */
@Composable
internal fun <T> Dissolve(
    targetState: T,
    modifier: Modifier = Modifier,
    durationMs: Int = 360,
    easing: Easing = TvMotion.EaseOut,
    label: String = "Dissolve",
    content: @Composable (T) -> Unit,
) {
    val reduced = TvMotion.isReducedMotion()
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(tween(if (reduced) 0 else durationMs, easing = easing)) togetherWith
                ExitTransition.KeepUntilTransitionsFinished).using(null)
        },
        label = label,
    ) { state ->
        content(state)
    }
}
