package kurei.plait.app.data.remote

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kurei.plait.app.data.local.DownloadedTrackEntity
import kurei.plait.app.data.local.PlaitDao
import kurei.plait.app.data.local.TrackEntity
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class DownloadPhase { READY, RUNNING, PAUSED, DONE }
enum class ItemStatus { QUEUED, SKIPPED, RESOLVING, DOWNLOADING, PAUSED, DONE, FAILED }

data class DownloadItem(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String? = null,
    val status: ItemStatus = ItemStatus.QUEUED,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L,
    val error: String? = null,
)

data class DownloadSession(
    val title: String,
    val phase: DownloadPhase,
    val items: List<DownloadItem>,
    val calculatingSize: Boolean = false,
    val speedBytesPerSec: Long = 0L,
    val minimized: Boolean = false,
) {
    val activeCount: Int get() = items.count { it.status != ItemStatus.SKIPPED }
    val doneCount: Int get() = items.count { it.status == ItemStatus.DONE }
    val failedCount: Int get() = items.count { it.status == ItemStatus.FAILED }
    val totalDownloadedBytes: Long get() = items.filter { it.status != ItemStatus.SKIPPED }.sumOf { it.bytesRead }
    val totalKnownBytes: Long get() = items.filter { it.status != ItemStatus.SKIPPED }.sumOf { maxOf(it.totalBytes, it.bytesRead) }
    val progressFraction: Float
        get() {
            val active = items.filter { it.status != ItemStatus.SKIPPED }
            if (active.isEmpty()) return 0f
            val allSizesKnown = active.all { it.totalBytes > 0L || it.status == ItemStatus.DONE }
            if (allSizesKnown && totalKnownBytes > 0L) {
                return (totalDownloadedBytes.toFloat() / totalKnownBytes).coerceIn(0f, 1f)
            }
            val sumProgress = active.sumOf { item ->
                when {
                    item.status == ItemStatus.DONE -> 1.0
                    item.totalBytes > 0L && item.bytesRead > 0L ->
                        (item.bytesRead.toDouble() / item.totalBytes).coerceIn(0.0, 1.0)
                    else -> 0.0
                }
            }
            return (sumProgress / active.size).toFloat().coerceIn(0f, 1f)
        }
}

/**
 * Downloads highest-bitrate native YouTube audio streams (m4a/webm) with Start, Pause,
 * Resume (via HTTP Range on .part files), and Cancel.
 */
class TrackDownloader(
    private val context: Context,
    private val dao: PlaitDao,
    private val settings: kurei.plait.app.data.AppSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client: OkHttpClient = PlaitNetwork.client.newBuilder()
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .build()

    private data class CachedStreams(val streams: List<AudioStream>, val expiresAtMs: Long)
    private val resolvedCache = ConcurrentHashMap<String, CachedStreams>()

    private val _session = MutableStateFlow<DownloadSession?>(null)
    val session = _session.asStateFlow()

    private var job: Job? = null
    private var sizeJob: Job? = null
    @Volatile private var paused = false

    private val offlineDir: File
        get() = File(context.filesDir, "offline").apply { mkdirs() }

    init {
        // Whenever connected, cache any missing track/playlist thumbnails locally for offline mode
        scope.launch {
            settings.isOnline.collect { online ->
                if (!online) return@collect
                runCatching {
                    // Prioritize downloaded tracks first, then all remaining playlist/track banners
                    val dlIds = dao.getAllDownloadedVideoIds()
                    for (vid in dlIds) {
                        if (!settings.hasInternet()) break
                        val thumb = dao.getTrackByVideoId(vid)?.thumbnailUrl
                        ThumbCache.downloadAndCache(context, client, thumb)
                    }
                    val allThumbs = dao.getAllThumbnailUrls()
                    for (url in allThumbs) {
                        if (!settings.hasInternet()) break
                        ThumbCache.downloadAndCache(context, client, url)
                    }
                }
            }
        }
    }

    fun prefetchSizes(videoIds: List<String>) {
        if (settings.pauseBackgroundSync()) return
        val ids = videoIds.filter { !it.startsWith("local_") }.distinct()
        if (ids.isEmpty()) return
        scope.launch {
            for (vid in ids) {
                if (settings.pauseBackgroundSync() || settings.isLimitBlocked()) break
                val track = dao.getTrackByVideoId(vid)
                if (!settings.useCacheOnlyImages()) {
                    ThumbCache.downloadAndCache(context, PlaitNetwork.imageClient, track?.thumbnailUrl)
                }
                val cur = track?.sizeBytes ?: 0L
                if (cur > 0L) continue
                runCatching { fetchAndStoreSize(vid) }
            }
        }
    }

    private fun existsDownloaded(localPath: String): Boolean =
        if (localPath.startsWith("content://")) {
            runCatching { DocumentFile.fromSingleUri(context, Uri.parse(localPath))?.exists() == true }.getOrDefault(false)
        } else {
            File(localPath).exists()
        }

    suspend fun deleteDownloadedTracks(videoIds: Collection<String>): Int =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            var removed = 0
            for (vid in videoIds.distinct()) {
                val dl = dao.getDownloaded(vid)
                if (dl != null) {
                    if (dl.localPath.startsWith("content://")) {
                        runCatching { DocumentFile.fromSingleUri(context, Uri.parse(dl.localPath))?.delete() }
                    } else {
                        runCatching { File(dl.localPath).delete() }
                    }
                    dao.deleteDownloaded(vid)
                    removed++
                }
                resolvedCache.remove(vid)
                offlineDir.listFiles()
                    ?.filter { it.name.startsWith("$vid.") && (it.name.endsWith(".part") || it.name.endsWith(".chunks")) }
                    ?.forEach { it.delete() }
            }
            removed
        }

    private fun fetchAndStoreSize(videoId: String): Long {
        val existing = kotlinx.coroutines.runBlocking { dao.getDownloaded(videoId) }
        if (existing != null && existsDownloaded(existing.localPath)) {
            kotlinx.coroutines.runBlocking { dao.setTrackSize(videoId, existing.sizeBytes) }
            return existing.sizeBytes
        }
        val stream = resolveBestAudio(videoId)
        val isHls = stream.deliveryMethod == DeliveryMethod.HLS || stream.content.contains(".m3u8", ignoreCase = true)
        if (isHls) return -1L
        var len = stream.itagItem?.contentLength ?: -1L
        if (len <= 0L) {
            val head = Request.Builder()
                .url(stream.content)
                .head()
                .addHeader("User-Agent", OkHttpDownloader.USER_AGENT)
                .build()
            client.newCall(head).execute().use { r ->
                len = r.header("Content-Length")?.toLongOrNull() ?: 0L
            }
        }
        if (len > 0L) kotlinx.coroutines.runBlocking { dao.setTrackSize(videoId, len) }
        return len
    }

    fun prepare(title: String, tracks: List<TrackEntity>) {
        if (tracks.isEmpty()) return
        job?.cancel()
        sizeJob?.cancel()
        paused = false
        val unique = tracks.filter { !it.videoId.startsWith("local_") }.distinctBy { it.videoId }
        if (unique.isEmpty()) return
        val needsCalc = unique.any { it.sizeBytes <= 0L }
        _session.value = DownloadSession(
            title = title,
            phase = DownloadPhase.READY,
            items = unique.map {
                DownloadItem(
                    videoId = it.videoId,
                    title = it.title,
                    channel = it.channel,
                    thumbnailUrl = it.thumbnailUrl,
                    totalBytes = it.sizeBytes,
                )
            },
            calculatingSize = needsCalc,
        )
        if (!needsCalc) return
        sizeJob = scope.launch {
            for ((idx, t) in unique.withIndex()) {
                ensureActive()
                if (t.sizeBytes > 0L) continue
                runCatching {
                    val len = fetchAndStoreSize(t.videoId)
                    if (len > 0L) updateItem(idx) { it.copy(totalBytes = len) }
                }
            }
            _session.value = _session.value?.copy(calculatingSize = false)
        }
    }

    fun toggleSkip(videoId: String) {
        val cur = _session.value ?: return
        _session.value = cur.copy(
            items = cur.items.map {
                if (it.videoId != videoId) it
                else when (it.status) {
                    ItemStatus.QUEUED -> it.copy(status = ItemStatus.SKIPPED)
                    ItemStatus.SKIPPED -> it.copy(status = ItemStatus.QUEUED)
                    else -> it
                }
            },
        )
    }

    fun skipSelected(videoIds: Set<String>) {
        if (videoIds.isEmpty()) return
        val cur = _session.value ?: return
        _session.value = cur.copy(
            items = cur.items.map {
                if (it.videoId in videoIds && (it.status == ItemStatus.QUEUED || it.status == ItemStatus.PAUSED || it.status == ItemStatus.FAILED)) {
                    it.copy(status = ItemStatus.SKIPPED, error = null)
                } else it
            },
        )
    }

    fun reorderQueued(fromVideoId: String, toVideoId: String) {
        if (fromVideoId == toVideoId) return
        val cur = _session.value ?: return
        val list = cur.items.toMutableList()
        val fromIdx = list.indexOfFirst { it.videoId == fromVideoId }
        val toIdx = list.indexOfFirst { it.videoId == toVideoId }
        if (fromIdx < 0 || toIdx < 0) return
        if (list[fromIdx].status != ItemStatus.QUEUED || list[toIdx].status != ItemStatus.QUEUED) return
        list.add(toIdx, list.removeAt(fromIdx))
        _session.value = cur.copy(items = list)
    }

    fun retryFailed(videoId: String? = null) {
        val cur = _session.value ?: return
        val retriedIds = mutableListOf<String>()
        val updated = cur.items.map {
            if (it.status == ItemStatus.FAILED && (videoId == null || it.videoId == videoId)) {
                retriedIds += it.videoId
                it.copy(status = ItemStatus.QUEUED, bytesRead = 0L, error = null)
            } else it
        }
        if (retriedIds.isEmpty()) return
        for (id in retriedIds) {
            resolvedCache.remove(id)
            offlineDir.listFiles()
                ?.filter { it.name.startsWith("$id.") && (it.name.endsWith(".part") || it.name.endsWith(".chunks")) }
                ?.forEach { it.delete() }
        }
        val shouldStart = cur.phase == DownloadPhase.DONE || cur.phase == DownloadPhase.PAUSED || cur.phase == DownloadPhase.RUNNING
        if (shouldStart) {
            paused = false
            _session.value = cur.copy(phase = DownloadPhase.RUNNING, items = updated)
            if (cur.phase != DownloadPhase.RUNNING || job?.isActive != true) launchLoop()
        } else {
            _session.value = cur.copy(items = updated)
        }
    }

    fun minimize() {
        _session.value = _session.value?.copy(minimized = true)
    }

    fun expand() {
        _session.value = _session.value?.copy(minimized = false)
    }

    /**
     * Adds [tracks] to the download queue without auto-starting if not already running.
     * When [openDialog] is true, ensures the download window is expanded so the user can review/start.
     */
    fun enqueueTracks(title: String, tracks: List<TrackEntity>, openDialog: Boolean = false) {
        val unique = tracks.filter { !it.videoId.startsWith("local_") }.distinctBy { it.videoId }
        if (unique.isEmpty()) return
        val cur = _session.value
        if (cur == null) {
            job?.cancel()
            sizeJob?.cancel()
            paused = false
            val needsCalc = unique.any { it.sizeBytes <= 0L }
            _session.value = DownloadSession(
                title = title,
                phase = DownloadPhase.READY,
                items = unique.map {
                    DownloadItem(
                        videoId = it.videoId,
                        title = it.title,
                        channel = it.channel,
                        thumbnailUrl = it.thumbnailUrl,
                        totalBytes = it.sizeBytes,
                    )
                },
                calculatingSize = needsCalc,
                minimized = !openDialog,
            )
            if (needsCalc) {
                sizeJob = scope.launch {
                    for (t in unique) {
                        ensureActive()
                        if (t.sizeBytes > 0L) continue
                        runCatching {
                            val len = fetchAndStoreSize(t.videoId)
                            if (len > 0L) updateItem(t.videoId) { it.copy(totalBytes = len) }
                        }
                    }
                    _session.value = _session.value?.copy(calculatingSize = false)
                }
            }
            return
        }

        val existingIds = cur.items.map { it.videoId }.toSet()
        val updatedExisting = cur.items.map { item ->
            if (unique.any { it.videoId == item.videoId } && (item.status == ItemStatus.SKIPPED || item.status == ItemStatus.FAILED)) {
                item.copy(status = ItemStatus.QUEUED, error = null)
            } else item
        }
        val toAdd = unique.filter { it.videoId !in existingIds }.map {
            DownloadItem(
                videoId = it.videoId,
                title = it.title,
                channel = it.channel,
                thumbnailUrl = it.thumbnailUrl,
                totalBytes = it.sizeBytes,
            )
        }
        val nextItems = updatedExisting + toAdd
        val nextPhase = if (cur.phase == DownloadPhase.DONE) DownloadPhase.READY else cur.phase
        _session.value = cur.copy(
            phase = nextPhase,
            items = nextItems,
            minimized = if (openDialog) false else cur.minimized,
        )
        val needSizes = toAdd.filter { it.totalBytes <= 0L }
        if (needSizes.isNotEmpty()) {
            scope.launch {
                for (item in needSizes) {
                    runCatching {
                        val len = fetchAndStoreSize(item.videoId)
                        if (len > 0L) updateItem(item.videoId) { it.copy(totalBytes = len) }
                    }
                }
            }
        }
    }

    fun start() {
        val cur = _session.value ?: return
        if (cur.phase == DownloadPhase.RUNNING) return
        paused = false
        _session.value = cur.copy(phase = DownloadPhase.RUNNING)
        launchLoop()
    }

    fun pause() {
        paused = true
        job?.cancel()
        job = null
        _session.value = _session.value?.let { s ->
            s.copy(
                phase = DownloadPhase.PAUSED,
                speedBytesPerSec = 0L,
                items = s.items.map {
                    if (it.status == ItemStatus.RESOLVING || it.status == ItemStatus.DOWNLOADING)
                        it.copy(status = ItemStatus.PAUSED)
                    else it
                },
            )
        }
    }

    fun resume() {
        val cur = _session.value ?: return
        if (cur.phase != DownloadPhase.PAUSED) return
        paused = false
        _session.value = cur.copy(
            phase = DownloadPhase.RUNNING,
            items = cur.items.map {
                if (it.status == ItemStatus.PAUSED || it.status == ItemStatus.FAILED)
                    it.copy(status = ItemStatus.QUEUED, error = null)
                else it
            },
        )
        launchLoop()
    }

    fun cancel() {
        paused = true
        sizeJob?.cancel()
        sizeJob = null
        job?.cancel()
        job = null
        offlineDir.listFiles()?.filter { it.name.endsWith(".part") || it.name.endsWith(".chunks") }?.forEach { it.delete() }
        _session.value = null
    }

    fun dismiss() {
        if (_session.value?.phase != DownloadPhase.RUNNING) _session.value = null
    }

    private fun launchLoop() {
        job?.cancel()
        job = scope.launch {
            while (true) {
                ensureActive()
                if (paused) break
                val cur = _session.value ?: break
                val idx = cur.items.indexOfFirst { it.status == ItemStatus.QUEUED }
                if (idx < 0) {
                    _session.value = cur.copy(phase = DownloadPhase.DONE, speedBytesPerSec = 0L)
                    break
                }
                val item = cur.items[idx]
                try {
                    val existing = dao.getDownloaded(item.videoId)
                    if (existing != null && existsDownloaded(existing.localPath)) {
                        updateItem(idx) {
                            it.copy(status = ItemStatus.DONE, bytesRead = existing.sizeBytes, totalBytes = existing.sizeBytes)
                        }
                        continue
                    }

                    val t0 = System.currentTimeMillis()
                    updateItem(item.videoId) { it.copy(status = ItemStatus.RESOLVING, error = null) }
                    val initialCandidates = resolveCandidateAudios(item.videoId, forceRefresh = false)
                    ensureActive()
                    val tResolved = System.currentTimeMillis()

                    suspend fun attemptDownload(stream: AudioStream, allowChunked: Boolean): Triple<String, String, File> {
                        val isHls = stream.deliveryMethod == DeliveryMethod.HLS || stream.content.contains(".m3u8", ignoreCase = true)
                        val rawSuffix = stream.format?.suffix?.takeIf { it != "m3u8" }
                        var ext = rawSuffix ?: if (isHls) "mp3" else "m4a"
                        var mime = stream.format?.mimeType?.takeIf { !it.contains("mpegurl", ignoreCase = true) }
                            ?: if (ext == "mp3") "audio/mpeg" else "audio/mp4"
                        val partFile = File(offlineDir, "${item.videoId}.$ext.part")
                        val chunksFile = File(offlineDir, "${item.videoId}.$ext.chunks")
                        try {
                            if (isHls) {
                                downloadHlsStream(
                                    videoId = item.videoId,
                                    m3u8Url = stream.content,
                                    partFile = partFile,
                                )
                                if (!paused) {
                                    if (AudioRemuxer.isMp4Container(partFile)) {
                                        ext = "m4a"
                                        mime = "audio/mp4"
                                    }
                                    AudioRemuxer.ensureSeekableIfFragmented(partFile)
                                }
                            } else {
                                var contentLen = if (allowChunked) (stream.itagItem?.contentLength ?: 0L) else 0L
                                if (allowChunked && contentLen <= 0L) {
                                    contentLen = probeContentLength(stream.content)
                                }

                                if (allowChunked && contentLen > 0L) {
                                    downloadChunked(
                                        videoId = item.videoId,
                                        url = stream.content,
                                        contentLen = contentLen,
                                        partFile = partFile,
                                        chunksFile = chunksFile,
                                    )
                                } else {
                                    downloadSingleStream(
                                        videoId = item.videoId,
                                        url = stream.content,
                                        partFile = partFile,
                                    )
                                }
                            }
                            if (!paused) chunksFile.delete()
                            return Triple(ext, mime, partFile)
                        } catch (e: Exception) {
                            if (!paused && e !is kotlinx.coroutines.CancellationException) {
                                chunksFile.delete()
                                partFile.delete()
                            }
                            throw e
                        }
                    }

                    val (ext, mime, partFile) = try {
                        attemptDownload(initialCandidates.first(), allowChunked = true)
                    } catch (firstErr: Exception) {
                        if (paused || firstErr is kotlinx.coroutines.CancellationException || firstErr is DataLimitExceededException) {
                            throw firstErr
                        }
                        Log.w("PlaiT-DL", "${item.videoId}: primary attempt failed (${firstErr.message}), refreshing stream & falling back")
                        resolvedCache.remove(item.videoId)
                        updateItem(item.videoId) { it.copy(status = ItemStatus.RESOLVING, bytesRead = 0L) }
                        val freshCandidates = resolveCandidateAudios(item.videoId, forceRefresh = true)
                        ensureActive()
                        var lastErr: Exception = firstErr
                        var succeeded: Triple<String, String, File>? = null
                        val fallbacks = freshCandidates.take(3)
                        for (cand in fallbacks) {
                            if (paused) break
                            try {
                                succeeded = attemptDownload(cand, allowChunked = false)
                                break
                            } catch (e: Exception) {
                                if (paused || e is kotlinx.coroutines.CancellationException || e is DataLimitExceededException) throw e
                                Log.w("PlaiT-DL", "${item.videoId}: fallback stream (${cand.format?.suffix}/${cand.averageBitrate}k) failed: ${e.message}")
                                lastErr = e
                            }
                        }
                        succeeded ?: throw lastErr
                    }
                    if (paused) return@launch
                    runCatching { ThumbCache.downloadAndCache(context, client, item.thumbnailUrl) }
                    val (storedPath, size) = commitToStorage(item, ext, mime, partFile)
                    val dlMs = (System.currentTimeMillis() - tResolved).coerceAtLeast(1L)
                    Log.d("PlaiT-DL", "${item.videoId}: resolve=${tResolved - t0}ms dl=${dlMs}ms size=${size}B speed=${(size / 1024.0) / (dlMs / 1000.0)}KB/s")
                    dao.upsertDownloaded(
                        DownloadedTrackEntity(
                            videoId = item.videoId,
                            localPath = storedPath,
                            mimeType = mime,
                            sizeBytes = size,
                            downloadedAt = System.currentTimeMillis(),
                        )
                    )
                    dao.setTrackSize(item.videoId, size)
                    updateItem(item.videoId) {
                        it.copy(status = ItemStatus.DONE, bytesRead = size, totalBytes = size)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    resolvedCache.remove(item.videoId)
                    Log.w("PlaiT-DL", "${item.videoId} (${item.title}) failed: ${e.message}", e)
                    updateItem(item.videoId) {
                        it.copy(status = ItemStatus.FAILED, error = e.message ?: "Download failed")
                    }
                }
            }
        }
    }

    private fun updateItem(videoId: String, transform: (DownloadItem) -> DownloadItem) {
        val cur = _session.value ?: return
        val index = cur.items.indexOfFirst { it.videoId == videoId }
        if (index !in cur.items.indices) return
        val list = cur.items.toMutableList()
        list[index] = transform(list[index])
        _session.value = cur.copy(items = list)
    }

    private fun updateItem(index: Int, transform: (DownloadItem) -> DownloadItem) {
        val cur = _session.value ?: return
        if (index !in cur.items.indices) return
        val list = cur.items.toMutableList()
        list[index] = transform(list[index])
        _session.value = cur.copy(items = list)
    }

    /**
     * Moves [partFile] into the user's chosen shared folder (`tracks/<videoId>.<ext>`) and updates
     * `plait_index.json` if a custom SAF folder is configured; otherwise stores in internal `offlineDir`.
     */
    private fun commitToStorage(
        item: DownloadItem,
        ext: String,
        mime: String,
        partFile: File,
    ): Pair<String, Long> {
        val size = partFile.length()
        val folderUriStr = settings.downloadFolderUri.value
        if (!folderUriStr.isNullOrBlank()) {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(folderUriStr))
            if (root != null && root.canWrite()) {
                val tracksDir = root.findFile("tracks")?.takeIf { it.isDirectory }
                    ?: root.createDirectory("tracks")
                    ?: throw IOException("Couldn't create tracks folder")
                val fileName = "${item.videoId}.$ext"
                tracksDir.findFile(fileName)?.delete()
                val target = tracksDir.createFile(mime, fileName)
                    ?: throw IOException("Couldn't create $fileName in selected folder")
                context.contentResolver.openOutputStream(target.uri)?.use { out ->
                    partFile.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
                } ?: throw IOException("Couldn't write to selected folder")
                partFile.delete()
                runCatching { updateIndexMetadata(root, item, fileName, mime, size) }
                return target.uri.toString() to size
            }
        }
        val finalFile = File(offlineDir, "${item.videoId}.$ext")
        if (partFile.renameTo(finalFile).not()) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
        return finalFile.absolutePath to finalFile.length()
    }

    private fun updateIndexMetadata(
        root: DocumentFile,
        item: DownloadItem,
        fileName: String,
        mime: String,
        size: Long,
    ) {
        val indexName = "plait_index.json"
        val existingDoc = root.findFile(indexName)
        val rootJson = if (existingDoc != null) {
            runCatching {
                context.contentResolver.openInputStream(existingDoc.uri)?.bufferedReader()?.use { JSONObject(it.readText()) }
            }.getOrNull() ?: JSONObject()
        } else JSONObject()

        val tracksObj = rootJson.optJSONObject("tracks") ?: JSONObject()
        tracksObj.put(
            item.videoId,
            JSONObject().apply {
                put("title", item.title)
                put("channel", item.channel)
                put("file", "tracks/$fileName")
                put("mimeType", mime)
                put("sizeBytes", size)
            },
        )
        rootJson.put("format", "plait.library")
        rootJson.put("version", 1)
        rootJson.put("tracks", tracksObj)

        existingDoc?.delete()
        val outDoc = root.createFile("application/json", indexName) ?: return
        context.contentResolver.openOutputStream(outDoc.uri)?.bufferedWriter()?.use {
            it.write(rootJson.toString(2))
        }
    }

    private fun probeContentLength(url: String): Long {
        val head = Request.Builder()
            .url(url)
            .head()
            .addHeader("User-Agent", OkHttpDownloader.USER_AGENT)
            .build()
        runCatching {
            client.newCall(head).execute().use { r ->
                val len = r.header("Content-Length")?.toLongOrNull() ?: 0L
                if (len > 0L) return len
            }
        }
        val rangeProbe = Request.Builder()
            .url(url)
            .addHeader("User-Agent", OkHttpDownloader.USER_AGENT)
            .addHeader("Range", "bytes=0-0")
            .build()
        return runCatching {
            client.newCall(rangeProbe).execute().use { r ->
                val cr = r.header("Content-Range") ?: return@use 0L
                cr.substringAfterLast('/', "").toLongOrNull() ?: 0L
            }
        }.getOrDefault(0L)
    }

    /**
     * Downloads [contentLen] bytes using 4 parallel 512 KB bounded Range connections.
     * Bounded Range requests bypass YouTube's single-stream realtime bitrate throttle.
     */
    private suspend fun downloadChunked(
        videoId: String,
        url: String,
        contentLen: Long,
        partFile: File,
        chunksFile: File,
    ) {
        val chunkSize = 512L * 1024L
        val totalChunks = ((contentLen + chunkSize - 1L) / chunkSize).toInt().coerceAtLeast(1)
        val completed = Collections.synchronizedSet(HashSet<Int>())
        if (chunksFile.exists() && partFile.exists() && partFile.length() == contentLen) {
            chunksFile.readText().split(',').mapNotNull { it.trim().toIntOrNull() }.forEach { completed.add(it) }
        } else {
            completed.clear()
        }

        val initialDoneBytes = completed.sumOf { idx ->
            val start = idx * chunkSize
            val end = minOf(contentLen - 1L, start + chunkSize - 1L)
            (end - start + 1L)
        }
        val totalBytesRead = AtomicLong(initialDoneBytes)
        val bytesSinceSpeed = AtomicLong(0L)
        val lastSpeedTime = AtomicLong(System.currentTimeMillis())

        updateItem(videoId) {
            it.copy(status = ItemStatus.DOWNLOADING, bytesRead = initialDoneBytes, totalBytes = contentLen)
        }

        val raf = RandomAccessFile(partFile, "rw")
        try {
            if (raf.length() != contentLen) raf.setLength(contentLen)
            val channel = raf.channel
            val nextChunkIdx = AtomicInteger(0)
            val workerCount = minOf(4, totalChunks)

            coroutineScope {
                repeat(workerCount) {
                    launch(Dispatchers.IO) {
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            if (paused) break
                            val idx = nextChunkIdx.getAndIncrement()
                            if (idx >= totalChunks) break
                            if (idx in completed) continue

                            val start = idx * chunkSize
                            val end = minOf(contentLen - 1L, start + chunkSize - 1L)
                            val req = Request.Builder()
                                .url(url)
                                .addHeader("User-Agent", OkHttpDownloader.USER_AGENT)
                                .addHeader("Range", "bytes=$start-$end")
                                .build()

                            client.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                                val body = resp.body ?: throw IOException("Empty chunk")
                                var filePos = start
                                body.byteStream().use { input ->
                                    while (true) {
                                        ensureActive()
                                        if (paused) return@use
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        val bb = ByteBuffer.wrap(buf, 0, n)
                                        while (bb.hasRemaining()) {
                                            filePos += channel.write(bb, filePos)
                                        }
                                        val writtenNow = totalBytesRead.addAndGet(n.toLong())
                                        bytesSinceSpeed.addAndGet(n.toLong())
                                        settings.addFallbackBytes(n.toLong())
                                        if (settings.isLimitBlocked()) throw DataLimitExceededException()

                                        val now = System.currentTimeMillis()
                                        val prev = lastSpeedTime.get()
                                        val dt = now - prev
                                        if (dt >= 250L && lastSpeedTime.compareAndSet(prev, now)) {
                                            val deltaBytes = bytesSinceSpeed.getAndSet(0L)
                                            val speed = (deltaBytes * 1000L) / dt.coerceAtLeast(1L)
                                            val s = _session.value
                                            val curIdx = s?.items?.indexOfFirst { it.videoId == videoId } ?: -1
                                            if (s != null && curIdx >= 0) {
                                                val list = s.items.toMutableList()
                                                list[curIdx] = list[curIdx].copy(bytesRead = writtenNow)
                                                _session.value = s.copy(items = list, speedBytesPerSec = speed)
                                            }
                                        }
                                    }
                                }
                            }
                            if (!paused) {
                                completed.add(idx)
                                synchronized(chunksFile) {
                                    chunksFile.writeText(completed.joinToString(","))
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { raf.close() }
        }
    }

    private suspend fun downloadSingleStream(
        videoId: String,
        url: String,
        partFile: File,
    ) {
        var offset = if (partFile.exists()) partFile.length() else 0L
        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("User-Agent", OkHttpDownloader.USER_AGENT)
        if (offset > 0L) reqBuilder.addHeader("Range", "bytes=$offset-")

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code == 416) {
                partFile.delete()
                offset = 0L
            } else if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val body = resp.body ?: throw IOException("Empty response")
            val append = resp.code == 206 && offset > 0L
            if (!append) offset = 0L
            val contentLen = body.contentLength().let { if (it > 0) it + offset else 0L }

            updateItem(videoId) {
                it.copy(status = ItemStatus.DOWNLOADING, bytesRead = offset, totalBytes = contentLen)
            }

            FileOutputStream(partFile, append).use { out ->
                val buf = ByteArray(64 * 1024)
                var written = offset
                var lastNotify = System.currentTimeMillis()
                var bytesSinceNotify = 0L
                body.byteStream().use { input ->
                    while (true) {
                        coroutineScope { ensureActive() }
                        if (paused) return@use
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        bytesSinceNotify += n
                        settings.addFallbackBytes(n.toLong())
                        if (settings.isLimitBlocked()) throw DataLimitExceededException()
                        val now = System.currentTimeMillis()
                        val dt = now - lastNotify
                        if (dt >= 250L) {
                            val speed = (bytesSinceNotify * 1000L) / dt.coerceAtLeast(1L)
                            lastNotify = now
                            bytesSinceNotify = 0L
                            val s = _session.value
                            val curIdx = s?.items?.indexOfFirst { it.videoId == videoId } ?: -1
                            if (s != null && curIdx >= 0) {
                                val list = s.items.toMutableList()
                                list[curIdx] = list[curIdx].copy(bytesRead = written)
                                _session.value = s.copy(items = list, speedBytesPerSec = speed)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun downloadHlsStream(
        videoId: String,
        m3u8Url: String,
        partFile: File,
    ) {
        fun fetchText(url: String): String {
            val req = Request.Builder().url(url).addHeader("User-Agent", OkHttpDownloader.USER_AGENT).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HLS HTTP ${resp.code}")
                return resp.body?.string() ?: throw IOException("Empty HLS playlist")
            }
        }

        var playlistUrl = m3u8Url
        var text = fetchText(playlistUrl)
        // Follow master playlist if needed
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variantLine = text.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: throw IOException("No HLS variant found")
            playlistUrl = java.net.URL(java.net.URL(playlistUrl), variantLine).toString()
            text = fetchText(playlistUrl)
        }

        val segmentUrls = ArrayList<String>()
        val base = java.net.URL(playlistUrl)
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-MAP:")) {
                val uriMatch = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                if (!uriMatch.isNullOrBlank()) {
                    segmentUrls += java.net.URL(base, uriMatch).toString()
                }
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                segmentUrls += java.net.URL(base, line).toString()
            }
        }
        if (segmentUrls.isEmpty()) throw IOException("HLS playlist has 0 segments")

        val totalSegs = segmentUrls.size
        var written = 0L
        var lastNotify = System.currentTimeMillis()
        var lastBytes = 0L

        partFile.outputStream().buffered().use { out ->
            for ((idx, segUrl) in segmentUrls.withIndex()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (paused) return
                val req = Request.Builder().url(segUrl).addHeader("User-Agent", OkHttpDownloader.USER_AGENT).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HLS segment HTTP ${resp.code}")
                    val rawBytes = resp.body?.bytes() ?: throw IOException("Empty HLS segment")
                    val bytes = AudioRemuxer.stripMp3SegmentHeaders(rawBytes)
                    out.write(bytes)
                    written += bytes.size
                }
                val doneSegs = idx + 1
                val estTotal = if (doneSegs == totalSegs) written else (written * totalSegs) / doneSegs
                val now = System.currentTimeMillis()
                if (now - lastNotify >= 250L || doneSegs == totalSegs) {
                    val dt = (now - lastNotify).coerceAtLeast(1L)
                    val speed = ((written - lastBytes) * 1000L) / dt
                    lastNotify = now
                    lastBytes = written
                    val s = _session.value
                    val curIdx = s?.items?.indexOfFirst { it.videoId == videoId } ?: -1
                    if (s != null && curIdx >= 0) {
                        val list = s.items.toMutableList()
                        list[curIdx] = list[curIdx].copy(
                            status = ItemStatus.DOWNLOADING,
                            bytesRead = written,
                            totalBytes = estTotal,
                        )
                        _session.value = s.copy(items = list, speedBytesPerSec = speed)
                    }
                }
            }
        }
    }

    private fun resolveBestAudio(videoId: String, forceRefresh: Boolean = false): AudioStream =
        resolveCandidateAudios(videoId, forceRefresh).first()

    private fun resolveCandidateAudios(videoId: String, forceRefresh: Boolean = false): List<AudioStream> {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            resolvedCache[videoId]?.let { cached ->
                if (now < cached.expiresAtMs && cached.streams.isNotEmpty()) return cached.streams
            }
        }
        val isSc = SourceIds.isSoundCloudId(videoId)
        val extractor = if (isSc) {
            ServiceList.SoundCloud.getStreamExtractor(SourceIds.decodeSoundCloudUrl(videoId))
        } else {
            ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=$videoId")
        }
        extractor.fetchPage()
        val progressive = extractor.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val preferred = progressive
            .filter { s ->
                val suf = s.format?.suffix
                if (isSc) suf == "mp3" || suf == "m4a" || suf == "ogg" || suf == "opus" else suf == "m4a" || suf == "webm"
            }
            .sortedByDescending { it.averageBitrate }
        val otherProgressive = progressive
            .filter { it !in preferred }
            .sortedByDescending { it.averageBitrate }
        val scFallback = if (isSc) {
            extractor.audioStreams
                .filter { it.isUrl && it !in preferred && it !in otherProgressive }
                .sortedByDescending { it.averageBitrate }
        } else {
            emptyList()
        }
        val candidates = (preferred + otherProgressive + scFallback).distinctBy { it.content }
        if (candidates.isEmpty()) throw IOException("No downloadable audio stream for $videoId")
        resolvedCache[videoId] = CachedStreams(candidates, now + 45L * 60L * 1000L)
        return candidates
    }
}
