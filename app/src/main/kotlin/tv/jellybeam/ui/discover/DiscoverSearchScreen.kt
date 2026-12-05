package tv.jellybeam.ui.discover

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import tv.jellybeam.AppGraph
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.ui.focus.FocusRestorer
import tv.jellybeam.ui.focus.asFocusTarget
import tv.jellybeam.ui.focus.focusKey
import tv.jellybeam.ui.focus.rememberFocusMemory
import tv.jellybeam.ui.focus.ringClearBringIntoViewSpec
import tv.jellybeam.ui.search.SearchGroupHeader
import tv.jellybeam.ui.search.TvSearchHeader
import uniffi.jellybeam_core.SeerrMediaType

private val PAGE_MARGIN = TvDesign.SafeHorizontal
private const val GRID_COLUMNS = 6
private val CELL_WIDTH_MAX = 220.dp
private const val CONTENT_TYPE_POSTER = "poster"

/**
 * Shares the Search header and D-pad behavior, but queries `seerr_search` instead of the
 * local mirror (docs/14). Results keep their server order within each media type.
 *
 * docs/15-focus-and-selection.md §2-§5, same shape as [tv.jellybeam.ui.search.SearchScreen]: [memory]
 * keys
 * `"field"` or `"result:<seerrCardKey>"`. No §2 rule-2 selected item, so `selectedKey` stays
 * `null`.
 * `ready` stays `true` since `state.results` is retained `ViewModel` state.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiscoverSearchScreen(
    onOpenDetail: (mediaType: SeerrMediaType, tmdbId: Long) -> Unit,
    isTop: Boolean = true,
    viewModel: DiscoverSearchViewModel = viewModel(factory = DiscoverSearchViewModelFactory(AppGraph.gateway)),
) {
    val state by viewModel.state.collectAsState()
    var focusedKey by remember { mutableStateOf<String?>(null) }
    val fieldFocusRequester = remember { FocusRequester() }
    val firstResultRequester = remember { FocusRequester() }
    val memory = rememberFocusMemory()
    val gridState = remember { LazyGridState() }
    val groups = remember(state.results) { state.results.groupBy { it.mediaType }.entries.toList() }

    // docs/15-focus-and-selection.md §5: scroll a not-yet-composed result cell into view by key
    // before
    // FocusRestorer retries the lookup. A key from a stale query short-circuits to the fallback.
    memory.scrollTo = scrollTo@{ key ->
        val cardKey = key.removePrefix("result:")
        if (cardKey == key) return@scrollTo false
        var offset = 0
        for ((_, cards) in groups) {
            val index = cards.indexOfFirst { seerrCardKey(it.mediaType, it.tmdbId) == cardKey }
            if (index >= 0) {
                gridState.scrollToItem(offset + 1 + index) // One full-span header per type.
                return@scrollTo true
            }
            offset += 1 + cards.size
        }
        false
    }

    FocusRestorer(
        memory = memory,
        isTop = isTop,
        ready = true,
        fallback = { fieldFocusRequester.asFocusTarget() },
        tag = "discover-search",
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(JellybeamTheme.Notte),
    ) {
        val availableWidth = maxWidth - PAGE_MARGIN * 2 - TvBrowseColumnGap * (GRID_COLUMNS - 1)
        val cellWidth = (availableWidth / GRID_COLUMNS).coerceIn(1.dp, CELL_WIDTH_MAX)
        val density = LocalDensity.current
        val ringSpec = remember(density) { ringClearBringIntoViewSpec(with(density) { TvBrowseFocusClearance.toPx() }) }

        Column(modifier = Modifier.fillMaxSize()) {
            TvSearchHeader(
                title = stringResource(R.string.discover_search_field_label),
                value = state.query,
                onValueChange = viewModel::onQueryChange,
                focusRequester = fieldFocusRequester,
                firstResultRequester = firstResultRequester,
                hasResults = state.query.isNotBlank() && !state.unavailable && state.results.isNotEmpty(),
                memory = memory,
                gridState = gridState,
                trailing = if (state.isSearching && groups.isNotEmpty()) stringResource(R.string.search_discover_searching) else null,
            )

            when {
                state.query.isBlank() -> TvBrowseStatus(
                    text = stringResource(R.string.discover_search_empty_hint), modifier = Modifier.weight(1f),
                )
                state.unavailable -> TvBrowseStatus(
                    text = stringResource(R.string.discover_search_unavailable), modifier = Modifier.weight(1f),
                )
                state.isSearching && state.results.isEmpty() -> TvBrowseStatus(
                    text = stringResource(R.string.search_discover_searching), modifier = Modifier.weight(1f), loading = true,
                )
                state.results.isEmpty() -> TvBrowseStatus(
                    text = stringResource(R.string.search_no_results_for, state.query.trim()), modifier = Modifier.weight(1f),
                )
                else -> CompositionLocalProvider(LocalBringIntoViewSpec provides ringSpec) {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(GRID_COLUMNS),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(
                            start = PAGE_MARGIN, end = PAGE_MARGIN, top = TvBrowseFocusClearance, bottom = TvDesign.SafeVertical,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(TvBrowseColumnGap),
                        verticalArrangement = Arrangement.spacedBy(TvBrowseRowGap),
                    ) {
                        groups.forEachIndexed { groupIndex, (mediaType, cards) ->
                            item(key = "group:$mediaType", span = { GridItemSpan(maxLineSpan) }) {
                                SearchGroupHeader(
                                    title = stringResource(if (mediaType == SeerrMediaType.MOVIE) R.string.discover_chip_movies else R.string.discover_chip_tv),
                                    count = cards.size,
                                    topGap = groupIndex > 0,
                                )
                            }
                            itemsIndexed(
                                cards,
                                key = { _, card -> seerrCardKey(card.mediaType, card.tmdbId) },
                                contentType = { _, _ -> CONTENT_TYPE_POSTER },
                            ) { index, card ->
                                val key = "result:${seerrCardKey(card.mediaType, card.tmdbId)}"
                                val isFocused by remember(key) { derivedStateOf { focusedKey == key } }
                                val isFirstRow = groupIndex == 0 && index < GRID_COLUMNS
                                SeerrPosterCard(
                                    posterUrl = card.posterUrl,
                                    title = card.title,
                                    year = card.year,
                                    availability = card.availability,
                                    isFocused = isFocused,
                                    onClick = { onOpenDetail(card.mediaType, card.tmdbId) },
                                    width = cellWidth,
                                    modifier = Modifier
                                        .focusKey(memory, key)
                                        .then(if (groupIndex == 0 && index == 0) Modifier.focusRequester(firstResultRequester) else Modifier)
                                        .then(if (isFirstRow) Modifier.focusProperties { up = fieldFocusRequester } else Modifier)
                                        .onFocusChanged { focusState ->
                                            if (focusState.isFocused) {
                                                focusedKey = key
                                            } else if (focusedKey == key) {
                                                focusedKey = null
                                            }
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

