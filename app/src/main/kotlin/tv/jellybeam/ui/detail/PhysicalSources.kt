package tv.jellybeam.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tv.jellybeam.AppGraph
import tv.jellybeam.data.SourceDetails
import tv.jellybeam.R
import tv.jellybeam.data.runCatchingCancellable
import tv.jellybeam.ui.focus.FocusMemory
import uniffi.jellybeam_core.Card

internal data class PhysicalSource(val card: Card, val label: String, val unavailable: Boolean)

/** An explicit selection stays visible if its probe later fails, so Play cannot silently switch files. */
internal fun preferredPhysicalCard(entry: Card, selected: Card?, choices: List<PhysicalSource>): Card {
    if (selected != null) return selected
    if (choices.none { it.card.id == entry.id && it.unavailable }) return entry
    return choices.firstOrNull { !it.unavailable }?.card ?: entry
}

internal class PhysicalSources(
    val choices: List<PhysicalSource>,
    val selectedCard: Card,
    val blockedLabel: Int?,
    val select: (Card) -> Unit,
)

@Composable
internal fun rememberPhysicalSources(entry: Card, isTop: Boolean): PhysicalSources {
    var choices by remember(entry.id) { mutableStateOf(emptyList<PhysicalSource>()) }
    var selected by remember(entry.id) { mutableStateOf<Card?>(null) }
    val needsSources = entry.itemType == "Movie" || entry.itemType == "Episode"
    var checking by remember(entry.id) { mutableStateOf(needsSources) }
    LaunchedEffect(entry.id, isTop) {
        if (!isTop || !needsSources) return@LaunchedEffect
        checking = true
        val gateway = AppGraph.gateway
        runCatchingCancellable {
            val files = gateway.mediaSourceCatalog(entry.id)?.sources(entry.id).orEmpty()
            if (files.isEmpty()) return@runCatchingCancellable emptyList()
            val unavailable = gateway.unavailableMediaSources(files)
            val siblings = files.map { it.itemId }.filter { it != entry.id }
            val cards = (if (siblings.isEmpty()) emptyList() else gateway.cardsByIds(siblings)).associateBy { it.id }
            files.mapNotNull { file ->
                val physical = if (file.itemId == entry.id) entry else cards[file.itemId]
                physical?.let { PhysicalSource(it, file.label, file.itemId in unavailable) }
            }
        }.onSuccess { choices = it }
        checking = false
    }
    val preferred = preferredPhysicalCard(entry, selected, choices)
    val unavailable = choices.firstOrNull { it.card.id == preferred.id }?.unavailable == true
    val blockedLabel = when {
        checking -> R.string.media_source_checking
        unavailable -> R.string.media_source_unavailable
        else -> null
    }
    return PhysicalSources(choices, preferred, blockedLabel) { card -> selected = card }
}

@Composable
internal fun SourceRow(sources: PhysicalSources, memory: FocusMemory) {
    val entry = sources.selectedCard
    if (entry.itemType !in setOf("Movie", "Episode")) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val only = sources.choices.singleOrNull()
        if (only != null) {
            val label = if (only.unavailable) stringResource(R.string.media_source_unavailable_label, only.label) else only.label
            BasicText(stringResource(R.string.media_source_single, label), style = DETAIL_META_LINE_STYLE)
        } else if (sources.choices.isNotEmpty()) {
            BasicText(stringResource(R.string.media_source_label), style = DETAIL_META_LINE_STYLE)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (sources.choices.size > 1) for (choice in sources.choices) key(choice.card.id) {
                val selected = choice.card.id == entry.id
                PrimaryPillButton(
                    label = when {
                        choice.unavailable -> stringResource(R.string.media_source_unavailable_label, choice.label)
                        selected -> stringResource(R.string.media_source_selected, choice.label)
                        else -> choice.label
                    },
                    enabled = !choice.unavailable, onClick = { sources.select(choice.card) },
                    memory = memory, key = "source:${choice.card.id}", primary = selected,
                )
            }
        }
        key(entry.id) { SelectedSourceDetails(entry.id) }
    }
}

@Composable
private fun SelectedSourceDetails(id: String) {
    var data by remember { mutableStateOf<SourceDetails?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(id) {
        data = runCatchingCancellable { AppGraph.gateway.mediaSourceDetails(listOf(id))[id] }.getOrNull()
        loading = false
    }
    val details = data
    if (!details?.streams.isNullOrEmpty()) BasicText(details!!.streams.joinToString(" · "), style = DETAIL_META_LINE_STYLE)
    if (!details?.filenameTags.isNullOrEmpty()) BasicText(
        stringResource(R.string.media_source_filename_tags, details!!.filenameTags.joinToString(" · ")),
        style = DETAIL_META_LINE_STYLE,
    )
    details?.filename?.let { BasicText(it, style = DETAIL_META_LINE_STYLE) }
    if (loading || (details?.streams.isNullOrEmpty() && details?.filenameTags.isNullOrEmpty() && details?.filename == null)) {
        BasicText(stringResource(if (loading) R.string.media_source_details_loading else R.string.media_source_details_unknown),
            style = DETAIL_META_LINE_STYLE)
    }
}
