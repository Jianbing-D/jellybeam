package tv.jellybeam.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import tv.jellybeam.TvDesign
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.i18n.rememberUiStrings
import tv.jellybeam.ui.cards.WIDE_ART_ASPECT
import tv.jellybeam.ui.cards.ArtBox
import tv.jellybeam.ui.cards.CardArtImage
import tv.jellybeam.ui.cards.CardFormatting
import tv.jellybeam.ui.cards.CardTitleText
import tv.jellybeam.ui.cards.SkeletonBlock
import tv.jellybeam.ui.cards.WatchIndicator
import tv.jellybeam.ui.cards.WatchProgressBar
import tv.jellybeam.ui.cards.rememberSkeletonPulseAlpha
import uniffi.jellybeam_core.Card
import uniffi.jellybeam_core.ImageKind

/** docs/07 §3 item 7: Series season shelf episode card, 172x97dp 16:9 art. */
val EPISODE_CARD_WIDTH = 172.dp

private val WATCHED_TICK_SIZE = 23.dp
private val STATUS_BACKING = JellybeamTheme.Notte.copy(alpha = 0.88f)
private val EPISODE_META_STYLE = EYEBROW_STYLE.copy(fontWeight = FontWeight.Normal)
// CardTitleText already reserves room below the artwork ring.
private val EPISODE_ART_GAP = 4.dp

/** One episode tile; click opens Detail, while [ArtBox] owns the 1.05× artwork lift and ring. */
@Composable
fun EpisodeGridCard(
    card: Card,
    isFocused: Boolean,
    imageUrl: (itemId: String, kind: ImageKind, tag: String) -> String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = EPISODE_CARD_WIDTH,
) {
    EpisodeShelfCard(card, isFocused, false, imageUrl, onClick, modifier, width)
}

@Composable
internal fun EpisodeShelfCard(
    card: Card,
    isFocused: Boolean,
    isCurrent: Boolean,
    imageUrl: (itemId: String, kind: ImageKind, tag: String) -> String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = EPISODE_CARD_WIDTH,
) {
    val height = width * WIDE_ART_ASPECT
    val strings = rememberUiStrings()
    // Computed inline, not remembered: a refreshed Card with the same id must recompute
    // rather than show the first composition's stale value (docs/07-home-browse-behavior.md §1).
    val artSource = CardFormatting.railArtSource(card)
    val title = CardFormatting.episodeTitle(strings, card.name, card.indexNumber)
    val metaLine = if (card.isVirtual) {
        CardFormatting.virtualStatusLabel(strings, card.premiereDate)
    } else {
        DetailFormatting.runtimeAndDateLine(strings, card.runtimeTicks, card.premiereDate).orEmpty()
    }
    val progress = CardFormatting.watchProgress(card)
    val indicator = CardFormatting.watchIndicator(card, progress)
    val metaHeight = rememberTextLineHeight(EPISODE_META_STYLE)

    Column(
        // tier-2 media-key direct play: Enter/click here opens the episode's Detail page, never
        // plays it.
        modifier = modifier.zIndex(if (isFocused) 1f else 0f).clickable(indication = null, interactionSource = null, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(EPISODE_ART_GAP),
    ) {
        ArtBox(width = width, height = height, isFocused = isFocused) {
            CardArtImage(
                source = artSource,
                imageUrl = imageUrl,
                itemName = card.name,
                contentAlpha = if (card.isVirtual) 0.4f else 1f,
                blurhash = card.blurhash,
                modifier = Modifier.fillMaxSize(),
                aspect = WIDE_ART_ASPECT,
            )
            // Mutually exclusive: [CardFormatting.watchIndicator] returns WatchedCheck only when
            // [progress] is null.
            progress?.let { WatchProgressBar(it) }
            if (indicator == WatchIndicator.WatchedCheck) EpisodeWatchedTick()
            if (isCurrent && !card.isVirtual) EpisodeCurrentBadge()
        }
        Column(modifier = Modifier.width(width)) {
            CardTitleText(title = title, color = JellybeamTheme.Panna)
            BasicText(
                text = metaLine,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(metaHeight),
                style = EPISODE_META_STYLE,
            )
        }
    }
}

@Composable
private fun BoxScope.EpisodeCurrentBadge() {
    BasicText(
        text = stringResource(R.string.detail_up_next),
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = 6.dp, end = WATCHED_TICK_SIZE + 12.dp, top = 6.dp)
            .background(STATUS_BACKING, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        style = GENRE_CHIP_STYLE,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Watched tick, top-right of the art. */
@Composable
private fun BoxScope.EpisodeWatchedTick() {
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
            .size(WATCHED_TICK_SIZE)
            .background(STATUS_BACKING, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = "✓",
            style = TextStyle(
                fontFamily = JellybeamTheme.Archivo,
                fontWeight = FontWeight.Bold,
                color = JellybeamTheme.Panna,
                fontSize = TvDesign.Caption,
            ),
        )
    }
}

/** Loading stand-in for [EpisodeGridCard]: matches its art box + two-zone text footprint exactly,
 * so swapping in real cells doesn't change the shelf's height. Not focusable/clickable.
 */
@Composable
fun EpisodeGridSkeletonCard(modifier: Modifier = Modifier, width: Dp = EPISODE_CARD_WIDTH) {
    val height = width * WIDE_ART_ASPECT
    val pulseAlpha = rememberSkeletonPulseAlpha()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(EPISODE_ART_GAP),
    ) {
        SkeletonBlock(pulseAlpha, TvDesign.CardRadius, Modifier.size(width, height))
        CardTextSkeleton(pulseAlpha, width, EPISODE_META_STYLE)
    }
}
