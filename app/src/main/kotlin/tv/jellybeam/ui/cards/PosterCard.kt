package tv.jellybeam.ui.cards

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.TvDesign
import tv.jellybeam.i18n.rememberUiStrings
import tv.jellybeam.ui.common.archivo
import tv.jellybeam.ui.common.monoStyle
import uniffi.jellybeam_core.Card
import uniffi.jellybeam_core.ImageKind

/**
 * Default width of a 2:3 poster on the Latest shelves.
 */
val POSTER_CELL_WIDTH = 128.dp

/** One "Latest in {library}" poster tile: 2:3 art, a fixed 2-line title block, badges and a
 * watch-progress bar per docs/07 §1-2.
 */
@Composable
fun PosterCard(
    card: Card,
    isFocused: Boolean,
    imageUrl: (itemId: String, kind: ImageKind, tag: String) -> String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = POSTER_CELL_WIDTH,
    /** Replaces the meta line under the title (a collection member's own caption). */
    metaOverride: String? = null,
    /** Replaces the watch badge; `null` keeps [CardFormatting.watchIndicator]. */
    indicatorOverride: WatchIndicator? = null,
    /** A mono tag docked top-start (the collection page's "UP NEXT"). */
    topStartTag: String? = null,
) {
    val height = width * 1.5f
    // Computed inline, not remembered: a refreshed Card with the same id must recompute
    // rather than show the first composition's stale value (docs/07-home-browse-behavior.md §1).
    val artSource = CardFormatting.posterArtSource(card)
    val progress = CardFormatting.watchProgress(card)
    val indicator = indicatorOverride ?: CardFormatting.watchIndicator(card, progress)
    val strings = rememberUiStrings()
    val (title, defaultMeta) = CardFormatting.posterLines(strings, card)
    val meta = metaOverride ?: defaultMeta
    val episodeTag = CardFormatting.posterEpisodeTag(strings, card)

    Column(
        modifier = modifier
            .zIndex(if (isFocused) 1f else 0f)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ArtBox(width = width, height = height, isFocused = isFocused) {
            CardArtImage(
                source = artSource,
                imageUrl = imageUrl,
                itemName = card.name,
                contentAlpha = if (card.isVirtual) 0.4f else 1f,
                blurhash = card.blurhash,
                modifier = Modifier.fillMaxSize(),
            )
            progress?.let { WatchProgressBar(it) }
            WatchBadge(indicator)
            episodeTag?.let { TimingPill(it, Alignment.BottomStart) }
            topStartTag?.let { TimingPill(it, Alignment.TopStart) }
        }
        PosterTitleBlock(width = width, title = title, meta = meta, isFocused = isFocused)
    }
}

/** Two title lines and one metadata line stay reserved so focus and missing metadata never shift the row. */
@Composable
internal fun PosterTitleBlock(width: Dp, title: String, meta: String?, isFocused: Boolean, monoMeta: Boolean = false) {
    val titleColor = if (isFocused) JellybeamTheme.Panna else JellybeamTheme.Panna2
    val metaColor = if (isFocused) JellybeamTheme.Panna2 else JellybeamTheme.Grigio

    Column(modifier = Modifier.width(width)) {
        CardTitleText(title = title, color = titleColor)
        BasicText(
            text = meta.orEmpty(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.heightIn(min = 19.dp),
            style = if (monoMeta) {
                monoStyle(metaColor, TvDesign.Caption)
            } else {
                archivo(metaColor, TvDesign.Caption, FontWeight.Normal)
            },
        )
    }
}
