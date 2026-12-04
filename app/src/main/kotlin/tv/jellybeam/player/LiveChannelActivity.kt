package tv.jellybeam.player

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.jellybeam.AppGraph
import tv.jellybeam.data.runCatchingCancellable

class LiveChannelActivity : ComponentActivity() {
    private lateinit var video: PlayerView
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private var lookup: Job? = null
    private var retried = false
    private var upstream: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        video = PlayerView(this).apply { useController = false }
        status = TextView(this).apply { setTextColor(-1); textSize = 22f; gravity = Gravity.CENTER }
        setContentView(FrameLayout(this).apply { addView(video); addView(status) })
    }

    override fun onStart() {
        super.onStart()
        retried = false
        player = ExoPlayer.Builder(this).build().also {
            video.player = it
            it.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    status.visibility = View.GONE
                    android.util.Log.i("JBLive", "First frame channel=" + intent.getStringExtra("channel"))
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (!retried && upstream != null) {
                        retried = true
                        tune(upstream)
                    } else show("直播源暂不可用，按返回键重新选台")
                }
            })
        }
        tune(null)
    }

    private fun show(message: String) { status.text = message; status.visibility = View.VISIBLE }

    private fun tune(failed: String?) {
        val id = intent.getStringExtra("channel") ?: return finish()
        show("正在连接 " + intent.getStringExtra("name").orEmpty())
        lookup?.cancel()
        lookup = lifecycleScope.launch {
            val url = runCatchingCancellable { AppGraph.gateway.liveChannelUrl(id, failed) }.getOrNull()
            if (url == null) { show("未取得直播直连地址，按返回键重新选台"); return@launch }
            upstream = url
            android.util.Log.i("JBLive", "Playing channel=$id host=" + android.net.Uri.parse(url).host)
            player?.apply {
                setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
                prepare()
                play()
            }
        }
    }

    override fun onStop() {
        lookup?.cancel()
        upstream = null
        video.player = null
        player?.release()
        player = null
        super.onStop()
    }
}
