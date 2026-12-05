package tv.jellybeam.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import uniffi.jellybeam_core.PlayMethodFfi
import uniffi.jellybeam_core.PlaybackPlan
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object MeasuredRuntime {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(4, TimeUnit.SECONDS).build()

    private fun sameId(left: String?, right: String): Boolean =
        left?.replace("-", "")?.equals(right.replace("-", ""), ignoreCase = true) == true

    fun request(plan: PlaybackPlan?, ticks: Long?): Request? {
        if (plan == null || plan.itemType !in setOf("Movie", "Episode") ||
            plan.playMethod != PlayMethodFfi.DIRECT_PLAY || (plan.runtimeTicks ?: 0) > 0 ||
            ticks == null || ticks !in 10_000_000L..6_048_000_000_000L) return null
        val url = plan.url.toHttpUrlOrNull() ?: return null
        val parts = url.pathSegments
        if (parts.size < 3 || !parts[parts.size - 3].equals("Videos", true) || parts.last() != "stream" ||
            !sameId(parts[parts.size - 2], plan.itemId) || url.queryParameter("static") != "true" ||
            !sameId(url.queryParameter("mediaSourceId"), plan.mediaSourceId) || !sameId(plan.mediaSourceId, plan.itemId)) return null
        val token = url.queryParameter("ApiKey")?.takeIf { it.isNotBlank() } ?: return null
        val endpoint = url.newBuilder().query(null)
        repeat(3) { endpoint.removePathSegment(endpoint.build().pathSegments.lastIndex) }
        val target = endpoint.addPathSegments("NetDiskDirect/Items").addPathSegment(plan.itemId)
            .addPathSegment("MeasuredRuntime").addQueryParameter("source", plan.mediaSourceId)
            .addQueryParameter("ticks", ticks.toString()).build()
        return Request.Builder().url(target).header("Authorization", "MediaBrowser Client=\"JellyBeam\", Device=\"TV\", Version=\"1\", Token=\"$token\"")
            .post(ByteArray(0).toRequestBody()).build()
    }

    suspend fun send(request: Request): Boolean = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (_: IOException) { false }
    }
}
