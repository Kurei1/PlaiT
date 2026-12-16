package kurei.plait.app.player

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.BitmapLoader
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kurei.plait.app.PlaiTApplication
import kurei.plait.app.data.remote.OkHttpDownloader
import kurei.plait.app.ui.FastBlur
import java.io.IOException

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var keyframes: KeyframeController? = null
    private var volumeShortcuts: VolumeShortcutController? = null
    private var audioFocus: PlaitAudioFocusController? = null
    @Volatile private var blurredIds: Set<String> = emptySet()
    @Volatile private var currentVideoId: String? = null
    @Volatile private var currentArtworkUri: Uri? = null
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main
    )

    override fun onCreate() {
        super.onCreate()
        val app = application as PlaiTApplication
        val dao = app.database.dao()
        val resolver = app.streamResolver

        val transferListener = object : androidx.media3.datasource.TransferListener {
            override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                if (isNetwork) app.settings.syncTrafficStatsNow()
            }
            override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                if (isNetwork) app.settings.addFallbackBytes(bytesTransferred.toLong())
            }
            override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                if (isNetwork) app.settings.syncTrafficStatsNow()
            }
        }

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(OkHttpDownloader.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setTransferListener(transferListener)

        // Just-in-time resolution: local downloaded/device files resolve immediately;
        // online YouTube & SoundCloud tracks resolve their stream URL and route to Progressive or HLS.
        val dataSourceFactory = DefaultDataSource.Factory(this, http)
        val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setMp3ExtractorFlags(androidx.media3.extractor.mp3.Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
        val hlsFactory = HlsMediaSource.Factory(http)
        val progressiveFactory = ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
        val defaultFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)

        val customSourceFactory = object : MediaSource.Factory {
            override fun setDrmSessionManagerProvider(drmSessionManagerProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider) = this
            override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy) = this
            override fun getSupportedTypes(): IntArray = defaultFactory.supportedTypes

            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val uri = mediaItem.localConfiguration?.uri
                if (uri?.scheme != PLAIT_SCHEME) {
                    return defaultFactory.createMediaSource(mediaItem)
                }
                return LazyPlaitMediaSource(
                    initialItem = mediaItem,
                    hlsFactory = hlsFactory,
                    progressiveFactory = progressiveFactory,
                    resolveBlock = { videoId ->
                        val downloaded = dao.getDownloaded(videoId)
                        val downloadedUri = downloaded?.let { dl ->
                            if (dl.localPath.startsWith("content://")) {
                                val u = Uri.parse(dl.localPath)
                                val exists = runCatching {
                                    androidx.documentfile.provider.DocumentFile.fromSingleUri(this@PlaybackService, u)?.exists() == true
                                }.getOrDefault(false)
                                if (exists) u else null
                            } else {
                                val f = java.io.File(dl.localPath)
                                if (f.exists()) {
                                    kurei.plait.app.data.remote.AudioRemuxer.ensureSeekableIfFragmented(f)
                                    Uri.fromFile(f)
                                } else null
                            }
                        }
                        if (downloadedUri != null) {
                            downloadedUri to false
                        } else if (videoId.startsWith("local_")) {
                            val localUri = dao.getTrackByVideoId(videoId)?.localUri
                                ?: throw IOException("Local audio file not found for $videoId")
                            Uri.parse(localUri) to false
                        } else {
                            val resolved = resolver.resolveStream(videoId)
                            Uri.parse(resolved.url) to resolved.isHls
                        }
                    },
                )
            }
        }

        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink {
                return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(androidx.media3.exoplayer.audio.TeeAudioProcessor(AudioWaveMonitor)))
                    .build()
            }
        }

        // Dynamic LoadControl: subclasses DefaultLoadControl cleanly and caps forward buffering
        // with proper hysteresis (8s..20s) when Data Saver Lean Buffering is active so toggling
        // Data Saver mid-playback never causes a tight true/false loading spin-loop.
        val dynamicLoadControl = object : androidx.media3.exoplayer.DefaultLoadControl() {
            private var leanLoading = true
            override fun shouldContinueLoading(parameters: androidx.media3.exoplayer.LoadControl.Parameters): Boolean {
                if (!app.settings.useLeanBuffering()) {
                    leanLoading = true
                    return super.shouldContinueLoading(parameters)
                }
                val bufUs = parameters.bufferedDurationUs
                if (bufUs < 8_000_000L) {
                    leanLoading = true
                } else if (bufUs >= 20_000_000L) {
                    leanLoading = false
                }
                return if (leanLoading) super.shouldContinueLoading(parameters) else false
            }
        }

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(customSourceFactory)
            .setLoadControl(dynamicLoadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ false,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        // Restore persisted shuffle & repeat (loop) modes
        val playbackPrefs = getSharedPreferences("plait_playback", MODE_PRIVATE)
        player.shuffleModeEnabled = playbackPrefs.getBoolean("shuffle_mode", false)
        player.repeatMode = playbackPrefs.getInt("repeat_mode", androidx.media3.common.Player.REPEAT_MODE_OFF)

        var transientRetries = 0
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                playbackPrefs.edit().putBoolean("shuffle_mode", shuffleModeEnabled).apply()
            }
            override fun onRepeatModeChanged(repeatMode: Int) {
                playbackPrefs.edit().putInt("repeat_mode", repeatMode).apply()
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                currentVideoId = mediaItem?.mediaId
                currentArtworkUri = mediaItem?.mediaMetadata?.artworkUri
                transientRetries = 0
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == androidx.media3.common.Player.STATE_READY) {
                    transientRetries = 0
                }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val resumePos = player.currentPosition.coerceAtLeast(0L)
                val curIdx = player.currentMediaItemIndex
                val count = player.mediaItemCount
                if (!app.settings.hasInternet()) {
                    // Offline: jump directly to the next downloaded/local track in the queue
                    scope.launch {
                        val downloaded = kotlinx.coroutines.withContext(Dispatchers.IO) {
                            dao.getAllDownloadedVideoIds().toSet()
                        }
                        var nextIdx = -1
                        for (i in (curIdx + 1) until count) {
                            val mid = player.getMediaItemAt(i).mediaId
                            if (mid.startsWith("local_") || mid in downloaded) {
                                nextIdx = i
                                break
                            }
                        }
                        if (nextIdx >= 0) {
                            player.seekTo(nextIdx, 0L)
                            player.prepare()
                            player.play()
                        }
                    }
                } else if (transientRetries < 2) {
                    // Online transient network drop (e.g. Wi-Fi <-> Mobile Data switch): resume at exact position
                    transientRetries++
                    player.seekTo(curIdx.coerceAtLeast(0), resumePos)
                    player.prepare()
                    player.play()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    runCatching {
                        androidx.core.content.ContextCompat.startForegroundService(
                            this@PlaybackService,
                            Intent(this@PlaybackService, PlaybackService::class.java),
                        )
                    }
                } else {
                    AudioWaveMonitor.reset()
                }
            }
        })

        val delegateLoader = DataSourceBitmapLoader(this)
        val bitmapLoader = object : BitmapLoader {
            override fun supportsMimeType(mimeType: String) = delegateLoader.supportsMimeType(mimeType)
            override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = delegateLoader.decodeBitmap(data)
            override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
                val cleanUri = if (uri.fragment?.startsWith("plait_blur=") == true) {
                    uri.buildUpon().fragment(null).build()
                } else uri
                val localThumb = kurei.plait.app.data.remote.ThumbCache.localFileForUrl(this@PlaybackService, cleanUri.toString())
                val future = if (localThumb != null) {
                    val bmp = android.graphics.BitmapFactory.decodeFile(localThumb.absolutePath)
                    if (bmp != null) Futures.immediateFuture(bmp) else delegateLoader.loadBitmap(cleanUri)
                } else {
                    delegateLoader.loadBitmap(cleanUri)
                }
                val shouldBlur = uri.fragment?.startsWith("plait_blur=")?.let { hasFrag ->
                    if (hasFrag) uri.fragment != "plait_blur=0" else false
                } ?: (blurredIds.any { vid -> cleanUri.toString().contains(vid) } ||
                    (currentArtworkUri == cleanUri && currentVideoId in blurredIds))
                val pct = app.settings.blurPercent.value
                return Futures.transform(
                    future,
                    { bmp ->
                        val cropped = kurei.plait.app.ui.SmartSquareCropTransformation.cropBitmap(bmp)
                        if (shouldBlur) FastBlur.blur(cropped, pct) else cropped
                    },
                    MoreExecutors.directExecutor(),
                )
            }
        }

        audioFocus = PlaitAudioFocusController(
            context = this,
            player = player,
            onPromoteForeground = {
                runCatching {
                    androidx.core.content.ContextCompat.startForegroundService(
                        this@PlaybackService,
                        Intent(this@PlaybackService, PlaybackService::class.java),
                    )
                }
            },
        ).also { it.start() }
        keyframes = KeyframeController(player, dao, scope)
        session = MediaSession.Builder(this, player)
            .setBitmapLoader(bitmapLoader)
            .build()
        volumeShortcuts = VolumeShortcutController(this, player, dao, scope).also { it.start() }

        scope.launch {
            app.settings.limitReached.collectLatest { action ->
                val curLang = app.settings.language.value
                if (action == kurei.plait.app.data.DataLimitAction.CLOSE) {
                    android.widget.Toast.makeText(
                        this@PlaybackService,
                        kurei.plait.app.ui.trLang(
                            curLang,
                            "Mobile data limit reached — closing app",
                            "Limite de données mobiles atteinte — fermeture de l'application",
                            "تم الوصول إلى حد بيانات الهاتف — جارٍ إغلاق التطبيق",
                        ),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                    stopEverything()
                } else {
                    player.pause()
                    android.widget.Toast.makeText(
                        this@PlaybackService,
                        kurei.plait.app.ui.trLang(
                            curLang,
                            "Mobile data limit reached — playback paused",
                            "Limite de données mobiles atteinte — lecture en pause",
                            "تم الوصول إلى حد بيانات الهاتف — تم إيقاف التشغيل مؤقتاً",
                        ),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }

        scope.launch {
            kotlinx.coroutines.flow.combine(
                dao.observeBlurredVideoIds(),
                app.settings.blurPercent,
            ) { ids, pct -> ids.toSet() to pct }.collectLatest { (newIds, pct) ->
                blurredIds = newIds
                val idx = player.currentMediaItemIndex
                val cur = player.currentMediaItem
                if (cur != null && idx >= 0) {
                    val baseUri = cur.mediaMetadata.artworkUri
                    if (baseUri != null) {
                        val tag = if (cur.mediaId in newIds) "plait_blur=$pct" else "plait_blur=0"
                        if (baseUri.fragment != tag) {
                            val newUri = baseUri.buildUpon().fragment(tag).build()
                            val updated = cur.buildUpon()
                                .setMediaMetadata(cur.mediaMetadata.buildUpon().setArtworkUri(newUri).build())
                                .build()
                            player.replaceMediaItem(idx, updated)
                        }
                    }
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    private fun stopEverything() {
        session?.run {
            player.stop()
            player.clearMediaItems()
            player.release()
            release()
        }
        session = null
        @Suppress("DEPRECATION")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val runBg = (application as PlaiTApplication).settings.runInBackground.value
        return if (runBg) START_STICKY else START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val runBg = (application as PlaiTApplication).settings.runInBackground.value
        if (!runBg) {
            stopEverything()
        }
    }

    override fun onDestroy() {
        volumeShortcuts?.release()
        volumeShortcuts = null
        audioFocus?.release()
        audioFocus = null
        keyframes?.release()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

private class LazyPlaitMediaSource(
    initialItem: MediaItem,
    private val hlsFactory: HlsMediaSource.Factory,
    private val progressiveFactory: ProgressiveMediaSource.Factory,
    private val resolveBlock: suspend (String) -> Pair<Uri, Boolean>,
) : CompositeMediaSource<Void>() {
    @Volatile private var currentItem: MediaItem = initialItem
    @Volatile private var released = false
    private var childSource: MediaSource? = null
    private var resolvedUri: Uri? = null
    private var resolvedIsHls = false
    private var resolveError: IOException? = null
    private var playbackHandler: Handler? = null
    private var ioScope: CoroutineScope? = null

    override fun getMediaItem(): MediaItem = currentItem

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean {
        if (mediaItem.mediaId.isNotEmpty() && mediaItem.mediaId == currentItem.mediaId) return true
        val newUri = mediaItem.localConfiguration?.uri
        return newUri != null && (newUri == currentItem.localConfiguration?.uri || newUri == resolvedUri)
    }

    override fun updateMediaItem(mediaItem: MediaItem) {
        currentItem = mediaItem
        val child = childSource
        val uri = resolvedUri
        if (child != null && uri != null && child.canUpdateMediaItem(
                mediaItem.buildUpon().setUri(uri).apply { if (resolvedIsHls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
            )
        ) {
            child.updateMediaItem(
                mediaItem.buildUpon()
                    .setUri(uri)
                    .apply { if (resolvedIsHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
                    .build()
            )
        }
    }

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        released = false
        resolveError = null
        val handler = Handler(Looper.myLooper() ?: Looper.getMainLooper())
        playbackHandler = handler
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ioScope = scope
        val itemSnapshot = currentItem
        val videoId = itemSnapshot.localConfiguration?.uri?.lastPathSegment.orEmpty()
        scope.launch {
            try {
                val (uri, isHls) = resolveBlock(videoId)
                if (released) return@launch
                val updatedItem = currentItem.buildUpon()
                    .setUri(uri)
                    .apply { if (isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
                    .build()
                val child = if (isHls) {
                    hlsFactory.createMediaSource(updatedItem)
                } else {
                    progressiveFactory.createMediaSource(updatedItem)
                }
                handler.post {
                    if (!released && childSource == null) {
                        resolvedUri = uri
                        resolvedIsHls = isHls
                        childSource = child
                        prepareChildSource(null, child)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (released) return@launch
                val ioEx = e as? IOException ?: IOException(e.message ?: "Stream resolution failed", e)
                handler.post {
                    if (!released) resolveError = ioEx
                }
            }
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        resolveError?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(
        childSourceId: Void?,
        mediaSource: MediaSource,
        newTimeline: Timeline,
    ) {
        if (!released) refreshSourceInfo(newTimeline)
    }

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long,
    ): MediaPeriod = childSource!!.createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        childSource?.releasePeriod(mediaPeriod)
    }

    override fun releaseSourceInternal() {
        released = true
        ioScope?.cancel()
        ioScope = null
        playbackHandler?.removeCallbacksAndMessages(null)
        playbackHandler = null
        childSource = null
        super.releaseSourceInternal()
    }
}
