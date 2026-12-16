package kurei.plait.app.player

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kurei.plait.app.data.local.TrackEntity
import org.json.JSONArray
import org.json.JSONObject

/** Scheme handled by the JIT [androidx.media3.datasource.ResolvingDataSource] in [PlaybackService]. */
const val PLAIT_SCHEME = "plait"
const val EXTRA_PLAYLIST_ID = "plait.playlist_id"

fun TrackEntity.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(videoId)
        .setUri("$PLAIT_SCHEME://stream/$videoId".toUri())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(channel)
                .setArtworkUri(thumbnailUrl?.toUri())
                .setExtras(
                    android.os.Bundle().apply {
                        putLong(KeyframeController.EXTRA_TRACK_ID, id)
                        putString(EXTRA_PLAYLIST_ID, playlistId)
                    }
                )
                .build()
        )
        .build()

/** Connects the UI to [PlaybackService] through a MediaController and persists the last queue/position. */
class PlayerConnection(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("plait_playback", Context.MODE_PRIVATE)
    private val _player = MutableStateFlow<Player?>(null)
    val player: StateFlow<Player?> = _player
    private val handler = Handler(Looper.getMainLooper())
    private var isRestoring = false
    private var saveTicks = 0
    /** Optional hook invoked with (currentMediaItem, positionMs, durationMs) for listening history & visited tracking. */
    var onPlaybackSnapshot: ((MediaItem, Long, Long) -> Unit)? = null
    private val periodicSave = object : Runnable {
        override fun run() {
            savePosition()
            saveTicks++
            if (saveTicks % 5 == 0) emitSnapshot()
            if (_player.value?.isPlaying == true) handler.postDelayed(this, 1000L)
        }
    }

    private fun emitSnapshot(p: Player? = _player.value) {
        if (isRestoring || p == null) return
        val item = p.currentMediaItem ?: return
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it > 0L } ?: 0L
        onPlaybackSnapshot?.invoke(item, pos, dur)
    }

    init {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            runCatching { future.get() }.onSuccess { controller ->
                if (controller.mediaItemCount == 0) restoreInto(controller)
                controller.addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (!isRestoring) {
                            saveState(controller)
                            emitSnapshot(controller)
                        }
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (isRestoring && playbackState == Player.STATE_READY) {
                            isRestoring = false
                        } else if (!isRestoring && playbackState == Player.STATE_READY) {
                            savePosition()
                            emitSnapshot(controller)
                        }
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) isRestoring = false
                        if (!isRestoring) {
                            savePosition()
                            emitSnapshot(controller)
                        }
                        handler.removeCallbacks(periodicSave)
                        if (isPlaying) handler.postDelayed(periodicSave, 1000L)
                    }
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) {
                        if (!isRestoring) {
                            savePosition()
                            emitSnapshot(controller)
                        }
                    }
                })
                _player.value = controller
            }
        }, ContextCompat.getMainExecutor(app))
    }

    fun playQueue(
        tracks: List<TrackEntity>,
        startIndex: Int,
        shuffle: Boolean? = null,
        startPositionMs: Long = 0L,
    ) {
        val p = _player.value ?: return
        if (tracks.isEmpty()) return
        isRestoring = false
        shuffle?.let { p.shuffleModeEnabled = it }
        p.setMediaItems(
            tracks.map { it.toMediaItem() },
            startIndex.coerceIn(0, tracks.lastIndex),
            startPositionMs.coerceAtLeast(0L),
        )
        saveState(p)
        p.prepare()
        p.play()
    }

    /** Stops playback, clears the current queue, and removes saved playback state. */
    fun clearPlayback() {
        val p = _player.value ?: return
        handler.removeCallbacks(periodicSave)
        p.stop()
        p.clearMediaItems()
        prefs.edit()
            .remove("queue")
            .remove("index")
            .remove("position_ms")
            .apply()
    }

    /** Removes any queued (non-current) items whose videoId is in [videoIds], e.g. when a track is hidden mid-queue. */
    fun removeFromQueue(videoIds: Set<String>) {
        val p = _player.value ?: return
        if (videoIds.isEmpty()) return
        var changed = false
        for (i in p.mediaItemCount - 1 downTo 0) {
            if (i != p.currentMediaItemIndex && p.getMediaItemAt(i).mediaId in videoIds) {
                p.removeMediaItem(i)
                changed = true
            }
        }
        if (changed) saveState(p)
    }

    fun savePosition() {
        if (isRestoring) return
        val p = _player.value ?: return
        if (p.mediaItemCount == 0) return
        prefs.edit()
            .putInt("index", p.currentMediaItemIndex)
            .putLong("position_ms", p.currentPosition.coerceAtLeast(0L))
            .apply()
    }

    private fun saveState(p: Player) {
        if (p.mediaItemCount == 0) return
        val arr = JSONArray()
        for (i in 0 until p.mediaItemCount) {
            val item = p.getMediaItemAt(i)
            val md = item.mediaMetadata
            arr.put(JSONObject().apply {
                put("videoId", item.mediaId)
                put("title", md.title?.toString().orEmpty())
                put("channel", md.artist?.toString().orEmpty())
                put("artwork", md.artworkUri?.toString())
                put("trackId", md.extras?.getLong(KeyframeController.EXTRA_TRACK_ID, -1L) ?: -1L)
                put("playlistId", md.extras?.getString(EXTRA_PLAYLIST_ID))
            })
        }
        prefs.edit()
            .putString("queue", arr.toString())
            .putInt("index", p.currentMediaItemIndex)
            .putLong("position_ms", p.currentPosition.coerceAtLeast(0L))
            .apply()
    }

    private fun restoreInto(p: Player) {
        val raw = prefs.getString("queue", null) ?: return
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        if (arr.length() == 0) return
        val items = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val vid = o.optString("videoId").ifEmpty { return@mapNotNull null }
            val tid = o.optLong("trackId", -1L)
            val pid = o.optString("playlistId").ifEmpty { null }
            MediaItem.Builder()
                .setMediaId(vid)
                .setUri("$PLAIT_SCHEME://stream/$vid".toUri())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(o.optString("title"))
                        .setArtist(o.optString("channel"))
                        .setArtworkUri(o.optString("artwork").ifEmpty { null }?.toUri())
                        .apply {
                            if (tid >= 0 || pid != null) {
                                setExtras(
                                    android.os.Bundle().apply {
                                        if (tid >= 0) putLong(KeyframeController.EXTRA_TRACK_ID, tid)
                                        if (pid != null) putString(EXTRA_PLAYLIST_ID, pid)
                                    }
                                )
                            }
                        }
                        .build()
                )
                .build()
        }
        if (items.isEmpty()) return
        val idx = prefs.getInt("index", 0).coerceIn(0, items.lastIndex)
        val pos = prefs.getLong("position_ms", 0L).coerceAtLeast(0L)
        isRestoring = true
        p.playWhenReady = false
        p.setMediaItems(items, idx, pos)
        p.prepare()
    }
}
