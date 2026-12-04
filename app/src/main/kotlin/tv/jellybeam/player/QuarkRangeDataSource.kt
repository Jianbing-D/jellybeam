package tv.jellybeam.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException

/** Split only confirmed Quark original downloads, after the server's ordinary redirects. */
internal class QuarkRangeDataSource(
    private val upstream: DataSource,
    private val chunkSize: Long,
) : DataSource by upstream {
    private var cdn: Uri? = null
    private var position = 0L
    private var end = 0L
    private var remaining = 0L
    private var total = 0L

    override fun open(dataSpec: DataSpec): Long {
        cdn = null
        val length = upstream.open(dataSpec)
        val resolved = upstream.uri ?: return length
        if (chunkSize <= 0 || resolved.scheme != "https" ||
            resolved.host?.endsWith(".drive.quark.cn", ignoreCase = true) != true ||
            dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || length <= 0 ||
            dataSpec.length != C.LENGTH_UNSET.toLong()) return length

        upstream.close()
        cdn = resolved
        position = dataSpec.position
        end = Math.addExact(position, length)
        total = end
        remaining = 0
        return length
    }

    private fun openChunk(target: Uri) {
        val size = minOf(chunkSize, end - position)
        val spec = DataSpec.Builder().setUri(target).setPosition(position).setLength(size).build()
        upstream.open(spec)
        val actual = upstream.responseHeaders.entries.firstOrNull {
            it.key.equals("Content-Range", ignoreCase = true)
        }?.value?.firstOrNull()
        if (actual != "bytes $position-${position + size - 1}/$total") {
            upstream.close()
            throw IOException("Unexpected Quark byte range")
        }
        android.util.Log.d("QuarkRange", "Validated original range start=$position length=$size")
        remaining = size
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val target = cdn ?: return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (position == end) return C.RESULT_END_OF_INPUT
        if (remaining == 0L) openChunk(target)
        val count = upstream.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (count < 0) throw EOFException("Incomplete Quark byte range")
        position += count
        remaining -= count
        if (remaining == 0L) upstream.close()
        return count
    }

    override fun getUri(): Uri? = cdn ?: upstream.uri
    override fun close() {
        cdn = null
        upstream.close()
    }

    companion object {
        val sizes = listOf(0, 1, 2, 4, 8)
        fun prefs(context: Context) = context.getSharedPreferences("quark_playback", Context.MODE_PRIVATE)
        fun size(context: Context) = prefs(context).getInt("chunk_mib", 2).takeIf { it in sizes } ?: 2
    }
}
