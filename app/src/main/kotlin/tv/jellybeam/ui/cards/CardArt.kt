package tv.jellybeam.ui.cards

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import kotlin.math.ceil
import kotlin.math.roundToInt
import tv.jellybeam.AppForeground
import tv.jellybeam.IMAGE_CROSSFADE_MS
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.LocalAccent
import tv.jellybeam.TvDesign
import tv.jellybeam.ui.common.TvMotion
import tv.jellybeam.ui.common.UiSounds
import tv.jellybeam.ui.common.archivo
import tv.jellybeam.ui.common.frozen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.jellybeam_core.ImageKind

private const val FOCUS_SPRING_IN_STIFFNESS = 700f
private const val FOCUS_SPRING_OUT_STIFFNESS = 2400f
private val CARD_SHADOW_BLUR = 20.dp
private val CARD_SHADOW_OFFSET_Y = 10.dp
private const val CARD_SHADOW_ALPHA = 0.68f

/** Keep the explicit-color ring defaults for existing non-artwork callers. */
private val RING_RADIUS = 10.dp
private val RING_WIDTH = 3.dp
private val RING_GAP = 3.dp

/** How far [focusRing] draws past its element's bounds: the gap plus the full stroke. */
internal val FOCUS_RING_EXTENT = RING_GAP + RING_WIDTH
private val ART_RADIUS = TvDesign.CardRadius
private val ART_SHAPE = RoundedCornerShape(ART_RADIUS)

/** Lighten the artwork with a restrained white wash as focus settles. */
private const val FOCUS_BRIGHTNESS_LIFT = 0.12f

/**
 * [ArtBox]'s three focus-visual axes as pure functions, so they're unit-testable without Compose
 * and read only from draw/graphicsLayer lambdas, never in composition. Ring and lift share one
 * 0..1 progress; the scale has its own timing.
 */
internal data class FocusVisuals(val scale: Float, val ringAlpha: Float, val brightnessLift: Float)

internal fun focusVisuals(progress: Float, scaleProgress: Float): FocusVisuals {
    val p = progress.coerceIn(0f, 1f)
    val sp = scaleProgress.coerceIn(0f, 1f)
    return FocusVisuals(
        scale = 1f + (TvDesign.FocusScale - 1f) * sp,
        ringAlpha = p,
        brightnessLift = FOCUS_BRIGHTNESS_LIFT * p,
    )
}

/**
 * Snaps a focused card's expanded pixel span to the nearest even integer delta so symmetric
 * center-scaling lands cleanly on physical pixel boundaries without half-pixel border shimmer.
 */
internal fun snappedFocusScale(basePx: Float, targetScale: Float): Float {
    if (basePx <= 0f || targetScale <= 1f) return targetScale
    val halfDelta = ((basePx * (targetScale - 1f)) * 0.5f).roundToInt()
    return (basePx + halfDelta * 2f) / basePx
}

private data class CardShadowKey(
    val widthPx: Int,
    val heightPx: Int,
    val radiusPx: Int,
    val blurPx: Int,
)

private data class BakedCardShadow(
    val bitmap: ImageBitmap,
    val padPx: Int,
)

private val cardShadowCache = LruCache<CardShadowKey, BakedCardShadow>(32)

private fun bakedCardShadow(
    widthPx: Int,
    heightPx: Int,
    radiusPx: Float,
    blurPx: Float,
): BakedCardShadow {
    val safeBlur = blurPx.coerceAtLeast(1f)
    val key = CardShadowKey(
        widthPx = widthPx,
        heightPx = heightPx,
        radiusPx = radiusPx.roundToInt(),
        blurPx = safeBlur.roundToInt(),
    )
    cardShadowCache.get(key)?.let { return it }

    val padPx = ceil(safeBlur * 1.5f).toInt().coerceAtLeast(1)
    val totalW = widthPx + padPx * 2
    val totalH = heightPx + padPx * 2
    val bitmap = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb((CARD_SHADOW_ALPHA * 255f).roundToInt(), 0, 0, 0)
        maskFilter = BlurMaskFilter(safeBlur, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawRoundRect(
        RectF(
            padPx.toFloat(),
            padPx.toFloat(),
            (padPx + widthPx).toFloat(),
            (padPx + heightPx).toFloat(),
        ),
        radiusPx,
        radiusPx,
        paint,
    )
    return BakedCardShadow(bitmap.frozen().asImageBitmap(), padPx).also {
        cardShadowCache.put(key, it)
    }
}

/** docs/07 §2/§6: skeleton pulse for pending loads. */
private const val SKELETON_PULSE_DURATION_MS = 2000
private const val SKELETON_PULSE_MIN_ALPHA = 0.85f
private const val SKELETON_PULSE_MAX_ALPHA = 1.0f

/** docs/07 §2: blurhash decode size -- tiny on purpose, shown scaled up and blurred-looking. */
private const val BLURHASH_DECODE_WIDTH = 32
private const val BLURHASH_DECODE_HEIGHT = 18

/**
 * A raw blurhash render is often brighter than the real image, so a freshly-pushed screen would
 * flash before the dark image loads. Dimmed toward Notte: [BLURHASH_DIM_DEFAULT] for card tiles,
 * [BACKDROP_PLACEHOLDER_DIM] for full-bleed hero/Detail backdrop bands.
 */
private const val BLURHASH_DIM_DEFAULT = 0.35f
const val BACKDROP_PLACEHOLDER_DIM = 0.55f

/** docs/07 §2: the interim chain stays hidden this long, so a cache-fast load fades straight in
 * instead of flashing flat tile, then blurhash, then art. */
private const val PLACEHOLDER_GRACE_MS = 250L

/** [CardArtImage]'s retry cap per URL, before giving up until the next foreground return. */
const val IMAGE_LOAD_MAX_RETRIES = 3

/** [CardArtImage]'s backoff base, doubled per attempt (2s/4s/8s) -- see [imageRetryDelayMs]. */
const val IMAGE_LOAD_RETRY_BASE_MS = 2000L

private val MAX_WIDTH_PARAM = Regex("[?&]maxWidth=(\\d+)")

/** The `maxWidth` the image URL asks the server for, i.e. the rendition's pixel width. */
internal fun urlMaxWidth(url: String): Int? = MAX_WIDTH_PARAM.find(url)?.groupValues?.get(1)?.toIntOrNull()

/** Height / width of a 16:9 rendition: backdrops, thumbs and episode stills. */
const val WIDE_ART_ASPECT = 9f / 16f

/** Height / width of a [source]'s rendition: Primary art is a 2:3 poster, everything else 16:9. */
internal fun renditionAspect(source: ArtSource): Float {
    val kind = (source as? ArtSource.Own)?.kind ?: (source as? ArtSource.Fallback)?.kind
    return if (kind == ImageKind.PRIMARY) 3f / 2f else WIDE_ART_ASPECT
}

/** The (width, height) Coil should decode [url] at, or `null` when the URL names no `maxWidth`. */
internal fun renditionSizePx(url: String, aspect: Float): Pair<Int, Int>? =
    urlMaxWidth(url)?.let { w -> w to (w * aspect).toInt().coerceAtLeast(1) }

/** Pure so the backoff schedule is unit-testable without Compose: 0 -> 2s, 1 -> 4s, 2 -> 8s. */
fun imageRetryDelayMs(attempt: Int): Long = IMAGE_LOAD_RETRY_BASE_MS shl attempt

/**
 * §6: every decode targets the same output size, so the hash string alone is a safe cache key.
 * Process-wide: the same hash recurs across shelves (Home, library grid, Detail).
 */
private val blurhashBitmapCache = BoundedLruCache<String, Bitmap>(64)

/**
 * A fixed-size artwork slot: the focus layer scales and lifts without changing the measured size,
 * and the white ring follows the scaled outline at a constant distance.
 */
@Composable
fun ArtBox(
    width: Dp,
    height: Dp,
    isFocused: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val reducedMotion = TvMotion.isReducedMotion()
    LaunchedEffect(isFocused) {
        if (isFocused) UiSounds.focusMoved()
    }
    // Seeded from the first isFocused so a card mounted already focused snaps, never grows in.
    val progress = remember { Animatable(if (isFocused) 1f else 0f) }
    val scaleProgress = remember { Animatable(if (isFocused) 1f else 0f) }
    LaunchedEffect(isFocused, reducedMotion) {
        val target = if (isFocused) 1f else 0f
        if (reducedMotion) {
            progress.snapTo(target)
            scaleProgress.snapTo(target)
        } else {
            val stiffness = if (isFocused) FOCUS_SPRING_IN_STIFFNESS else FOCUS_SPRING_OUT_STIFFNESS
            val spec = spring<Float>(dampingRatio = 1f, stiffness = stiffness)
            launch { progress.animateTo(targetValue = target, animationSpec = spec) }
            launch { scaleProgress.animateTo(targetValue = target, animationSpec = spec) }
        }
    }

    val density = LocalDensity.current
    val bakedShadow = remember(width, height, density) {
        with(density) {
            val wPx = width.toPx().roundToInt()
            val hPx = height.toPx().roundToInt()
            if (wPx > 0 && hPx > 0) {
                bakedCardShadow(wPx, hPx, ART_RADIUS.toPx(), CARD_SHADOW_BLUR.toPx())
            } else {
                null
            }
        }
    }

    Box(
        modifier = modifier
            .size(width, height)
            .zIndex(if (isFocused) 1f else 0f)
            .drawBehind {
                val p = progress.value
                if (p > 0.01f && bakedShadow != null) {
                    val targetScale = snappedFocusScale(size.width, TvDesign.FocusScale)
                    val scale = 1f + (targetScale - 1f) * scaleProgress.value.coerceIn(0f, 1f)
                    val scaledW = size.width * scale
                    val scaledH = size.height * scale
                    val padScaled = bakedShadow.padPx * scale
                    val left = ((size.width - scaledW) * 0.5f - padScaled).roundToInt()
                    val top = ((size.height - scaledH) * 0.5f - padScaled + CARD_SHADOW_OFFSET_Y.toPx() * p).roundToInt()
                    val dstW = (scaledW + padScaled * 2f).roundToInt().coerceAtLeast(1)
                    val dstH = (scaledH + padScaled * 2f).roundToInt().coerceAtLeast(1)
                    drawImage(
                        image = bakedShadow.bitmap,
                        dstOffset = IntOffset(left, top),
                        dstSize = IntSize(dstW, dstH),
                        alpha = p,
                        filterQuality = FilterQuality.Low,
                    )
                }
            }
            .drawWithContent {
                drawContent()
                val visuals = focusVisuals(progress.value, scaleProgress.value)
                if (visuals.ringAlpha > 0f) {
                    val targetScale = snappedFocusScale(size.width, TvDesign.FocusScale)
                    val snappedScale = 1f + (targetScale - 1f) * scaleProgress.value.coerceIn(0f, 1f)
                    drawFocusOutline(
                        color = TvDesign.FocusRingColor.copy(alpha = visuals.ringAlpha),
                        cornerRadius = ART_RADIUS,
                        width = TvDesign.FocusRingWidth,
                        gap = TvDesign.FocusRingGap,
                        scale = snappedScale,
                    )
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val targetScale = snappedFocusScale(size.width, TvDesign.FocusScale)
                    val scale = 1f + (targetScale - 1f) * scaleProgress.value.coerceIn(0f, 1f)
                    scaleX = scale
                    scaleY = scale
                    shape = ART_SHAPE
                    clip = true
                    shadowElevation = 0f
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                .background(JellybeamTheme.SurfaceRaised)
                .drawWithContent {
                    drawContent()
                    val p = progress.value.coerceIn(0f, 1f)
                    if (p > 0.01f && size.width > 0f && size.height > 0f) {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.24f * p),
                                    Color.Transparent,
                                ),
                                center = Offset(size.width * 0.3f, -size.height * 0.2f),
                                radius = size.width * 0.8f,
                            ),
                            blendMode = BlendMode.Screen,
                        )
                    }
                    val strokePx = 0.5.dp.toPx()
                    val halfStroke = strokePx * 0.5f
                    val radiusPx = (ART_RADIUS.toPx() - halfStroke).coerceAtLeast(0f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.07f + 0.08f * p),
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size(
                            (size.width - strokePx).coerceAtLeast(0f),
                            (size.height - strokePx).coerceAtLeast(0f),
                        ),
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        style = Stroke(width = strokePx),
                    )
                },
        ) {
            content()
        }
    }
}

/**
 * Explicit-color ring for unscaled chrome or previews; artwork uses [ArtBox]'s tvOS ring.
 * The focused element paints above its siblings so its outline can extend past its bounds.
 */
fun Modifier.focusRing(
    isFocused: Boolean,
    cornerRadius: Dp = RING_RADIUS,
    color: Color,
    width: Dp = RING_WIDTH,
    gap: Dp = RING_GAP,
): Modifier = this
    .zIndex(if (isFocused) 1f else 0f)
    .drawWithContent {
        drawContent()
        if (isFocused) drawFocusOutline(color, cornerRadius, width, gap)
    }

private fun DrawScope.drawFocusOutline(color: Color, cornerRadius: Dp, width: Dp, gap: Dp, scale: Float = 1f) {
    val alpha = color.alpha
    if (alpha <= 0f) return
    val strokeWidthPx = width.toPx()
    val outset = strokeWidthPx / 2f + gap.toPx()
    val scaledWidth = size.width * scale
    val scaledHeight = size.height * scale
    val left = (size.width - scaledWidth) / 2f - outset
    val top = (size.height - scaledHeight) / 2f - outset
    val rectW = scaledWidth + outset * 2f
    val rectH = scaledHeight + outset * 2f
    val ringRadius = CornerRadius(cornerRadius.toPx() * scale + outset)

    // Subtle dark halo behind the ring keeps bright rings razor-sharp over white artwork.
    val haloWidthPx = strokeWidthPx + 2.dp.toPx()
    drawRoundRect(
        color = Color.Black.copy(alpha = 0.32f * alpha),
        topLeft = Offset(left, top),
        size = Size(rectW, rectH),
        style = Stroke(width = haloWidthPx),
        cornerRadius = ringRadius,
    )

    val ringBrush = Brush.linearGradient(
        colorStops = arrayOf(
            0f to color.copy(alpha = alpha),
            0.45f to color.copy(alpha = alpha * 0.82f),
            1f to color.copy(alpha = alpha * 0.96f),
        ),
        start = Offset(left, top),
        end = Offset(left + rectW, top + rectH),
    )
    drawRoundRect(
        brush = ringBrush,
        topLeft = Offset(left, top),
        size = Size(rectW, rectH),
        style = Stroke(width = strokeWidthPx),
        cornerRadius = ringRadius,
    )
}

/**
 * Process-wide skeleton pulse (docs/07 §6): one [Animatable] shared by every caller of
 * [rememberSkeletonPulseAlpha] instead of each giving itself its own infinite transition.
 * Whichever caller wins [tryClaim] drives the loop for as long as it stays composed; losing it
 * (composed away, or cancelled) hands the loop to the next caller reactively, and zero callers
 * means zero running animation.
 */
private object SkeletonPulse {
    val alpha = Animatable(SKELETON_PULSE_MIN_ALPHA)
    private val hasDriver = mutableStateOf(false)

    @Synchronized
    private fun tryClaim(): Boolean {
        if (hasDriver.value) return false
        hasDriver.value = true
        return true
    }

    @Synchronized
    private fun release() {
        hasDriver.value = false
    }

    suspend fun runWhileComposed() = coroutineScope {
        var driverJob: Job? = null
        try {
            snapshotFlow { hasDriver.value }.collect { claimed ->
                if (!claimed && driverJob?.isActive != true && tryClaim()) {
                    driverJob = launch {
                        try {
                            val motion = coroutineContext[MotionDurationScale]
                            // Compose's MotionDurationScaleImpl lazily writes its mutable state on
                            // first read; prime it outside snapshotFlow's read-only snapshot.
                            val initialScale = motion?.scaleFactor ?: 1f
                            if (initialScale <= 0f) alpha.snapTo(SKELETON_PULSE_MIN_ALPHA)
                            snapshotFlow { (motion?.scaleFactor ?: 1f) > 0f }.collectLatest { enabled ->
                                if (enabled) {
                                    while (true) {
                                        alpha.animateTo(SKELETON_PULSE_MAX_ALPHA, tween(SKELETON_PULSE_DURATION_MS, easing = LinearEasing))
                                        alpha.animateTo(SKELETON_PULSE_MIN_ALPHA, tween(SKELETON_PULSE_DURATION_MS, easing = LinearEasing))
                                    }
                                } else {
                                    alpha.snapTo(SKELETON_PULSE_MIN_ALPHA)
                                }
                            }
                        } finally {
                            release()
                        }
                    }
                }
            }
        } finally {
            driverJob?.cancel()
        }
    }
}

/** [SkeletonPulse.alpha] exposed as a [State] so a reader doesn't need the animation-core
 * [Animatable] type; the underlying read is still tracked, so this stays safe to poll in a draw
 * lambda without subscribing composition.
 */
private object SkeletonPulseAlphaState : State<Float> {
    override val value: Float get() = SkeletonPulse.alpha.value
}

/**
 * §6's skeleton pulse for [PulsingFlatTile]. Returns the raw [State] (not unwrapped with `by`)
 * so a function returning a derived `Float` can't be skipped, so every tick would recompose the
 * caller; read `.value` only inside a `graphicsLayer{}` lambda so the tick invalidates the draw
 * phase, not composition.
 */
@Composable
fun rememberSkeletonPulseAlpha(): State<Float> {
    LaunchedEffect(Unit) { SkeletonPulse.runWhileComposed() }
    return SkeletonPulseAlphaState
}

/**
 * One pulsing skeleton shape (same recipe as [PulsingFlatTile]) with a configurable corner radius,
 * covering tile, bar and circle shapes. A plain non-focusable [Box]: a skeleton must never be
 * reachable by D-pad navigation (docs/07 §6, docs/11 §Loading state).
 */
@Composable
internal fun SkeletonBlock(pulseAlpha: State<Float>, cornerRadius: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .graphicsLayer { alpha = pulseAlpha.value }
            .clip(RoundedCornerShape(cornerRadius))
            .background(JellybeamTheme.SurfaceRaised),
    )
}

/** docs/07 §2: missing artwork is a settled state, so the named fallback never animates. */
@Composable
fun PlaceholderTile(name: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(JellybeamTheme.SurfacePanel)
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = name,
            style = TextStyle(
                fontFamily = JellybeamTheme.Archivo,
                color = JellybeamTheme.Grigio,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            ),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** docs/07 §2's other placeholder: pre-load flat SURFACE_RAISED + skeleton pulse, no text. */
@Composable
private fun PulsingFlatTile(modifier: Modifier = Modifier, animate: Boolean = true) {
    val animatedModifier = if (animate) {
        val pulseAlpha = rememberSkeletonPulseAlpha()
        modifier.graphicsLayer { alpha = pulseAlpha.value }
    } else {
        modifier
    }
    Box(modifier = animatedModifier.background(JellybeamTheme.SurfaceRaised))
}

/** Decodes [blurhash] off the main thread and paints it, falling back to [PulsingFlatTile] while
 * decoding, absent, or malformed (fail open).
 */
@Composable
private fun BlurhashOrPulsingTile(blurhash: String?, dimAlpha: Float, modifier: Modifier = Modifier, animate: Boolean = true) {
    if (blurhash == null) {
        PulsingFlatTile(modifier, animate)
        return
    }

    var bitmap by remember(blurhash) { mutableStateOf(blurhashBitmapCache.get(blurhash)) }
    LaunchedEffect(blurhash) {
        if (bitmap != null) return@LaunchedEffect
        val decoded = withContext(Dispatchers.Default) {
            Blurhash.decode(blurhash, BLURHASH_DECODE_WIDTH, BLURHASH_DECODE_HEIGHT)?.let { pixels ->
                Bitmap.createBitmap(pixels, BLURHASH_DECODE_WIDTH, BLURHASH_DECODE_HEIGHT, Bitmap.Config.ARGB_8888)
            }
        }
        decoded?.let { blurhashBitmapCache.put(blurhash, it) }
        bitmap = decoded
    }

    val decoded = bitmap
    if (decoded != null) {
        Box(modifier = modifier) {
            Image(
                bitmap = decoded.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // The luminance-taming scrim (BLURHASH_DIM_DEFAULT); PulsingFlatTile needs none
            // (SurfaceRaised is already dark).
            if (dimAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(JellybeamTheme.Notte.copy(alpha = dimAlpha)),
                )
            }
        }
    } else {
        PulsingFlatTile(modifier, animate)
    }
}

/**
 * The item's art via Coil, or [PlaceholderTile] when [source] resolves to nothing. While the Coil
 * request is in flight, shows docs/07 §2's interim chain underneath it ([blurhash] decoded, else
 * [PulsingFlatTile]).
 *
 * [imageUrl] crosses into blocking FFI, so it's [remember]ed rather than called in the body,
 * keyed on [imageUrl] itself (not just [source]) since callers bake kind/width into its closure.
 *
 * Coil never retries a failed load, and a card's composition outlives a single fetch, so a
 * transient failure would otherwise stick forever. One effect covers both triggers: a bounded
 * backoff (up to [IMAGE_LOAD_MAX_RETRIES], [imageRetryDelayMs]), pre-empted by an uncounted,
 * immediate retry on foreground return ([AppForeground.resumeCount]) if that comes first. Each
 * bumps `retryToken` so Coil treats it as a new fetch; the first request stays plain `url`.
 */
@Composable
fun CardArtImage(
    source: ArtSource,
    imageUrl: (itemId: String, kind: ImageKind, tag: String) -> String?,
    itemName: String,
    contentAlpha: Float,
    modifier: Modifier = Modifier,
    blurhash: String? = null,
    /** Dim for the blurhash placeholder; backdrop bands pass [BACKDROP_PLACEHOLDER_DIM]. */
    placeholderDimAlpha: Float = BLURHASH_DIM_DEFAULT,
    /** A memory-cache key for a same-item rendition already likely resident (docs/07 §1's shared
     * 240 bucket) -- shown instantly and crossfaded over on a hit; a miss falls through to the
     * blurhash chain unchanged.
     */
    placeholderMemoryCacheKey: MemoryCache.Key? = null,
    /** 0 when an outgoing image fades over this one (Home hero), since an empty grace dips to dark. */
    placeholderGraceMs: Long = PLACEHOLDER_GRACE_MS,
    /** Height / width of the server rendition; null derives it from the kind (Primary 3:2, else 16:9). */
    aspect: Float? = null,
    /** docs/07: a full-bleed backdrop fades in from the disk cache too, since popping in reads as a
     * flash; only a memory hit, already there on the first frame, skips the fade.
     */
    fadeFromDisk: Boolean = false,
) {
    // The ImageKind comes from the source case, never the caller: a fallback changes the image
    // type too.
    val url = remember(source, imageUrl) { CardFormatting.resolveArtUrl(source, imageUrl) }
    if (url == null) {
        PlaceholderTile(name = itemName, modifier = modifier.alpha(contentAlpha))
        return
    }

    // Only Error is ever written here (via Coil's onError, and cleared once a retry is
    // dispatched) -- Loading/Success never touch snapshot state, so a card recomposes at most
    // once per genuine error, not once per Coil callback.
    var errorState by remember(url) { mutableStateOf<AsyncImagePainter.State.Error?>(null) }

    // retryToken never resets, so the rebuilt model below stays distinct and Coil re-fetches
    // instead of reusing the failed result; retryAttempt is the bounded-backoff budget only --
    // a foreground-return retry resets it (see the effect below).
    var retryAttempt by remember(url) { mutableIntStateOf(0) }
    var retryToken by remember(url) { mutableIntStateOf(0) }
    LaunchedEffect(url, retryToken) {
        snapshotFlow { errorState }.filterNotNull().first()
        val resumeCountAtEntry = AppForeground.resumeCount.intValue
        val resumedFirst = if (retryAttempt < IMAGE_LOAD_MAX_RETRIES) {
            withTimeoutOrNull(imageRetryDelayMs(retryAttempt)) {
                snapshotFlow { AppForeground.resumeCount.intValue }.first { it != resumeCountAtEntry }
            } != null
        } else {
            // Backoff is exhausted; a foreground return is still an uncounted, unbounded trigger.
            snapshotFlow { AppForeground.resumeCount.intValue }.first { it != resumeCountAtEntry }
            true
        }
        retryAttempt = if (resumedFirst) 0 else retryAttempt + 1
        retryToken++
        errorState = null
    }

    // retryToken == 0 and no placeholder key keeps model == url exactly; a retry switches to an
    // ImageRequest carrying the bump as a non-cache-key parameter, so Coil sees a new request
    // without changing caching.
    val context = LocalContext.current
    val cacheKey = placeholderMemoryCacheKey
    // An explicit size (the rendition the URL asks for) lets Coil start at composition instead of
    // waiting for layout to measure the slot.
    val model = remember(url, retryToken, cacheKey, source, aspect, fadeFromDisk) {
        val builder = ImageRequest.Builder(context).data(url)
        // Coil's own crossfade factory already skips memory-cache hits.
        if (fadeFromDisk) builder.crossfade(IMAGE_CROSSFADE_MS)
        renditionSizePx(url, aspect ?: renditionAspect(source))?.let { (w, h) ->
            builder.size(w, h)
            builder.precision(Precision.INEXACT)
        }
        if (retryToken != 0) builder.setParameter("retry", retryToken, memoryCacheKey = null)
        if (cacheKey != null) builder.placeholderMemoryCacheKey(cacheKey)
        builder.build()
    }

    val painter = rememberAsyncImagePainter(
        model = model,
        contentScale = ContentScale.Crop,
        onError = { errorState = it },
    )
    // Collapses every intermediate Coil emission (Empty/Loading/Error) to one boolean, so this
    // only recomposes the card on the one transition that changes what's drawn underneath.
    val isSuccess by remember(painter) {
        derivedStateOf { painter.state is AsyncImagePainter.State.Success }
    }

    // Composed at once so the blurhash decodes during the grace, but drawn only after it; read in
    // graphicsLayer so the reveal redraws without recomposing the card.
    var placeholderShown by remember(url) { mutableStateOf(placeholderGraceMs <= 0L) }
    LaunchedEffect(url) {
        if (placeholderShown) return@LaunchedEffect
        delay(placeholderGraceMs)
        placeholderShown = true
    }

    Box(modifier = modifier.alpha(contentAlpha)) {
        if (!isSuccess) {
            BlurhashOrPulsingTile(
                blurhash = blurhash,
                dimAlpha = placeholderDimAlpha,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (placeholderShown) 1f else 0f },
                animate = errorState == null || retryAttempt < IMAGE_LOAD_MAX_RETRIES,
            )
        }
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private val ProgressShape = RoundedCornerShape(50)

/** Inset progress pill with a dark track so the white fill stays legible on bright artwork. */
@Composable
fun BoxScope.WatchProgressBar(fraction: Float) {
    val progress = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, bottom = 3.dp)
            .height(3.dp)
            .clip(ProgressShape)
            .background(JellybeamTheme.Notte.copy(alpha = 0.82f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress)
                .height(3.dp)
                .background(JellybeamTheme.Panna, ProgressShape),
        )
    }
}

/** docs/07 §1: watch-state badge, top-right, ~20dp -- unplayed count pill XOR watched checkmark. */
@Composable
fun BoxScope.WatchBadge(indicator: WatchIndicator) {
    val accent = LocalAccent.current
    when (indicator) {
        is WatchIndicator.Count -> Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .background(accent.accent, RoundedCornerShape(50)),
        ) {
            BasicText(
                text = indicator.count.toString(),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                style = TextStyle(
                    fontFamily = JellybeamTheme.Archivo,
                    fontWeight = FontWeight.SemiBold,
                    color = accent.onAccent,
                    fontSize = 11.sp,
                ),
            )
        }

        WatchIndicator.WatchedCheck -> Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(20.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50)),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = "✓",
                style = TextStyle(color = JellybeamTheme.Panna, fontSize = 12.sp),
            )
        }

        WatchIndicator.None -> Unit
    }
}

/** Always reserves two title lines, growing with the system font scale rather than clipping. */
@Composable
fun CardTitleText(title: String, color: Color, modifier: Modifier = Modifier) {
    BasicText(
        text = title,
        minLines = 2,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.heightIn(min = CARD_TITLE_BLOCK_HEIGHT).padding(top = CARD_TITLE_TOP_CLEARANCE),
        style = archivo(color, CARD_TITLE_FONT_SIZE, FontWeight.SemiBold).copy(lineHeight = CARD_TITLE_LINE_HEIGHT),
    )
}

val CARD_TITLE_FONT_SIZE = 16.sp

val CARD_TITLE_LINE_HEIGHT = 20.sp

/** Two lines plus clearance for the downward edge of the raised artwork outline. */
val CARD_TITLE_BLOCK_HEIGHT = 48.dp
private val CARD_TITLE_TOP_CLEARANCE = 8.dp

/** §7's resume-shelf thumb pill: small rounded label docked top-right by default; not
 * Resume-specific (a poster's episode tag docks it bottom-start).
 */
@Composable
fun BoxScope.TimingPill(text: String, alignment: Alignment = Alignment.TopEnd) {
    Box(
        modifier = Modifier
            .align(alignment)
            .padding(6.dp)
            .background(JellybeamTheme.Notte.copy(alpha = 0.82f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp),
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                fontFamily = JellybeamTheme.MartianMono,
                color = JellybeamTheme.Panna2,
                fontSize = 12.sp,
                letterSpacing = (-0.02).em,
            ),
        )
    }
}
