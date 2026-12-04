package tv.jellybeam.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.LocalAccent

internal val HOME_BRAND_HEIGHT = 56.dp
internal val HOME_NAV_HEIGHT = 48.dp

/** All destinations stay attached, so the active tab can receive focus even when scrolled off screen. */
@Composable
internal fun TopNavigationBar(
    entries: List<DrawerEntry>,
    currentIndex: Int,
    currentRequester: FocusRequester,
    onSelect: (DrawerEntry) -> Unit,
    onEnterContent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = entries.filter { it.pinned }
    val extra = entries.filterNot { it.pinned }
    val selectedIndex = primary.indexOf(entries[currentIndex]).let { if (it < 0) primary.size else it }
    val requesters = remember(primary.size, selectedIndex, currentRequester) {
        List(primary.size + 1) { if (it == selectedIndex) currentRequester else FocusRequester() }
    }
    var menuOpen by remember { mutableStateOf(false) }
    val scrim = remember {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = .38f), Color.Black.copy(alpha = .22f)))
    }
    Box(
        modifier = modifier.fillMaxWidth().height(HOME_NAV_HEIGHT).background(scrim),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 26.dp)
                .focusGroup()
                .onPreviewKeyEvent { event ->
                    when (event.key) {
                        Key.DirectionDown -> {
                            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) onEnterContent()
                            true
                        }
                        Key.DirectionUp -> true
                        else -> false
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            primary.forEachIndexed { index, entry ->
                GlassNavTab(
                    entry = entry,
                    onClick = { onSelect(entry) },
                    modifier = Modifier.focusRequester(requesters[index]).focusProperties {
                        left = requesters.getOrNull(index - 1) ?: FocusRequester.Cancel
                        right = requesters.getOrNull(index + 1) ?: FocusRequester.Cancel
                    },
                )
            }
            }
            Box {
                GlassNavTab(
                    DrawerEntry("⚙", selectedIndex == primary.size) {},
                    onClick = { menuOpen = true },
                    modifier = Modifier.focusRequester(requesters.last()).focusProperties {
                        left = requesters.getOrNull(primary.lastIndex) ?: FocusRequester.Cancel
                        right = FocusRequester.Cancel
                    }.semantics { contentDescription = "更多" },
                )
                if (menuOpen) {
                    val first = remember { FocusRequester() }
                    val offset = with(LocalDensity.current) { 40.dp.roundToPx() }
                    Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, offset),
                        onDismissRequest = { menuOpen = false; requesters.last().requestFocus() },
                        properties = PopupProperties(focusable = true)) {
                        Column(Modifier.background(Color(0xFF202326), RoundedCornerShape(12.dp))
                            .heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            extra.forEachIndexed { index, entry ->
                                GlassNavTab(entry, onClick = { menuOpen = false; onSelect(entry) },
                                    modifier = (if (index == 0) Modifier.focusRequester(first) else Modifier).widthIn(min = 155.dp))
                            }
                        }
                        LaunchedEffect(Unit) { first.requestFocus() }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassNavTab(entry: DrawerEntry, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(12.dp)
    val glass = remember(focused, entry.isCurrent, accent) {
        val top = when {
            focused -> Color.White.copy(alpha = .94f)
            entry.isCurrent -> accent.accentInk.copy(alpha = .40f)
            else -> Color.White.copy(alpha = .17f)
        }
        val bottom = when {
            focused -> Color.White.copy(alpha = .76f)
            entry.isCurrent -> accent.accentInk.copy(alpha = .21f)
            else -> Color.White.copy(alpha = .065f)
        }
        Brush.verticalGradient(listOf(top, bottom))
    }
    val text = if (focused) Color(0xFF151918) else Color.White
    Column(
        modifier = modifier.widthIn(max = 190.dp).height(36.dp).clip(shape)
            .background(glass)
            .border(
                if (focused) 1.5.dp else .75.dp,
                when {
                    focused -> Color.White
                    entry.isCurrent -> accent.accentInk.copy(alpha = .85f)
                    else -> Color.White.copy(alpha = .32f)
                },
                shape,
            )
            .semantics { selected = entry.isCurrent }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(
            entry.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontFamily = JellybeamTheme.Archivo,
                fontWeight = if (focused || entry.isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 14.sp,
                color = text,
            ),
        )
        entry.subline?.let {
            BasicText(
                it, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontFamily = JellybeamTheme.Archivo, fontSize = 10.sp, color = text.copy(alpha = .85f)),
            )
        }
    }
}
