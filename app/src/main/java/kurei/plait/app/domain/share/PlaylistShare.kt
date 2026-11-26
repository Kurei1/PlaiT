package kurei.plait.app.domain.share

import kurei.plait.app.data.local.PresetEntity
import kurei.plait.app.data.local.PresetTrackCrossRef
import kurei.plait.app.data.local.TrackEntity
import kurei.plait.app.data.local.TrackKeyframeEntity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class ShareParseException(message: String) : Exception(message)

data class SharedTrack(
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
    /** trackId inside is meaningless (0) – it is rebound on import. */
    val keyframe: TrackKeyframeEntity?,
    val blurThumb: Boolean = false,
)

/** entries = (videoId, isHidden) in preset order. */
data class SharedPreset(val name: String, val entries: List<Pair<String, Boolean>>)

data class SharedPlaylist(
    val playlistId: String,
    val title: String,
    val sourceUrl: String,
    val tracks: List<SharedTrack>,
    val presets: List<SharedPreset>,
)

/** Portable JSON format for a playlist with all its presets and keyframes. */
object PlaylistShare {
    const val FORMAT = "plait.playlist"
    const val VERSION = 1
    const val MIN_READER_VERSION = 1

    fun toJson(
        playlistId: String,
        title: String,
        sourceUrl: String,
        tracks: List<TrackEntity>,
        presets: List<Pair<PresetEntity, List<PresetTrackCrossRef>>>,
        keyframes: List<TrackKeyframeEntity>,
        includePresets: Boolean = true,
        includeKeyframes: Boolean = true,
    ): String {
        val kfByTrack = keyframes.associateBy { it.trackId }
        val idToVideo = tracks.associate { it.id to it.videoId }
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", VERSION)
        // Oldest reader that can still understand this file. Bump only on breaking changes;
        // additive changes (new optional sections/fields) keep this at 1.
        root.put("minReaderVersion", MIN_READER_VERSION)
        root.put("exportedAt", System.currentTimeMillis())
        root.put("includes", JSONObject().put("presets", includePresets).put("keyframes", includeKeyframes))
        root.put("playlistId", playlistId)
        root.put("title", title)
        root.put("sourceUrl", sourceUrl)

        val tArr = JSONArray()
        for (t in tracks) {
            val o = JSONObject()
            o.put("videoId", t.videoId)
            o.put("title", t.title)
            o.put("channel", t.channel)
            o.put("durationSeconds", t.durationSeconds)
            o.put("thumbnailUrl", t.thumbnailUrl ?: JSONObject.NULL)
            if (includeKeyframes && t.blurThumb) o.put("blurThumb", true)
            if (includeKeyframes) kfByTrack[t.id]?.let { k ->
                o.put("keyframes", JSONObject().apply {
                    put("startMs", k.startMs ?: JSONObject.NULL)
                    put("startFadeEnabled", k.startFadeEnabled)
                    put("startFadeMs", k.startFadeMs)
                    put("startDb", k.startDb)
                    put("stopMs", k.stopMs ?: JSONObject.NULL)
                    put("stopFadeEnabled", k.stopFadeEnabled)
                    put("stopFadeMs", k.stopFadeMs)
                })
            }
            tArr.put(o)
        }
        root.put("tracks", tArr)

        val pArr = JSONArray()
        for ((preset, refs) in (if (includePresets) presets else emptyList())) {
            val o = JSONObject()
            o.put("name", preset.name)
            val order = JSONArray()
            refs.sortedBy { it.position }.forEach { r ->
                val v = idToVideo[r.trackId] ?: return@forEach
                order.put(JSONObject().put("videoId", v).put("hidden", r.isHidden))
            }
            o.put("order", order)
            pArr.put(o)
        }
        root.put("presets", pArr)
        return root.toString(2)
    }

    fun parse(raw: String): SharedPlaylist {
        val text = raw.replace(Regex("```[a-zA-Z0-9_-]*"), "").trim()
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw ShareParseException("This doesn't look like a PlaiT playlist export.")
        try {
            val root = JSONObject(text.substring(start, end + 1))
            if (root.optString("format") != FORMAT) throw ShareParseException("Not a PlaiT playlist export.")
            if (root.optInt("minReaderVersion", root.optInt("version", 1)) > VERSION) throw ShareParseException("Export made by a newer PlaiT version.")

            val tracks = root.getJSONArray("tracks").let { arr ->
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val k = o.optJSONObject("keyframes")?.let { kj ->
                        TrackKeyframeEntity(
                            trackId = 0,
                            startMs = if (kj.isNull("startMs")) null else kj.getLong("startMs"),
                            startFadeEnabled = kj.optBoolean("startFadeEnabled", false),
                            startFadeMs = kj.optLong("startFadeMs", 3000),
                            startDb = kj.optInt("startDb", -60).coerceAtMost(0),
                            stopMs = if (kj.isNull("stopMs")) null else kj.getLong("stopMs"),
                            stopFadeEnabled = kj.optBoolean("stopFadeEnabled", false),
                            stopFadeMs = kj.optLong("stopFadeMs", 3000),
                        )
                    }
                    SharedTrack(
                        videoId = o.getString("videoId"),
                        title = o.optString("title", o.getString("videoId")),
                        channel = o.optString("channel", ""),
                        durationSeconds = o.optLong("durationSeconds", 0),
                        thumbnailUrl = if (o.isNull("thumbnailUrl")) null else o.optString("thumbnailUrl"),
                        keyframe = k,
                        blurThumb = o.optBoolean("blurThumb", false),
                    )
                }
            }
            val presets = root.optJSONArray("presets")?.let { arr ->
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val order = o.getJSONArray("order")
                    SharedPreset(
                        o.getString("name"),
                        (0 until order.length()).map {
                            val e = order.getJSONObject(it)
                            e.getString("videoId") to e.optBoolean("hidden", false)
                        },
                    )
                }
            } ?: emptyList()
            if (tracks.isEmpty()) throw ShareParseException("The export contains no tracks.")
            return SharedPlaylist(
                playlistId = root.getString("playlistId"),
                title = root.optString("title", "Imported playlist"),
                sourceUrl = root.optString("sourceUrl", ""),
                tracks = tracks.distinctBy { it.videoId },
                presets = presets,
            )
        } catch (e: JSONException) {
            throw ShareParseException("Invalid export file: ${e.message}")
        }
    }
}

