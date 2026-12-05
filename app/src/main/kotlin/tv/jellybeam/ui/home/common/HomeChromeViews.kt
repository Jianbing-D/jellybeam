package tv.jellybeam.ui.home.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.i18n.rememberUiStrings
import tv.jellybeam.ui.common.PILL_SHAPE
import tv.jellybeam.ui.common.emptyLibrarySpecLine
import tv.jellybeam.ui.common.rememberMinuteClock

/**
 * The top-right clock, gated on `Settings.showClock` (default on). Format is the device's
 * locale-aware short time pattern via [android.text.format.DateFormat.getTimeFormat], never a
 * hand-rolled `SimpleDateFormat`. Ticks once a minute via [rememberMinuteClock].
 */
@Composable
internal fun HomeClock(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val nowMillis = rememberMinuteClock()
    val timeFormat = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val text = remember(nowMillis, timeFormat) { timeFormat.format(java.util.Date(nowMillis)) }
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            fontFamily = JellybeamTheme.MartianMono,
            color = JellybeamTheme.Panna2,
            fontSize = TvDesign.Caption,
            letterSpacing = (-0.02).em,
        ),
    )
}

/**
 * The explanatory state when Home has no items (docs/07 §2); it is focusable but has no action.
 */
@Composable
internal fun EmptyLibraryState(host: String?, libraries: Int, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(TvDesign.PanelRadius)
    Column(
        modifier = Modifier.onFocusChanged { focused = it.hasFocus }.then(modifier)
            .padding(horizontal = TvDesign.SafeHorizontal, vertical = TvDesign.SafeVertical),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.widthIn(max = EMPTY_STATE_MAX_WIDTH)
                .background(JellybeamTheme.GlassSurface, shape)
                .border(1.dp, if (focused) JellybeamTheme.PannaTertiary else JellybeamTheme.GlassBorder, shape)
                .padding(horizontal = TvDesign.SectionGap, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
        ) {
            Image(
                painter = painterResource(R.drawable.jb_mascot_curious),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.width(EMPTY_STATE_MASCOT_WIDTH),
            )
            BasicText(
                text = stringResource(R.string.home_empty_title),
                modifier = Modifier.semantics { heading() },
                style = TextStyle(
                    fontFamily = JellybeamTheme.Archivo,
                    fontWeight = FontWeight.Bold,
                    color = JellybeamTheme.Panna,
                    fontSize = TvDesign.Title,
                    textAlign = TextAlign.Center,
                ),
            )
            BasicText(
                text = stringResource(R.string.home_empty_body),
                style = TextStyle(
                    fontFamily = JellybeamTheme.Archivo,
                    color = JellybeamTheme.Panna2,
                    fontSize = TvDesign.Body,
                    textAlign = TextAlign.Center,
                ),
            )
            BasicText(
                text = emptyLibrarySpecLine(rememberUiStrings(), host, libraries, items = 0),
                modifier = Modifier.padding(top = 4.dp),
                style = TextStyle(
                    fontFamily = JellybeamTheme.MartianMono,
                    color = JellybeamTheme.Grigio,
                    fontSize = TvDesign.Caption,
                    textAlign = TextAlign.Center,
                ),
            )
        }
    }
}

private val EMPTY_STATE_MASCOT_WIDTH = 132.dp
private val EMPTY_STATE_MAX_WIDTH = 490.dp

/** Passive cold-start or sync status, visually distinct from an interactive pill. */
@Composable
internal fun HomeSyncStatusPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .widthIn(max = 300.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .background(JellybeamTheme.Notte.copy(alpha = .65f), PILL_SHAPE)
            .background(JellybeamTheme.GlassSurface, PILL_SHAPE)
            .border(1.dp, JellybeamTheme.GlassBorder, PILL_SHAPE)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        BasicText(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontFamily = JellybeamTheme.Archivo,
                color = JellybeamTheme.Panna2,
                fontSize = TvDesign.Caption,
            ),
        )
    }
}
