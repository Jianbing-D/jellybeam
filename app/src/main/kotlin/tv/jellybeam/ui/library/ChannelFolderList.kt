package tv.jellybeam.ui.library

import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.nav.CHANNEL_FOLDER_ITEM_TYPE
import tv.jellybeam.ui.common.archivo
import tv.jellybeam.ui.common.tvControlLift
import tv.jellybeam.ui.discover.TvBrowseFocusClearance
import tv.jellybeam.ui.discover.TvBrowseStatus
import tv.jellybeam.ui.focus.FocusRestorer
import tv.jellybeam.ui.focus.asFocusTarget
import tv.jellybeam.ui.focus.focusKey
import tv.jellybeam.ui.focus.rememberFocusMemory
import tv.jellybeam.ui.focus.ringClearBringIntoViewSpec
import uniffi.jellybeam_core.Card
import uniffi.jellybeam_core.ViewSnapshot

private val ROW_HEIGHT = 68.dp
private val ROW_SHAPE = RoundedCornerShape(TvDesign.ControlRadius)
private val LEADING_WIDTH = 132.dp
private val TRAILING_WIDTH = 48.dp
private val ROW_HPADDING = 16.dp

/** Load-more threshold in rows; row-granular analog of the grid's `GRID_COLUMNS * 3` window. */
private const val LOAD_MORE_THRESHOLD_ROWS = 12

private const val CONTENT_TYPE_FOLDER = "folder"
private const val CONTENT_TYPE_RECORDING = "recording"

/**
 * Full-width row list for a live channel/folder view, replacing [LibraryScreen]'s poster grid
 * since folder/recording items have no art or runtime. Reuses [LibraryViewModel]/[LibraryUiState],
 * rendering [state] as rows over a [LazyColumn] with the grid's own focus-restore contract
 * (docs/15-focus-and-selection.md §1.2).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChannelFolderList(
    view: ViewSnapshot,
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    onOpenDetail: (Card) -> Unit,
    isTop: Boolean,
) {
    var focusedIndex by remember { mutableStateOf<Int?>(null) }
    val initialFocusRequester = remember { FocusRequester() }
    val listState = remember { LazyListState() }
    val density = LocalDensity.current
    val ringSpec = remember(density) { ringClearBringIntoViewSpec(with(density) { TvBrowseFocusClearance.toPx() }) }

    // Computed once at the list level, not per row.
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(zone) { LocalDate.now(zone) }
    val context = LocalContext.current
    val use24h = remember(context) { DateFormat.is24HourFormat(context) }

    // Mirrors LibraryScreen's load-more shape against a LazyListState instead of LazyGridState.
    LaunchedEffect(listState, state.items.size, state.hasMore) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .filter { it >= state.items.size - LOAD_MORE_THRESHOLD_ROWS }
            .collect { viewModel.loadNextPage() }
    }

    // Stands in for the ChangeEvent stream this live view lacks (see onBecameTop).
    LaunchedEffect(isTop) {
        if (isTop) viewModel.onBecameTop()
    }

    val memory = rememberFocusMemory(view.id)

    memory.scrollTo = scrollTo@{ key ->
        val id = key.removePrefix("card:")
        if (id == key) return@scrollTo false
        val index = state.items.indexOfFirst { it.id == id }
        if (index >= 0) listState.scrollToItem(index)
        index >= 0
    }

    FocusRestorer(
        memory = memory,
        isTop = isTop,
        ready = state.items.isNotEmpty(),
        fallback = {
            if (memory.seeded && state.items.isNotEmpty()) {
                val items = state.items
                val index = listState.firstVisibleItemIndex.coerceIn(0, items.lastIndex)
                memory.target("card:${items[index].id}") ?: initialFocusRequester.asFocusTarget()
            } else {
                initialFocusRequester.asFocusTarget()
            }
        },
        tag = "channel-list",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JellybeamTheme.Notte),
    ) {
        BasicText(
            text = view.name,
            modifier = Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, top = TvDesign.SafeVertical, bottom = TvDesign.RowGap),
            style = archivo(JellybeamTheme.Panna, TvDesign.Title, FontWeight.Bold),
        )

        if (state.items.isEmpty()) {
            TvBrowseStatus(
                text = stringResource(if (state.isLoading) R.string.browse_loading_library else R.string.browse_empty_library),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                loading = state.isLoading,
            )
        } else CompositionLocalProvider(LocalBringIntoViewSpec provides ringSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = PAGE_MARGIN, end = PAGE_MARGIN, top = TvBrowseFocusClearance, bottom = TvDesign.SafeVertical),
                verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
            ) {
                itemsIndexed(
                    state.items,
                    key = { _, card -> card.id },
                    contentType = { _, card -> if (card.itemType == CHANNEL_FOLDER_ITEM_TYPE) CONTENT_TYPE_FOLDER else CONTENT_TYPE_RECORDING },
                ) { index, card ->
                    val isFocused by remember(index) { derivedStateOf { focusedIndex == index } }

                    val rowModifier = Modifier
                        .fillMaxWidth()
                        .height(ROW_HEIGHT)
                        .tvControlLift(isFocused, ROW_SHAPE)
                        .background(if (isFocused) JellybeamTheme.Panna else JellybeamTheme.GlassSurface, ROW_SHAPE)
                        .then(if (isFocused) Modifier else Modifier.border(1.dp, JellybeamTheme.GlassBorder, ROW_SHAPE))
                        .focusKey(memory, "card:${card.id}")
                        .then(if (index == 0) Modifier.focusRequester(initialFocusRequester) else Modifier)
                        .onFocusChanged { focusState ->
                            if (focusState.isFocused) {
                                focusedIndex = index
                            } else if (focusedIndex == index) {
                                focusedIndex = null
                            }
                        }
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            onOpenDetail(card)
                        }
                        .padding(horizontal = ROW_HPADDING)

                    ChannelFolderRow(
                        card = card,
                        zone = zone,
                        today = today,
                        use24h = use24h,
                        isFocused = isFocused,
                        modifier = rowModifier,
                    )
                }
            }
        }
    }
}

/**
 * One row: leading glyph or recording date/time ([RecordingFormatting]), name (+ overview for
 * recordings), and a played/resume/disclosure glyph; [modifier] carries height/background/focus.
 */
@Composable
private fun ChannelFolderRow(
    card: Card,
    zone: ZoneId,
    today: LocalDate,
    use24h: Boolean,
    isFocused: Boolean,
    modifier: Modifier = Modifier,
) {
    val ink = if (isFocused) JellybeamTheme.Notte else JellybeamTheme.Panna
    val supportingInk = if (isFocused) JellybeamTheme.Notte.copy(alpha = 0.72f) else JellybeamTheme.Panna2
    val isFolder = card.itemType == CHANNEL_FOLDER_ITEM_TYPE

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(LEADING_WIDTH)) {
            if (isFolder) {
                BasicText(
                    text = stringResource(R.string.library_folder_tag),
                    style = TextStyle(
                        fontFamily = JellybeamTheme.MartianMono,
                        color = supportingInk,
                        fontSize = TvDesign.Caption,
                    ),
                )
            } else {
                val dateLine = remember(card.id, card.premiereDate, zone, today) {
                    RecordingFormatting.dateLine(card.premiereDate, zone, today)
                }
                val timeLine = remember(card.id, card.premiereDate, zone, use24h) {
                    RecordingFormatting.timeLine(card.premiereDate, zone, use24h)
                }
                Column {
                    dateLine?.let {
                        BasicText(
                            text = it,
                            style = TextStyle(fontFamily = JellybeamTheme.MartianMono, color = ink, fontSize = TvDesign.Body),
                        )
                    }
                    timeLine?.let {
                        BasicText(
                            text = it,
                            style = TextStyle(fontFamily = JellybeamTheme.MartianMono, color = supportingInk, fontSize = TvDesign.Caption),
                        )
                    }
                }
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = card.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = archivo(ink, TvDesign.Section, FontWeight.SemiBold),
            )
            if (!isFolder) {
                card.overview?.takeIf { it.isNotBlank() }?.let { overview ->
                    BasicText(
                        text = overview,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = archivo(supportingInk, TvDesign.Caption),
                    )
                }
            }
        }

        Box(modifier = Modifier.width(TRAILING_WIDTH), contentAlignment = Alignment.Center) {
            when {
                isFolder -> BasicText(
                    text = "›",
                    style = archivo(supportingInk, TvDesign.Section),
                )
                card.played -> BasicText(
                    text = "✓",
                    style = archivo(ink, TvDesign.Body),
                )
                card.positionTicks > 0 -> BasicText(
                    text = stringResource(R.string.library_resume_tag),
                    style = TextStyle(fontFamily = JellybeamTheme.MartianMono, color = supportingInk, fontSize = TvDesign.Caption),
                )
            }
        }
    }
}
