package tv.jellybeam.ui.common

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.SoundEffectConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure D-pad gating state machine: allows at most one navigation sound per remote press within
 * [windowMs], keeping programmatic focus restores and animations completely silent.
 */
internal class DpadSoundGate(private val windowMs: Long = 250L) {
    var lastMoveEffect: Int = DIR_RIGHT
        private set

    private var lastDpadAt: Long = -1L
    private var consumedAt: Long = -1L

    fun onDpadDown(uptimeMs: Long, direction: Int) {
        lastDpadAt = uptimeMs
        lastMoveEffect = direction
    }

    fun consumeFocusMove(uptimeMs: Long): Int? {
        if (lastDpadAt < 0L) return null
        val elapsed = uptimeMs - lastDpadAt
        if (elapsed !in 0L..windowMs || lastDpadAt == consumedAt) return null
        consumedAt = lastDpadAt
        return lastMoveEffect
    }

    companion object {
        const val DIR_LEFT = 1
        const val DIR_RIGHT = 2
        const val DIR_UP = 3
        const val DIR_DOWN = 4
    }
}

/**
 * App-wide D-pad navigation audio feedback: respects the user preference, Android's system sound
 * effects toggle, and full-screen playback muting; never throws if AudioManager is absent.
 */
internal object UiSounds {
    private const val PREFS_NAME = "jellybeam_ui_prefs"
    private const val KEY_ENABLED = "navigation_sounds_enabled"
    private const val LIMIT_MIN_INTERVAL_MS = 140L

    private val gate = DpadSoundGate()
    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var audioManager: AudioManager? = null

    @Volatile
    private var mutedForPlayback: Boolean = false

    @Volatile
    private var lastLimitAt: Long = 0L

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        audioManager = try {
            app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        } catch (_: RuntimeException) {
            null
        }
        val stored = try {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)
        } catch (_: RuntimeException) {
            true
        }
        _enabled.value = stored
    }

    fun setEnabled(context: Context, value: Boolean) {
        _enabled.value = value
        val app = context.applicationContext
        if (appContext == null) init(app)
        try {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, value)
                .apply()
        } catch (_: RuntimeException) {
            // Best-effort local preference write.
        }
    }

    fun setMutedForPlayback(muted: Boolean) {
        mutedForPlayback = muted
    }

    fun onKey(event: KeyEvent) {
        if (event.action != KeyEvent.ACTION_DOWN) return
        val now = if (event.eventTime > 0L) event.eventTime else SystemClock.uptimeMillis()
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> gate.onDpadDown(now, DpadSoundGate.DIR_LEFT)
            KeyEvent.KEYCODE_DPAD_RIGHT -> gate.onDpadDown(now, DpadSoundGate.DIR_RIGHT)
            KeyEvent.KEYCODE_DPAD_UP -> gate.onDpadDown(now, DpadSoundGate.DIR_UP)
            KeyEvent.KEYCODE_DPAD_DOWN -> gate.onDpadDown(now, DpadSoundGate.DIR_DOWN)
            KeyEvent.KEYCODE_BACK -> if (event.repeatCount == 0) playEffect(SoundEffectConstants.CLICK)
        }
    }

    fun focusMoved() {
        if (!canPlay()) return
        val direction = gate.consumeFocusMove(SystemClock.uptimeMillis()) ?: return
        playEffect(directionToSoundEffect(direction))
    }

    fun select() {
        playEffect(SoundEffectConstants.CLICK)
    }

    fun limit() {
        if (!canPlay()) return
        val now = SystemClock.uptimeMillis()
        if (now - lastLimitAt < LIMIT_MIN_INTERVAL_MS) return
        lastLimitAt = now
        playEffect(SoundEffectConstants.NAVIGATION_DOWN, volume = 0.5f)
    }

    private fun canPlay(): Boolean = _enabled.value && !mutedForPlayback

    private fun systemSoundEffectsEnabled(): Boolean {
        val ctx = appContext ?: return true
        return try {
            Settings.System.getInt(ctx.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0
        } catch (_: RuntimeException) {
            true
        }
    }

    private fun playEffect(effectType: Int, volume: Float = -1f) {
        if (!canPlay() || !systemSoundEffectsEnabled()) return
        val am = audioManager ?: return
        try {
            am.playSoundEffect(effectType, volume)
        } catch (_: RuntimeException) {
            // Audio service can be unavailable on headless or test hosts.
        }
    }

    private fun directionToSoundEffect(direction: Int): Int = when (direction) {
        DpadSoundGate.DIR_LEFT -> SoundEffectConstants.NAVIGATION_LEFT
        DpadSoundGate.DIR_UP -> SoundEffectConstants.NAVIGATION_UP
        DpadSoundGate.DIR_DOWN -> SoundEffectConstants.NAVIGATION_DOWN
        else -> SoundEffectConstants.NAVIGATION_RIGHT
    }
}
