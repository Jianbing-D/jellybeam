package tv.jellybeam.player

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.jellybeam.AppGraph
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.data.runCatchingCancellable
import tv.jellybeam.ui.common.UiSounds
import tv.jellybeam.ui.common.bakedVerticalScrimBitmap
import tv.jellybeam.ui.common.tvLiquidGlass

private val LIVE_BOTTOM_SCRIM_STOPS = listOf(
    0f to 0f,
    0.33f to 0.48f,
    0.66f to 0.83f,
    1f to 0.96f,
)

class LiveChannelActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var videoView: PlayerView? = null
    private var osdVisible by mutableStateOf(true)
    private var statusMessage by mutableStateOf("")
    private val hideBand = Runnable { if (player?.isPlaying == true) osdVisible = false }
    private var player: ExoPlayer? = null
    private var lookup: Job? = null
    private var retried = false
    private var upstream: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        UiSounds.init(applicationContext)
        val channelName = intent.getStringExtra("name").orEmpty()
        setContent {
            LiveChannelOverlay(
                channelName = channelName,
                statusMessage = statusMessage,
                osdVisible = osdVisible,
                onVideoViewReady = { view ->
                    videoView = view
                    view.player = player
                },
                onVideoViewRelease = { view ->
                    view.player = null
                    if (videoView === view) videoView = null
                },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        retried = false
        player = ExoPlayer.Builder(this).build().also {
            videoView?.player = it
            it.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    showTransport()
                    android.util.Log.i("JBLive", "First frame channel=" + intent.getStringExtra("channel"))
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING) show(getString(R.string.transport_live_connecting))
                    if (playbackState == Player.STATE_READY) showTransport()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (player?.playbackState == Player.STATE_READY) showTransport()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (!retried && upstream != null) {
                        retried = true
                        tune(upstream)
                    } else show(getString(R.string.transport_live_failed))
                }
            })
        }
        tune(null)
    }

    private fun show(message: String) {
        mainHandler.removeCallbacks(hideBand)
        statusMessage = message
        osdVisible = true
    }

    private fun showTransport() {
        val current = player ?: return
        show(getString(if (current.playWhenReady) R.string.transport_live else R.string.player_live_state_paused))
        if (current.isPlaying) mainHandler.postDelayed(hideBand, TRANSPORT_IDLE_MS)
    }

    @SuppressLint("RestrictedApi") // lint flags every ComponentActivity override of this framework method
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        UiSounds.onKey(event)
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val current = player ?: return super.onKeyDown(keyCode, event)
        val select = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
        val direction = keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        val transport = keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY || keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE
        if (!select && !direction && !transport) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0 && current.playbackState == Player.STATE_READY) {
            if (transport || (select && osdVisible)) {
                if (select) UiSounds.select()
                when (keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY -> current.play()
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> current.pause()
                    else -> if (current.playWhenReady) current.pause() else current.play()
                }
            }
            showTransport()
        }
        return true
    }

    private fun tune(failed: String?) {
        val id = intent.getStringExtra("channel") ?: return finish()
        show(getString(R.string.transport_live_connecting))
        lookup?.cancel()
        lookup = lifecycleScope.launch {
            val url = runCatchingCancellable { AppGraph.gateway.liveChannelUrl(id, failed) }.getOrNull()
            if (url == null) { show(getString(R.string.transport_live_failed)); return@launch }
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
        mainHandler.removeCallbacks(hideBand)
        UiSounds.setMutedForPlayback(false)
        lookup?.cancel()
        upstream = null
        videoView?.player = null
        player?.release()
        player = null
        super.onStop()
    }
}

@Composable
private fun LiveChannelOverlay(
    channelName: String,
    statusMessage: String,
    osdVisible: Boolean,
    onVideoViewReady: (PlayerView) -> Unit,
    onVideoViewRelease: (PlayerView) -> Unit,
) {
    LaunchedEffect(osdVisible) {
        UiSounds.setMutedForPlayback(!osdVisible)
    }
    DisposableEffect(Unit) {
        onDispose { UiSounds.setMutedForPlayback(false) }
    }

    val bottomScrim = remember {
        bakedVerticalScrimBitmap(JellybeamTheme.Notte, LIVE_BOTTOM_SCRIM_STOPS, heightPx = 128)
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    setBackgroundColor(android.graphics.Color.BLACK)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    onVideoViewReady(this)
                }
            },
            onRelease = { view -> onVideoViewRelease(view) },
        )

        if (osdVisible) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(),
            ) {
                Canvas(
                    modifier = Modifier
                        .matchParentSize(),
                ) {
                    val dst = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    if (dst.width > 0 && dst.height > 0) {
                        drawImage(bottomScrim, dstSize = dst, filterQuality = FilterQuality.Low)
                    }
                }
                Column(
                    modifier = Modifier
                        .padding(
                            start = TvDesign.SafeHorizontal,
                            top = 92.dp,
                            end = TvDesign.SafeHorizontal,
                            bottom = TvDesign.SafeVertical,
                        ),
                    verticalArrangement = Arrangement.Top,
                ) {
                    Column(
                        modifier = Modifier
                            .tvLiquidGlass(cornerRadius = TvDesign.PanelRadius, filmMode = true)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        if (channelName.isNotEmpty()) {
                            BasicText(
                                text = channelName,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontFamily = JellybeamTheme.Archivo,
                                    fontWeight = FontWeight.Medium,
                                    color = JellybeamTheme.Panna,
                                    fontSize = TvDesign.Title,
                                ),
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                        BasicText(
                            text = statusMessage,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = TextStyle(
                                fontFamily = JellybeamTheme.Archivo,
                                fontWeight = FontWeight.Medium,
                                color = JellybeamTheme.Panna2,
                                fontSize = TvDesign.Body,
                            ),
                        )
                    }
                }
            }
        }
    }
}
