package kurei.plait.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Clean audio-focus manager for PlaybackService that behaves identically to ExoPlayer's built-in
 * AudioFocusManager during normal foreground/notification playback, while allowing screen-off
 * hardware volume shortcuts to start playback on Android 15+ (targetSdk 36), where background
 * requestAudioFocus() returns AUDIOFOCUS_REQUEST_FAILED until the screen next turns on.
 */
class PlaitAudioFocusController(
    private val context: Context,
    private val player: ExoPlayer,
    private val onPromoteForeground: () -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hasFocus = false
    private var resumeOnFocusGain = false
    private var resumeAfterCall = false
    private var registered = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    player.play()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                resumeOnFocusGain = false
                if (player.playWhenReady) {
                    player.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                if (player.playWhenReady) {
                    resumeOnFocusGain = true
                    player.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // System automatic ducking handles volume on API 26+ (setWillPauseWhenDucked(false))
            }
        }
    }

    private val focusRequest: AudioFocusRequest? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener, mainHandler)
            .build()
    } else {
        null
    }

    private val modeListener: AudioManager.OnModeChangedListener? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioManager.OnModeChangedListener { mode ->
                mainHandler.post {
                    if (mode != AudioManager.MODE_NORMAL) {
                        if (player.playWhenReady) {
                            resumeAfterCall = true
                            player.pause()
                        }
                    } else if (resumeAfterCall) {
                        resumeAfterCall = false
                        player.play()
                    }
                }
            }
        } else {
            null
        }

    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON && player.playWhenReady && !hasFocus) {
                requestFocus()
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                resumeOnFocusGain = false
                // Never start music over an active phone/VoIP call
                if (audioManager.mode != AudioManager.MODE_NORMAL) {
                    player.pause()
                    return
                }
                onPromoteForeground()
                requestFocus()
            } else if (!resumeOnFocusGain && !resumeAfterCall) {
                abandonFocus()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                if (!player.playWhenReady) {
                    resumeOnFocusGain = false
                    abandonFocus()
                }
            }
        }
    }

    fun start() {
        if (registered) return
        registered = true
        player.addListener(playerListener)
        ContextCompat.registerReceiver(
            context,
            screenOnReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val ml = modeListener
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ml != null) {
            runCatching {
                audioManager.addOnModeChangedListener(ContextCompat.getMainExecutor(context), ml)
            }
        }
    }

    fun release() {
        if (!registered) return
        registered = false
        player.removeListener(playerListener)
        runCatching { context.unregisterReceiver(screenOnReceiver) }
        val ml = modeListener
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ml != null) {
            runCatching { audioManager.removeOnModeChangedListener(ml) }
        }
        abandonFocus()
    }

    private fun requestFocus() {
        if (hasFocus) return
        val res = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.requestAudioFocus(focusRequest)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    focusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN,
                )
            }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        hasFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        Log.d(TAG, "requestAudioFocus -> granted=$hasFocus (res=$res)")
    }

    private fun abandonFocus() {
        if (!hasFocus) return
        hasFocus = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest)
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusListener)
            }
        }
    }

    companion object {
        private const val TAG = "PlaitVolShortcut"
    }
}
