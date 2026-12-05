package tv.jellybeam.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.ui.cards.rememberSkeletonPulseAlpha
import tv.jellybeam.ui.common.Glyph
import tv.jellybeam.ui.common.Pill
import tv.jellybeam.ui.common.PillMetrics
import tv.jellybeam.ui.common.archivo

/**
 * Shared inline-message/skeleton composables for every Discover screen's
 * isLoading/notConfigured/error/
 * empty branch (docs/14-seerr-discover.md), pulled into one file rather than duplicated per screen.
 */
internal val DISCOVER_PAGE_MARGIN = TvDesign.SafeHorizontal
// Both the outgoing and incoming 220dp card can be painted beyond its cell during a focus transfer.
internal val TvBrowseColumnGap = TvDesign.RowItemGap + TvDesign.FocusRingGap * 2
internal val TvBrowseRowGap = TvDesign.SectionGap
internal val TvBrowseFocusClearance = 16.dp

private val BrowseChipMetrics = PillMetrics(
    height = 38.dp,
    padding = 14.dp,
    gap = 8.dp,
    glyph = 16.dp,
    text = TvDesign.Body,
)

@Composable
internal fun TvBrowseChip(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    glyph: Glyph? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    Pill(
        label = label,
        focused = isFocused,
        metrics = BrowseChipMetrics,
        action = modifier
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onSelect),
        selected = selected,
        primary = primary,
        glyph = glyph,
    )
}

@Composable
internal fun TvBrowseStatus(
    text: String,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    supportingText: String? = null,
    illustration: (@Composable () -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Box(
        modifier = modifier.fillMaxWidth().heightIn(min = 112.dp).padding(horizontal = TvDesign.SafeHorizontal, vertical = TvDesign.RowItemGap),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
        ) {
            if (loading) {
                val pulse = rememberSkeletonPulseAlpha()
                Row(
                    modifier = Modifier.progressSemantics().graphicsLayer { alpha = pulse.value },
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    repeat(3) { Box(Modifier.size(6.dp).background(JellybeamTheme.Panna2, CircleShape)) }
                }
            }
            illustration?.invoke()
            BasicText(
                text = text,
                style = archivo(
                    if (loading) JellybeamTheme.Panna2 else JellybeamTheme.Panna,
                    if (loading) TvDesign.Body else TvDesign.Section,
                    FontWeight.SemiBold,
                ).copy(textAlign = TextAlign.Center),
            )
            supportingText?.let {
                BasicText(it, style = archivo(JellybeamTheme.Panna2, TvDesign.Body).copy(textAlign = TextAlign.Center))
            }
            action?.invoke()
        }
    }
}

@Composable
internal fun DiscoverMessage(text: String, modifier: Modifier = Modifier) {
    TvBrowseStatus(text = text, modifier = modifier.fillMaxSize())
}

@Composable
internal fun DiscoverErrorMessage(
    text: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryFocusRequester: FocusRequester? = null,
    /** Applied to the Retry chip, e.g. a docs/15 §5 `focusKey`. */
    retryModifier: Modifier = Modifier,
) {
    TvBrowseStatus(text = text, modifier = modifier) {
        TvBrowseChip(
            label = stringResource(R.string.discover_error_retry),
            selected = false,
            onSelect = onRetry,
            modifier = if (retryFocusRequester != null) retryModifier.focusRequester(retryFocusRequester) else retryModifier,
            primary = true,
        )
    }
}

/** A row of pulsing poster-shaped blocks -- [tv.jellybeam.ui.home.HomeScreen]'s loading-skeleton
 * philosophy, reduced to a Discover grid/shelf's simplest useful shape.
 */
@Composable
internal fun DiscoverPosterSkeletonRow(count: Int, modifier: Modifier = Modifier) {
    val pulseAlpha = rememberSkeletonPulseAlpha()
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = DISCOVER_PAGE_MARGIN),
        horizontalArrangement = Arrangement.spacedBy(TvBrowseColumnGap),
    ) {
        repeat(count) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .aspectRatio(2f / 3f)
                    .graphicsLayer { alpha = pulseAlpha.value }
                    .background(JellybeamTheme.GlassSurface, RoundedCornerShape(TvDesign.CardRadius)),
            )
        }
    }
}
