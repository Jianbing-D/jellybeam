package tv.jellybeam.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.ui.cards.rememberEdgeMarginBringIntoViewSpec
import tv.jellybeam.ui.common.Glyph
import tv.jellybeam.ui.common.GlyphIcon
import tv.jellybeam.ui.common.NudgeDirection
import tv.jellybeam.ui.common.PILL_SHAPE
import tv.jellybeam.ui.common.archivo
import tv.jellybeam.ui.common.rememberEdgeNudgeState
import tv.jellybeam.ui.common.tvControlLift
import tv.jellybeam.ui.common.tvEdgeNudge
import tv.jellybeam.ui.common.tvLiquidGlass
import tv.jellybeam.ui.common.tvPressTracker
import tv.jellybeam.ui.focus.LocalFocusGate
import tv.jellybeam.ui.focus.requestFocusWithRetry

internal val HOME_BRAND_HEIGHT = 56.dp
internal val HOME_NAV_HEIGHT = 56.dp
private val NAV_CONTROL_HEIGHT = 40.dp
private val NAV_SCROLL_CLEARANCE = 6.dp
private val NAV_PANEL_TINT = JellybeamTheme.Notte.copy(alpha = 0.72f)

internal val SearchGlyph: Glyph = { tint ->
    val d = size.minDimension
    val lens = Offset(d * .43f, d * .43f)
    drawCircle(tint, d * .27f, center = lens, style = Stroke(d * .1f))
    drawLine(tint, Offset(d * .63f, d * .63f), Offset(d * .85f, d * .85f), d * .1f, StrokeCap.Round)
}

private val GearGlyph: Glyph = { tint ->
    val d = size.minDimension
    drawCircle(tint, d * .29f, style = Stroke(d * .12f))
    repeat(8) { i ->
        rotate(i * 45f) {
            drawLine(
                tint, Offset(center.x, center.y - d * .30f), Offset(center.x, center.y - d * .42f),
                d * .11f, cap = StrokeCap.Round,
            )
        }
    }
}

/** All destinations stay attached, so the active tab can receive focus even when scrolled off screen. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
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
    val search = entries.firstOrNull { it.kind == DrawerEntryKind.Search }
    val extra = entries.filter { !it.pinned && it.kind != DrawerEntryKind.Search }
    val hasOverflow = extra.isNotEmpty()
    val current = entries.getOrNull(currentIndex)
    val overflowIndex = primary.size + if (search == null) 0 else 1
    val itemCount = overflowIndex + if (hasOverflow) 1 else 0
    val selectedIndex = when {
        current != null && current == search -> primary.size
        else -> primary.indexOfFirst { it == current }.takeIf { it >= 0 }
            ?: if (hasOverflow) overflowIndex else 0
    }
    val requesters = remember(itemCount, selectedIndex, currentRequester) {
        List(itemCount) { if (it == selectedIndex) currentRequester else FocusRequester() }
    }
    var focusedIndex by remember { mutableIntStateOf(-1) }
    val edgeNudge = rememberEdgeNudgeState()
    fun itemFocus(index: Int) = Modifier
        .focusRequester(requesters[index])
        .onFocusChanged { if (it.isFocused) focusedIndex = index }
        .focusProperties {
            left = requesters.getOrNull(index - 1) ?: FocusRequester.Cancel
            right = requesters.getOrNull(index + 1) ?: FocusRequester.Cancel
        }
    val focusGate = LocalFocusGate.current
    var menuOpen by remember { mutableStateOf(false) }
    var restoreMenuFocus by remember { mutableStateOf(false) }
    LaunchedEffect(hasOverflow) {
        if (!hasOverflow && menuOpen) menuOpen = false
    }
    LaunchedEffect(menuOpen) {
        if (!menuOpen && restoreMenuFocus) {
            restoreMenuFocus = false
            requesters.getOrNull(overflowIndex)?.let { target ->
                requestFocusWithRetry(focusGate) { target.requestFocus() }
            }
        }
    }
    val moreLabel = stringResource(R.string.browse_more_destinations)
    Box(
        modifier = modifier.fillMaxWidth().height(HOME_NAV_HEIGHT).padding(horizontal = TvDesign.SafeHorizontal),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                .focusGroup()
                .tvEdgeNudge(edgeNudge)
                .onPreviewKeyEvent { event ->
                    when (event.key) {
                        Key.DirectionDown -> {
                            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) onEnterContent()
                            true
                        }
                        Key.DirectionUp -> true
                        Key.DirectionLeft -> {
                            if (focusedIndex == 0 && itemCount > 0) {
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                    edgeNudge.trigger(NudgeDirection.Left)
                                }
                                true
                            } else {
                                false
                            }
                        }
                        Key.DirectionRight -> {
                            if (focusedIndex == itemCount - 1 && itemCount > 0) {
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                    edgeNudge.trigger(NudgeDirection.Right)
                                }
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                }
                .shadow(TvDesign.ControlFocusElevation, PILL_SHAPE, clip = false)
                .tvLiquidGlass(cornerRadius = 50.dp, tint = NAV_PANEL_TINT)
                .padding(end = NAV_SCROLL_CLEARANCE),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides rememberEdgeMarginBringIntoViewSpec(NAV_SCROLL_CLEARANCE)) {
                Row(
                    Modifier.weight(1f, fill = false)
                        .horizontalScroll(rememberScrollState())
                        .padding(NAV_SCROLL_CLEARANCE),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    primary.forEachIndexed { index, entry ->
                        GlassNavItem(
                            label = entry.label,
                            isCurrent = entry.isCurrent,
                            onClick = { onSelect(entry) },
                            modifier = itemFocus(index).widthIn(max = 200.dp),
                            role = Role.Tab,
                        )
                    }
                }
            }
            if (search != null) {
                GlassNavItem(
                    label = search.label,
                    isCurrent = search.isCurrent,
                    glyph = SearchGlyph,
                    onClick = { onSelect(search) },
                    modifier = Modifier.padding(vertical = NAV_SCROLL_CLEARANCE).then(itemFocus(primary.size)),
                )
            }
            if (hasOverflow) {
                Box(Modifier.padding(vertical = NAV_SCROLL_CLEARANCE)) {
                    GlassNavItem(
                        label = moreLabel,
                        isCurrent = current != null && selectedIndex == overflowIndex,
                        glyph = GearGlyph,
                        onClick = { menuOpen = true },
                        modifier = itemFocus(overflowIndex),
                    )
                    if (menuOpen) {
                        NavigationOverflow(
                            entries = extra,
                            current = current,
                            navigationLabel = moreLabel,
                            onDismiss = {
                                restoreMenuFocus = true
                                menuOpen = false
                            },
                            onSelect = { entry ->
                                menuOpen = false
                                onSelect(entry)
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun NavigationOverflow(
    entries: List<DrawerEntry>,
    current: DrawerEntry?,
    navigationLabel: String,
    onDismiss: () -> Unit,
    onSelect: (DrawerEntry) -> Unit,
) {
    val first = remember { FocusRequester() }
    val openingIndex = entries.indexOfFirst { it == current }.coerceAtLeast(0)
    val sectionStart = entries.indexOfFirst { it.kind == DrawerEntryKind.Server }
    val shape = RoundedCornerShape(TvDesign.PanelRadius)
    val offset = with(LocalDensity.current) { (NAV_CONTROL_HEIGHT + 10.dp).roundToPx() }
    Popup(
        alignment = Alignment.TopEnd,
        offset = IntOffset(0, offset),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides rememberEdgeMarginBringIntoViewSpec(8.dp)) {
            Column(
                Modifier.width(264.dp)
                    .heightIn(max = 360.dp)
                    .shadow(TvDesign.CardFocusElevation, shape, clip = false)
                    .tvLiquidGlass(
                        cornerRadius = TvDesign.PanelRadius,
                        tint = JellybeamTheme.Surface.copy(alpha = 0.92f),
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (sectionStart != 0) OverflowLabel(navigationLabel)
                entries.forEachIndexed { index, entry ->
                    if (index == sectionStart) {
                        if (index > 0) {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp)
                                .height(1.dp).background(JellybeamTheme.GlassBorder))
                        }
                        OverflowLabel(stringResource(R.string.drawer_servers_section))
                    }
                    GlassNavItem(
                        label = entry.label,
                        subline = entry.subline,
                        isCurrent = entry.isCurrent,
                        onClick = { onSelect(entry) },
                        modifier = Modifier.fillMaxWidth()
                            .then(if (index == openingIndex) Modifier.focusRequester(first) else Modifier),
                        shape = RoundedCornerShape(TvDesign.ControlRadius),
                    )
                }
            }
        }
        if (entries.isNotEmpty()) LaunchedEffect(Unit) { requestFocusWithRetry { first.requestFocus() } }
    }
}

@Composable
private fun OverflowLabel(label: String) {
    BasicText(
        label,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).semantics { heading() },
        style = archivo(JellybeamTheme.PannaTertiary, TvDesign.Caption, FontWeight.SemiBold),
    )
}

@Composable
private fun GlassNavItem(
    label: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    glyph: Glyph? = null,
    subline: String? = null,
    shape: Shape = PILL_SHAPE,
    role: Role = Role.Button,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var pressed by remember { mutableStateOf(false) }
    if (!focused && pressed) pressed = false
    val fill = when {
        focused -> JellybeamTheme.Panna
        isCurrent -> JellybeamTheme.GlassSelected
        else -> Color.Transparent
    }
    val ink = when {
        focused -> JellybeamTheme.Notte
        isCurrent -> JellybeamTheme.Panna
        else -> JellybeamTheme.Grigio
    }
    val item = modifier.heightIn(min = NAV_CONTROL_HEIGHT)
        .tvPressTracker(onPressedChange = { pressed = it })
        .semantics {
            selected = isCurrent
            if (glyph != null) contentDescription = label
        }
        .clickable(interactionSource = interaction, indication = null, role = role, onClick = onClick)
        .tvControlLift(focused, shape, pressed = pressed)
        .background(fill, shape)
    if (glyph != null) {
        Box(item.size(NAV_CONTROL_HEIGHT), contentAlignment = Alignment.Center) { GlyphIcon(glyph, ink, 20.dp) }
    } else {
        Column(item.padding(horizontal = 14.dp, vertical = 5.dp), verticalArrangement = Arrangement.Center) {
            BasicText(label, style = archivo(ink, TvDesign.Body, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subline != null) {
                val detailInk = if (focused) ink.copy(alpha = .72f) else JellybeamTheme.Grigio
                BasicText(subline, style = archivo(detailInk, TvDesign.Caption, FontWeight.Normal), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
