package kurei.plait.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kurei.plait.app.data.local.PlaitDao

/**
 * Detects hardware volume button patterns while PlaybackService is running (including with the
 * screen off), matches user-configured multi-step patterns, restores the initial volume when a
 * shortcut triggers, and executes the action.
 *
 * Detection: a lightweight main-thread poll of STREAM_MUSIC volume (served from AudioManager's
 * client-side cache, so it costs almost nothing) that only runs while the screen is off (or always,
 * if "screen off only" is disabled). This avoids VOLUME_CHANGED_ACTION broadcasts, which modern
 * Android / ColorOS delays and coalesces (dropping rapid intermediate clicks), and does not touch
 * the MediaSession at all.
 *
 * While the screen is off and playback is paused, a silent AudioTrack keeps STREAM_MUSIC as the
 * stream targeted by the volume keys (otherwise they would adjust the ringer and never reach us).
 */
class VolumeShortcutController(
    private val context: Context,
    private val player: ExoPlayer,
    private val dao: PlaitDao,
    private val scope: CoroutineScope,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val mainHandler = Handler(Looper.getMainLooper())

    // Pattern matching state
    private val buffer = mutableListOf<VolumeStep>()
    private var sequenceStartMs = 0L
    private var lastStepMs = 0L
    private var lastStepDir: VolumeStep? = null
    private var sameDirFastCount = 0
    private var holdingVolume = false
    private var initialVolume = -1
    private var pendingTrigger: Runnable? = null

    // Detection state
    private var lastObservedVolume = -1
    private var ignoreChangesUntilMs = 0L
    private var polling = false
    private var registered = false
    private var silentTrack: AudioTrack? = null
    private var settingsJob: Job? = null

    private val speedCycle = listOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            refreshState()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON -> {
                    // Never carry a half-typed pattern across a screen state change
                    resetSequence()
                    refreshState()
                }
            }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!polling) return
            pollVolumeOnce()
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    fun start() {
        if (registered) return
        VolumeShortcutStore.ensureLoaded(context)
        lastObservedVolume = readMusicVolume()
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(context, screenReceiver, screenFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        player.addListener(playerListener)
        registered = true
        // React immediately when the user toggles shortcuts / "screen off only" in Settings
        settingsJob = scope.launch(Dispatchers.Main) {
            combine(VolumeShortcutStore.masterEnabled, VolumeShortcutStore.screenOffOnly) { a, b -> a to b }
                .collect { refreshState() }
        }
        refreshState()
    }

    fun release() {
        if (!registered) return
        registered = false
        settingsJob?.cancel()
        settingsJob = null
        stopPolling()
        stopSilentKeepAlive()
        resetSequence()
        player.removeListener(playerListener)
        runCatching { context.unregisterReceiver(screenReceiver) }
    }

    // ---------------------------------------------------------------------------------------------
    // State management
    // ---------------------------------------------------------------------------------------------

    private fun refreshState() {
        if (!registered) return
        VolumeShortcutStore.ensureLoaded(context)
        val enabled = VolumeShortcutStore.masterEnabled.value
        val screenOff = !powerManager.isInteractive

        val shouldPoll = enabled && (screenOff || !VolumeShortcutStore.screenOffOnly.value)
        if (shouldPoll) startPolling() else stopPolling()

        val shouldKeepAlive = enabled && screenOff && !player.isPlaying &&
            audioManager.mode == AudioManager.MODE_NORMAL
        if (shouldKeepAlive) startSilentKeepAlive() else stopSilentKeepAlive()
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        lastObservedVolume = readMusicVolume()
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        Log.d(TAG, "Polling started (vol=$lastObservedVolume)")
    }

    private fun stopPolling() {
        if (!polling) return
        polling = false
        mainHandler.removeCallbacks(pollRunnable)
        Log.d(TAG, "Polling stopped")
    }

    private fun readMusicVolume(): Int =
        runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)

    private fun pollVolumeOnce() {
        val newVol = readMusicVolume()
        if (newVol < 0) return
        val prevVol = lastObservedVolume
        if (newVol == prevVol) return
        lastObservedVolume = newVol
        if (prevVol < 0) return

        val now = SystemClock.elapsedRealtime()
        if (now < ignoreChangesUntilMs) return
        if (VolumeShortcutRecorderBus.isRecording) return
        if (!VolumeShortcutStore.masterEnabled.value) return
        if (VolumeShortcutStore.screenOffOnly.value && powerManager.isInteractive) return

        val step = if (newVol > prevVol) VolumeStep.UP else VolumeStep.DOWN
        Log.d(TAG, "Step $step ($prevVol->$newVol) playing=${player.isPlaying}")
        handleStep(step, prevVol, now)
    }

    // ---------------------------------------------------------------------------------------------
    // Silent keep-alive (screen off + paused only)
    // ---------------------------------------------------------------------------------------------

    private fun startSilentKeepAlive() {
        if (silentTrack != null) return
        if (audioManager.isMusicActive) return
        runCatching {
            val sampleRate = 8000
            val numFrames = sampleRate // 1 second of digital silence, looped
            val silence = ShortArray(numFrames)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(silence.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(silence, 0, silence.size)
            track.setLoopPoints(0, numFrames, -1)
            track.play()
            silentTrack = track
            Log.d(TAG, "Silent keep-alive started")
        }.onFailure {
            Log.w(TAG, "Silent keep-alive failed: ${it.message}")
        }
    }

    private fun stopSilentKeepAlive() {
        val t = silentTrack ?: return
        silentTrack = null
        runCatching {
            t.pause()
            t.flush()
            t.stop()
        }
        runCatching { t.release() }
        Log.d(TAG, "Silent keep-alive stopped")
    }

    // ---------------------------------------------------------------------------------------------
    // Pattern matching
    // ---------------------------------------------------------------------------------------------

    private fun cancelPending() {
        pendingTrigger?.let { mainHandler.removeCallbacks(it) }
        pendingTrigger = null
    }

    private fun resetSequence() {
        cancelPending()
        buffer.clear()
        sequenceStartMs = 0L
        lastStepMs = 0L
        lastStepDir = null
        sameDirFastCount = 0
        holdingVolume = false
        initialVolume = -1
    }

    private fun handleStep(step: VolumeStep, prevVol: Int, nowMs: Long) {
        cancelPending()

        val gapSinceLast = if (lastStepMs > 0L) nowMs - lastStepMs else Long.MAX_VALUE

        // Hold-to-change-volume rejection: 3+ consecutive very fast same-direction steps = key held.
        if (lastStepDir == step && gapSinceLast < HOLD_REPEAT_MS) {
            sameDirFastCount++
            if (sameDirFastCount >= 3) {
                holdingVolume = true
                buffer.clear()
                initialVolume = -1
                lastStepMs = nowMs
                return
            }
        } else {
            sameDirFastCount = 1
        }

        if (holdingVolume) {
            if (lastStepDir == step && gapSinceLast < 300L) {
                lastStepMs = nowMs
                return
            }
            holdingVolume = false
            sameDirFastCount = 1
        }

        val maxGapMs = VolumeShortcutStore.maxStepGapMs.value
        val expiredWindow = buffer.isNotEmpty() && (nowMs - sequenceStartMs) > VolumeShortcutStore.MAX_WINDOW_MS
        val tooSlowBetweenClicks = buffer.isNotEmpty() && gapSinceLast > maxGapMs

        if (buffer.isEmpty() || expiredWindow || tooSlowBetweenClicks) {
            buffer.clear()
            sequenceStartMs = nowMs
            initialVolume = prevVol
        }

        lastStepMs = nowMs
        lastStepDir = step
        buffer.add(step)

        val enabled = VolumeShortcutStore.shortcuts.value.filter { it.enabled && it.pattern.isNotEmpty() }
        if (enabled.isEmpty()) {
            resetSequence()
            return
        }

        val exactMatch = enabled.firstOrNull { it.pattern == buffer }
        val hasLongerPrefixMatch = enabled.any {
            it.pattern.size > buffer.size && it.pattern.subList(0, buffer.size) == buffer
        }

        when {
            exactMatch != null && !hasLongerPrefixMatch -> triggerShortcut(exactMatch)
            exactMatch != null && hasLongerPrefixMatch -> {
                val r = Runnable { triggerShortcut(exactMatch) }
                pendingTrigger = r
                mainHandler.postDelayed(r, minOf(maxGapMs, 450L))
            }
            !hasLongerPrefixMatch -> {
                // Keep this click as a fresh start if it begins any enabled shortcut
                if (buffer.size > 1 && enabled.any { it.pattern.first() == step }) {
                    buffer.clear()
                    buffer.add(step)
                    sequenceStartMs = nowMs
                    initialVolume = prevVol
                } else {
                    resetSequence()
                }
            }
        }
    }

    private fun triggerShortcut(shortcut: VolumeShortcut) {
        val restoreVol = initialVolume
        resetSequence()

        // Always restore the volume the user had before typing the pattern.
        if (restoreVol >= 0) {
            ignoreChangesUntilMs = SystemClock.elapsedRealtime() + RESTORE_IGNORE_MS
            runCatching {
                if (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) != restoreVol) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, restoreVol, 0)
                }
            }
            lastObservedVolume = readMusicVolume().takeIf { it >= 0 } ?: restoreVol
        }

        Log.d(TAG, "Triggered ${shortcut.type} (${shortcut.patternKey()})")
        vibrateTick()
        mainHandler.post { executeAction(shortcut) }
    }

    private fun vibrateTick() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(VibrationEffect.createOneShot(30L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v?.vibrate(VibrationEffect.createOneShot(30L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v?.vibrate(30L)
                }
            }
        }
    }

    private fun startPlayback() {
        if (player.mediaItemCount == 0) return
        stopSilentKeepAlive()
        when (player.playbackState) {
            Player.STATE_IDLE -> player.prepare()
            Player.STATE_ENDED -> player.seekTo(0, 0L)
            else -> Unit
        }
        player.play()
    }

    private fun executeAction(shortcut: VolumeShortcut) {
        when (shortcut.type) {
            ShortcutActionType.NEXT -> {
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                else if (player.mediaItemCount > 0) player.seekTo(0, 0L)
            }
            ShortcutActionType.PREVIOUS -> {
                if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
                else player.seekTo(0L)
            }
            ShortcutActionType.PLAY_PAUSE -> {
                if (player.isPlaying || player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
                    player.pause()
                } else {
                    startPlayback()
                }
            }
            ShortcutActionType.SKIP_FORWARD -> {
                val deltaMs = shortcut.amountSec.coerceAtLeast(1) * 1000L
                val dur = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                player.seekTo((player.currentPosition + deltaMs).coerceAtMost(dur))
            }
            ShortcutActionType.SKIP_BACKWARD -> {
                val deltaMs = shortcut.amountSec.coerceAtLeast(1) * 1000L
                player.seekTo((player.currentPosition - deltaMs).coerceAtLeast(0L))
            }
            ShortcutActionType.CHANGE_SPEED -> {
                val nextSpeed = if (shortcut.speedValue > 0.1f) {
                    shortcut.speedValue
                } else {
                    val cur = player.playbackParameters.speed
                    val idx = speedCycle.indexOfFirst { kotlin.math.abs(it - cur) < 0.08f }
                    speedCycle[(idx + 1) % speedCycle.size]
                }
                player.setPlaybackSpeed(nextSpeed)
            }
            ShortcutActionType.TOGGLE_SHUFFLE -> {
                player.shuffleModeEnabled = !player.shuffleModeEnabled
            }
            ShortcutActionType.TOGGLE_LOOP -> {
                player.repeatMode = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
            ShortcutActionType.PLAY_PLAYLIST -> {
                val pid = shortcut.playlistId ?: return
                scope.launch(Dispatchers.IO) {
                    val tracks = dao.getTracks(pid)
                    if (tracks.isEmpty()) return@launch
                    val items = tracks.map { it.toMediaItem() }
                    withContext(Dispatchers.Main) {
                        stopSilentKeepAlive()
                        player.setMediaItems(items, 0, 0L)
                        player.prepare()
                        player.play()
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "PlaitVolShortcut"
        private const val POLL_INTERVAL_MS = 30L
        private const val HOLD_REPEAT_MS = 110L
        private const val RESTORE_IGNORE_MS = 400L
    }
}
