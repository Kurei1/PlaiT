package kurei.plait.app.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.first
import kurei.plait.app.data.local.PlaitDatabase
import kurei.plait.app.data.local.PlaylistEntity
import kurei.plait.app.data.local.PresetEntity
import kurei.plait.app.data.local.PresetTrackCrossRef
import kurei.plait.app.data.remote.PlaylistFetcher
import kurei.plait.app.domain.command.ReorderCommand
import kurei.plait.app.data.local.TrackEntity
import kurei.plait.app.data.local.TrackKeyframeEntity
import kurei.plait.app.domain.share.BackupCounts
import kurei.plait.app.domain.share.BackupSelection
import kurei.plait.app.domain.share.FullBackup
import kurei.plait.app.domain.share.ParsedBackup
import kurei.plait.app.domain.share.PlaylistShare
import kurei.plait.app.domain.share.SelectiveImportSummary
import kurei.plait.app.domain.share.SharedPreset
import kurei.plait.app.data.remote.FollowedCreator
import org.json.JSONArray
import org.json.JSONObject

data class ImportInfo(val playlistId: String, val title: String, val tracks: Int, val presetsAdded: Int)

data class DupCopy(
    val trackId: Long, val playlistId: String, val playlistTitle: String,
    val title: String, val channel: String, val thumbnailUrl: String?,
)
data class DupGroup(val key: String, val copies: List<DupCopy>)

/** Normalises song titles so "X - Song (Lyrics)" and "X - Song (Official Video)" compare equal. */
object TitleNormalizer {
    private val noise = setOf(
        "lyrics", "lyric", "lyrical", "official", "video", "music", "audio", "hd", "hq", "4k", "visualizer",
        "visualiser", "with", "ft", "feat", "featuring", "remastered", "mv",
    )
    fun key(title: String): String =
        title.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .split(' ')
            .filter { it.isNotEmpty() && it !in noise }
            .joinToString(" ")
}

data class SyncResult(
    val playlistId: String,
    val title: String,
    val added: Int,
    val total: Int,
    val videoIds: List<String> = emptyList(),
)

data class ApplyResult(
    val presetId: Long,
    val presetName: String,
    val placed: Int,
    val hidden: Int,
    val unknownIds: List<String>,
)

class PlaitRepository(private val db: PlaitDatabase, private val fetcher: PlaylistFetcher) {
    private val dao = db.dao()

    fun playlists() = dao.observePlaylistSummaries()
    fun offlinePlaylists() = dao.observeOfflinePlaylistSummaries()
    fun libraryCreators(): kotlinx.coroutines.flow.Flow<List<kurei.plait.app.data.local.LibraryCreatorRow>> = dao.observeLibraryCreators()
    fun downloadedVideoIds() = dao.observeDownloadedVideoIds()
    suspend fun getAllDownloadedVideoIds(): List<String> = dao.getAllDownloadedVideoIds()
    fun playlist(id: String) = dao.observePlaylist(id)
    fun presets(playlistId: String) = dao.observePresets(playlistId)
    fun rows(presetId: Long) = dao.observeRows(presetId)
    suspend fun getAllPlaylists(): List<PlaylistEntity> = dao.getAllPlaylists()
    suspend fun findTrackByVideoId(videoId: String): TrackEntity? = dao.getTrackByVideoId(videoId)
    suspend fun findSoundCloudTrackIdForChannel(channel: String): String? = dao.findSoundCloudTrackIdForChannel(channel)
    fun searchTracks(query: String) = dao.searchTracks(query)
    suspend fun getPlaylistsForVideoId(videoId: String): List<kurei.plait.app.data.local.TrackPlaylistEntry> =
        dao.getPlaylistsForVideoId(videoId)

    suspend fun updatePlaylistMeta(playlistId: String, title: String, customCoverUri: String?) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        dao.updatePlaylistMeta(playlistId, clean, customCoverUri?.takeIf { it.isNotBlank() })
    }

    suspend fun getPlayableTracks(playlistId: String): List<TrackEntity> {
        val presets = dao.observePresets(playlistId).first()
        val preset = presets.firstOrNull() ?: return emptyList()
        return dao.observeRows(preset.presetId).first()
            .filter { !it.isHidden }
            .map { it.track }
    }

    suspend fun getPlaylistTrackVideoIds(playlistId: String): List<String> =
        dao.getTracks(playlistId).map { it.videoId }

    /** Imports a new playlist, or smart-syncs it if the playlist already exists. */
    suspend fun importOrSync(
        url: String,
        onProgress: (kurei.plait.app.data.remote.ImportProgress) -> Unit = {},
    ): SyncResult {
        val remote = fetcher.fetch(url, onProgress)
        val now = System.currentTimeMillis()
        return db.withTransaction {
            val existing = dao.getPlaylist(remote.playlistId)
            val order = existing?.sortOrder ?: ((dao.maxPlaylistSortOrder() ?: -1) + 1)
            dao.upsertPlaylist(
                PlaylistEntity(
                    playlistId = remote.playlistId,
                    title = existing?.title?.takeIf { it.isNotBlank() } ?: remote.title,
                    sourceUrl = existing?.sourceUrl ?: url.trim(),
                    lastSyncedAt = now,
                    sortOrder = order,
                    customCoverUri = existing?.customCoverUri,
                )
            )

            val known = dao.getTracks(remote.playlistId)
            val byVideo = known.associateBy { it.videoId }

            // Refresh metadata of existing tracks
            val updated = remote.tracks.mapNotNull { r ->
                byVideo[r.videoId]?.copy(
                    title = r.title, channel = r.channel,
                    durationSeconds = r.durationSeconds, thumbnailUrl = r.thumbnailUrl ?: byVideo[r.videoId]!!.thumbnailUrl,
                )
            }
            if (updated.isNotEmpty()) dao.updateTracks(updated)

            val fresh = remote.tracks.filter { it.videoId !in byVideo }
            dao.insertTracks(fresh.map {
                kurei.plait.app.data.local.TrackEntity(
                    playlistId = remote.playlistId, videoId = it.videoId, title = it.title,
                    channel = it.channel, durationSeconds = it.durationSeconds, thumbnailUrl = it.thumbnailUrl,
                )
            })
            val all = dao.getTracks(remote.playlistId).associateBy { it.videoId }
            val newTracks = fresh.mapNotNull { all[it.videoId] }

            val presets = dao.getPresets(remote.playlistId)
            if (presets.isEmpty()) {
                val pid = dao.insertPreset(PresetEntity(playlistId = remote.playlistId, name = "Original", createdAt = now))
                val ordered = remote.tracks.mapNotNull { all[it.videoId] }
                dao.insertRefs(ordered.mapIndexed { i, t -> PresetTrackCrossRef(pid, t.id, i) })
            } else if (newTracks.isNotEmpty()) {
                // In "Original", newly synced tracks are always visible; in custom presets they start hidden.
                for (p in presets) {
                    val start = (dao.maxPosition(p.presetId) ?: -1) + 1
                    val hideInPreset = !p.name.equals("Original", ignoreCase = true)
                    dao.insertRefs(newTracks.mapIndexed { i, t -> PresetTrackCrossRef(p.presetId, t.id, start + i, isHidden = hideInPreset) })
                }
            }
            SyncResult(remote.playlistId, remote.title, fresh.size, remote.tracks.size, remote.tracks.map { it.videoId })
        }
    }

    suspend fun resync(playlistId: String): SyncResult {
        val pl = dao.getPlaylist(playlistId) ?: error("Playlist not found")
        require(pl.sourceUrl.isNotBlank()) { "Local playlist has no YouTube URL to sync." }
        return importOrSync(pl.sourceUrl)
    }

    suspend fun createEmptyPlaylist(title: String): String = db.withTransaction {
        val now = System.currentTimeMillis()
        val id = "local_${java.util.UUID.randomUUID()}"
        val order = (dao.maxPlaylistSortOrder() ?: -1) + 1
        dao.upsertPlaylist(PlaylistEntity(id, title.trim(), "", now, order))
        dao.insertPreset(PresetEntity(playlistId = id, name = "Original", createdAt = now))
        id
    }

    /**
     * Seeds the default starter playlist ("الحمد لله") once on a fresh install so new users
     * immediately have a ready-to-play playlist. Never re-adds it if deleted later.
     */
    suspend fun ensureStarterPlaylistSeeded(context: android.content.Context) {
        val prefs = context.applicationContext.getSharedPreferences("plait_onboarding_prefs", android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean("starter_playlist_seeded_v1", false)) return
        val starterPlaylistId = "plait_starter_alhamdulillah"
        val starterVideoId = "LcRpdONuDIU"
        val seededNow = db.withTransaction {
            if (dao.getAllPlaylists().isNotEmpty()) {
                false
            } else {
                val now = System.currentTimeMillis()
                dao.upsertPlaylist(
                    PlaylistEntity(
                        playlistId = starterPlaylistId,
                        title = "الحمد لله",
                        sourceUrl = "",
                        lastSyncedAt = now,
                        sortOrder = 0,
                    )
                )
                val presetId = dao.insertPreset(
                    PresetEntity(
                        playlistId = starterPlaylistId,
                        name = "Original",
                        createdAt = now,
                    )
                )
                val insertedIds = dao.insertTracks(
                    listOf(
                        TrackEntity(
                            playlistId = starterPlaylistId,
                            videoId = starterVideoId,
                            title = "الحمد لله",
                            channel = "",
                            durationSeconds = 0,
                            thumbnailUrl = "https://i.ytimg.com/vi/$starterVideoId/hqdefault.jpg",
                        )
                    )
                )
                val trackId = insertedIds.firstOrNull() ?: 0L
                if (trackId > 0L) {
                    dao.insertRefs(listOf(PresetTrackCrossRef(presetId, trackId, 0, false)))
                }
                true
            }
        }
        prefs.edit().putBoolean("starter_playlist_seeded_v1", true).apply()
        if (seededNow) {
            runCatching {
                val remote = fetcher.fetchVideo("https://www.youtube.com/watch?v=$starterVideoId")
                val existing = dao.getTracks(starterPlaylistId).firstOrNull { it.videoId == starterVideoId }
                if (existing != null) {
                    dao.updateTracks(
                        listOf(
                            existing.copy(
                                title = remote.title.ifBlank { existing.title },
                                channel = "",
                                durationSeconds = if (remote.durationSeconds > 0) remote.durationSeconds else existing.durationSeconds,
                                thumbnailUrl = remote.thumbnailUrl ?: existing.thumbnailUrl,
                            )
                        )
                    )
                }
            }
        }
    }

    suspend fun savePlaylistOrder(orderedIds: List<String>) = db.withTransaction {
        orderedIds.forEachIndexed { idx, id -> dao.setPlaylistOrder(id, idx) }
    }

    fun observePlaylistsContaining(videoId: String) = dao.observePlaylistsContaining(videoId)

    fun favouriteVideoIds() = dao.observeFavouriteVideoIds()

    /** Adds or removes [track] from the built-in Favourites playlist. Returns true if now favourited. */
    suspend fun toggleFavourite(track: TrackEntity): Boolean = db.withTransaction {
        val existing = dao.getTracks(FAVOURITES_PLAYLIST_ID).firstOrNull { it.videoId == track.videoId }
        if (existing != null) {
            dao.deleteTrackFromPlaylist(FAVOURITES_PLAYLIST_ID, track.videoId)
            return@withTransaction false
        }
        val now = System.currentTimeMillis()
        if (dao.getPlaylist(FAVOURITES_PLAYLIST_ID) == null) {
            dao.upsertPlaylist(PlaylistEntity(FAVOURITES_PLAYLIST_ID, "Favourites", "", now, sortOrder = -1))
            dao.insertPreset(PresetEntity(playlistId = FAVOURITES_PLAYLIST_ID, name = "Original", createdAt = now))
        } else if (dao.getPresets(FAVOURITES_PLAYLIST_ID).isEmpty()) {
            dao.insertPreset(PresetEntity(playlistId = FAVOURITES_PLAYLIST_ID, name = "Original", createdAt = now))
        }
        val insertedIds = dao.insertTracks(listOf(track.copy(id = 0, playlistId = FAVOURITES_PLAYLIST_ID)))
        val tid = insertedIds.firstOrNull()?.takeIf { it > 0 }
            ?: dao.getTracks(FAVOURITES_PLAYLIST_ID).first { it.videoId == track.videoId }.id
        for (p in dao.getPresets(FAVOURITES_PLAYLIST_ID)) {
            val pos = (dao.maxPosition(p.presetId) ?: -1) + 1
            dao.insertRefs(listOf(PresetTrackCrossRef(p.presetId, tid, pos)))
        }
        true
    }

    companion object {
        const val FAVOURITES_PLAYLIST_ID = "plait_favourites"
        const val DOWNLOADS_PLAYLIST_ID = "plait_downloads"
    }

    suspend fun addTracksToPlaylist(
        playlistId: String,
        tracks: List<kurei.plait.app.data.remote.RemoteTrack>,
    ): Int = db.withTransaction {
        val known = dao.getTracks(playlistId).map { it.videoId }.toSet()
        val fresh = tracks.filter { it.videoId !in known }.distinctBy { it.videoId }
        if (fresh.isEmpty()) return@withTransaction 0
        dao.insertTracks(fresh.map {
            TrackEntity(
                playlistId = playlistId, videoId = it.videoId, title = it.title,
                channel = it.channel, durationSeconds = it.durationSeconds, thumbnailUrl = it.thumbnailUrl,
            )
        })
        val byVideo = dao.getTracks(playlistId).associateBy { it.videoId }
        val newEntities = fresh.mapNotNull { byVideo[it.videoId] }
        for (p in dao.getPresets(playlistId)) {
            val start = (dao.maxPosition(p.presetId) ?: -1) + 1
            dao.insertRefs(newEntities.mapIndexed { i, t -> PresetTrackCrossRef(p.presetId, t.id, start + i) })
        }
        newEntities.size
    }

    suspend fun addTrackToPlaylist(playlistId: String, track: kurei.plait.app.data.remote.RemoteTrack): Boolean =
        db.withTransaction {
            val existing = dao.getTracks(playlistId).firstOrNull { it.videoId == track.videoId }
            if (existing != null) return@withTransaction false
            val insertedIds = dao.insertTracks(
                listOf(
                    TrackEntity(
                        playlistId = playlistId,
                        videoId = track.videoId,
                        title = track.title,
                        channel = track.channel,
                        durationSeconds = track.durationSeconds,
                        thumbnailUrl = track.thumbnailUrl,
                    )
                )
            )
            val tid = insertedIds.firstOrNull()?.takeIf { it > 0 }
                ?: dao.getTracks(playlistId).first { it.videoId == track.videoId }.id
            for (p in dao.getPresets(playlistId)) {
                val pos = (dao.maxPosition(p.presetId) ?: -1) + 1
                dao.insertRefs(listOf(PresetTrackCrossRef(p.presetId, tid, pos)))
            }
            true
        }

    suspend fun addTrackEntityToPlaylist(playlistId: String, track: TrackEntity): Boolean =
        db.withTransaction {
            val existing = dao.getTracks(playlistId).firstOrNull { it.videoId == track.videoId }
            if (existing != null) return@withTransaction false
            val insertedIds = dao.insertTracks(
                listOf(
                    track.copy(id = 0, playlistId = playlistId)
                )
            )
            val tid = insertedIds.firstOrNull()?.takeIf { it > 0 }
                ?: dao.getTracks(playlistId).first { it.videoId == track.videoId }.id
            for (p in dao.getPresets(playlistId)) {
                val pos = (dao.maxPosition(p.presetId) ?: -1) + 1
                dao.insertRefs(listOf(PresetTrackCrossRef(p.presetId, tid, pos)))
            }
            true
        }

    /**
     * Ensures [track] is saved in a playlist according to the user's Downloads setting
     * (Downloads playlist, Channel-named playlist, or a chosen existing playlist) so downloaded
     * tracks never become orphaned/invisible. Returns the destination playlist title.
     */
    suspend fun ensureTrackSavedForDownload(
        track: TrackEntity,
        mode: DownloadSaveMode,
        existingPlaylistId: String? = null,
    ): String {
        val (targetId, targetTitle) = db.withTransaction {
            val now = System.currentTimeMillis()
            val allPlaylists = dao.getAllPlaylists()
            when {
                mode == DownloadSaveMode.CHANNEL_PLAYLIST && track.channel.isNotBlank() -> {
                    val cleanChannel = track.channel.trim()
                    val existingByName = allPlaylists.firstOrNull {
                        it.playlistId != FAVOURITES_PLAYLIST_ID && it.title.equals(cleanChannel, ignoreCase = true)
                    }
                    if (existingByName != null) {
                        existingByName.playlistId to existingByName.title
                    } else {
                        val newId = "local_${java.util.UUID.randomUUID()}"
                        val order = (dao.maxPlaylistSortOrder() ?: -1) + 1
                        dao.upsertPlaylist(PlaylistEntity(newId, cleanChannel, "", now, order))
                        dao.insertPreset(PresetEntity(playlistId = newId, name = "Original", createdAt = now))
                        newId to cleanChannel
                    }
                }
                mode == DownloadSaveMode.EXISTING_PLAYLIST && !existingPlaylistId.isNullOrBlank() -> {
                    val found = dao.getPlaylist(existingPlaylistId)
                    if (found != null) {
                        found.playlistId to found.title
                    } else {
                        ensureDownloadsPlaylistLocked(now)
                    }
                }
                else -> ensureDownloadsPlaylistLocked(now)
            }
        }
        addTrackEntityToPlaylist(targetId, track)
        return targetTitle
    }

    private suspend fun ensureDownloadsPlaylistLocked(now: Long): Pair<String, String> {
        val existing = dao.getPlaylist(DOWNLOADS_PLAYLIST_ID)
            ?: dao.getAllPlaylists().firstOrNull { it.title.equals("Downloads", ignoreCase = true) }
        if (existing != null) {
            if (dao.getPresets(existing.playlistId).isEmpty()) {
                dao.insertPreset(PresetEntity(playlistId = existing.playlistId, name = "Original", createdAt = now))
            }
            return existing.playlistId to existing.title
        }
        val order = (dao.maxPlaylistSortOrder() ?: -1) + 1
        dao.upsertPlaylist(PlaylistEntity(DOWNLOADS_PLAYLIST_ID, "Downloads", "", now, order))
        dao.insertPreset(PresetEntity(playlistId = DOWNLOADS_PLAYLIST_ID, name = "Original", createdAt = now))
        return DOWNLOADS_PLAYLIST_ID to "Downloads"
    }

    suspend fun importFolder(context: android.content.Context, treeUri: android.net.Uri): SyncResult =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val dir = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, treeUri)
                ?: error("Couldn't access folder")
            val folderName = dir.name?.ifBlank { null } ?: "Device Audio"
            val audioExts = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "webm")
            val files = dir.listFiles().filter { f ->
                f.isFile && (f.type?.startsWith("audio/") == true ||
                    f.name?.substringAfterLast('.', "")?.lowercase() in audioExts)
            }.sortedBy { it.name.orEmpty().lowercase() }
            require(files.isNotEmpty()) { "No audio files found in \"$folderName\"" }

            val mmr = android.media.MediaMetadataRetriever()
            val scanned = files.map { f ->
                val uriStr = f.uri.toString()
                var title = f.name?.substringBeforeLast('.') ?: "Track"
                var artist = folderName
                var durSec = 0L
                runCatching {
                    mmr.setDataSource(context, f.uri)
                    mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.takeIf { it.isNotBlank() }?.let { title = it }
                    mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?.takeIf { it.isNotBlank() }?.let { artist = it }
                    mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.let { durSec = (it / 1000L).coerceAtLeast(0L) }
                }
                val hash = java.security.MessageDigest.getInstance("SHA-1")
                    .digest(uriStr.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                    .take(12)
                Triple("local_$hash", uriStr, Triple(title, artist, durSec))
            }
            runCatching { mmr.release() }

            val folderHash = java.security.MessageDigest.getInstance("SHA-1")
                .digest(treeUri.toString().toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(12)
            val pid = "folder_$folderHash"
            val now = System.currentTimeMillis()

            db.withTransaction {
                val existing = dao.getPlaylist(pid)
                val order = existing?.sortOrder ?: ((dao.maxPlaylistSortOrder() ?: -1) + 1)
                dao.upsertPlaylist(PlaylistEntity(pid, folderName, "folder://$treeUri", now, order))
                val known = dao.getTracks(pid).associateBy { it.videoId }
                val fresh = scanned.filter { it.first !in known }
                dao.insertTracks(fresh.map { (vid, uriStr, meta) ->
                    TrackEntity(
                        playlistId = pid,
                        videoId = vid,
                        title = meta.first,
                        channel = meta.second,
                        durationSeconds = meta.third,
                        thumbnailUrl = null,
                        localUri = uriStr,
                    )
                })
                val all = dao.getTracks(pid).associateBy { it.videoId }
                val newEntities = fresh.mapNotNull { all[it.first] }
                val presets = dao.getPresets(pid)
                if (presets.isEmpty()) {
                    val prId = dao.insertPreset(PresetEntity(playlistId = pid, name = "Original", createdAt = now))
                    val ordered = scanned.mapNotNull { all[it.first] }
                    dao.insertRefs(ordered.mapIndexed { i, t -> PresetTrackCrossRef(prId, t.id, i) })
                } else if (newEntities.isNotEmpty()) {
                    for (p in presets) {
                        val start = (dao.maxPosition(p.presetId) ?: -1) + 1
                        dao.insertRefs(newEntities.mapIndexed { i, t -> PresetTrackCrossRef(p.presetId, t.id, start + i, isHidden = true) })
                    }
                }
                SyncResult(pid, folderName, fresh.size, scanned.size)
            }
        }

    suspend fun deletePlaylist(id: String) = dao.deletePlaylist(id)

    // ---- Presets ----

    suspend fun createPreset(playlistId: String, name: String, copyFrom: Long?): Long = db.withTransaction {
        require(dao.getPresets(playlistId).none { it.name.equals(name.trim(), ignoreCase = true) }) {
            "A preset named \"${name.trim()}\" already exists"
        }
        val pid = dao.insertPreset(PresetEntity(playlistId = playlistId, name = name.trim(), createdAt = System.currentTimeMillis()))
        val refs = copyFrom?.let { dao.getRefs(it) }
            ?: dao.getTracks(playlistId).mapIndexed { i, t -> PresetTrackCrossRef(0, t.id, i) }
        dao.insertRefs(refs.map { it.copy(presetId = pid) })
        pid
    }

    suspend fun renamePreset(playlistId: String, presetId: Long, name: String) {
        require(dao.getPresets(playlistId).none { it.presetId != presetId && it.name.equals(name.trim(), ignoreCase = true) }) {
            "A preset named \"${name.trim()}\" already exists"
        }
        dao.renamePreset(presetId, name.trim())
    }

    suspend fun deletePreset(presetId: Long) = dao.deletePreset(presetId)

    suspend fun setHidden(presetId: Long, trackId: Long, hidden: Boolean) = dao.setHidden(presetId, trackId, hidden)

    /** Persist a manual drag-and-drop order (all tracks of the preset, in new order). */
    suspend fun saveOrder(presetId: Long, orderedTrackIds: List<Long>) = db.withTransaction {
        val hidden = dao.getRefs(presetId).associate { it.trackId to it.isHidden }
        dao.insertRefs(orderedTrackIds.mapIndexed { i, id ->
            PresetTrackCrossRef(presetId, id, i, hidden[id] ?: false)
        })
    }

    fun observeBlurredVideoIds() = dao.observeBlurredVideoIds()

    suspend fun setBlurByVideoId(videoId: String, blur: Boolean) = dao.setBlurByVideoId(videoId, blur)

    // ---- Keyframes ----

    fun keyframe(trackId: Long) = dao.observeKeyframe(trackId)

    suspend fun saveKeyframe(trackId: Long, k: TrackKeyframeEntity?) {
        if (k == null || (k.startMs == null && k.stopMs == null)) dao.deleteKeyframe(trackId)
        else dao.upsertKeyframe(k.copy(trackId = trackId))
    }

    // ---- Export / import ----

    suspend fun exportPlaylist(playlistId: String, includeSettings: Boolean = true): String {
        val pl = dao.getPlaylist(playlistId) ?: error("Playlist not found")
        val presets = if (includeSettings) dao.getPresets(playlistId).map { it to dao.getRefs(it.presetId) } else emptyList()
        return PlaylistShare.toJson(
            pl.playlistId, pl.title, pl.sourceUrl,
            dao.getTracks(playlistId), presets,
            if (includeSettings) dao.getKeyframes(playlistId) else emptyList(),
            includePresets = includeSettings, includeKeyframes = includeSettings,
        )
    }

    // ---- Duplicate detection across freshly imported playlists ----

    suspend fun findDuplicates(playlistIds: List<String>): List<DupGroup> {
        val copies = ArrayList<DupCopy>()
        for (pid in playlistIds.distinct()) {
            val title = dao.getPlaylist(pid)?.title ?: continue
            dao.getTracks(pid).forEach {
                copies += DupCopy(it.id, pid, title, it.title, it.channel, it.thumbnailUrl)
            }
        }
        return copies.groupBy { TitleNormalizer.key(it.title) }
            .filter { (k, v) -> k.isNotEmpty() && v.size > 1 }
            .map { (k, v) -> DupGroup(k, v) }
    }

    /** "Discarding" hides the track in every preset of its playlist (non-destructive, survives re-sync). */
    suspend fun discardTracks(trackIds: List<Long>, playlistOf: Map<Long, String>) = db.withTransaction {
        for (tid in trackIds) {
            val pid = playlistOf[tid] ?: continue
            dao.getPresets(pid).forEach { dao.setHidden(it.presetId, tid, true) }
        }
    }

    suspend fun importShared(text: String): ImportInfo {
        val sp = PlaylistShare.parse(text)
        return db.withTransaction {
            val now = System.currentTimeMillis()
            val id = sp.playlistId
            val existing = dao.getPlaylist(id)
            if (existing == null) {
                val order = (dao.maxPlaylistSortOrder() ?: -1) + 1
                dao.upsertPlaylist(PlaylistEntity(id, sp.title, sp.sourceUrl, now, order))
            }

            val before = dao.getTracks(id).associateBy { it.videoId }
            val missing = sp.tracks.filter { it.videoId !in before }
            dao.insertTracks(missing.map {
                TrackEntity(
                    playlistId = id, videoId = it.videoId, title = it.title, channel = it.channel,
                    durationSeconds = it.durationSeconds, thumbnailUrl = it.thumbnailUrl,
                    blurThumb = it.blurThumb,
                )
            })
            val byVideo = dao.getTracks(id).associateBy { it.videoId }
            val newTracks = missing.mapNotNull { byVideo[it.videoId] }

            sp.tracks.forEach { st ->
                val t = byVideo[st.videoId] ?: return@forEach
                if (st.blurThumb && !t.blurThumb) dao.setBlurByVideoId(st.videoId, true)
                st.keyframe?.let { dao.upsertKeyframe(it.copy(trackId = t.id)) }
            }

            val oldPresets = dao.getPresets(id)
            if (newTracks.isNotEmpty()) {
                for (p in oldPresets) {
                    val start = (dao.maxPosition(p.presetId) ?: -1) + 1
                    dao.insertRefs(newTracks.mapIndexed { i, t -> PresetTrackCrossRef(p.presetId, t.id, start + i) })
                }
            }

            val used = oldPresets.map { it.name.lowercase() }.toMutableSet()
            fun unique(base: String): String {
                var n = base; var i = 2
                while (n.lowercase() in used) { n = "$base ($i)"; i++ }
                used += n.lowercase(); return n
            }

            val presets = sp.presets.ifEmpty { listOf(SharedPreset("Original", sp.tracks.map { it.videoId to false })) }
            var added = 0
            for (sPreset in presets) {
                val pid = dao.insertPreset(PresetEntity(playlistId = id, name = unique(sPreset.name), createdAt = now))
                val listed = LinkedHashMap<Long, Boolean>()
                sPreset.entries.forEach { (v, hidden) -> byVideo[v]?.let { listed.putIfAbsent(it.id, hidden) } }
                var pos = 0
                val refs = ArrayList<PresetTrackCrossRef>()
                listed.forEach { (tid, h) -> refs += PresetTrackCrossRef(pid, tid, pos++, h) }
                byVideo.values.filter { it.id !in listed }.sortedBy { it.id }
                    .forEach { refs += PresetTrackCrossRef(pid, it.id, pos++, true) }
                dao.insertRefs(refs)
                added++
            }
            ImportInfo(id, sp.title, sp.tracks.size, added)
        }
    }

    suspend fun getBackupCounts(followingCount: Int): BackupCounts {
        val all = dao.getAllPlaylists()
        val normal = all.filter { it.playlistId != FAVOURITES_PLAYLIST_ID }
        var presetCount = 0
        var kfCount = 0
        for (pl in all) {
            presetCount += dao.getPresets(pl.playlistId).size
            val tracks = dao.getTracks(pl.playlistId)
            val kfs = dao.getKeyframes(pl.playlistId).map { it.trackId }.toSet()
            kfCount += tracks.count { it.blurThumb || it.id in kfs }
        }
        val favCount = dao.getTracks(FAVOURITES_PLAYLIST_ID).size
        return BackupCounts(
            playlists = normal.size,
            presets = presetCount,
            favourites = favCount,
            following = followingCount,
            keyframesAndBlurs = kfCount,
        )
    }

    suspend fun exportSelectiveBackup(
        selection: BackupSelection,
        followed: List<FollowedCreator>,
    ): String {
        val all = dao.getAllPlaylists()
        val normal = all.filter { it.playlistId != FAVOURITES_PLAYLIST_ID }
        val root = JSONObject()
        root.put("format", FullBackup.FORMAT)
        root.put("version", FullBackup.VERSION)
        root.put("exportedAt", System.currentTimeMillis())
        root.put(
            "includes",
            JSONObject()
                .put("playlists", selection.playlists)
                .put("presets", selection.presets)
                .put("favourites", selection.favourites)
                .put("following", selection.following)
                .put("keyframesAndBlurs", selection.keyframesAndBlurs)
        )

        if (selection.playlists) {
            val plArr = JSONArray()
            for (pl in normal) {
                val tracks = dao.getTracks(pl.playlistId)
                val presets = if (selection.presets) dao.getPresets(pl.playlistId).map { it to dao.getRefs(it.presetId) } else emptyList()
                val kfs = if (selection.keyframesAndBlurs) dao.getKeyframes(pl.playlistId) else emptyList()
                plArr.put(
                    FullBackup.encodePlaylistObject(
                        playlistId = pl.playlistId,
                        title = pl.title,
                        sourceUrl = pl.sourceUrl,
                        tracks = tracks,
                        presets = presets,
                        keyframes = kfs,
                        includePresets = selection.presets,
                        includeKeyframes = selection.keyframesAndBlurs,
                    )
                )
            }
            root.put("playlists", plArr)
        } else if (selection.presets) {
            val spArr = JSONArray()
            for (pl in normal) {
                val tracks = dao.getTracks(pl.playlistId)
                val idToVideo = tracks.associate { it.id to it.videoId }
                val presets = dao.getPresets(pl.playlistId)
                if (presets.isEmpty()) continue
                val pArr = JSONArray()
                for (preset in presets) {
                    val refs = dao.getRefs(preset.presetId)
                    val ord = JSONArray()
                    refs.sortedBy { it.position }.forEach { r ->
                        val v = idToVideo[r.trackId] ?: return@forEach
                        ord.put(JSONObject().put("videoId", v).put("hidden", r.isHidden))
                    }
                    pArr.put(JSONObject().put("name", preset.name).put("order", ord))
                }
                spArr.put(
                    JSONObject()
                        .put("playlistId", pl.playlistId)
                        .put("playlistTitle", pl.title)
                        .put("presets", pArr)
                )
            }
            root.put("standalonePresets", spArr)
        }

        if (selection.favourites) {
            val favPl = dao.getPlaylist(FAVOURITES_PLAYLIST_ID)
            val favTracks = dao.getTracks(FAVOURITES_PLAYLIST_ID)
            if (favTracks.isNotEmpty()) {
                val presets = if (selection.presets) dao.getPresets(FAVOURITES_PLAYLIST_ID).map { it to dao.getRefs(it.presetId) } else emptyList()
                val kfs = if (selection.keyframesAndBlurs) dao.getKeyframes(FAVOURITES_PLAYLIST_ID) else emptyList()
                root.put(
                    "favourites",
                    FullBackup.encodePlaylistObject(
                        playlistId = FAVOURITES_PLAYLIST_ID,
                        title = favPl?.title ?: "Favourites",
                        sourceUrl = "",
                        tracks = favTracks,
                        presets = presets,
                        keyframes = kfs,
                        includePresets = selection.presets,
                        includeKeyframes = selection.keyframesAndBlurs,
                    )
                )
            }
        }

        if (selection.following && followed.isNotEmpty()) {
            root.put("following", FullBackup.encodeFollowing(followed))
        }

        return root.toString(2)
    }

    suspend fun importSelectiveBackup(
        parsed: ParsedBackup,
        selection: BackupSelection,
        onImportFollowed: (List<FollowedCreator>) -> Int,
    ): SelectiveImportSummary {
        var playlistsImported = 0
        var tracksImported = 0
        var presetsImported = 0
        var favouritesImported = 0
        var keyframesImported = 0

        db.withTransaction {
            val now = System.currentTimeMillis()

            // 1. Playlists & tracks
            if (selection.playlists) {
                for (sp in parsed.playlists) {
                    val id = sp.playlistId
                    val existing = dao.getPlaylist(id)
                    if (existing == null) {
                        val order = (dao.maxPlaylistSortOrder() ?: -1) + 1
                        dao.upsertPlaylist(PlaylistEntity(id, sp.title, sp.sourceUrl, now, order))
                    }
                    playlistsImported++

                    val before = dao.getTracks(id).associateBy { it.videoId }
                    val missing = sp.tracks.filter { it.videoId !in before }
                    if (missing.isNotEmpty()) {
                        dao.insertTracks(missing.map {
                            TrackEntity(
                                playlistId = id,
                                videoId = it.videoId,
                                title = it.title,
                                channel = it.channel,
                                durationSeconds = it.durationSeconds,
                                thumbnailUrl = it.thumbnailUrl,
                                blurThumb = selection.keyframesAndBlurs && it.blurThumb,
                            )
                        })
                        tracksImported += missing.size
                    }
                    val byVideo = dao.getTracks(id).associateBy { it.videoId }
                    val newTracks = missing.mapNotNull { byVideo[it.videoId] }
                    val oldPresets = dao.getPresets(id)
                    if (newTracks.isNotEmpty() && oldPresets.isNotEmpty()) {
                        for (p in oldPresets) {
                            val start = (dao.maxPosition(p.presetId) ?: -1) + 1
                            dao.insertRefs(newTracks.mapIndexed { i, t -> PresetTrackCrossRef(p.presetId, t.id, start + i) })
                        }
                    } else if (oldPresets.isEmpty() && (!selection.presets || sp.presets.isEmpty())) {
                        val pid = dao.insertPreset(PresetEntity(playlistId = id, name = "Original", createdAt = now))
                        val refs = sp.tracks.mapNotNull { byVideo[it.videoId] }.mapIndexed { i, t ->
                            PresetTrackCrossRef(pid, t.id, i, false)
                        }
                        dao.insertRefs(refs)
                    }
                }
            }

            // 2. Presets (for imported or already-existing playlists)
            if (selection.presets) {
                suspend fun applyPresetsToPlaylist(playlistId: String, presets: List<SharedPreset>) {
                    if (dao.getPlaylist(playlistId) == null || presets.isEmpty()) return
                    val byVideo = dao.getTracks(playlistId).associateBy { it.videoId }
                    if (byVideo.isEmpty()) return
                    val oldPresets = dao.getPresets(playlistId)
                    val used = oldPresets.map { it.name.lowercase() }.toMutableSet()
                    fun unique(base: String): String {
                        var n = base; var i = 2
                        while (n.lowercase() in used) { n = "$base ($i)"; i++ }
                        used += n.lowercase(); return n
                    }
                    for (sPreset in presets) {
                        val pid = dao.insertPreset(PresetEntity(playlistId = playlistId, name = unique(sPreset.name), createdAt = now))
                        val listed = LinkedHashMap<Long, Boolean>()
                        sPreset.entries.forEach { (v, hidden) -> byVideo[v]?.let { listed.putIfAbsent(it.id, hidden) } }
                        var pos = 0
                        val refs = ArrayList<PresetTrackCrossRef>()
                        listed.forEach { (tid, h) -> refs += PresetTrackCrossRef(pid, tid, pos++, h) }
                        byVideo.values.filter { it.id !in listed }.sortedBy { it.id }
                            .forEach { refs += PresetTrackCrossRef(pid, it.id, pos++, true) }
                        dao.insertRefs(refs)
                        presetsImported++
                    }
                }
                for (sp in parsed.playlists) {
                    applyPresetsToPlaylist(sp.playlistId, sp.presets)
                }
                for (sp in parsed.standalonePresets) {
                    applyPresetsToPlaylist(sp.playlistId, sp.presets)
                }
            }

            // 3. Favourites
            if (selection.favourites && parsed.favourites != null) {
                val fav = parsed.favourites
                if (dao.getPlaylist(FAVOURITES_PLAYLIST_ID) == null) {
                    dao.upsertPlaylist(PlaylistEntity(FAVOURITES_PLAYLIST_ID, "Favourites", "", now, sortOrder = -1))
                    dao.insertPreset(PresetEntity(playlistId = FAVOURITES_PLAYLIST_ID, name = "Original", createdAt = now))
                } else if (dao.getPresets(FAVOURITES_PLAYLIST_ID).isEmpty()) {
                    dao.insertPreset(PresetEntity(playlistId = FAVOURITES_PLAYLIST_ID, name = "Original", createdAt = now))
                }
                val before = dao.getTracks(FAVOURITES_PLAYLIST_ID).associateBy { it.videoId }
                val missing = fav.tracks.filter { it.videoId !in before }
                if (missing.isNotEmpty()) {
                    dao.insertTracks(missing.map {
                        TrackEntity(
                            playlistId = FAVOURITES_PLAYLIST_ID,
                            videoId = it.videoId,
                            title = it.title,
                            channel = it.channel,
                            durationSeconds = it.durationSeconds,
                            thumbnailUrl = it.thumbnailUrl,
                            blurThumb = selection.keyframesAndBlurs && it.blurThumb,
                        )
                    })
                    val byVideo = dao.getTracks(FAVOURITES_PLAYLIST_ID).associateBy { it.videoId }
                    val newTracks = missing.mapNotNull { byVideo[it.videoId] }
                    for (p in dao.getPresets(FAVOURITES_PLAYLIST_ID)) {
                        val start = (dao.maxPosition(p.presetId) ?: -1) + 1
                        dao.insertRefs(newTracks.mapIndexed { i, t -> PresetTrackCrossRef(p.presetId, t.id, start + i) })
                    }
                    favouritesImported += missing.size
                }
            }

            // 4. Keyframes & thumbnail blurs
            if (selection.keyframesAndBlurs) {
                val allSources = parsed.playlists + listOfNotNull(parsed.favourites)
                for (sp in allSources) {
                    val byVideo = dao.getTracks(sp.playlistId).associateBy { it.videoId }
                    if (byVideo.isEmpty()) continue
                    for (st in sp.tracks) {
                        val t = byVideo[st.videoId] ?: continue
                        if (st.blurThumb && !t.blurThumb) {
                            dao.setBlurByVideoId(st.videoId, true)
                            keyframesImported++
                        }
                        if (st.keyframe != null) {
                            dao.upsertKeyframe(st.keyframe.copy(trackId = t.id))
                            keyframesImported++
                        }
                    }
                }
            }
        }

        // 5. Following creators
        val followingImported = if (selection.following && parsed.following.isNotEmpty()) {
            onImportFollowed(parsed.following)
        } else {
            0
        }

        return SelectiveImportSummary(
            playlistsImported = playlistsImported,
            tracksImported = tracksImported,
            presetsImported = presetsImported,
            favouritesImported = favouritesImported,
            followingImported = followingImported,
            keyframesImported = keyframesImported,
        )
    }

    // ---- Script reordering ----

    suspend fun applyCommand(playlistId: String, activePresetId: Long, cmd: ReorderCommand): ApplyResult =
        db.withTransaction {
            val tracks = dao.getTracks(playlistId)
            val byVideo = tracks.associateBy { it.videoId }
            val presets = dao.getPresets(playlistId)

            val target = cmd.presetName?.let { n -> presets.firstOrNull { it.name.equals(n, ignoreCase = true) } }
            val targetId: Long
            val targetName: String
            // Baseline = what the target currently looks like (or the active preset for a new one)
            val baseRefs: List<PresetTrackCrossRef>
            if (target != null) {
                targetId = target.presetId; targetName = target.name
                baseRefs = dao.getRefs(targetId)
            } else if (cmd.presetName != null) {
                targetName = cmd.presetName
                targetId = dao.insertPreset(PresetEntity(playlistId = playlistId, name = targetName, createdAt = System.currentTimeMillis()))
                baseRefs = dao.getRefs(activePresetId)
            } else {
                targetId = activePresetId
                targetName = presets.firstOrNull { it.presetId == activePresetId }?.name ?: "Preset"
                baseRefs = dao.getRefs(targetId)
            }

            val unknown = ArrayList<String>()
            val listedIds = LinkedHashSet<Long>()
            for (v in cmd.order) {
                val t = byVideo[v]
                if (t == null) unknown += v else listedIds += t.id
            }
            val baseByTrack = baseRefs.associateBy { it.trackId }
            val hideIds = cmd.hide.mapNotNull { v -> byVideo[v]?.id.also { if (it == null) unknown += v } }.toSet()
            val showIds = cmd.show.mapNotNull { v -> byVideo[v]?.id.also { if (it == null) unknown += v } }.toSet()
            // Without an "order", the current order is kept as-is.
            val rest = tracks.map { it.id }.filter { it !in listedIds }
                .sortedBy { baseByTrack[it]?.position ?: Int.MAX_VALUE }

            val refs = ArrayList<PresetTrackCrossRef>()
            var pos = 0
            var hidden = 0
            fun hiddenFor(id: Long, unlisted: Boolean): Boolean {
                val base = if (unlisted) {
                    if (cmd.dropUnlisted && listedIds.isNotEmpty()) true else baseByTrack[id]?.isHidden ?: false
                } else false
                return when (id) {
                    in hideIds -> true
                    in showIds -> false
                    else -> base
                }
            }
            listedIds.forEach {
                val h = hiddenFor(it, false); if (h) hidden++
                refs += PresetTrackCrossRef(targetId, it, pos++, h)
            }
            rest.forEach {
                val h = hiddenFor(it, true); if (h) hidden++
                refs += PresetTrackCrossRef(targetId, it, pos++, h)
            }
            dao.deleteRefs(targetId)
            dao.insertRefs(refs)
            ApplyResult(targetId, targetName, listedIds.size, hidden, unknown)
        }
}
