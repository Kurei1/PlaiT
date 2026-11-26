package kurei.plait.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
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
import android.provider.Settings
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CopyOnWriteArraySet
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
    private var remoteVolumeActive = false

    /** Hook invoked when MediaSession should switch between LOCAL (screen on) and REMOTE (screen off) volume. */
    var onRemoteVolumeModeChanged: ((Boolean) -> Unit)? = null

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
        val screenOffShortcutsOn = VolumeShortcutStore.masterEnabled.value &&
            !powerManager.isInteractive &&
            audioManager.mode == AudioManager.MODE_NORMAL

        if (remoteVolumeActive != screenOffShortcutsOn) {
            remoteVolumeActive = screenOffShortcutsOn
            Log.d(TAG, "Remote volume interception -> $screenOffShortcutsOn")
            mainHandler.post { onRemoteVolumeModeChanged?.invoke(screenOffShortcutsOn) }
        }

        val shouldKeepAlive = screenOffShortcutsOn && !player.isPlaying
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

    /**
     * Direct Binder ContentObserver on Settings.System — unlike VOLUME_CHANGED_ACTION broadcasts
     * (which Android 14+ marks DEFERRAL_POLICY_UNTIL_ACTIVE + MOST_RECENT when backgrounded/screen-off),
     * ContentObserver callbacks are delivered immediately without broadcast deferral or coalescing.
     */
    private val volumeObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val curVol = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
            if (curVol >= 0) {
                onVolumeObserved(source = "observer", newVol = curVol, rawPrev = -1)
            }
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

            onVolumeObserved(source = "broadcast", newVol = newVol, rawPrev = rawPrev)
        }
    }

    /**
     * Returns true if [step] continues an active multi-click shortcut sequence (click 2+)
     * so we can keep audio volume smooth without bouncing up and down while the user finishes tapping.
     */
    fun isContinuingShortcut(step: VolumeStep): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (buffer.isEmpty()) return false
        val maxGapMs = VolumeShortcutStore.maxStepGapMs.value
        if ((now - sequenceStartMs) > VolumeShortcutStore.MAX_WINDOW_MS) return false
        if ((now - lastStepMs) > maxGapMs) return false
        val candidate = buffer + step
        val enabled = VolumeShortcutStore.shortcuts.value.filter { it.enabled && it.pattern.isNotEmpty() }
        return enabled.any { it.pattern.size >= candidate.size && it.pattern.subList(0, candidate.size) == candidate }
    }

    fun currentInitialVolume(): Int = initialVolume

    /**
     * Direct Binder IPC volume key press from MediaSession's screen-off VolumeProvider
     * or MainActivity.dispatchKeyEvent. Delivered with 0ms latency and zero BroadcastQueue coalescing.
     */
    fun onDirectHardwareStep(step: VolumeStep, prevVol: Int, newVol: Int) {
        val now = SystemClock.elapsedRealtime()
        lastObservedVolume = newVol
        // Suppress delayed VOLUME_CHANGED_ACTION broadcast & ContentObserver for our own adjustStreamVolume
        ignoreRestoreUntilMs = maxOf(ignoreRestoreUntilMs, now + 750L)
        if (VolumeShortcutRecorderBus.isRecording) return

        VolumeShortcutStore.ensureLoaded(context)
        if (!VolumeShortcutStore.masterEnabled.value) return
        if (VolumeShortcutStore.screenOffOnly.value && powerManager.isInteractive) return

        Log.d(TAG, "Step (direct) $step ($prevVol->$newVol) interactive=${powerManager.isInteractive} playing=${player.isPlaying}")
        handleStep(step, prevVol, now)
    }

    private fun onVolumeObserved(source: String, newVol: Int, rawPrev: Int) {
        // Deduplicate between BroadcastReceiver and ContentObserver for the exact same step
        if (newVol == lastObservedVolume) return

        val prevVol = if (lastObservedVolume >= 0) lastObservedVolume else rawPrev
        lastObservedVolume = newVol
        if (prevVol < 0 || newVol == prevVol) return

        val now = SystemClock.elapsedRealtime()
        if (now < ignoreRestoreUntilMs) return
        if (VolumeShortcutRecorderBus.isRecording) return

        VolumeShortcutStore.ensureLoaded(context)
        if (!VolumeShortcutStore.masterEnabled.value) return
        if (VolumeShortcutStore.screenOffOnly.value && powerManager.isInteractive) {
            Log.d(TAG, "Ignored ($source) $prevVol->$newVol: screenOffOnly & screen is ON")
            return
        }

        val step = if (newVol > prevVol) VolumeStep.UP else VolumeStep.DOWN
        Log.d(TAG, "Step ($source) $step ($prevVol->$newVol) interactive=${powerManager.isInteractive} playing=${player.isPlaying}")
        handleStep(step, prevVol, now)
    }

    fun start() {
        VolumeShortcutStore.ensureLoaded(context)
        lastObservedVolume = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        if (registered) return
        val volFilter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        ContextCompat.registerReceiver(context, volumeReceiver, volFilter, ContextCompat.RECEIVER_EXPORTED)
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                volumeObserver,
            )
        }
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(context, screenReceiver, screenFilter, ContextCompat.RECEIVER_EXPORTED)
        player.addListener(playerListener)
        VolumeShortcutDirectBus.listener = { step ->
            val cur = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
            onDirectHardwareStep(step, prevVol = cur, newVol = cur)
        }
        registered = true
        updateScreenOffKeepAlive()
    }

    fun release() {
        cancelPending()
        stopSilentKeepAlive()
        VolumeShortcutDirectBus.listener = null
        if (registered) {
            player.removeListener(playerListener)
            runCatching { context.contentResolver.unregisterContentObserver(volumeObserver) }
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

        // Hold-to-volume rejection: only trigger hold mode after 3+ consecutive rapid (< 120ms) same-direction repeats
        // so fast intentional 2-taps (like ↑ ↑ in ↓ ↑ ↑) are NEVER rejected!
        if (lastStepDir == step && gapSinceLast < 120L) {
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
                val waitMs = minOf(maxGapMs, 380L)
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

        // Rule: always reset volume back to its initial state automatically (skip if already restored smoothly!)
        if (restoreVol >= 0) {
            ignoreRestoreUntilMs = SystemClock.elapsedRealtime() + 650L
            lastObservedVolume = restoreVol
            runCatching {
                val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (cur != restoreVol) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, restoreVol, 0)
                }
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

/**
 * Wraps ExoPlayer for MediaSession so that ONLY when the screen is off (and volume shortcuts are
 * enabled), the session switches to PLAYBACK_TYPE_REMOTE. Android's MediaSessionService then routes
 * every hardware Volume Up / Volume Down press directly over Binder to increaseDeviceVolume /
 * decreaseDeviceVolume with 0ms latency and zero BroadcastQueue deferral or coalescing.
 * When the screen turns back on, it immediately reverts to PLAYBACK_TYPE_LOCAL for the normal UI slider.
 */
@OptIn(UnstableApi::class)
class ScreenOffVolumeForwardingPlayer(
    private val realPlayer: ExoPlayer,
    context: Context,
    private val controller: VolumeShortcutController,
) : ForwardingPlayer(realPlayer) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    private val wrappedListeners = java.util.concurrent.ConcurrentHashMap<Player.Listener, Player.Listener>()
    @Volatile
    private var remoteActive: Boolean = false

    fun setRemoteVolumeActive(active: Boolean) {
        if (remoteActive == active) return
        remoteActive = active
        val info = deviceInfo
        val cmds = availableCommands
        val vol = deviceVolume
        val muted = isDeviceMuted
        val pbState = playbackState
        val pwr = playWhenReady
        val playing = isPlaying
        listeners.forEach { l ->
            l.onDeviceInfoChanged(info)
            l.onAvailableCommandsChanged(cmds)
            l.onDeviceVolumeChanged(vol, muted)
            l.onPlaybackStateChanged(pbState)
            l.onPlayWhenReadyChanged(pwr, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            l.onIsPlayingChanged(playing)
            l.onEvents(
                this,
                Player.Events(
                    androidx.media3.common.FlagSet.Builder()
                        .addAll(
                            Player.EVENT_DEVICE_INFO_CHANGED,
                            Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                            Player.EVENT_DEVICE_VOLUME_CHANGED,
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                            Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_IS_PLAYING_CHANGED,
                        )
                        .build()
                ),
            )
        }
    }

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
        val filtered = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                listener.onEvents(this@ScreenOffVolumeForwardingPlayer, events)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                listener.onPlaybackStateChanged(if (remoteActive) Player.STATE_READY else playbackState)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                listener.onPlayWhenReadyChanged(if (remoteActive) true else playWhenReady, reason)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listener.onIsPlayingChanged(if (remoteActive) true else isPlaying)
            }
            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                listener.onPlaybackSuppressionReasonChanged(
                    if (remoteActive) Player.PLAYBACK_SUPPRESSION_REASON_NONE else playbackSuppressionReason
                )
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                listener.onMediaItemTransition(mediaItem, reason)
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                listener.onTimelineChanged(timeline, reason)
            }
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                listener.onMediaMetadataChanged(mediaMetadata)
            }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                listener.onShuffleModeEnabledChanged(shuffleModeEnabled)
            }
            override fun onRepeatModeChanged(repeatMode: Int) {
                listener.onRepeatModeChanged(repeatMode)
            }
            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                listener.onPlaybackParametersChanged(playbackParameters)
            }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                listener.onPositionDiscontinuity(oldPosition, newPosition, reason)
            }
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                listener.onAvailableCommandsChanged(this@ScreenOffVolumeForwardingPlayer.availableCommands)
            }
            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
                listener.onDeviceInfoChanged(this@ScreenOffVolumeForwardingPlayer.deviceInfo)
            }
            override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
                listener.onDeviceVolumeChanged(
                    this@ScreenOffVolumeForwardingPlayer.deviceVolume,
                    this@ScreenOffVolumeForwardingPlayer.isDeviceMuted,
                )
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                listener.onPlayerError(error)
            }
        }
        wrappedListeners[listener] = filtered
        realPlayer.addListener(filtered)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
        wrappedListeners.remove(listener)?.let { realPlayer.removeListener(it) }
    }

    override fun getPlaybackState(): Int {
        return if (remoteActive) Player.STATE_READY else super.getPlaybackState()
    }

    override fun getPlayWhenReady(): Boolean {
        return if (remoteActive) true else super.getPlayWhenReady()
    }

    override fun isPlaying(): Boolean {
        return if (remoteActive) true else super.isPlaying()
    }

    override fun getPlaybackSuppressionReason(): Int {
        return if (remoteActive) Player.PLAYBACK_SUPPRESSION_REASON_NONE else super.getPlaybackSuppressionReason()
    }

    override fun pause() {
        // If headset Play/Pause button triggers pause() while screen-off keep-alive is spoofing PLAYING on a paused player, resume!
        if (remoteActive && !realPlayer.isPlaying) {
            if (realPlayer.playbackState == Player.STATE_IDLE && realPlayer.mediaItemCount > 0) {
                realPlayer.prepare()
            }
            realPlayer.play()
        } else {
            super.pause()
        }
    }

    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        if (!remoteActive) return base
        return base.buildUpon()
            .add(Player.COMMAND_GET_DEVICE_VOLUME)
            .add(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)
            .add(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
            .build()
    }

    override fun isCommandAvailable(command: Int): Boolean {
        if (remoteActive && (
                command == Player.COMMAND_GET_DEVICE_VOLUME ||
                command == Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS ||
                command == Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
            )
        ) {
            return true
        }
        return super.isCommandAvailable(command)
    }

    override fun getDeviceInfo(): DeviceInfo {
        if (!remoteActive) return super.getDeviceInfo()
        val maxVol = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(15)
        return DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMinVolume(0)
            .setMaxVolume(maxVol)
            .build()
    }

    override fun getDeviceVolume(): Int {
        if (!remoteActive) return super.getDeviceVolume()
        return runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
    }

    override fun isDeviceMuted(): Boolean {
        if (!remoteActive) return super.isDeviceMuted()
        return deviceVolume == 0
    }

    @Deprecated("Deprecated in Media3")
    override fun increaseDeviceVolume() {
        increaseDeviceVolume(0)
    }

    override fun increaseDeviceVolume(flags: Int) {
        if (!remoteActive) {
            super.increaseDeviceVolume(flags)
            return
        }
        handleDirectVolumeStep(VolumeStep.UP, AudioManager.ADJUST_RAISE)
    }

    @Deprecated("Deprecated in Media3")
    override fun decreaseDeviceVolume() {
        decreaseDeviceVolume(0)
    }

    override fun decreaseDeviceVolume(flags: Int) {
        if (!remoteActive) {
            super.decreaseDeviceVolume(flags)
            return
        }
        handleDirectVolumeStep(VolumeStep.DOWN, AudioManager.ADJUST_LOWER)
    }

    @Deprecated("Deprecated in Media3")
    override fun setDeviceVolume(volume: Int) {
        setDeviceVolume(volume, 0)
    }

    override fun setDeviceVolume(volume: Int, flags: Int) {
        if (!remoteActive) {
            super.setDeviceVolume(volume, flags)
            return
        }
        val prevVol = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0) }
        val newVol = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(volume)
        if (newVol != prevVol) {
            val step = if (newVol > prevVol) VolumeStep.UP else VolumeStep.DOWN
            controller.onDirectHardwareStep(step, prevVol, newVol)
        }
        listeners.forEach { it.onDeviceVolumeChanged(newVol, newVol == 0) }
    }

    private fun handleDirectVolumeStep(step: VolumeStep, direction: Int) {
        val prevVol = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        val continuing = controller.isContinuingShortcut(step)
        val newVol = if (continuing) {
            // Mid-shortcut (click 2+): smoothly return to initialVolume once instead of bouncing volume up/down
            val initVol = controller.currentInitialVolume()
            if (initVol >= 0 && prevVol != initVol) {
                runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, initVol, 0) }
                initVol
            } else {
                prevVol
            }
        } else {
            runCatching { audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0) }
            runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(prevVol)
        }
        controller.onDirectHardwareStep(step, prevVol, newVol)
        listeners.forEach { it.onDeviceVolumeChanged(newVol, newVol == 0) }
    }
}
