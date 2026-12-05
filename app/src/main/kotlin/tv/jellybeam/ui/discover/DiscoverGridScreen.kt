package tv.jellybeam.ui.discover

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import tv.jellybeam.AppGraph
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.ui.common.archivo
import tv.jellybeam.ui.focus.FocusRestorer
import tv.jellybeam.ui.focus.LocalFocusGate
import tv.jellybeam.ui.focus.asFocusTarget
import tv.jellybeam.ui.focus.focusKey
import tv.jellybeam.ui.focus.rememberFocusMemory
import tv.jellybeam.ui.focus.requestFocusWithRetry
import tv.jellybeam.ui.focus.ringClearBringIntoViewSpec
import uniffi.jellybeam_core.SeerrBrowseKind
import uniffi.jellybeam_core.SeerrGenre
import uniffi.jellybeam_core.SeerrMediaType

private val PAGE_MARGIN = TvDesign.SafeHorizontal
private const val GRID_COLUMNS = 6
private val CELL_WIDTH_MAX = 220.dp
private const val CONTENT_TYPE_POSTER = "poster"

/** [DiscoverSortOption]'s chip label -- verbatim strings, docs/14's own sort list. */
@Composable
private fun DiscoverSortOption.chipLabel(): String = when (this) {
    DiscoverSortOption.POPULARITY -> stringResource(R.string.discover_sort_popularity)
    DiscoverSortOption.RELEASE_DATE -> stringResource(R.string.discover_sort_release_date)
    DiscoverSortOption.RATING -> stringResource(R.string.discover_sort_rating)
    DiscoverSortOption.TITLE_ASC -> stringResource(R.string.discover_sort_az)
    DiscoverSortOption.TITLE_DESC -> stringResource(R.string.discover_sort_za)
}

/**
 * A paged Seerr grid (docs/14-seerr-discover.md): [tv.jellybeam.ui.library.LibraryScreen]'s grid
 * recipe
 * reused for [SeerrCard]s. Sort + genre-filter chips only for
 * [SeerrBrowseKind.MOVIES]/[SeerrBrowseKind.TV]
 * ([supportsSortAndFilter]); paging resets in [DiscoverGridViewModel] on sort/genre change.
 *
 * docs/15-focus-and-selection.md §2-§5: cells keyed `"card:<seerrCardKey>"`; no §2 rule-2 selected
 * item.
 * Once [tv.jellybeam.ui.focus.FocusMemory.seeded], a stale/missing key falls back to the first-visible
 * card;
 * a fresh entry lands on [initialFocusRequester], cell 0.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiscoverGridScreen(
    kind: SeerrBrowseKind,
    title: String,
    genreId: Long?,
    genreName: String?,
    onOpenDetail: (mediaType: SeerrMediaType, tmdbId: Long) -> Unit,
    isTop: Boolean = true,
    viewModel: DiscoverGridViewModel = viewModel(
        factory = DiscoverGridViewModelFactory(
            gateway = AppGraph.gateway,
            strings = AppGraph.strings,
            kind = kind,
            initialGenre = genreId?.let { SeerrGenre(id = it, name = genreName.orEmpty()) },
        ),
    ),
) {
    val state by viewModel.state.collectAsState()
    var genrePickerOpen by remember { mutableStateOf(false) }
    var retryAttempt by remember { mutableIntStateOf(0) }
    var focusedIndex by remember { mutableStateOf<Int?>(null) }
    val gridState = remember { LazyGridState() }
    val initialFocusRequester = remember { FocusRequester() }
    val retryRequester = remember { FocusRequester() }
    val sortRequester = remember { FocusRequester() }
    val genreOpenerRequester = remember { FocusRequester() }
    val selectedGenreRequester = remember { FocusRequester() }
    val focusGate = LocalFocusGate.current
    val scope = rememberCoroutineScope()
    val sortAndFilter = kind.supportsSortAndFilter()
    val showRetry = !state.notConfigured && state.error != null
    val showGrid = !state.isLoading && !state.notConfigured && state.error == null && state.cards.isNotEmpty()

    fun closeGenres() {
        genrePickerOpen = false
        scope.launch { requestFocusWithRetry(focusGate) { genreOpenerRequester.requestFocus() } }
    }

    LaunchedEffect(genrePickerOpen) {
        if (genrePickerOpen) requestFocusWithRetry(focusGate) { selectedGenreRequester.requestFocus() }
    }
    BackHandler(enabled = isTop && genrePickerOpen) { closeGenres() }

    // Keyed on the page cursor too: a page that added nothing leaves the count unchanged, and
    // re-collecting here is what carries paging on to the next page (docs/14).
    LaunchedEffect(gridState, state.cards.size, state.hasMore, state.page) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisible -> viewModel.loadNextPageIfNeeded(lastVisible, GRID_COLUMNS) }
    }

    val memory = rememberFocusMemory()

    // docs/15-focus-and-selection.md §5: scroll a not-yet-composed card into view by key before
    // FocusRestorer retries the lookup. Returns whether the key is a current card, so a stale key
    // short-circuits to the fallback below.
    memory.scrollTo = scrollTo@{ key ->
        val cardKey = key.removePrefix("card:")
        if (cardKey == key) return@scrollTo false
        val index = state.cards.indexOfFirst { seerrCardKey(it.mediaType, it.tmdbId) == cardKey }
        if (index >= 0) gridState.scrollToItem(index)
        index >= 0
    }

    // docs/15-focus-and-selection.md §2 rule 3: only once seeded does a stale/missing key fall back
    // to
    // the first-visible card, never a hardcoded cell 0.
    FocusRestorer(
        memory = memory,
        isTop = isTop,
        ready = !state.isLoading && (showGrid || sortAndFilter || showRetry),
        fallback = {
            if (!showGrid) {
                if (showRetry) retryRequester.asFocusTarget() else sortRequester.asFocusTarget()
            } else if (memory.seeded) {
                val cards = state.cards
                val index = gridState.firstVisibleItemIndex.coerceIn(0, cards.lastIndex)
                val nearbyKey = "card:${seerrCardKey(cards[index].mediaType, cards[index].tmdbId)}"
                memory.target(nearbyKey) ?: initialFocusRequester.asFocusTarget()
            } else {
                initialFocusRequester.asFocusTarget()
            }
        },
        tag = "discover-grid",
        reloadKey = retryAttempt,
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(JellybeamTheme.Notte)) {
        val availableWidth = maxWidth - PAGE_MARGIN * 2 - TvBrowseColumnGap * (GRID_COLUMNS - 1)
        val cellWidth = (availableWidth / GRID_COLUMNS).coerceIn(1.dp, CELL_WIDTH_MAX)
        val density = LocalDensity.current
        val ringSpec = remember(density) { ringClearBringIntoViewSpec(with(density) { TvBrowseFocusClearance.toPx() }) }

        Column(modifier = Modifier.fillMaxSize()) {
            BasicText(
                text = title,
                modifier = Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, top = TvDesign.SafeVertical, bottom = TvDesign.RowGap),
                style = archivo(JellybeamTheme.Panna, TvDesign.Title, FontWeight.Bold),
            )

            if (sortAndFilter) {
                Column(
                    modifier = Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, bottom = TvDesign.RowGap),
                    verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(TvDesign.RowGap), verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap)) {
                        DISCOVER_SORT_OPTIONS.forEach { option ->
                            TvBrowseChip(
                                label = option.chipLabel(),
                                selected = option == state.sort,
                                onSelect = { viewModel.selectSort(option) },
                                modifier = if (option == state.sort) Modifier.focusRequester(sortRequester) else Modifier,
                            )
                        }
                        if (state.genres.isNotEmpty()) {
                            TvBrowseChip(
                                label = state.selectedGenre?.name ?: stringResource(R.string.discover_genre_all),
                                selected = state.selectedGenre != null || genrePickerOpen,
                                onSelect = { if (genrePickerOpen) closeGenres() else genrePickerOpen = true },
                                modifier = Modifier.focusRequester(genreOpenerRequester),
                            )
                        }
                    }
                    if (state.genres.isNotEmpty() && genrePickerOpen) {
                        val pickerShape = RoundedCornerShape(TvDesign.PanelRadius)
                        Box(Modifier.fillMaxWidth().background(JellybeamTheme.GlassSurface, pickerShape)) {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 132.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = TvDesign.RowItemGap, vertical = TvDesign.RowGap),
                                horizontalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
                                verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
                            ) {
                                TvBrowseChip(
                                    label = stringResource(R.string.discover_genre_all),
                                    selected = state.selectedGenre == null,
                                    onSelect = { viewModel.selectGenre(null); closeGenres() },
                                    modifier = if (state.selectedGenre == null) Modifier.focusRequester(selectedGenreRequester) else Modifier,
                                )
                                state.genres.forEach { genre ->
                                    TvBrowseChip(
                                        label = genre.name,
                                        selected = state.selectedGenre?.id == genre.id,
                                        onSelect = { viewModel.selectGenre(genre); closeGenres() },
                                        modifier = if (state.selectedGenre?.id == genre.id) Modifier.focusRequester(selectedGenreRequester) else Modifier,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            when {
                state.isLoading -> TvBrowseStatus(
                    text = stringResource(R.string.home_loading),
                    modifier = Modifier.weight(1f),
                    loading = true,
                )
                state.notConfigured -> DiscoverMessage(stringResource(R.string.discover_not_configured))
                state.error != null -> DiscoverErrorMessage(
                    text = state.error!!,
                    onRetry = {
                        retryAttempt++
                        viewModel.retry()
                    },
                    modifier = Modifier.weight(1f),
                    retryFocusRequester = retryRequester,
                )
                state.cards.isEmpty() -> DiscoverMessage(stringResource(R.string.discover_empty))
                else -> CompositionLocalProvider(LocalBringIntoViewSpec provides ringSpec) { LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(GRID_COLUMNS),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = PAGE_MARGIN, end = PAGE_MARGIN, top = TvBrowseFocusClearance, bottom = TvDesign.SafeVertical,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(TvBrowseColumnGap),
                    verticalArrangement = Arrangement.spacedBy(TvBrowseRowGap),
                ) {
                    itemsIndexed(
                        state.cards,
                        key = { _, card -> seerrCardKey(card.mediaType, card.tmdbId) },
                        contentType = { _, _ -> CONTENT_TYPE_POSTER },
                    ) { index, card ->
                        val cardKey = remember(card.mediaType, card.tmdbId) { seerrCardKey(card.mediaType, card.tmdbId) }
                        val isFocused by remember(index) { derivedStateOf { focusedIndex == index } }
                        var cellModifier = Modifier
                            .focusKey(memory, "card:$cardKey")
                            .onFocusChanged { focusState ->
                                if (focusState.isFocused) {
                                    focusedIndex = index
                                    if (genrePickerOpen) genrePickerOpen = false
                                } else if (focusedIndex == index) {
                                    focusedIndex = null
                                }
                            }
                        if (index == 0) cellModifier = cellModifier.focusRequester(initialFocusRequester)

                        SeerrPosterCard(
                            posterUrl = card.posterUrl,
                            title = card.title,
                            year = card.year,
                            availability = card.availability,
                            isFocused = isFocused,
                            onClick = { onOpenDetail(card.mediaType, card.tmdbId) },
                            modifier = cellModifier,
                            width = cellWidth,
                        )
                    }
                } }
            }
        }
    }
}

