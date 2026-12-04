package tv.jellybeam.data

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import uniffi.jellybeam_core.ImageUrlPrefix
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One physical Jellyfin target. Playback always uses its own item id and session. */
data class MediaFileSource(val itemId: String, val label: String, val isCloud: Boolean = false)

internal data class SourceRow(
    val id: String,
    val type: String,
    val path: String,
    val providerKey: String?,
    val series: String?,
    val season: Int?,
    val number: Int?,
    val lastNumber: Int?,
)

private val compactJellyfinId = Regex("[a-fA-F0-9]{32}")

// Jellyfin serializes compact GUIDs; the Rust mirror indexes UUID::to_string() with hyphens.
internal fun mirrorItemId(raw: String): String {
    if (!compactJellyfinId.matches(raw)) return if (raw.length == 36) raw.lowercase() else raw
    val id = raw.lowercase()
    return "${id.substring(0, 8)}-${id.substring(8, 12)}-${id.substring(12, 16)}-${id.substring(16, 20)}-${id.substring(20)}"
}

class MediaSourceCatalog internal constructor(rows: List<SourceRow>) {
    private val groups: Map<String, List<MediaFileSource>>
    private val keys: Map<String, String>

    init {
        val seriesKeys = rows.filter { it.type == "Series" }.associate { it.id to (it.providerKey ?: it.id) }
        keys = rows.associate { row ->
            val key = when (row.type) {
                "Episode" -> {
                    val series = seriesKeys[row.series]
                    if (series != null && row.number != null && row.season != null) {
                        "episode/$series/${row.season}/${row.number}/${row.lastNumber ?: row.number}"
                    } else row.id
                }
                else -> row.providerKey?.let { "${row.type}/$it" } ?: row.id
            }
            row.id to key
        }
        groups = rows.distinctBy { it.id }.groupBy { keys.getValue(it.id) }.mapValues { (_, bucket) ->
            val labeled = bucket.sortedBy { it.id }.map { row ->
                val parts = row.path.replace('\\', '/').split('/').filter { it.isNotBlank() }
                val cloudComponent = parts.indexOf("网盘")
                val cloud = if (cloudComponent >= 0) parts.getOrNull(cloudComponent + 1) else null
                MediaFileSource(row.id, cloud ?: "NAS", cloud != null)
            }
            // More than one file can live on the same drive (e.g. two editions).
            val counts = labeled.groupingBy { it.label }.eachCount()
            val ordinals = mutableMapOf<String, Int>()
            labeled.map { source ->
                if (counts.getValue(source.label) == 1) source else {
                    val ordinal = (ordinals[source.label] ?: 0) + 1
                    ordinals[source.label] = ordinal
                    source.copy(label = "${source.label} · $ordinal")
                }
            }
        }
    }

    fun hasDuplicates(): Boolean = groups.values.any { it.size > 1 }
    fun groupKey(itemId: String): String = keys[mirrorItemId(itemId)] ?: mirrorItemId(itemId)
    fun sources(itemId: String): List<MediaFileSource> = groups[groupKey(itemId)].orEmpty()
    internal fun contains(itemId: String): Boolean = mirrorItemId(itemId) in keys
}

private fun JSONObject.stringOrNull(name: String): String? =
    if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }

private fun JSONObject.indexOrNull(name: String): Int? =
    if (isNull(name)) null else optInt(name, -1).takeIf { it >= 0 }

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

private fun JSONObject.sourceRow(): SourceRow? {
    val type = stringOrNull("Type") ?: return null
    val path = stringOrNull("Path") ?: return null
    if (optString("LocationType") in setOf("Virtual", "Offline") || optBoolean("IsMissing")) return null
    if (type != "Series" && optString("MediaType") != "Video") return null
    val ids = optJSONObject("ProviderIds")
    val provider = listOf("Tmdb", "Imdb", "Tvdb").firstNotNullOfOrNull { name ->
        val id = ids?.stringOrNull(name)?.lowercase()
        id?.takeIf { if (name == "Imdb") IMDB.matches(it) else it.toLongOrNull()?.let { n -> n > 0 } == true }
            ?.let { "$name/$it" }
    }
    return SourceRow(mirrorItemId(getString("Id")), type, path, provider, stringOrNull("SeriesId")?.let(::mirrorItemId), indexOrNull("ParentIndexNumber"),
        indexOrNull("IndexNumber"), indexOrNull("IndexNumberEnd"))
}

private val IMDB = Regex("tt[0-9]+")

internal class MediaSourceRepository {
    // Never forward Jellyfin credentials on a redirect, including a cloud playback redirect.
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(4, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
    private val lock = Mutex()
    private var cachedEpoch: ULong? = null
    private var viewExpiry = 0L
    private var views = emptySet<String>()
    private val catalogs = mutableMapOf<String, Pair<Long, MediaSourceCatalog>>()

    private fun request(auth: ImageUrlPrefix, segments: List<String>, query: Map<String, String>): Request {
        val base = auth.baseUrl.trimEnd('/').toHttpUrl().newBuilder()
        for (part in segments) base.addPathSegment(part)
        for ((key, value) in query) base.addQueryParameter(key, value)
        return Request.Builder().url(base.build()).header("Authorization", "MediaBrowser Token=\"${auth.token}\"").build()
    }

    suspend fun liveUrl(auth: ImageUrlPrefix, id: String, failed: String?): String? = withContext(Dispatchers.IO) {
        val req = request(auth, listOf("Items", id, "PlaybackInfo"), mapOf("AutoOpenLiveStream" to "false")).newBuilder()
            .header("X-RangeTV-Live", "1").header("X-Emby-Token", auth.token)
        if (failed != null) {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(failed.toByteArray())
            req.header("X-RangeTV-Failed", digest.joinToString("") { "%02x".format(it) })
        }
        client.newCall(req.build()).execute().use { response ->
            if (!response.isSuccessful || response.header("X-RangeTV-Direct") != "1") return@use null
            val src = JSONObject(response.body?.string() ?: return@use null).getJSONArray("MediaSources").getJSONObject(0)
            src.getString("Path").takeIf { src.optBoolean("SupportsDirectPlay") && !src.optBoolean("SupportsTranscoding") }
        }
    }

    private fun json(auth: ImageUrlPrefix, segments: List<String>, query: Map<String, String> = emptyMap()): String =
        client.newCall(request(auth, segments, query)).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Library response ${response.code}")
            response.body?.string() ?: throw IOException("Missing library response body")
        }

    suspend fun catalog(auth: ImageUrlPrefix, userId: String, rawItemId: String): MediaSourceCatalog? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val itemOrLibraryId = mirrorItemId(rawItemId)
                val now = SystemClock.elapsedRealtime()
                if (cachedEpoch != auth.epoch) {
                    catalogs.clear()
                    views = emptySet()
                    viewExpiry = 0L
                    cachedEpoch = auth.epoch
                }
                try {
                    if (now >= viewExpiry) {
                        val result = JSONObject(json(auth, listOf("Users", userId, "Views")))
                        views = result.getJSONArray("Items").objects()
                            .filter { it.optString("CollectionType") in setOf("movies", "tvshows", "mixed") }
                            .mapTo(mutableSetOf()) { mirrorItemId(it.getString("Id")) }
                        viewExpiry = now + 30_000
                    }
                    val cached = catalogs.entries.firstOrNull { (id, entry) ->
                        id in views && (id == itemOrLibraryId || entry.second.contains(itemOrLibraryId))
                    }
                    if (cached != null && now < cached.value.first) return@withLock cached.value.second
                    val library = when {
                        cached != null -> cached.key
                        itemOrLibraryId in views -> itemOrLibraryId
                        else -> JSONArray(json(auth, listOf("Items", itemOrLibraryId, "Ancestors"), mapOf("UserId" to userId)))
                            .objects().map { mirrorItemId(it.getString("Id")) }.firstOrNull { it in views }
                    } ?: return@withLock null
                    val rows = mutableListOf<SourceRow>()
                    var offset = 0
                    do {
                        val page = JSONObject(json(auth, listOf("Users", userId, "Items"), mapOf(
                            "ParentId" to library, "Recursive" to "true", "IncludeItemTypes" to "Series,Episode,Movie",
                            "Fields" to "Path,ProviderIds", "EnableImages" to "false", "EnableUserData" to "false",
                            "StartIndex" to offset.toString(), "Limit" to "250",
                        )))
                        val items = page.getJSONArray("Items")
                        if (items.length() == 0) break
                        rows += items.objects().mapNotNull { it.sourceRow() }
                        offset += items.length()
                    } while (offset < page.getInt("TotalRecordCount"))
                    MediaSourceCatalog(rows).also { catalogs[library] = (SystemClock.elapsedRealtime() + 30_000) to it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    null
                } catch (_: org.json.JSONException) {
                    null
                }
            }
        }

    suspend fun unavailable(auth: ImageUrlPrefix, sources: List<MediaFileSource>): Set<String> = coroutineScope {
        if (sources.size < 2) return@coroutineScope emptySet()
        sources.filter { it.isCloud }.distinctBy { it.itemId }.map { source ->
            async(Dispatchers.IO) {
                val id = source.itemId
                val req = request(auth, listOf("Videos", id, "stream"), mapOf(
                    "static" to "true", "mediaSourceId" to id, "ApiKey" to auth.token,
                )).newBuilder().head().build()
                try {
                    client.newCall(req).execute().use { response ->
                        id.takeIf { response.code in setOf(404, 410) || response.code in 500..599 }
                    }
                } catch (_: IOException) { null }
            }
        }.awaitAll().filterNotNull().toSet()
    }
}
