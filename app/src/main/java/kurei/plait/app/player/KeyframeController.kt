package kurei.plait.app.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kurei.plait.app.data.local.PlaitDao
import kurei.plait.app.data.local.TrackKeyframeEntity
import kotlin.math.pow

/**
 * Runs inside the playback service (so it works with the screen off): applies start keyframes
 * (jump + fade-in) when an item begins and stop keyframes (fade-out + advance) while it plays.
 */
class KeyframeController(
    private val player: Player,
    private val dao: PlaitDao,
    scope: CoroutineScope,
) {
    private val trackId = MutableStateFlow<Long?>(null)
    private var kf: TrackKeyframeEntity? = null
    private var startPending = false
    private var seekGuardUntilMs = 0L
    private val handler = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            update()
            if (player.isPlaying) handler.postDelayed(this, TICK_MS)
        }
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = onItem(mediaItem)
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                handler.removeCallbacks(tick)
                if (isPlaying) {
                    val k = kf
                    val stop = k?.stopMs
                    if (stop != null && player.currentPosition >= (stop - 150L)) {
                        seekGuardUntilMs = android.os.SystemClock.uptimeMillis() + 350L
                        player.seekTo(k.startMs ?: 0L)
                        player.volume = 1f
                    }
                    handler.post(tick)
                }
            }
        })
        @OptIn(ExperimentalCoroutinesApi::class)
        scope.launch {
            trackId.flatMapLatest { id -> if (id == null) flowOf(null) else dao.observeKeyframe(id) }
                .collectLatest { onKeyframe(it) }
        }
        onItem(player.currentMediaItem)
    }

    private fun idOf(item: MediaItem?): Long? =
        item?.mediaMetadata?.extras?.getLong(EXTRA_TRACK_ID, -1L)?.takeIf { it >= 0 }

    private fun onItem(item: MediaItem?) {
        player.volume = 1f
        val id = idOf(item)
        startPending = true
        if (id == trackId.value) {
            // Same track starting again (repeat-one): keyframe already loaded.
            startPending = false
            applyStart(kf)
        } else {
            kf = null
            trackId.value = id
            if (id == null) startPending = false
        }
    }

    private fun onKeyframe(k: TrackKeyframeEntity?) {
        kf = k
        if (startPending) {
            startPending = false
            applyStart(k)
        } else update()
    }

    private fun applyStart(k: TrackKeyframeEntity?) {
        k?.startMs?.let { if (player.currentPosition < it) player.seekTo(it) }
        update()
    }

    private fun update() {
        if (android.os.SystemClock.uptimeMillis() < seekGuardUntilMs) return
        val k = kf ?: run { if (player.volume != 1f) player.volume = 1f; return }
        val pos = player.currentPosition
        var gain = 1f

        val s = k.startMs
        if (s != null && k.startFadeEnabled && k.startFadeMs > 0 && pos >= s && pos < s + k.startFadeMs) {
            val t = (pos - s).toFloat() / k.startFadeMs
            val db = k.startDb.coerceAtMost(0) * (1f - t)
            gain = 10f.pow(db / 20f)
        }
        val e = k.stopMs
        if (e != null) {
            if (pos >= e) { finishItem(k); return }
            if (k.stopFadeEnabled && k.stopFadeMs > 0 && pos >= e - k.stopFadeMs) {
                gain *= ((e - pos).toFloat() / k.stopFadeMs).coerceIn(0f, 1f)
            }
        }
        player.volume = gain.coerceIn(0f, 1f)
    }

    private fun finishItem(k: TrackKeyframeEntity) {
        when {
            player.repeatMode == Player.REPEAT_MODE_ONE -> {
                seekGuardUntilMs = android.os.SystemClock.uptimeMillis() + 350L
                player.seekTo(k.startMs ?: 0L)
                player.volume = 1f
            }
            player.hasNextMediaItem() -> {
                seekGuardUntilMs = android.os.SystemClock.uptimeMillis() + 350L
                player.seekToNextMediaItem()
            }
            else -> {
                seekGuardUntilMs = android.os.SystemClock.uptimeMillis() + 350L
                player.pause()
                player.seekTo(k.startMs ?: 0L)
                player.volume = 1f
            }
        }
    }

    fun release() {
        handler.removeCallbacks(tick)
    }

    companion object {
        const val EXTRA_TRACK_ID = "plait_track_id"
        private const val TICK_MS = 100L
    }
}
