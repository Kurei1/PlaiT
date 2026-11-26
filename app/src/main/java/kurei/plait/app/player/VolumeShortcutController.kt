package kurei.plait.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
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
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kurei.plait.app.data.local.PlaitDao

/**
 * Listens for hardware volume button changes while PlaybackService is running (including with
 * screen off), matches user-configured multi-step patterns within a 10-second window,
 * automatically restores the initial volume when a shortcut triggers, and executes the action.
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

    private val buffer = mutableListOf<VolumeStep>()
    private var sequenceStartMs = 0L
    private var lastStepMs = 0L
    private var lastStepDir: VolumeStep? = null
    private var sameDirFastCount = 0
    private var holdingVolume = false
    private var lastObservedVolume = -1
    private var initialVolume = -1
    private var ignoreRestoreUntilMs = 0L
    private var pendingTrigger: Runnable? = null
    private var registered = false
    private var silentTrack: AudioTrack? = null

    private val speedCycle = listOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateScreenOffKeepAlive()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON -> updateScreenOffKeepAlive()
            }
        }
    }

    /**
     * When the screen is off and playback is paused, Android stops routing hardware volume key
     * presses to STREAM_MUSIC (so shortcuts like Play/Pause or Play Playlist can't wake playback).
     * Playing a zero-CPU, all-zero static AudioTrack (without requesting audio focus) keeps
     * STREAM_MUSIC active ONLY while the screen is off, playback is paused, and shortcuts are on.
     */
    private fun updateScreenOffKeepAlive() {
        VolumeShortcutStore.ensureLoaded(context)
        val shouldKeepAlive = VolumeShortcutStore.masterEnabled.value &&
            !powerManager.isInteractive &&
            !player.isPlaying &&
            audioManager.mode == AudioManager.MODE_NORMAL

        if (shouldKeepAlive) {
            startSilentKeepAlive()
        } else {
            stopSilentKeepAlive()
        }
    }

    private fun startSilentKeepAlive() {
        if (silentTrack != null) return
        // Don't interfere if another app is already playing audio
        if (audioManager.isMusicActive) return
        runCatching {
            val sampleRate = 8000
            val numFrames = sampleRate // 1 second of pure digital silence (16 KB)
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
            track.setVolume(0.01f)
            track.play()
            silentTrack = track
            Log.d(TAG, "Silent keep-alive started (screen off + paused)")
        }.onFailure {
            Log.w(TAG, "Failed to start silent keep-alive: ${it.message}")
        }
    }

    private fun stopSilentKeepAlive() {
        val t = silentTrack ?: return
        silentTrack = null
        runCatching {
            t.pause()
            t.flush()
            t.stop()
            t.release()
            Log.d(TAG, "Silent keep-alive stopped")
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != "android.media.VOLUME_CHANGED_ACTION") return
            val stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
            if (stream != AudioManager.STREAM_MUSIC) return

            val newVol = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
            val rawPrev = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
            if (newVol < 0) return

            val prevVol = if (rawPrev >= 0) rawPrev else lastObservedVolume
            lastObservedVolume = newVol
            if (prevVol < 0 || newVol == prevVol) return

            val now = SystemClock.elapsedRealtime()
            if (now < ignoreRestoreUntilMs) return
            if (VolumeShortcutRecorderBus.isRecording) return

            VolumeShortcutStore.ensureLoaded(context)
            if (!VolumeShortcutStore.masterEnabled.value) return
            if (VolumeShortcutStore.screenOffOnly.value && powerManager.isInteractive) return

            val step = if (newVol > prevVol) VolumeStep.UP else VolumeStep.DOWN
            handleStep(step, prevVol, now)
        }
    }

    fun start() {
        VolumeShortcutStore.ensureLoaded(context)
        lastObservedVolume = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        if (registered) return
        val volFilter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        ContextCompat.registerReceiver(context, volumeReceiver, volFilter, ContextCompat.RECEIVER_EXPORTED)
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(context, screenReceiver, screenFilter, ContextCompat.RECEIVER_EXPORTED)
        player.addListener(playerListener)
        registered = true
        updateScreenOffKeepAlive()
    }

    fun release() {
        cancelPending()
        stopSilentKeepAlive()
        if (registered) {
            player.removeListener(playerListener)
            runCatching { context.unregisterReceiver(volumeReceiver) }
            runCatching { context.unregisterReceiver(screenReceiver) }
            registered = false
        }
    }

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

        // Hold-to-volume rejection: only trigger hold mode after 3+ consecutive rapid (< 85ms) same-direction repeats
        // so fast intentional 2-taps (like ↑ ↑ in ↓ ↑ ↑) are NEVER rejected!
        if (lastStepDir == step && gapSinceLast < 85L) {
            sameDirFastCount++
            if (sameDirFastCount >= 3) {
                holdingVolume = true
                buffer.clear()
                lastStepMs = nowMs
                return
            }
        } else {
            sameDirFastCount = 1
        }

        if (holdingVolume) {
            if (gapSinceLast < 280L && lastStepDir == step) {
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
            exactMatch != null && !hasLongerPrefixMatch -> {
                triggerShortcut(exactMatch)
            }
            exactMatch != null && hasLongerPrefixMatch -> {
                val waitMs = minOf(maxGapMs, 550L)
                val r = Runnable { triggerShortcut(exactMatch) }
                pendingTrigger = r
                mainHandler.postDelayed(r, waitMs)
            }
            !hasLongerPrefixMatch -> {
                // Keep the very last click as a potential fresh start if it begins any enabled shortcut
                val startsAny = enabled.any { it.pattern.firstOrNull() == step }
                if (startsAny && buffer.size > 1) {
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

        // Rule: always reset volume back to its initial state automatically!
        if (restoreVol >= 0) {
            ignoreRestoreUntilMs = SystemClock.elapsedRealtime() + 450L
            lastObservedVolume = restoreVol
            runCatching {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, restoreVol, 0)
            }
        }

        Log.d(TAG, "Triggered ${shortcut.type} (${shortcut.patternKey()}) interactive=${powerManager.isInteractive}")
        vibrateTick()

        mainHandler.post {
            executeAction(shortcut)
        }
    }

    private fun vibrateTick() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(VibrationEffect.createOneShot(25L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v?.vibrate(VibrationEffect.createOneShot(25L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v?.vibrate(25L)
                }
            }
        }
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
                if (player.isPlaying) {
                    player.pause()
                } else {
                    stopSilentKeepAlive()
                    if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                        player.prepare()
                    } else if (player.playbackState == Player.STATE_ENDED && player.mediaItemCount > 0) {
                        player.seekTo(0, 0L)
                    }
                    player.play()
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
    }
}
