package kurei.plait.app.domain.share

import kurei.plait.app.data.local.PresetEntity
import kurei.plait.app.data.local.PresetTrackCrossRef
import kurei.plait.app.data.local.TrackEntity
import kurei.plait.app.data.local.TrackKeyframeEntity
import kurei.plait.app.data.remote.FollowedCreator
import kurei.plait.app.data.remote.SearchSource
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class BackupSelection(
    val playlists: Boolean = true,
    val presets: Boolean = true,
    val favourites: Boolean = true,
    val following: Boolean = true,
    val keyframesAndBlurs: Boolean = true,
) {
    val anySelected: Boolean
        get() = playlists || presets || favourites || following || keyframesAndBlurs
}

data class BackupCounts(
    val playlists: Int = 0,
    val presets: Int = 0,
    val favourites: Int = 0,
    val following: Int = 0,
    val keyframesAndBlurs: Int = 0,
)

data class BackupPlaylistPresets(
    val playlistId: String,
    val playlistTitle: String,
    val presets: List<SharedPreset>,
)

data class ParsedBackup(
    val isLegacySinglePlaylist: Boolean,
    val playlists: List<SharedPlaylist>,
    val standalonePresets: List<BackupPlaylistPresets>,
    val favourites: SharedPlaylist?,
    val following: List<FollowedCreator>,
    val keyframeCount: Int,
) {
    val totalPresetCount: Int
        get() = playlists.sumOf { it.presets.size } + standalonePresets.sumOf { it.presets.size }
    val favouriteTrackCount: Int
        get() = favourites?.tracks?.size ?: 0
}

data class SelectiveImportSummary(
    val playlistsImported: Int,
    val tracksImported: Int,
    val presetsImported: Int,
    val favouritesImported: Int,
    val followingImported: Int,
    val keyframesImported: Int,
) {
    fun formatSummary(): String {
        val parts = mutableListOf<String>()
        if (playlistsImported > 0) parts += "$playlistsImported playlist${if (playlistsImported == 1) "" else "s"} ($tracksImported tracks)"
        if (presetsImported > 0) parts += "$presetsImported preset${if (presetsImported == 1) "" else "s"}"
        if (favouritesImported > 0) parts += "$favouritesImported favorite${if (favouritesImported == 1) "" else "s"}"
        if (followingImported > 0) parts += "$followingImported following"
        if (keyframesImported > 0) parts += "$keyframesImported keyframe${if (keyframesImported == 1) "" else "s"}/blur${if (keyframesImported == 1) "" else "s"}"
        return if (parts.isEmpty()) "Nothing new to import." else "Imported " + parts.joinToString(", ")
    }
}

object FullBackup {
    const val FORMAT = "plait.backup"
    const val VERSION = 2

    fun encodePlaylistObject(
        playlistId: String,
        title: String,
        sourceUrl: String,
        tracks: List<TrackEntity>,
        presets: List<Pair<PresetEntity, List<PresetTrackCrossRef>>>,
        keyframes: List<TrackKeyframeEntity>,
        includePresets: Boolean,
        includeKeyframes: Boolean,
    ): JSONObject {
        val kfByTrack = keyframes.associateBy { it.trackId }
        val idToVideo = tracks.associate { it.id to it.videoId }
        val obj = JSONObject()
        obj.put("playlistId", playlistId)
        obj.put("title", title)
        obj.put("sourceUrl", sourceUrl)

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
        obj.put("tracks", tArr)

        val pArr = JSONArray()
        if (includePresets) {
            for ((preset, refs) in presets) {
                val po = JSONObject()
                po.put("name", preset.name)
                val order = JSONArray()
                refs.sortedBy { it.position }.forEach { r ->
                    val v = idToVideo[r.trackId] ?: return@forEach
                    order.put(JSONObject().put("videoId", v).put("hidden", r.isHidden))
                }
                po.put("order", order)
                pArr.put(po)
            }
        }
        obj.put("presets", pArr)
        return obj
    }

    fun encodeFollowing(followed: List<FollowedCreator>): JSONArray {
        val arr = JSONArray()
        for (f in followed) {
            arr.put(
                JSONObject()
                    .put("id", f.id)
                    .put("name", f.name)
                    .put("channelUrl", f.channelUrl)
                    .put("avatarUrl", f.avatarUrl)
                    .put("source", f.source.id)
            )
        }
        return arr
    }

    private fun parsePlaylistObject(obj: JSONObject): SharedPlaylist {
        val tracksArr = obj.optJSONArray("tracks") ?: JSONArray()
        val tracks = (0 until tracksArr.length()).map { i ->
            val o = tracksArr.getJSONObject(i)
            val k = o.optJSONObject("keyframes")?.let { kj ->
                TrackKeyframeEntity(
                    trackId = 0,
                    startMs = if (kj.isNull("startMs")) null else kj.optLong("startMs"),
                    startFadeEnabled = kj.optBoolean("startFadeEnabled", false),
                    startFadeMs = kj.optLong("startFadeMs", 2500L),
                    startDb = kj.optInt("startDb", 0),
                    stopMs = if (kj.isNull("stopMs")) null else kj.optLong("stopMs"),
                    stopFadeEnabled = kj.optBoolean("stopFadeEnabled", false),
                    stopFadeMs = kj.optLong("stopFadeMs", 2500L),
                )
            }
            SharedTrack(
                videoId = o.getString("videoId"),
                title = o.optString("title", "Untitled"),
                channel = o.optString("channel", ""),
                durationSeconds = o.optLong("durationSeconds", 0L),
                thumbnailUrl = if (o.isNull("thumbnailUrl")) null else o.optString("thumbnailUrl").ifBlank { null },
                keyframe = k,
                blurThumb = o.optBoolean("blurThumb", false),
            )
        }

        val presetsArr = obj.optJSONArray("presets") ?: JSONArray()
        val presets = (0 until presetsArr.length()).map { i ->
            val po = presetsArr.getJSONObject(i)
            val ord = po.optJSONArray("order") ?: JSONArray()
            val entries = (0 until ord.length()).map { j ->
                val e = ord.getJSONObject(j)
                e.getString("videoId") to e.optBoolean("hidden", false)
            }
            SharedPreset(po.optString("name", "Preset"), entries)
        }

        return SharedPlaylist(
            playlistId = obj.getString("playlistId"),
            title = obj.optString("title", "Playlist"),
            sourceUrl = obj.optString("sourceUrl", ""),
            tracks = tracks,
            presets = presets,
        )
    }

    fun parse(raw: String): ParsedBackup {
        val text = raw.replace(Regex("```[a-zA-Z0-9_-]*"), "").trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw ShareParseException("This doesn't look like a PlaiT backup file.")
        }
        try {
            val root = JSONObject(text.substring(start, end + 1))
            val fmt = root.optString("format", "")

            // Backwards-compatible support for single-playlist exports ("plait.playlist")
            if (fmt == PlaylistShare.FORMAT) {
                val sp = PlaylistShare.parse(text)
                val kfCount = sp.tracks.count { it.keyframe != null || it.blurThumb }
                return ParsedBackup(
                    isLegacySinglePlaylist = true,
                    playlists = listOf(sp),
                    standalonePresets = emptyList(),
                    favourites = null,
                    following = emptyList(),
                    keyframeCount = kfCount,
                )
            }

            if (fmt != FORMAT) {
                throw ShareParseException("Unrecognized backup format. Please choose a PlaiT export file.")
            }

            val playlists = mutableListOf<SharedPlaylist>()
            root.optJSONArray("playlists")?.let { arr ->
                for (i in 0 until arr.length()) {
                    playlists += parsePlaylistObject(arr.getJSONObject(i))
                }
            }

            val standalonePresets = mutableListOf<BackupPlaylistPresets>()
            root.optJSONArray("standalonePresets")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pArr = o.optJSONArray("presets") ?: JSONArray()
                    val list = (0 until pArr.length()).map { j ->
                        val po = pArr.getJSONObject(j)
                        val ord = po.optJSONArray("order") ?: JSONArray()
                        val entries = (0 until ord.length()).map { k ->
                            val e = ord.getJSONObject(k)
                            e.getString("videoId") to e.optBoolean("hidden", false)
                        }
                        SharedPreset(po.optString("name", "Preset"), entries)
                    }
                    if (list.isNotEmpty()) {
                        standalonePresets += BackupPlaylistPresets(
                            playlistId = o.getString("playlistId"),
                            playlistTitle = o.optString("playlistTitle", ""),
                            presets = list,
                        )
                    }
                }
            }

            val favourites = root.optJSONObject("favourites")?.let { parsePlaylistObject(it) }

            val following = mutableListOf<FollowedCreator>()
            root.optJSONArray("following")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val name = o.optString("name", "").trim()
                    if (name.isBlank()) continue
                    val srcId = o.optString("source", "youtube")
                    val src = if (srcId.equals("soundcloud", ignoreCase = true)) SearchSource.SOUNDCLOUD else SearchSource.YOUTUBE
                    val id = o.optString("id", "").ifBlank { "${src.id}_${name.lowercase()}" }
                    following += FollowedCreator(
                        id = id,
                        name = name,
                        channelUrl = o.optString("channelUrl", ""),
                        source = src,
                        avatarUrl = o.optString("avatarUrl", ""),
                    )
                }
            }

            val kfCount = playlists.sumOf { pl -> pl.tracks.count { it.keyframe != null || it.blurThumb } } +
                (favourites?.tracks?.count { it.keyframe != null || it.blurThumb } ?: 0)

            return ParsedBackup(
                isLegacySinglePlaylist = false,
                playlists = playlists,
                standalonePresets = standalonePresets,
                favourites = favourites,
                following = following,
                keyframeCount = kfCount,
            )
        } catch (e: ShareParseException) {
            throw e
        } catch (e: JSONException) {
            throw ShareParseException("Corrupted or incomplete backup file (${e.message}).")
        }
    }
}
