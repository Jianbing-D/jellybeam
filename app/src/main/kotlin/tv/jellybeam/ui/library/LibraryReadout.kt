package tv.jellybeam.ui.library

import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.i18n.AppLocale
import tv.jellybeam.i18n.UiStrings
import tv.jellybeam.i18n.rememberUiStrings
import tv.jellybeam.ui.cards.CardFormatting
import tv.jellybeam.ui.common.rememberMinuteClock
import tv.jellybeam.ui.detail.endsAtLabel
import uniffi.jellybeam_core.Card

private val READOUT_ROW_GAP = 6.dp
private val READOUT_COLUMN_GAP = TvDesign.RowItemGap
private val READOUT_TITLE_GAP = TvDesign.RowGap
private val READOUT_TITLE_MAX_WIDTH = 280.dp

private val TitleStyle = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.SemiBold, color = JellybeamTheme.Panna, fontSize = TvDesign.Body)
private val MetaStyle = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Panna2, fontSize = TvDesign.Caption)
private val LabelStyle = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Grigio, fontSize = TvDesign.Caption)
private val ValueStyle = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.SemiBold, color = JellybeamTheme.Panna, fontSize = TvDesign.Caption)

/**
 * docs/16 §4: the rested poster's title, year/runtime and ENDS AT / LAST PLAYED / ADDED, end-aligned
 * in the header's empty upper-right. It never grows or paints outside the header;
 * when the available space is too small or [card] is `null`, it shows nothing.
 */
@Composable
fun LibraryReadout(card: Card?, startInset: Dp, modifier: Modifier = Modifier) {
    // Hiding is immediate: a fade-out would show the outgoing card in a state that has none.
    if (card == null) return
    Crossfade(
        targetState = card,
        modifier = modifier,
        animationSpec = tween(TvDesign.MotionMs),
        label = "libraryReadout",
    ) { shown ->
        Box(modifier = Modifier.fillMaxWidth().padding(start = startInset), contentAlignment = Alignment.TopEnd) {
            ReadoutBody(card = shown, modifier = Modifier.padding(top = TvDesign.SafeVertical, end = PAGE_MARGIN).onlyIfItFits())
        }
    }
}

/** Check both axes against the readout's natural size; text scaling must not make it spill onto row 1. */
private fun Modifier.onlyIfItFits(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(Constraints())
    if (placeable.width > constraints.maxWidth || placeable.height > constraints.maxHeight) {
        layout(0, 0) {}
    } else {
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}

@Composable
private fun ReadoutBody(card: Card, modifier: Modifier) {
    val strings = rememberUiStrings()
    val context = LocalContext.current
    val timeFormat = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    // Read here, not in the grid: a minute tick recomposes only this body.
    val nowMillis = rememberMinuteClock()
    val zone = ZoneId.systemDefault()
    val locale = AppLocale.format
    val now = Instant.ofEpochMilli(nowMillis)

    val meta = CardFormatting.detailMetaLine(strings, card.productionYear, card.runtimeTicks)
    val endsAt = endsAtLabel(card.runtimeTicks, card.positionTicks, nowMillis, zone) { timeFormat.format(Date(it)) }
    val endsSub = endsSub(strings, card.runtimeTicks, card.positionTicks)
    val lastPlayed = lastPlayedValue(strings, card.lastPlayedDate, card.played, now, zone)
    val lastPlayedSub = lastPlayedSub(strings, card.played, card.positionTicks)
    val addedRelative = relativeDay(strings, card.dateCreated, now, zone)
    val addedAbsolute = addedAbsolute(card.dateCreated, zone, locale)

    Column(modifier = modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(READOUT_ROW_GAP)) {
        Row(horizontalArrangement = Arrangement.spacedBy(READOUT_TITLE_GAP)) {
            BasicText(
                text = card.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = READOUT_TITLE_MAX_WIDTH).alignByBaseline(),
                style = TitleStyle,
            )
            if (meta != null) {
                BasicText(text = meta, maxLines = 1, modifier = Modifier.alignByBaseline(), style = MetaStyle)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(READOUT_COLUMN_GAP)) {
            if (endsAt != null) {
                ReadoutColumn(strings, R.string.library_readout_ends_at, endsAt, endsSub)
            }
            ReadoutColumn(strings, R.string.library_readout_last_played, lastPlayed, lastPlayedSub)
            if (addedRelative != null) {
                ReadoutColumn(strings, R.string.library_readout_added, addedRelative, addedAbsolute)
            }
        }
    }
}

@Composable
private fun ReadoutColumn(strings: UiStrings, @StringRes label: Int, value: String, sub: String?) {
    Column(horizontalAlignment = Alignment.End) {
        BasicText(text = strings.get(label), maxLines = 1, style = LabelStyle)
        BasicText(text = value, maxLines = 1, style = ValueStyle)
        if (sub != null) BasicText(text = sub, maxLines = 1, style = MetaStyle)
    }
}
