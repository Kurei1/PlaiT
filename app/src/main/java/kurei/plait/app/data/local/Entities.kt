package kurei.plait.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val playlistId: String,
    val title: String,
    val sourceUrl: String,
    val lastSyncedAt: Long,
    val sortOrder: Int = 0,
    val customCoverUri: String? = null,
)

@Entity(
    tableName = "tracks",
    foreignKeys = [ForeignKey(
        entity = PlaylistEntity::class,
        parentColumns = ["playlistId"],
        childColumns = ["playlistId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("playlistId"), Index(value = ["playlistId", "videoId"], unique = true)],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: String,
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
    val blurThumb: Boolean = false,
    val localUri: String? = null,
    val sizeBytes: Long = 0L,
)

@Entity(tableName = "downloaded_tracks")
data class DownloadedTrackEntity(
    @PrimaryKey val videoId: String,
    val localPath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val downloadedAt: Long,
)

@Entity(
    tableName = "presets",
    foreignKeys = [ForeignKey(
        entity = PlaylistEntity::class,
        parentColumns = ["playlistId"],
        childColumns = ["playlistId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("playlistId")],
)
data class PresetEntity(
    @PrimaryKey(autoGenerate = true) val presetId: Long = 0,
    val playlistId: String,
    val name: String,
    val createdAt: Long,
)

/**
 * Per-track playback keyframes. [startMs] = where playback begins (optionally fading in
 * from [startDb] to 0 dB over [startFadeMs]); [stopMs] = where playback ends
 * (optionally fading out, finishing exactly at [stopMs]). Null = keyframe not set.
 */
@Entity(
    tableName = "track_keyframes",
    foreignKeys = [ForeignKey(
        entity = TrackEntity::class,
        parentColumns = ["id"],
        childColumns = ["trackId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class TrackKeyframeEntity(
    @PrimaryKey val trackId: Long,
    val startMs: Long?,
    val startFadeEnabled: Boolean,
    val startFadeMs: Long,
    val startDb: Int,
    val stopMs: Long?,
    val stopFadeEnabled: Boolean,
    val stopFadeMs: Long,
)

@Entity(
    tableName = "preset_tracks",
    primaryKeys = ["presetId", "trackId"],
    foreignKeys = [
        ForeignKey(
            entity = PresetEntity::class,
            parentColumns = ["presetId"],
            childColumns = ["presetId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("trackId")],
)
data class PresetTrackCrossRef(
    val presetId: Long,
    val trackId: Long,
    val position: Int,
    val isHidden: Boolean = false,
)
