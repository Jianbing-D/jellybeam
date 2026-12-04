package tv.jellybeam.ui.detail

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.jellybeam.data.CoreGateway
import tv.jellybeam.data.FakeCoreGateway
import tv.jellybeam.data.MediaSourceCatalog
import tv.jellybeam.data.SourceRow
import tv.jellybeam.ui.cards.testCard
import uniffi.jellybeam_core.Card
import uniffi.jellybeam_core.SortOrder

class GroupedSeriesTest {
    @Test
    fun mergedSeasonIncludesEpisodesPresentOnOnlyOneSource() = runTest {
        val rows = listOf("a", "b").flatMap { series ->
            listOf(SourceRow(series, "Series", "/$series", "tmdb/123", null, null, null, null)) +
                (if (series == "a") listOf(1, 2) else listOf(2, 3)).map { index ->
                    SourceRow("$series$index", "Episode", "/$series/$index.strm", null, series, 1, index, null)
                }
        }
        val catalog = MediaSourceCatalog(rows)
        val gateway = object : CoreGateway by FakeCoreGateway() {
            override suspend fun children(parentId: String, sort: SortOrder, offset: UInt, limit: UInt): List<Card> =
                listOf(testCard(id = "season-$parentId", itemType = "Season", indexNumber = 1))
            override suspend fun seasonEpisodes(seasonId: String): List<Card> =
                rows.filter { it.type == "Episode" && seasonId == "season-${it.series}" }.map {
                    testCard(id = it.id, itemType = "Episode", indexNumber = it.number, positionTicks = if (it.id == "b2") 50 else 0)
                }
        }
        val merged = requireNotNull(GroupedSeries.read(gateway, "a", catalog))
        assertEquals(listOf("season-a"), merged.seasons.map { it.id })
        assertEquals(listOf("a1", "b2", "b3"), merged.episodes.getValue("season-a").map { it.id })
        assertEquals(setOf("b2"), merged.sourceChoices)
        assertEquals("b2", merged.summary().target?.episode?.id)
        assertEquals(3u, merged.summary().seasons.single().have)
    }
}
