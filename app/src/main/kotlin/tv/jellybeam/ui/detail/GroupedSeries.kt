package tv.jellybeam.ui.detail

import java.time.LocalDate
import java.time.ZoneOffset
import tv.jellybeam.data.CoreGateway
import tv.jellybeam.data.MediaSourceCatalog
import uniffi.jellybeam_core.Card
import uniffi.jellybeam_core.SeasonStats
import uniffi.jellybeam_core.SeriesPlayKind
import uniffi.jellybeam_core.SeriesPlayTarget
import uniffi.jellybeam_core.SeriesSummary
import uniffi.jellybeam_core.SortOrder

/** A season tab and its playable episode IDs always point at real mirror rows. */
internal class GroupedSeries(
    val seasons: List<Card>,
    val episodes: Map<String, List<Card>>,
    val sourceChoices: Set<String>,
    val memberIds: Set<String>,
) {
    fun summary(): SeriesSummary {
        val today = LocalDate.now(ZoneOffset.UTC).toString()
        val stats = seasons.map { season ->
            val rows = episodes.getValue(season.id)
            SeasonStats(
                season.id,
                rows.count { !it.isVirtual }.toUInt(),
                rows.count { !it.isVirtual && it.played }.toUInt(),
                rows.count { it.isVirtual && (it.premiereDate?.take(10) ?: "") <= today }.toUInt(),
                rows.any { it.played || it.positionTicks > 0L },
            )
        }
        // Same play order as the core: regular seasons, specials, then resume / next / replay.
        val candidates = seasons.sortedBy { it.indexNumber == 0 }.flatMap { season ->
            episodes.getValue(season.id).filterNot { it.isVirtual }.map { season.id to it }
        }
        val (pick, kind) = candidates.firstOrNull { it.second.positionTicks > 0 }?.let { it to SeriesPlayKind.RESUME }
            ?: candidates.firstOrNull { !it.second.played }?.let { it to SeriesPlayKind.NEXT_UP }
            ?: (candidates.firstOrNull() to SeriesPlayKind.REPLAY)
        return SeriesSummary(pick?.let { SeriesPlayTarget(it.second, it.first, kind) }, stats)
    }

    companion object {
        suspend fun read(gateway: CoreGateway, seriesId: String, catalog: MediaSourceCatalog): GroupedSeries? {
            val members = catalog.sources(seriesId).map { it.itemId }.distinct()
            if (members.size < 2) return null
            val allSeasons = (listOf(seriesId) + members).distinct().flatMap {
                gateway.children(it, SortOrder.INDEX_NUMBER, 0u, UInt.MAX_VALUE)
            }.filter { it.itemType == "Season" }.distinctBy { it.id }
            val alternatives = allSeasons.groupBy { season -> season.indexNumber?.let { "number:$it" } ?: "id:${season.id}" }
            val seasons = alternatives.values.map { it.first() }.sortedBy { it.indexNumber ?: Int.MAX_VALUE }
            val episodes = mutableMapOf<String, List<Card>>()
            val sourceChoices = mutableSetOf<String>()
            val itemIds = members.toMutableSet()
            for (copies in alternatives.values) {
                val all = copies.flatMap { season ->
                    itemIds.add(season.id)
                    gateway.seasonEpisodes(season.id)
                }.distinctBy { it.id }
                itemIds += all.map { it.id }
                episodes[copies.first().id] = all.groupBy { catalog.groupKey(it.id) }.values.map { versions ->
                    val playable = versions.filterNot { it.isVirtual }
                    val inProgress = playable.filter { it.positionTicks > 0 }.maxByOrNull { it.lastPlayedDate.orEmpty() }
                    val selected = inProgress ?: playable.firstOrNull { it.played } ?: playable.firstOrNull() ?: versions.first()
                    if (catalog.sources(selected.id).size > 1) sourceChoices += selected.id
                    selected
                }.sortedBy { it.indexNumber ?: Int.MAX_VALUE }
            }
            return GroupedSeries(seasons, episodes, sourceChoices, itemIds)
        }
    }
}
