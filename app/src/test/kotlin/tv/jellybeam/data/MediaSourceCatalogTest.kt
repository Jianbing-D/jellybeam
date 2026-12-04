package tv.jellybeam.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceCatalogTest {
    private fun series(id: String, drive: String, provider: String?) = SourceRow(
        id, "Series", "/library/网盘/$drive/电视剧/Same Title", provider, null, null, null, null,
    )

    private fun episode(id: String, drive: String, parent: String, season: Int?, index: Int?, last: Int? = null) = SourceRow(
        id, "Episode", "/library/网盘/$drive/电视剧/Same Title/Season/episode.strm",
        null, parent, season, index, last,
    )

    @Test
    fun compactAndHyphenatedServerIdsResolveToTheMirrorId() {
        val compact = "0123456789abcdef0123456789abcdef"
        val mirror = "01234567-89ab-cdef-0123-456789abcdef"
        val index = MediaSourceCatalog(listOf(series(mirror, "Drive A", "Tmdb/42")))
        assertEquals(mirror, mirrorItemId(compact.uppercase()))
        assertEquals(index.sources(mirror), index.sources(compact))
        assertEquals(mirror, index.sources(compact).single().itemId)
    }

    @Test
    fun mergeSeriesButBuildEachSourceListFromThatPhysicalEpisode() {
        val index = MediaSourceCatalog(listOf(
            series("one", "Drive A", "Tmdb/42"), series("two", "Drive B", "Tmdb/42"),
            episode("a1", "Drive A", "one", 1, 1), episode("a2", "Drive A", "one", 1, 2),
            episode("b2", "Drive B", "two", 1, 2), episode("b3", "Drive B", "two", 1, 3),
        ))
        assertTrue(index.hasDuplicates())
        assertEquals(index.groupKey("one"), index.groupKey("two"))
        assertEquals(listOf(MediaFileSource("a1", "Drive A", true)), index.sources("a1"))
        assertEquals(listOf("a2", "b2"), index.sources("b2").map { it.itemId })
        assertEquals(listOf("b3"), index.sources("b3").map { it.itemId })
    }

    @Test
    fun matchingNamesDoNotOverrideDifferentOrMissingProviderIds() {
        val index = MediaSourceCatalog(listOf(
            series("one", "A", "Tmdb/42"), series("two", "B", "Tmdb/43"),
            series("three", "A", null), series("four", "B", null),
            episode("first", "A", "one", 1, 1), episode("other", "B", "two", 1, 1),
        ))
        assertFalse(index.hasDuplicates())
        assertNotEquals(index.groupKey("one"), index.groupKey("two"))
        assertNotEquals(index.groupKey("three"), index.groupKey("four"))
        assertNotEquals(index.groupKey("first"), index.groupKey("other"))
        assertTrue(index.sources("outside-library").isEmpty())
    }

    @Test
    fun seasonsUnknownNumbersAndMultiEpisodeFilesKeepTheirOwnIdentity() {
        val index = MediaSourceCatalog(listOf(
            series("one", "A", "Tmdb/42"), series("two", "B", "Tmdb/42"),
            episode("a", "A", "one", 1, 1), episode("b", "B", "two", 2, 1),
            episode("both", "B", "two", 1, 1, 2),
            episode("unknownA", "A", "one", 1, null), episode("unknownB", "B", "two", 1, null),
        ))
        listOf("a", "b", "both", "unknownA", "unknownB").forEach {
            assertEquals(listOf(it), index.sources(it).map { source -> source.itemId })
        }
    }

    @Test
    fun movieVersionsRetainPhysicalIdsAndLabelsWithoutMergingWithSeries() {
        val local = SourceRow("local", "Movie", "/library/NAS/film.mkv", "Tmdb/42", null, null, null, null)
        val index = MediaSourceCatalog(listOf(
            local, local.copy(id = "cloud", path = "/library/网盘/Drive A/电影/film.strm"),
            series("series", "Drive A", "Tmdb/42"),
        ))
        assertEquals(setOf("Drive A", "NAS"), index.sources("local").map { it.label }.toSet())
        assertEquals(index.groupKey("local"), index.groupKey("cloud"))
        assertNotEquals(index.groupKey("local"), index.groupKey("series"))
    }
}
