package tv.jellybeam.ui.discover

import tv.jellybeam.TvDesign
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import tv.jellybeam.AppGraph
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.ui.common.ActiveWhileTop
import tv.jellybeam.ui.focus.FocusRestorer
import tv.jellybeam.ui.focus.asFocusTarget
import tv.jellybeam.ui.focus.focusKey
import tv.jellybeam.ui.focus.rememberFocusMemory
import tv.jellybeam.ui.focus.ringClearBringIntoViewSpec
import uniffi.jellybeam_core.SeerrMediaType
import uniffi.jellybeam_core.SeerrRequestStatus

private val PAGE_MARGIN = TvDesign.PageInset
private const val GRID_COLUMNS = 6
private val CELL_WIDTH_MIN = 100.dp
private val CELL_WIDTH_MAX = 220.dp
private const val CONTENT_TYPE_REQUEST = "request"

/** [SeerrRequestStatus]'s small mono status label (docs/14). */
@Composable
private fun SeerrRequestStatus.label(): String = when (this) {
    SeerrRequestStatus.PENDING -> stringResource(R.string.discover_status_pending)
    SeerrRequestStatus.APPROVED -> stringResource(R.string.discover_status_approved)
    SeerrRequestStatus.DECLINED -> stringResource(R.string.discover_status_declined)
}

/**
 * "My Requests" grid (docs/14); Select opens [DiscoverDetailScreen]. Focus restore as
 * [DiscoverGridScreen] (docs/15 §2-§5): cells keyed `"request:<request_id>"`, no selected item.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiscoverRequestsScreen(
    onOpenDetail: (mediaType: SeerrMediaType, tmdbId: Long) -> Unit,
    isTop: Boolean = true,
    viewModel: DiscoverRequestsViewModel = viewModel(factory = DiscoverRequestsViewModelFactory(AppGraph.gateway, AppGraph.strings)),
) {
    val state by viewModel.state.collectAsState()
    // docs/14: a Seerr change made while this screen was off the top shows on return.
    ActiveWhileTop(isTop, viewModel::setActive)
    var retryAttempt by remember { mutableIntStateOf(0) }
    var focusedIndex by remember { mutableStateOf<Int?>(null) }
    val gridState = remember { LazyGridState() }
    val initialFocusRequester = remember { FocusRequester() }
    val retryRequester = remember { FocusRequester() }
    val showRetry = !state.notConfigured && state.error != null
    val showGrid = !state.isLoading && !state.notConfigured && state.error == null && state.requests.isNotEmpty()

    val memory = rememberFocusMemory()
    memory.scrollTo = scrollTo@{ key ->
        val requestId = key.removePrefix("request:").toLongOrNull() ?: return@scrollTo false
        val index = state.requests.indexOfFirst { it.requestId == requestId }
        if (index >= 0) gridState.scrollToItem(index)
        index >= 0
    }

    FocusRestorer(
        memory = memory,
        isTop = isTop,
        ready = !state.isLoading && (showGrid || showRetry),
        fallback = {
            if (!showGrid) {
                retryRequester.asFocusTarget()
            } else if (memory.seeded) {
                val requests = state.requests
                val index = gridState.firstVisibleItemIndex.coerceIn(0, requests.lastIndex)
                val nearbyKey = "request:${requests[index].requestId}"
                memory.target(nearbyKey) ?: initialFocusRequester.asFocusTarget()
            } else {
                initialFocusRequester.asFocusTarget()
            }
        },
        tag = "discover-requests",
        reloadKey = retryAttempt,
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(JellybeamTheme.Notte)) {
        val availableWidth = maxWidth - PAGE_MARGIN * 2 - TvBrowseColumnGap * (GRID_COLUMNS - 1)
        val cellWidth = (availableWidth / GRID_COLUMNS).coerceIn(CELL_WIDTH_MIN, CELL_WIDTH_MAX)
        val density = LocalDensity.current
        val ringSpec = remember(density) { ringClearBringIntoViewSpec(with(density) { TvBrowseFocusClearance.toPx() }) }

        Column(modifier = Modifier.fillMaxSize()) {
            BasicText(
                text = stringResource(R.string.discover_requests_title),
                modifier = Modifier.padding(horizontal = PAGE_MARGIN, vertical = 24.dp),
                style = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.Bold, color = JellybeamTheme.Panna, fontSize = TvDesign.Title),
            )

            when {
                state.isLoading -> DiscoverPosterSkeletonRow(count = GRID_COLUMNS, modifier = Modifier.padding(top = 8.dp))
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
                state.requests.isEmpty() -> DiscoverMessage(stringResource(R.string.discover_requests_empty))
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
                        itemsIndexed(
                            state.requests,
                            // Keyed by request, not card: one title can carry several requests
                            // (SD + 4K, season batches), and LazyGrid throws on a repeated key.
                            key = { _, request -> request.requestId },
                            contentType = { _, _ -> CONTENT_TYPE_REQUEST },
                        ) { index, request ->
                            val isFocused by remember(index) { derivedStateOf { focusedIndex == index } }
                            var cellModifier = Modifier
                                .focusKey(memory, "request:${request.requestId}")
                                .onFocusChanged { focusState ->
                                    if (focusState.isFocused) {
                                        focusedIndex = index
                                    } else if (focusedIndex == index) {
                                        focusedIndex = null
                                    }
                                }
                            if (index == 0) cellModifier = cellModifier.focusRequester(initialFocusRequester)

                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                SeerrPosterCard(
                                    posterUrl = request.card.posterUrl,
                                    title = request.card.title,
                                    year = request.card.year,
                                    availability = request.card.availability,
                                    isFocused = isFocused,
                                    onClick = { onOpenDetail(request.card.mediaType, request.card.tmdbId) },
                                    modifier = cellModifier,
                                    width = cellWidth,
                                )
                                BasicText(
                                    text = request.status.label(),
                                    style = TextStyle(fontFamily = JellybeamTheme.MartianMono, color = JellybeamTheme.Panna2, fontSize = TvDesign.Caption),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
