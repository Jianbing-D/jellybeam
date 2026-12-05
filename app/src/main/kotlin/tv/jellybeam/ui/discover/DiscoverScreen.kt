package tv.jellybeam.ui.discover

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.viewmodel.compose.viewModel
import tv.jellybeam.AppGraph
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.ui.cards.POSTER_CELL_WIDTH
import tv.jellybeam.ui.cards.ShelfEntry
import tv.jellybeam.ui.cards.rememberShelfBringIntoViewSpec
import tv.jellybeam.ui.common.ActiveWhileTop
import tv.jellybeam.ui.common.archivo
import tv.jellybeam.ui.focus.FocusMemory
import tv.jellybeam.ui.focus.FocusRestorer
import tv.jellybeam.ui.focus.LocalFocusGate
import tv.jellybeam.ui.focus.LocalFocusSeat
import tv.jellybeam.ui.focus.asFocusTarget
import tv.jellybeam.ui.focus.focusKey
import tv.jellybeam.ui.focus.latestBringIntoView
import tv.jellybeam.ui.focus.rememberFocusMemory
import tv.jellybeam.ui.focus.rememberRefreshRestoreOwner
import tv.jellybeam.ui.focus.restoreNow
import tv.jellybeam.ui.focus.restoreOnRefresh
import tv.jellybeam.ui.focus.ringClearBringIntoViewSpec
import tv.jellybeam.ui.nav.LocalDrawerFocusCoordinator
import tv.jellybeam.ui.search.SearchGlyph
import uniffi.jellybeam_core.SeerrBrowseKind
import uniffi.jellybeam_core.SeerrHomeRow
import uniffi.jellybeam_core.SeerrMediaType

private val PAGE_MARGIN = TvDesign.SafeHorizontal

/** Focus-key prefix for the top action-chip row -- never collides with a real shelf's own
 * `"shelf:<rowId>/card:<key>"` key (row ids come from Rust: `"trending"`, `"movies"`, etc). */
private const val CHIP_ID_SEARCH = "chip:search"
private const val CHIP_ID_MY_REQUESTS = "chip:my-requests"
private const val CHIP_ID_MOVIES = "chip:movies"
private const val CHIP_ID_TV = "chip:tv"

/**
 * Discover home (docs/14-seerr-discover.md UI section): a top action-chip row (Search / My
 * Requests / Movies / TV) plus an eager [Column] of [SeerrHomeRow] shelves, not a `LazyColumn`.
 * Row titles render verbatim (server-string rule).
 *
 * docs/15-focus-and-selection.md §2-§5: every focusable is keyed directly, group baked into the
 * key so shelves can't collide (`"chip:search"`/etc, `"shelf:<row.id>/card:<seerrCardKey>"`). No
 * §2 rule-2 selected item, so `selectedKey` stays `null`. First open lands on [CHIP_ID_SEARCH]; a
 * becoming-top return restores the last-focused chip/cell (scrolling its [LazyListState] via
 * [tv.jellybeam.ui.focus.FocusMemory.scrollTo]), falling back per [discoverRefocusKey] if gone; a reload
 * that removes the focused card re-places focus the same way (§3 refresh guard).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiscoverScreen(
    onOpenGrid: (kind: SeerrBrowseKind, title: String, genreId: Long?, genreName: String?) -> Unit,
    onOpenDetail: (mediaType: SeerrMediaType, tmdbId: Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMyRequests: () -> Unit,
    isTop: Boolean = true,
    viewModel: DiscoverViewModel = viewModel(factory = DiscoverViewModelFactory(AppGraph.gateway, AppGraph.strings)),
) {
    val state by viewModel.state.collectAsState()
    // docs/14: a Seerr change made while this screen was off the top shows on return.
    ActiveWhileTop(isTop, viewModel::setActive)
    val moviesLabel = stringResource(R.string.discover_chip_movies)
    val tvLabel = stringResource(R.string.discover_chip_tv)

    val memory = rememberFocusMemory()
    val shelfScroll = rememberScrollState()
    val density = LocalDensity.current
    val verticalRingSpec = remember(density) { ringClearBringIntoViewSpec(with(density) { TvBrowseFocusClearance.toPx() }) }

    // Search chip keeps a plain requester only for the fresh-entry fallback (§2 rule 3).
    val chipSearchRequester = remember { FocusRequester() }

    // One LazyListState per shelf, keyed by row id -- same "shelfListStates" primitive as
    // HomeScreen.
    val shelfListStates = remember { mutableStateMapOf<String, LazyListState>() }

    // §5: scroll a not-yet-composed shelf cell into view by key before FocusRestorer retries.
    // Chip keys are never scrolled, so they never reach this lambda.
    memory.scrollTo = scrollTo@{ key ->
        if (!key.startsWith("shelf:")) return@scrollTo false
        val rest = key.removePrefix("shelf:")
        val cardMarker = "/card:"
        val markerIndex = rest.indexOf(cardMarker)
        if (markerIndex < 0) return@scrollTo false
        val rowId = rest.substring(0, markerIndex)
        val cardKey = rest.substring(markerIndex + cardMarker.length)
        val row = state.rows.firstOrNull { it.id == rowId } ?: return@scrollTo false
        val index = row.cards.indexOfFirst { seerrCardKey(it.mediaType, it.tmdbId) == cardKey }
        if (index < 0) return@scrollTo false
        val listState = shelfListStates[rowId] ?: return@scrollTo false
        listState.scrollToItem(index)
        true
    }

    // §2 rule 3: a stale key lands on [discoverRefocusKey]'s card; a chip or fresh entry on the first chip.
    val discoverFallback = {
        val nearbyKey = discoverRefocusKey(state.rows, memory.lastKey) { shelfListStates[it]?.firstVisibleItemIndex ?: 0 }
        nearbyKey?.let { memory.target(it) } ?: chipSearchRequester.asFocusTarget()
    }

    FocusRestorer(
        memory = memory,
        isTop = isTop,
        ready = !state.isLoading,
        fallback = discoverFallback,
        tag = "discover-home",
    )

    // docs/15 §3: a reload can drop the focused card (e.g. the title just removed from the watchlist)
    // and leave focus nowhere; `frame` lets Compose apply the new rows before [discoverHasFocus] is read.
    val focusGate = LocalFocusGate.current
    val seat = LocalFocusSeat.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var discoverHasFocus by remember { mutableStateOf(false) }
    val refreshOwner = rememberRefreshRestoreOwner(isTop)
    val latestIsTop by rememberUpdatedState(isTop)
    var drawerOpen by remember { mutableStateOf(false) }
    val drawerFocusCoordinator = LocalDrawerFocusCoordinator.current
    if (drawerFocusCoordinator != null) {
        SideEffect {
            drawerFocusCoordinator.onDrawerOpened = {
                drawerOpen = true
                refreshOwner.ownershipLost()
            }
            drawerFocusCoordinator.onDrawerClosed = { _ ->
                drawerOpen = false
                false
            }
        }
    }
    LaunchedEffect(state.rows) {
        refreshOwner.restoreOnRefresh(
            scope = scope,
            memory = memory,
            lifecycle = lifecycleOwner.lifecycle,
            seat = seat,
            isTop = { latestIsTop },
            screenHasFocus = { discoverHasFocus },
            blocked = { drawerOpen },
            restore = { memory.restoreNow(focusGate, fallback = discoverFallback, tag = "discover-refresh") },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JellybeamTheme.Notte)
            .onFocusChanged { discoverHasFocus = it.hasFocus }
            .focusGroup(),
    ) {
        BasicText(
            text = stringResource(R.string.drawer_discover),
            modifier = Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, top = TvDesign.SafeVertical, bottom = TvDesign.RowGap),
            style = archivo(JellybeamTheme.Panna, TvDesign.Title, FontWeight.Bold),
        )
        FlowRow(
            modifier = Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, bottom = TvDesign.RowItemGap),
            horizontalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
            verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
        ) {
            TvBrowseChip(
                label = stringResource(R.string.discover_chip_search),
                selected = false,
                onSelect = onOpenSearch,
                primary = true,
                glyph = SearchGlyph,
                modifier = Modifier
                    .focusKey(memory, CHIP_ID_SEARCH)
                    .focusRequester(chipSearchRequester),
            )
            TvBrowseChip(
                label = stringResource(R.string.discover_chip_my_requests),
                selected = false,
                onSelect = onOpenMyRequests,
                modifier = Modifier.focusKey(memory, CHIP_ID_MY_REQUESTS),
            )
            TvBrowseChip(
                label = moviesLabel,
                selected = false,
                onSelect = { onOpenGrid(SeerrBrowseKind.MOVIES, moviesLabel, null, null) },
                modifier = Modifier.focusKey(memory, CHIP_ID_MOVIES),
            )
            TvBrowseChip(
                label = tvLabel,
                selected = false,
                onSelect = { onOpenGrid(SeerrBrowseKind.TV, tvLabel, null, null) },
                modifier = Modifier.focusKey(memory, CHIP_ID_TV),
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.isLoading -> TvBrowseStatus(
                    text = stringResource(R.string.home_loading), loading = true, modifier = Modifier.fillMaxSize(),
                )
                state.notConfigured -> DiscoverMessage(stringResource(R.string.discover_not_configured))
                state.error != null -> DiscoverErrorMessage(
                    text = state.error!!,
                    onRetry = {
                        chipSearchRequester.requestFocus()
                        viewModel.retry()
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                state.rows.isEmpty() -> DiscoverMessage(stringResource(R.string.discover_empty))
                else -> CompositionLocalProvider(LocalBringIntoViewSpec provides verticalRingSpec) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(shelfScroll).latestBringIntoView(shelfScroll).padding(bottom = TvDesign.SafeVertical),
                        verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
                    ) {
                        state.rows.forEach { row ->
                            // A changing Watchlist shelf must not hand its state to a neighbour.
                            key(row.id) {
                                if (row.cards.isNotEmpty()) {
                                    val listState = shelfListStates.getOrPut(row.id) { LazyListState() }
                                    DiscoverShelf(
                                        row = row,
                                        listState = listState,
                                        onOpenDetail = onOpenDetail,
                                        memory = memory,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun DiscoverShelf(
    row: SeerrHomeRow,
    listState: LazyListState,
    onOpenDetail: (SeerrMediaType, Long) -> Unit,
    memory: FocusMemory,
) {
    var focusedIndex by remember(row.id) { mutableStateOf<Int?>(null) }
    val shelfEntry = remember(row.id) { ShelfEntry() }

    Column {
        BasicText(
            text = row.title,
            modifier = Modifier.padding(horizontal = PAGE_MARGIN),
            style = archivo(JellybeamTheme.Panna, TvDesign.Section, FontWeight.Bold),
        )
        // Pins the focused item at PAGE_MARGIN when scrolled, matching this row's unscrolled
        // contentPadding.
        CompositionLocalProvider(LocalBringIntoViewSpec provides rememberShelfBringIntoViewSpec(startMargin = PAGE_MARGIN)) {
            LazyRow(
                state = listState,
                horizontalArrangement = Arrangement.spacedBy(TvDesign.RowItemGap),
                contentPadding = PaddingValues(horizontal = PAGE_MARGIN, vertical = TvDesign.RowGap),
                // docs/15 §2: Up/Down into a shelf lands on its first visible card, not the one spatially nearest.
                modifier = Modifier
                    .focusProperties { enter = { shelfEntry.target(memory, listState, row.cards.size) } }
                    .focusGroup(),
            ) {
                itemsIndexed(
                    row.cards,
                    key = { _, card -> seerrCardKey(card.mediaType, card.tmdbId) },
                    contentType = { _, _ -> "poster" },
                ) { index, card ->
                    val focusKey = remember(row.id, card.mediaType, card.tmdbId) { discoverCardFocusKey(row.id, card) }
                    val isFocused by remember(index) { derivedStateOf { focusedIndex == index } }
                    SeerrPosterCard(
                        posterUrl = card.posterUrl,
                        title = card.title,
                        year = card.year,
                        availability = card.availability,
                        isFocused = isFocused,
                        onClick = { onOpenDetail(card.mediaType, card.tmdbId) },
                        width = POSTER_CELL_WIDTH,
                        modifier = Modifier
                            .focusKey(memory, focusKey)
                            .focusRequester(shelfEntry.requester(index))
                            .onFocusChanged { focusState ->
                                if (focusState.isFocused) {
                                    focusedIndex = index
                                } else if (focusedIndex == index) {
                                    focusedIndex = null
                                }
                            },
                    )
                }
            }
        }
    }
}

