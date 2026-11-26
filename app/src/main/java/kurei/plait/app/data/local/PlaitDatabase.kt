package kurei.plait.app.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class PlaylistSummary(
    @Embedded val playlist: PlaylistEntity,
    val trackCount: Int,
    val coverUrl: String?,
)

data class PresetTrackRow(
    @Embedded val track: TrackEntity,
    val position: Int,
    val isHidden: Boolean,
)

data class TrackSearchHit(
    @Embedded val track: TrackEntity,
    val playlistTitle: String,
)

data class TrackPlaylistEntry(
    val playlistId: String,
    val playlistTitle: String,
    val trackId: Long,
)

data class LibraryCreatorRow(
    val name: String,
    val sampleVideoId: String,
)

@Dao
interface PlaitDao {
    @Query(
        """SELECT p.*, 
        (SELECT COUNT(*) FROM tracks t WHERE t.playlistId = p.playlistId) AS trackCount,
        COALESCE(
            NULLIF(p.customCoverUri, ''),
            (SELECT thumbnailUrl FROM tracks t WHERE t.playlistId = p.playlistId ORDER BY t.id LIMIT 1)
        ) AS coverUrl
        FROM playlists p ORDER BY p.sortOrder ASC, p.title COLLATE NOCASE"""
    )
    fun observePlaylistSummaries(): Flow<List<PlaylistSummary>>

    @Query("UPDATE playlists SET title = :title, customCoverUri = :customCoverUri WHERE playlistId = :id")
    suspend fun updatePlaylistMeta(id: String, title: String, customCoverUri: String?)

    @Query("SELECT MAX(sortOrder) FROM playlists")
    suspend fun maxPlaylistSortOrder(): Int?

    @Query("UPDATE playlists SET sortOrder = :order WHERE playlistId = :id")
    suspend fun setPlaylistOrder(id: String, order: Int)

    @Query("SELECT playlistId FROM tracks WHERE videoId = :videoId")
    fun observePlaylistsContaining(videoId: String): Flow<List<String>>

    @Query("SELECT videoId FROM tracks WHERE playlistId = 'plait_favourites'")
    fun observeFavouriteVideoIds(): Flow<List<String>>

    @Query("DELETE FROM tracks WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun deleteTrackFromPlaylist(playlistId: String, videoId: String)

    @Query("SELECT DISTINCT videoId FROM tracks WHERE blurThumb = 1")
    fun observeBlurredVideoIds(): Flow<List<String>>

    @Query("SELECT channel AS name, MAX(videoId) AS sampleVideoId FROM tracks WHERE channel IS NOT NULL AND channel != '' GROUP BY channel ORDER BY MAX(id) DESC LIMIT 500")
    fun observeLibraryCreators(): Flow<List<LibraryCreatorRow>>

    @Query("UPDATE tracks SET blurThumb = :blur WHERE videoId = :videoId")
    suspend fun setBlurByVideoId(videoId: String, blur: Boolean)

    @Query("SELECT * FROM tracks WHERE videoId = :videoId LIMIT 1")
    suspend fun getTrackByVideoId(videoId: String): TrackEntity?

    @Query("SELECT videoId FROM tracks WHERE channel = :channel COLLATE NOCASE AND videoId LIKE 'sc_%' LIMIT 1")
    suspend fun findSoundCloudTrackIdForChannel(channel: String): String?

    @Query(
        """SELECT t.*, p.title AS playlistTitle
        FROM tracks t
        INNER JOIN playlists p ON p.playlistId = t.playlistId
        WHERE t.title LIKE '%' || :query || '%' OR t.channel LIKE '%' || :query || '%'
        ORDER BY CASE WHEN p.playlistId = 'plait_favourites' THEN 1 ELSE 0 END, p.sortOrder ASC, t.id ASC
        LIMIT 80"""
    )
    fun searchTracks(query: String): Flow<List<TrackSearchHit>>

    @Query(
        """SELECT t.playlistId AS playlistId, p.title AS playlistTitle, t.id AS trackId
        FROM tracks t
        INNER JOIN playlists p ON p.playlistId = t.playlistId
        WHERE t.videoId = :videoId
        ORDER BY CASE WHEN p.playlistId = 'plait_favourites' THEN 1 ELSE 0 END, p.sortOrder ASC, t.id ASC"""
    )
    suspend fun getPlaylistsForVideoId(videoId: String): List<TrackPlaylistEntry>

    @Query("UPDATE tracks SET sizeBytes = :sizeBytes WHERE videoId = :videoId")
    suspend fun setTrackSize(videoId: String, sizeBytes: Long)

    // Downloads & Offline
    @Query("SELECT videoId FROM downloaded_tracks")
    fun observeDownloadedVideoIds(): Flow<List<String>>

    @Query("SELECT videoId FROM downloaded_tracks")
    suspend fun getAllDownloadedVideoIds(): List<String>

    @Query("SELECT DISTINCT thumbnailUrl FROM tracks WHERE thumbnailUrl IS NOT NULL AND thumbnailUrl != ''")
    suspend fun getAllThumbnailUrls(): List<String>

    @Query("SELECT * FROM downloaded_tracks WHERE videoId = :videoId")
    suspend fun getDownloaded(videoId: String): DownloadedTrackEntity?

    @Upsert
    suspend fun upsertDownloaded(d: DownloadedTrackEntity)

    @Query("DELETE FROM downloaded_tracks WHERE videoId = :videoId")
    suspend fun deleteDownloaded(videoId: String)

    @Query(
        """SELECT p.*,
        (SELECT COUNT(*) FROM tracks t WHERE t.playlistId = p.playlistId
            AND (t.localUri IS NOT NULL OR t.videoId IN (SELECT videoId FROM downloaded_tracks))) AS trackCount,
        COALESCE(
            NULLIF(p.customCoverUri, ''),
            (SELECT thumbnailUrl FROM tracks t WHERE t.playlistId = p.playlistId
                AND (t.localUri IS NOT NULL OR t.videoId IN (SELECT videoId FROM downloaded_tracks))
                AND t.thumbnailUrl IS NOT NULL ORDER BY t.id LIMIT 1),
            (SELECT thumbnailUrl FROM tracks t WHERE t.playlistId = p.playlistId ORDER BY t.id LIMIT 1)
        ) AS coverUrl
        FROM playlists p
        WHERE EXISTS (
            SELECT 1 FROM tracks t WHERE t.playlistId = p.playlistId
            AND (t.localUri IS NOT NULL OR t.videoId IN (SELECT videoId FROM downloaded_tracks))
        )
        ORDER BY p.sortOrder ASC, p.title COLLATE NOCASE"""
    )
    fun observeOfflinePlaylistSummaries(): Flow<List<PlaylistSummary>>

    @Query("SELECT * FROM playlists WHERE playlistId = :id")
    suspend fun getPlaylist(id: String): PlaylistEntity?

    @Query("SELECT * FROM playlists ORDER BY sortOrder ASC")
    suspend fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE playlistId = :id")
    fun observePlaylist(id: String): Flow<PlaylistEntity?>

    @Upsert
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE playlistId = :id")
    suspend fun deletePlaylist(id: String)

    // Tracks
    @Query("SELECT * FROM tracks WHERE playlistId = :playlistId ORDER BY id")
    suspend fun getTracks(playlistId: String): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTracks(tracks: List<TrackEntity>): List<Long>

    @Update
    suspend fun updateTracks(tracks: List<TrackEntity>)

    // Presets
    @Query("SELECT * FROM presets WHERE playlistId = :playlistId ORDER BY presetId")
    fun observePresets(playlistId: String): Flow<List<PresetEntity>>

    @Query("SELECT * FROM presets WHERE playlistId = :playlistId ORDER BY presetId")
    suspend fun getPresets(playlistId: String): List<PresetEntity>

    @Insert
    suspend fun insertPreset(preset: PresetEntity): Long

    @Query("UPDATE presets SET name = :name WHERE presetId = :presetId")
    suspend fun renamePreset(presetId: Long, name: String)

    @Query("DELETE FROM presets WHERE presetId = :presetId")
    suspend fun deletePreset(presetId: Long)

    // Cross refs
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRefs(refs: List<PresetTrackCrossRef>)

    @Query("DELETE FROM preset_tracks WHERE presetId = :presetId")
    suspend fun deleteRefs(presetId: Long)

    @Query("SELECT * FROM preset_tracks WHERE presetId = :presetId ORDER BY position")
    suspend fun getRefs(presetId: Long): List<PresetTrackCrossRef>

    @Query("SELECT MAX(position) FROM preset_tracks WHERE presetId = :presetId")
    suspend fun maxPosition(presetId: Long): Int?

    @Query("UPDATE preset_tracks SET isHidden = :hidden WHERE presetId = :presetId AND trackId = :trackId")
    suspend fun setHidden(presetId: Long, trackId: Long, hidden: Boolean)

    // Keyframes
    @Query("SELECT * FROM track_keyframes WHERE trackId = :trackId")
    fun observeKeyframe(trackId: Long): Flow<TrackKeyframeEntity?>

    @Upsert
    suspend fun upsertKeyframe(k: TrackKeyframeEntity)

    @Query("DELETE FROM track_keyframes WHERE trackId = :trackId")
    suspend fun deleteKeyframe(trackId: Long)

    @Query(
        """SELECT k.* FROM track_keyframes k INNER JOIN tracks t ON t.id = k.trackId
        WHERE t.playlistId = :playlistId"""
    )
    suspend fun getKeyframes(playlistId: String): List<TrackKeyframeEntity>

    @Query(
        """SELECT t.*, c.position AS position, c.isHidden AS isHidden
        FROM tracks t INNER JOIN preset_tracks c ON c.trackId = t.id
        WHERE c.presetId = :presetId ORDER BY c.position"""
    )
    fun observeRows(presetId: Long): Flow<List<PresetTrackRow>>
}

@Database(
    entities = [
        PlaylistEntity::class, TrackEntity::class, PresetEntity::class,
        PresetTrackCrossRef::class, TrackKeyframeEntity::class, DownloadedTrackEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class PlaitDatabase : RoomDatabase() {
    abstract fun dao(): PlaitDao

    companion object {
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `track_keyframes` (`trackId` INTEGER NOT NULL, " +
                        "`startMs` INTEGER, `startFadeEnabled` INTEGER NOT NULL, `startFadeMs` INTEGER NOT NULL, " +
                        "`startDb` INTEGER NOT NULL, `stopMs` INTEGER, `stopFadeEnabled` INTEGER NOT NULL, " +
                        "`stopFadeMs` INTEGER NOT NULL, PRIMARY KEY(`trackId`), " +
                        "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
            }
        }
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `playlists` ADD COLUMN `sortOrder` INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `blurThumb` INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `localUri` TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `downloaded_tracks` (`videoId` TEXT NOT NULL, " +
                        "`localPath` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
                        "`downloadedAt` INTEGER NOT NULL, PRIMARY KEY(`videoId`))"
                )
            }
        }
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `sizeBytes` INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `playlists` ADD COLUMN `customCoverUri` TEXT")
            }
        }
    }
}
