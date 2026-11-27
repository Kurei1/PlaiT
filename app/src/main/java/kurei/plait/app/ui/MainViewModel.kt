package kurei.plait.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kurei.plait.app.PlaiTApplication
import kurei.plait.app.data.local.PlaylistEntity
import kurei.plait.app.data.local.PresetEntity
import kurei.plait.app.data.local.PresetTrackRow
import kurei.plait.app.domain.command.CommandParseException
import kurei.plait.app.domain.command.CommandParser
import kurei.plait.app.domain.command.TracklistExporter
import kurei.plait.app.player.PlayerConnection

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as PlaiTApplication).repository
    private val fetcher = (app as PlaiTApplication).fetcher
    val settings = (app as PlaiTApplication).settings
    val downloader = (app as PlaiTApplication).downloader
    val notificationRepo = (app as PlaiTApplication).notificationRepo
    val connection = PlayerConnection(app)

    val offlinePlaylists = repo.offlinePlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val downloadedVideoIds: StateFlow<Set<String>> = repo.downloadedVideoIds()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val _offlineMode = MutableStateFlow(false)
    val offlineMode = _offlineMode.asStateFlow()

    val blurredVideoIds: StateFlow<Set<String>> = repo.observeBlurredVideoIds()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val favouriteVideoIds: StateFlow<Set<String>> = repo.favouriteVideoIds()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    fun toggleFavourite(track: kurei.plait.app.data.local.TrackEntity) = viewModelScope.launch {
        val added = repo.toggleFavourite(track)
        _messages.tryEmit(if (added) "Added to Favourites" else "Removed from Favourites")
    }

    fun searchTracks(query: String): Flow<List<kurei.plait.app.data.local.TrackSearchHit>> {
        val q = query.trim()
        if (q.isEmpty()) return flowOf(emptyList())
        return repo.searchTracks(q).map { list -> list.distinctBy { it.track.videoId } }
    }

    suspend fun getPlaylistsForVideoId(videoId: String): List<kurei.plait.app.data.local.TrackPlaylistEntry> =
        repo.getPlaylistsForVideoId(videoId).distinctBy { it.playlistId }

    fun openTrackInPlaylist(playlistId: String, trackId: Long) {
        if (playlistId.isBlank()) return
        if (_lookedUpVideo.value != null) closeVideoPage()
        if (selectedPlaylistId.value != playlistId) {
            openPlaylist(playlistId, offline = false)
        }
        _scrollToTrackId.value = trackId
    }

    fun playSearchHit(hit: kurei.plait.app.data.local.TrackSearchHit) = viewModelScope.launch {
        val playable = repo.getPlayableTracks(hit.track.playlistId)
        val idx = playable.indexOfFirst { it.videoId == hit.track.videoId }
        if (idx >= 0) {
            connection.playQueue(playable, idx)
        } else {
            connection.playQueue(listOf(hit.track), 0)
        }
    }

    fun setBlur(videoId: String, blur: Boolean) = viewModelScope.launch {
        repo.setBlurByVideoId(videoId, blur)
    }

    val playlists = repo.playlists().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val selectedPlaylistId = MutableStateFlow<String?>(null)
    private val selectedPresetPref = MutableStateFlow<Long?>(null)

    val playlist: StateFlow<PlaylistEntity?> = selectedPlaylistId
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.playlist(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val presets: StateFlow<List<PresetEntity>> = selectedPlaylistId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.presets(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activePresetId: StateFlow<Long?> = combine(presets, selectedPresetPref) { list, pref ->
        list.firstOrNull { it.presetId == pref }?.presetId ?: list.firstOrNull()?.presetId
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val rows: StateFlow<List<PresetTrackRow>> = activePresetId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.rows(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    private val _scrollToTrackId = MutableStateFlow<Long?>(null)
    val scrollToTrackId = _scrollToTrackId.asStateFlow()

    private val _homeTab = MutableStateFlow(0)
    val homeTab = _homeTab.asStateFlow()

    private val _offlineOnlyFilter = MutableStateFlow(!settings.hasInternet())
    val offlineOnlyFilter = _offlineOnlyFilter.asStateFlow()

    fun setHomeTab(tab: Int) { _homeTab.value = tab }
    fun setOfflineOnlyFilter(enabled: Boolean) { _offlineOnlyFilter.value = enabled }

    // ── Online Search & Followed Creators ──
    val searchStore = kurei.plait.app.data.remote.SearchAndFollowStore(app)
    val libraryCreators: StateFlow<List<kurei.plait.app.data.local.LibraryCreatorRow>> = repo.libraryCreators()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        connection.onPlaybackSnapshot = { mediaItem, posMs, durMs ->
            val vid = mediaItem.mediaId
            if (vid.isNotBlank()) {
                searchStore.markVisited(vid)
                val md = mediaItem.mediaMetadata
                searchStore.recordListening(
                    videoId = vid,
                    title = md.title?.toString().orEmpty(),
                    channel = md.artist?.toString().orEmpty(),
                    thumbnailUrl = md.artworkUri?.toString(),
                    positionMs = posMs,
                    durationMs = durMs,
                )
            }
        }
        if (searchStore.followed.value.any { it.notifyEnabled }) {
            kurei.plait.app.data.remote.CreatorNotifier.schedulePeriodicSync(app)
        }
    }

    private val _searchSource = MutableStateFlow(kurei.plait.app.data.remote.SearchSource.ALL)
    val searchSource = _searchSource.asStateFlow()

    private val _showVolumeShortcuts = MutableStateFlow(false)
    val showVolumeShortcuts = _showVolumeShortcuts.asStateFlow()
    fun setShowVolumeShortcuts(show: Boolean) { _showVolumeShortcuts.value = show }

    private val _showSupportPage = MutableStateFlow(false)
    val showSupportPage = _showSupportPage.asStateFlow()
    fun setShowSupportPage(show: Boolean) { _showSupportPage.value = show }

    private val _searchContentType = MutableStateFlow<kurei.plait.app.data.remote.SearchContentType?>(null)
    val searchContentType = _searchContentType.asStateFlow()

    private val _onlineAudioResults = MutableStateFlow<List<kurei.plait.app.data.remote.SearchAudioResult>>(emptyList())
    val onlineAudioResults = _onlineAudioResults.asStateFlow()

    private val _onlinePlaylistResults = MutableStateFlow<List<kurei.plait.app.data.remote.SearchPlaylistResult>>(emptyList())
    val onlinePlaylistResults = _onlinePlaylistResults.asStateFlow()

    private val _onlineProfileResults = MutableStateFlow<List<kurei.plait.app.data.remote.SearchProfileResult>>(emptyList())
    val onlineProfileResults = _onlineProfileResults.asStateFlow()

    private val _onlineSearching = MutableStateFlow(false)
    val onlineSearching = _onlineSearching.asStateFlow()

    private val _onlineSearchError = MutableStateFlow<String?>(null)
    val onlineSearchError = _onlineSearchError.asStateFlow()

    private var onlineSearchJob: kotlinx.coroutines.Job? = null
    private var followSyncJob: kotlinx.coroutines.Job? = null
    private var profileJob: kotlinx.coroutines.Job? = null
    private val avatarInFlight = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val avatarHttpClient get() = kurei.plait.app.data.remote.PlaitNetwork.client

    private val _openedCreatorName = MutableStateFlow<String?>(null)
    val openedCreatorName = _openedCreatorName.asStateFlow()

    private val _creatorProfile = MutableStateFlow<kurei.plait.app.data.remote.CreatorProfileData?>(null)
    val creatorProfile = _creatorProfile.asStateFlow()

    private val _creatorProfileLoading = MutableStateFlow(false)
    val creatorProfileLoading = _creatorProfileLoading.asStateFlow()

    private val _creatorLoadingMore = MutableStateFlow(false)
    val creatorLoadingMore = _creatorLoadingMore.asStateFlow()

    private val _creatorHasMore = MutableStateFlow(false)
    val creatorHasMore = _creatorHasMore.asStateFlow()

    private var creatorProfileSession: kurei.plait.app.data.remote.CreatorProfileSession? = null
    private var loadMoreJob: kotlinx.coroutines.Job? = null

    private val _creatorSearchResults = MutableStateFlow<List<kurei.plait.app.data.remote.SearchAudioResult>?>(null)
    val creatorSearchResults = _creatorSearchResults.asStateFlow()

    private val _creatorSearching = MutableStateFlow(false)
    val creatorSearching = _creatorSearching.asStateFlow()

    private var creatorSearchJob: kotlinx.coroutines.Job? = null

    private fun vmTr(en: String, fr: String, ar: String): String =
        trLang(settings.language.value, en, fr, ar)

    fun searchCreatorUploads(creatorName: String, query: String, source: kurei.plait.app.data.remote.SearchSource) {
        val q = query.trim()
        if (q.isEmpty()) {
            clearCreatorSearch()
            return
        }
        if (!settings.hasInternet()) {
            _messages.tryEmit(vmTr("No internet connection", "Pas de connexion internet", "لا يوجد اتصال بالإنترنت"))
            return
        }
        creatorSearchJob?.cancel()
        creatorSearchJob = viewModelScope.launch {
            _creatorSearching.value = true
            try {
                val res = kurei.plait.app.data.remote.OnlineSearchEngine.searchChannelVideos(creatorName, q, source)
                _creatorSearchResults.value = res
            } catch (_: kotlinx.coroutines.CancellationException) {
            } finally {
                _creatorSearching.value = false
            }
        }
    }

    fun clearCreatorSearch() {
        creatorSearchJob?.cancel()
        _creatorSearchResults.value = null
        _creatorSearching.value = false
    }

    fun openCreatorProfile(
        name: String,
        channelUrl: String = "",
        source: kurei.plait.app.data.remote.SearchSource = kurei.plait.app.data.remote.SearchSource.YOUTUBE,
    ) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val actualSrc = if (source == kurei.plait.app.data.remote.SearchSource.ALL) {
            if (kurei.plait.app.data.remote.SourceIds.isSoundCloudUrl(channelUrl)) kurei.plait.app.data.remote.SearchSource.SOUNDCLOUD
            else kurei.plait.app.data.remote.SearchSource.YOUTUBE
        } else source

        val cached = searchStore.getCreatorMeta(clean, actualSrc)
        val scDerivedUrl = if (actualSrc == kurei.plait.app.data.remote.SearchSource.SOUNDCLOUD) {
            val libRow = libraryCreators.value.firstOrNull {
                it.name.equals(clean, ignoreCase = true) && kurei.plait.app.data.remote.SourceIds.isSoundCloudId(it.sampleVideoId)
            }
            libRow?.let { kurei.plait.app.data.remote.SourceIds.soundCloudUserUrlFromTrackId(it.sampleVideoId) }.orEmpty()
        } else ""

        val resolvedUrl = channelUrl.ifBlank { scDerivedUrl }.ifBlank { cached?.second.orEmpty() }
        _openedCreatorName.value = clean
        _creatorProfile.value = kurei.plait.app.data.remote.CreatorProfileData(
            name = clean,
            channelUrl = resolvedUrl,
            source = actualSrc,
            avatarUrl = cached?.first?.ifBlank { null },
            bannerUrl = null,
            subscriberCount = -1L,
            uploads = emptyList(),
        )
        profileJob?.cancel()
        loadMoreJob?.cancel()
        creatorProfileSession = null
        _creatorHasMore.value = false
        _creatorLoadingMore.value = false
        profileJob = viewModelScope.launch {
            _creatorProfileLoading.value = true
            try {
                // For SoundCloud, if we have a track by this creator in the local DB, its decoded URL gives the 100% exact profile URL
                val dbScUrl = if (actualSrc == kurei.plait.app.data.remote.SearchSource.SOUNDCLOUD) {
                    val vid = repo.findSoundCloudTrackIdForChannel(clean)
                    if (!vid.isNullOrBlank()) kurei.plait.app.data.remote.SourceIds.soundCloudUserUrlFromTrackId(vid) else ""
                } else ""
                val bestUrl = dbScUrl.ifBlank { resolvedUrl }
                val session = kurei.plait.app.data.remote.OnlineSearchEngine.openCreatorProfileSession(clean, bestUrl, actualSrc)
                creatorProfileSession = session
                val data = session.initialProfile
                _creatorProfile.value = data
                _creatorHasMore.value = session.hasMore
                searchStore.cacheCreatorMeta(data.name, data.source, data.avatarUrl, data.channelUrl)
                data.avatarUrl?.let { av ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        kurei.plait.app.data.remote.ThumbCache.downloadAndCache(getApplication<Application>(), avatarHttpClient, av)
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
            } finally {
                _creatorProfileLoading.value = false
            }
        }
    }

    fun loadMoreCreatorUploads() {
        val session = creatorProfileSession ?: return
        if (!session.hasMore || _creatorLoadingMore.value || loadMoreJob?.isActive == true) return
        loadMoreJob = viewModelScope.launch {
            _creatorLoadingMore.value = true
            try {
                val more = session.loadNextPage()
                val cur = _creatorProfile.value
                if (cur != null && more.isNotEmpty()) {
                    _creatorProfile.value = cur.copy(uploads = (cur.uploads + more).distinctBy { it.videoId })
                }
                _creatorHasMore.value = session.hasMore
            } catch (_: kotlinx.coroutines.CancellationException) {
            } finally {
                _creatorLoadingMore.value = false
            }
        }
    }

    fun closeCreatorProfile() {
        profileJob?.cancel()
        loadMoreJob?.cancel()
        creatorProfileSession = null
        clearCreatorSearch()
        _openedCreatorName.value = null
        _creatorProfile.value = null
        _creatorProfileLoading.value = false
        _creatorLoadingMore.value = false
        _creatorHasMore.value = false
    }

    fun prefetchCreatorAvatars(items: List<Triple<String, String, kurei.plait.app.data.remote.SearchSource>>) {
        if (!settings.hasInternet() || settings.pauseBackgroundSync()) return
        val existing = searchStore.creatorMeta.value
        val missing = items.filter { (name, _, src) ->
            val key = searchStore.metaKey(name, src)
            name.isNotBlank() && existing[key]?.first.isNullOrBlank() && avatarInFlight.add(key)
        }
        if (missing.isEmpty()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            for ((name, url, src) in missing.take(12)) {
                try {
                    val actualSrc = if (src == kurei.plait.app.data.remote.SearchSource.ALL) kurei.plait.app.data.remote.SearchSource.YOUTUBE else src
                    val derivedUrl = if (url.isBlank() && actualSrc == kurei.plait.app.data.remote.SearchSource.SOUNDCLOUD) {
                        val libRow = libraryCreators.value.firstOrNull {
                            it.name.equals(name, ignoreCase = true) && kurei.plait.app.data.remote.SourceIds.isSoundCloudId(it.sampleVideoId)
                        }
                        libRow?.let { kurei.plait.app.data.remote.SourceIds.soundCloudUserUrlFromTrackId(it.sampleVideoId) }.orEmpty()
                    } else url
                    val (av, chUrl) = kurei.plait.app.data.remote.OnlineSearchEngine.resolveCreatorAvatar(name, derivedUrl, actualSrc)
                    if (!av.isNullOrBlank() || !chUrl.isNullOrBlank()) {
                        searchStore.cacheCreatorMeta(name, actualSrc, av, chUrl)
                        if (!av.isNullOrBlank()) {
                            kurei.plait.app.data.remote.ThumbCache.downloadAndCache(getApplication<Application>(), avatarHttpClient, av)
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun setSearchSource(src: kurei.plait.app.data.remote.SearchSource) { _searchSource.value = src }
    fun setSearchContentType(type: kurei.plait.app.data.remote.SearchContentType?) { _searchContentType.value = type }

    fun clearOnlineSearchResults() {
        onlineSearchJob?.cancel()
        _onlineSearching.value = false
        _onlineSearchError.value = null
        _onlineAudioResults.value = emptyList()
        _onlinePlaylistResults.value = emptyList()
        _onlineProfileResults.value = emptyList()
    }

    fun runOnlineSearch(rawQuery: String, recordHistory: Boolean = true) {
        val q = rawQuery.trim()
        if (q.isEmpty()) return
        if (!settings.hasInternet()) {
            _onlineSearchError.value = vmTr("No internet connection", "Pas de connexion internet", "لا يوجد اتصال بالإنترنت")
            return
        }
        val src = _searchSource.value
        val type = _searchContentType.value
        if (recordHistory) searchStore.addHistory(q, src)
        onlineSearchJob?.cancel()
        onlineSearchJob = viewModelScope.launch {
            _onlineSearching.value = true
            _onlineSearchError.value = null
            try {
                when (type) {
                    null -> {
                        coroutineScope {
                            val audioDef = async {
                                runCatching { kurei.plait.app.data.remote.OnlineSearchEngine.searchAudio(q, src) }.getOrDefault(emptyList())
                            }
                            val plDef = async {
                                runCatching { kurei.plait.app.data.remote.OnlineSearchEngine.searchPlaylists(q, src) }.getOrDefault(emptyList())
                            }
                            val profDef = async {
                                runCatching { kurei.plait.app.data.remote.OnlineSearchEngine.searchProfiles(q, src) }.getOrDefault(emptyList())
                            }
                            val a = audioDef.await()
                            val p = plDef.await()
                            val pr = profDef.await()
                            _onlineAudioResults.value = a
                            _onlinePlaylistResults.value = p
                            _onlineProfileResults.value = pr
                            if (a.isEmpty() && p.isEmpty() && pr.isEmpty()) {
                                _onlineSearchError.value = vmTr("No results found", "Aucun résultat trouvé", "لم يتم العثور على نتائج")
                            }
                        }
                    }
                    kurei.plait.app.data.remote.SearchContentType.AUDIO -> {
                        val res = kurei.plait.app.data.remote.OnlineSearchEngine.searchAudio(q, src)
                        _onlineAudioResults.value = res
                        if (res.isEmpty()) _onlineSearchError.value = vmTr("No audio results found", "Aucun résultat audio trouvé", "لم يتم العثور على مقاطع صوتية")
                    }
                    kurei.plait.app.data.remote.SearchContentType.PLAYLISTS -> {
                        val res = kurei.plait.app.data.remote.OnlineSearchEngine.searchPlaylists(q, src)
                        _onlinePlaylistResults.value = res
                        if (res.isEmpty()) _onlineSearchError.value = vmTr("No playlists found", "Aucune playlist trouvée", "لم يتم العثور على قوائم تشغيل")
                    }
                    kurei.plait.app.data.remote.SearchContentType.PROFILES -> {
                        val res = kurei.plait.app.data.remote.OnlineSearchEngine.searchProfiles(q, src)
                        _onlineProfileResults.value = res
                        if (res.isEmpty()) _onlineSearchError.value = vmTr("No profiles found", "Aucun profil trouvé", "لم يتم العثور على حسابات")
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _onlineSearchError.value = e.message ?: vmTr("Search failed", "Échec de la recherche", "فشل البحث")
            } finally {
                _onlineSearching.value = false
            }
        }
    }

    fun playOnlineAudio(item: kurei.plait.app.data.remote.SearchAudioResult, list: List<kurei.plait.app.data.remote.SearchAudioResult>) {
        searchStore.markVisited(item.videoId)
        val tracks = list.map { it.toTrackEntity() }
        val idx = list.indexOfFirst { it.videoId == item.videoId }.coerceAtLeast(0)
        connection.playQueue(tracks, idx)
    }

    fun resumeFromListeningHistory(entry: kurei.plait.app.data.remote.ListeningHistoryEntry) {
        searchStore.markVisited(entry.videoId)
        val startPos = if (entry.durationMs > 0L && entry.positionMs >= entry.durationMs - 3000L) 0L else entry.positionMs
        connection.playQueue(listOf(entry.toTrackEntity()), 0, startPositionMs = startPos)
    }

    fun downloadOnlineAudio(
        item: kurei.plait.app.data.remote.SearchAudioResult,
        mode: kurei.plait.app.data.DownloadSaveMode? = null,
        existingPlaylistId: String? = null,
    ) {
        val entity = item.toTrackEntity()
        val effectiveMode = mode ?: settings.downloadSaveMode.value
        val targetPlId = existingPlaylistId ?: settings.downloadTargetPlaylistId.value
        viewModelScope.launch {
            runCatching {
                repo.ensureTrackSavedForDownload(entity, effectiveMode, targetPlId)
            }
        }
        downloader.enqueueTracks(item.title, listOf(entity), openDialog = true)
    }

    fun toggleFollowCreator(
        name: String,
        channelUrl: String = "",
        source: kurei.plait.app.data.remote.SearchSource = kurei.plait.app.data.remote.SearchSource.YOUTUBE,
    ) {
        val nowFollowed = searchStore.toggleFollow(name, channelUrl, source)
        _messages.tryEmit(
            if (nowFollowed) vmTr("Following $name", "Abonné à $name", "تتم متابعة $name")
            else vmTr("Unfollowed $name", "Désabonné de $name", "تم إلغاء متابعة $name")
        )
        if (nowFollowed) {
            kurei.plait.app.data.remote.CreatorNotifier.schedulePeriodicSync(getApplication())
            syncFollowedCreators(force = true)
        } else if (searchStore.followed.value.none { it.notifyEnabled }) {
            kurei.plait.app.data.remote.CreatorNotifier.cancelPeriodicSync(getApplication())
        }
    }

    fun setCreatorNotifyEnabled(id: String, name: String, enabled: Boolean) {
        searchStore.setCreatorNotifyEnabled(id, enabled)
        _messages.tryEmit(
            if (enabled) vmTr("Notifications enabled for $name", "Notifications activées pour $name", "تم تفعيل الإشعارات لـ $name")
            else vmTr("Notifications disabled for $name", "Notifications désactivées pour $name", "تم إيقاف الإشعارات لـ $name")
        )
        if (searchStore.followed.value.any { it.notifyEnabled }) {
            kurei.plait.app.data.remote.CreatorNotifier.schedulePeriodicSync(getApplication())
        } else {
            kurei.plait.app.data.remote.CreatorNotifier.cancelPeriodicSync(getApplication())
        }
    }

    fun unfollowCreator(id: String, name: String) {
        searchStore.unfollow(id)
        _messages.tryEmit(vmTr("Unfollowed $name", "Désabonné de $name", "تم إلغاء متابعة $name"))
        if (searchStore.followed.value.none { it.notifyEnabled }) {
            kurei.plait.app.data.remote.CreatorNotifier.cancelPeriodicSync(getApplication())
        }
    }

    /** Refreshes latest uploads from followed creators (at most once per hour unless [force]). */
    fun syncFollowedCreators(force: Boolean = false) {
        if (!settings.hasInternet()) return
        if (!force && settings.pauseBackgroundSync()) return
        val followed = searchStore.followed.value
        if (followed.isEmpty()) return
        if (followSyncJob?.isActive == true) return
        followSyncJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val toCheck = if (force) followed else followed.filter { (now - it.lastCheckedAt) >= AUTO_SYNC_INTERVAL_MS }
            if (toCheck.isEmpty()) return@launch
            val collected = mutableListOf<kurei.plait.app.data.remote.SearchAudioResult>()
            val muted = settings.areNotificationsMuted.value
            for (c in toCheck.take(12)) {
                val uploads = runCatching {
                    kurei.plait.app.data.remote.OnlineSearchEngine.fetchLatestFromCreator(c, limit = 5)
                }.getOrDefault(emptyList())
                if (uploads.isNotEmpty()) {
                    collected.addAll(uploads)
                    val newest = uploads.first()
                    if (c.notifyEnabled && c.lastSeenVideoId.isNotBlank() && newest.videoId != c.lastSeenVideoId) {
                        notificationRepo.pushLocalNotification(
                            id = "follow_${c.id}_${newest.videoId}",
                            title = "New from ${c.name}",
                            message = newest.title,
                            actionType = "creator_upload",
                            actionUrl = "${c.source.name}|${c.name}|${c.channelUrl}",
                            durationSeconds = 6,
                            coverUrl = newest.thumbnailUrl,
                            badgeText = "NEW",
                        )
                        if (!muted) {
                            kurei.plait.app.data.remote.CreatorNotifier.notifyNewUpload(
                                context = getApplication(),
                                creatorName = c.name,
                                videoTitle = newest.title,
                                videoId = newest.videoId,
                            )
                        }
                    }
                    searchStore.updateCreatorChecked(c.id, newest.videoId, now)
                }
            }
            if (collected.isNotEmpty()) {
                val merged = (collected + searchStore.latestFeed.value).distinctBy { it.videoId }.take(30)
                searchStore.updateLatestFeed(merged)
            }
        }
    }

    fun consumeScrollToTrack() { _scrollToTrackId.value = null }

    fun setOfflineMode(enabled: Boolean) {
        _offlineMode.value = enabled
    }

    fun updatePlaylistMeta(playlistId: String, newTitle: String, pickedCoverUri: String?, originalCoverUri: String? = null) {
        val clean = newTitle.trim()
        val effectiveTitle = if (playlistId == "plait_favourites") "Favourites" else clean
        if (effectiveTitle.isEmpty()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<Application>()
            val dir = java.io.File(app.filesDir, "playlist_covers").apply { mkdirs() }
            val safeName = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_")

            // Persist the original uncropped image alongside so "Calibrate cover" always starts from the full photo
            if (!originalCoverUri.isNullOrBlank() && originalCoverUri.startsWith("content://")) {
                runCatching {
                    val origFile = java.io.File(dir, "${safeName}_orig.jpg")
                    app.contentResolver.openInputStream(android.net.Uri.parse(originalCoverUri))?.use { input ->
                        origFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            } else if (pickedCoverUri.isNullOrBlank()) {
                runCatching { java.io.File(dir, "${safeName}_orig.jpg").delete() }
            }

            val savedCover = when {
                pickedCoverUri.isNullOrBlank() -> null
                pickedCoverUri.startsWith("content://") -> {
                    runCatching {
                        val outFile = java.io.File(dir, "${safeName}_${System.currentTimeMillis()}.jpg")
                        app.contentResolver.openInputStream(android.net.Uri.parse(pickedCoverUri))?.use { input ->
                            outFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        outFile.toURI().toString()
                    }.getOrNull() ?: pickedCoverUri
                }
                else -> pickedCoverUri
            }
            repo.updatePlaylistMeta(playlistId, effectiveTitle, savedCover)
            _messages.tryEmit(vmTr("Playlist updated", "Playlist mise à jour", "تم تحديث قائمة التشغيل"))
        }
    }

    fun openPlaylist(id: String?, offline: Boolean = false) {
        _offlineMode.value = offline
        selectedPlaylistId.value = id
        selectedPresetPref.value = null
    }

    fun openCurrentTrackInPlaylist(item: androidx.media3.common.MediaItem?) {
        if (item == null) return
        val extras = item.mediaMetadata.extras
        val extraPid = extras?.getString(kurei.plait.app.player.EXTRA_PLAYLIST_ID)?.takeIf { it.isNotBlank() }
        val extraTid = extras?.getLong(kurei.plait.app.player.KeyframeController.EXTRA_TRACK_ID, -1L)?.takeIf { it > 0L }
        viewModelScope.launch {
            val resolved = if (extraPid != null && extraTid != null) {
                extraPid to extraTid
            } else {
                val track = repo.findTrackByVideoId(item.mediaId) ?: return@launch
                track.playlistId to track.id
            }
            val (pid, tid) = resolved
            if (pid.isBlank()) return@launch
            if (_lookedUpVideo.value != null) closeVideoPage()
            if (selectedPlaylistId.value != pid) {
                openPlaylist(pid, offline = _offlineMode.value)
            }
            _scrollToTrackId.value = tid
        }
    }

    fun selectPreset(id: Long) { selectedPresetPref.value = id }

    private fun launchBusy(block: suspend () -> Unit) = viewModelScope.launch {
        _busy.value = true
        try { block() } catch (e: Exception) {
            _messages.tryEmit(e.message ?: e.javaClass.simpleName)
        } finally { _busy.value = false }
    }

    private val _dupGroups = MutableStateFlow<List<kurei.plait.app.data.DupGroup>?>(null)
    val dupGroups = _dupGroups.asStateFlow()

    private val _importProgress = MutableStateFlow<kurei.plait.app.data.remote.ImportProgress?>(null)
    val importProgress = _importProgress.asStateFlow()
    private var importJob: kotlinx.coroutines.Job? = null

    fun cancelImport() {
        importJob?.cancel()
        importJob = null
        _importProgress.value = null
        _busy.value = false
    }

    /**
     * Imports several playlist URLs. [onFinished] gets the (url, error) pairs that failed
     * (empty = everything imported). With 2+ successes the imported playlists are scanned for
     * duplicate song titles.
     */
    fun importPlaylists(urls: List<String>, onFinished: (List<Pair<String, String>>) -> Unit) {
        val clean = urls.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        importJob?.cancel()
        importJob = viewModelScope.launch {
            _busy.value = true
            _importProgress.value = kurei.plait.app.data.remote.ImportProgress(overallPercent = 5)
            val failed = ArrayList<Pair<String, String>>()
            val okIds = ArrayList<String>()
            try {
                clean.forEachIndexed { idx, url ->
                    try {
                        val r = repo.importOrSync(url) { p ->
                            val slice = 100f / clean.size
                            val overall = ((idx * slice) + (p.overallPercent * slice / 100f)).toInt().coerceIn(0, 100)
                            _importProgress.value = p.copy(overallPercent = overall)
                        }
                        okIds += r.playlistId
                        downloader.prefetchSizes(r.videoIds)
                        _messages.tryEmit(
                            vmTr(
                                "Imported \"${r.title}\" (${r.total} tracks)",
                                "\"${r.title}\" importée (${r.total} pistes)",
                                "تم استيراد \"${r.title}\" (${r.total} مقطع)",
                            )
                        )
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed += url to (
                            if (e is org.schabi.newpipe.extractor.exceptions.ParsingException || e is IllegalArgumentException)
                                vmTr(
                                    "Not a valid playlist URL, or the playlist is private/unavailable.",
                                    "URL de playlist invalide, ou la playlist est privée/indisponible.",
                                    "رابط قائمة التشغيل غير صالح، أو أن القائمة خاصة/غير متوفرة.",
                                )
                            else "${e.javaClass.simpleName}: ${e.message}"
                            )
                    }
                }
                if (okIds.size >= 2) {
                    val groups = repo.findDuplicates(okIds)
                    if (groups.isNotEmpty()) _dupGroups.value = groups
                }
                onFinished(failed)
            } finally {
                _importProgress.value = null
                _busy.value = false
                importJob = null
            }
        }
    }

    /** [discard] = trackIds to hide (the copies the user did not keep). */
    fun resolveDuplicates(discard: List<Long>) {
        val groups = _dupGroups.value ?: return
        _dupGroups.value = null
        if (discard.isEmpty()) return
        val playlistOf = groups.flatMap { it.copies }.associate { it.trackId to it.playlistId }
        viewModelScope.launch {
            repo.discardTracks(discard, playlistOf)
            _messages.tryEmit(
                vmTr(
                    "Discarded ${discard.size} duplicate(s) (hidden, not deleted)",
                    "${discard.size} doublon(s) masqué(s) (non supprimés)",
                    "تم استبعاد ${discard.size} مكرر (مخفي، غير محذوف)",
                )
            )
        }
    }

    fun dismissDuplicates() { _dupGroups.value = null }

    private var autoSyncJob: kotlinx.coroutines.Job? = null

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            repo.ensureStarterPlaylistSeeded(getApplication())
        }
        autoSyncStalePlaylists()
    }

    fun sync() {
        val id = selectedPlaylistId.value ?: return
        launchBusy {
            val r = repo.resync(id)
            downloader.prefetchSizes(r.videoIds)
            _messages.tryEmit(
                if (r.added == 0) vmTr("Already up to date", "Déjà à jour", "القائمة محدّثة بالفعل")
                else vmTr("Added ${r.added} new tracks", "${r.added} nouvelles pistes ajoutées", "تمت إضافة ${r.added} مقاطع جديدة")
            )
        }
    }

    /**
     * Silently checks remote playlists for updates on app open/resume, at most once per hour per playlist.
     */
    fun autoSyncStalePlaylists() {
        if (!settings.hasInternet() || settings.pauseBackgroundSync()) return
        if (autoSyncJob?.isActive == true) return
        autoSyncJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val stale = runCatching { repo.getAllPlaylists() }.getOrDefault(emptyList())
                .filter { it.sourceUrl.isNotBlank() && (now - it.lastSyncedAt) >= AUTO_SYNC_INTERVAL_MS }
            if (stale.isEmpty()) return@launch

            var totalAdded = 0
            for (pl in stale) {
                if (!settings.hasInternet()) break
                runCatching {
                    val r = repo.resync(pl.playlistId)
                    if (r.added > 0) {
                        totalAdded += r.added
                        downloader.prefetchSizes(r.videoIds)
                        val itemWord = if (r.added == 1) "item has" else "items have"
                        val cover = playlists.value.firstOrNull { it.playlist.playlistId == pl.playlistId }?.coverUrl
                            ?: pl.customCoverUri
                        notificationRepo.pushLocalNotification(
                            id = "sync_${pl.playlistId}_${System.currentTimeMillis()}",
                            title = "Playlist updated",
                            message = "${r.added} $itemWord been added to the \"${r.title}\" playlist",
                            actionType = "playlist_update",
                            actionUrl = pl.playlistId,
                            durationSeconds = 6,
                            coverUrl = cover,
                            badgeText = "+${r.added}",
                        )
                    }
                }
            }
            if (totalAdded > 0) {
                _messages.tryEmit(
                    vmTr(
                        "Auto-synced playlists: +$totalAdded new track(s)",
                        "Playlists synchronisées : +$totalAdded nouvelle(s) piste(s)",
                        "تمت مزامنة القوائم تلقائياً: +$totalAdded مقاطع جديدة",
                    )
                )
            }
        }
    }

    companion object {
        private const val AUTO_SYNC_INTERVAL_MS = 60L * 60L * 1000L // 1 hour
    }

    fun observeKeyframe(trackId: Long) = repo.keyframe(trackId)

    fun saveKeyframe(trackId: Long, k: kurei.plait.app.data.local.TrackKeyframeEntity?) {
        viewModelScope.launch { repo.saveKeyframe(trackId, k) }
    }

    fun exportCurrent(includeSettings: Boolean, onJson: (String) -> Unit) {
        val id = selectedPlaylistId.value ?: return
        viewModelScope.launch {
            try { onJson(repo.exportPlaylist(id, includeSettings)) } catch (e: Exception) {
                _messages.tryEmit(e.message ?: "Export failed")
            }
        }
    }

    fun importShared(text: String, onResult: (String, Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val r = repo.importShared(text)
                onResult("Imported \"${r.title}\": ${r.tracks} tracks, ${r.presetsAdded} preset(s)", true)
            } catch (e: kurei.plait.app.domain.share.ShareParseException) {
                onResult(e.message ?: "Invalid export", false)
            } catch (e: Exception) {
                onResult(e.message ?: "Import failed", false)
            }
        }
    }

    suspend fun getBackupCounts(): kurei.plait.app.domain.share.BackupCounts =
        repo.getBackupCounts(searchStore.followed.value.size)

    fun exportSelectiveBackup(
        selection: kurei.plait.app.domain.share.BackupSelection,
        onResult: (String?, String?) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val json = repo.exportSelectiveBackup(selection, searchStore.followed.value)
                onResult(json, null)
            } catch (e: Exception) {
                onResult(null, e.message ?: "Export failed")
            }
        }
    }

    fun importSelectiveBackup(
        parsed: kurei.plait.app.domain.share.ParsedBackup,
        selection: kurei.plait.app.domain.share.BackupSelection,
        onResult: (String, Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val summary = repo.importSelectiveBackup(parsed, selection) { creators ->
                    searchStore.importFollowed(creators)
                }
                onResult(summary.formatSummary(), true)
            } catch (e: Exception) {
                onResult(e.message ?: "Import failed", false)
            }
        }
    }

    fun deletePlaylist(id: String) = viewModelScope.launch {
        repo.deletePlaylist(id)
    }

    fun deletePlaylists(ids: Collection<String>, deleteDownloadedFiles: Boolean = false) = viewModelScope.launch {
        val videoIds = if (deleteDownloadedFiles) {
            ids.flatMap { repo.getPlaylistTrackVideoIds(it) }.distinct()
        } else {
            emptyList()
        }
        ids.forEach { repo.deletePlaylist(it) }
        if (deleteDownloadedFiles && videoIds.isNotEmpty()) {
            val removed = downloader.deleteDownloadedTracks(videoIds)
            if (removed > 0) {
                _messages.tryEmit(
                    vmTr(
                        "Deleted $removed downloaded file(s) from device",
                        "$removed fichier(s) téléchargé(s) supprimé(s) de l'appareil",
                        "تم حذف $removed من الملفات المحمّلة من الجهاز",
                    )
                )
            }
        }
    }

    fun createPreset(name: String) {
        val pid = selectedPlaylistId.value ?: return
        viewModelScope.launch {
            try {
                selectedPresetPref.value = repo.createPreset(pid, name, activePresetId.value)
            } catch (e: IllegalArgumentException) { _messages.tryEmit(e.message ?: "Invalid name") }
        }
    }

    /** The first preset ever created for a playlist ("Original") can't be renamed or deleted. */
    fun isOriginal(presetId: Long?): Boolean = presetId != null && presets.value.firstOrNull()?.presetId == presetId

    fun renamePreset(name: String) {
        val pid = selectedPlaylistId.value ?: return
        val id = activePresetId.value ?: return
        if (isOriginal(id)) return
        viewModelScope.launch {
            try { repo.renamePreset(pid, id, name) } catch (e: IllegalArgumentException) {
                _messages.tryEmit(e.message ?: "Invalid name")
            }
        }
    }

    fun deleteActivePreset() {
        val id = activePresetId.value ?: return
        if (isOriginal(id)) {
            _messages.tryEmit(
                vmTr(
                    "The original preset can't be deleted",
                    "Le préréglage original ne peut pas être supprimé",
                    "لا يمكن حذف الإعداد الأصلي",
                )
            )
            return
        }
        viewModelScope.launch { repo.deletePreset(id); selectedPresetPref.value = null }
    }

    fun saveOrder(trackIds: List<Long>) {
        val id = activePresetId.value ?: return
        viewModelScope.launch { repo.saveOrder(id, trackIds) }
    }

    fun toggleHidden(row: PresetTrackRow) {
        val id = activePresetId.value ?: return
        val newHidden = !row.isHidden
        if (newHidden) connection.removeFromQueue(setOf(row.track.videoId))
        viewModelScope.launch { repo.setHidden(id, row.track.id, newHidden) }
    }

    private val _lookedUpVideo = MutableStateFlow<kurei.plait.app.data.remote.RemoteTrack?>(null)
    val lookedUpVideo = _lookedUpVideo.asStateFlow()

    fun isPlaylistUrl(url: String) = fetcher.isPlaylistUrl(url)

    fun lookupVideo(url: String) = launchBusy {
        val resolved = fetcher.resolveShortlink(url)
        if (fetcher.isPlaylistUrl(resolved)) {
            val r = repo.importOrSync(resolved)
            downloader.prefetchSizes(r.videoIds)
            _messages.tryEmit(
                vmTr(
                    "Imported \"${r.title}\" (${r.total} tracks)",
                    "\"${r.title}\" importée (${r.total} pistes)",
                    "تم استيراد \"${r.title}\" (${r.total} مقطع)",
                )
            )
        } else {
            _lookedUpVideo.value = fetcher.fetchVideo(resolved)
        }
    }

    fun closeVideoPage() { _lookedUpVideo.value = null }

    fun playSingleVideo(track: kurei.plait.app.data.remote.RemoteTrack) {
        val t = kurei.plait.app.data.local.TrackEntity(
            id = 0, playlistId = "", videoId = track.videoId, title = track.title,
            channel = track.channel, durationSeconds = track.durationSeconds, thumbnailUrl = track.thumbnailUrl,
        )
        connection.playQueue(listOf(t), 0)
    }

    fun createEmptyPlaylist(title: String) = viewModelScope.launch {
        repo.createEmptyPlaylist(title)
        _messages.tryEmit(
            vmTr(
                "Created \"${title.trim()}\"",
                "\"${title.trim()}\" créée",
                "تم إنشاء \"${title.trim()}\"",
            )
        )
    }

    fun savePlaylistOrder(orderedIds: List<String>) = viewModelScope.launch {
        repo.savePlaylistOrder(orderedIds)
    }

    fun observePlaylistsContaining(videoId: String) = repo.observePlaylistsContaining(videoId)

    /** Adds one or more newline-separated video or playlist URLs to the currently open playlist. */
    fun addElementsToCurrent(rawLinks: String, onDone: (Int, List<String>) -> Unit) {
        val pid = selectedPlaylistId.value ?: return
        val lines = rawLinks.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return
        viewModelScope.launch {
            _busy.value = true
            var added = 0
            val errors = ArrayList<String>()
            try {
                for (url in lines) {
                    try {
                        val resolved = fetcher.resolveShortlink(url)
                        val tracks = if (fetcher.isPlaylistUrl(resolved)) fetcher.fetch(resolved).tracks else listOf(fetcher.fetchVideo(resolved))
                        added += repo.addTracksToPlaylist(pid, tracks)
                        downloader.prefetchSizes(tracks.map { it.videoId })
                    } catch (e: Exception) {
                        errors += "${url.takeLast(35)}: ${e.message ?: "Failed"}"
                    }
                }
                if (added > 0) {
                    _messages.tryEmit(
                        vmTr(
                            "Added $added track(s)",
                            "$added piste(s) ajoutée(s)",
                            "تمت إضافة $added مقطع",
                        )
                    )
                }
            } finally {
                _busy.value = false
                onDone(added, errors)
            }
        }
    }

    fun addVideoToPlaylist(playlistId: String, playlistTitle: String, track: kurei.plait.app.data.remote.RemoteTrack) =
        viewModelScope.launch {
            val added = repo.addTrackToPlaylist(playlistId, track)
            if (added) downloader.prefetchSizes(listOf(track.videoId))
            _messages.tryEmit(
                if (added) vmTr("Added to \"$playlistTitle\"", "Ajouté à \"$playlistTitle\"", "تمت الإضافة إلى \"$playlistTitle\"")
                else vmTr("Already in \"$playlistTitle\"", "Déjà dans \"$playlistTitle\"", "موجود بالفعل في \"$playlistTitle\"")
            )
        }

    fun createPlaylistWithVideo(title: String, track: kurei.plait.app.data.remote.RemoteTrack) =
        viewModelScope.launch {
            val id = repo.createEmptyPlaylist(title)
            repo.addTrackToPlaylist(id, track)
            downloader.prefetchSizes(listOf(track.videoId))
            _messages.tryEmit(
                vmTr(
                    "Created \"${title.trim()}\" and added track",
                    "\"${title.trim()}\" créée et piste ajoutée",
                    "تم إنشاء \"${title.trim()}\" وإضافة المقطع",
                )
            )
        }

    fun exportText(): String? {
        val pl = playlist.value ?: return null
        return TracklistExporter.export(pl, rows.value)
    }

    /** Returns a human-readable result line. */
    fun applyCommand(script: String, onResult: (String, Boolean) -> Unit) {
        val pid = selectedPlaylistId.value
        val active = activePresetId.value
        if (pid == null || active == null) return
        viewModelScope.launch {
            try {
                val cmd = CommandParser.parse(script)
                val r = repo.applyCommand(pid, active, cmd)
                if (cmd.hide.isNotEmpty()) connection.removeFromQueue(cmd.hide.toSet())
                selectedPresetPref.value = r.presetId
                val msg = buildString {
                    append("Applied to \"${r.presetName}\": ${r.placed} ordered")
                    if (r.hidden > 0) append(", ${r.hidden} hidden")
                    if (r.unknownIds.isNotEmpty()) append(". Ignored ${r.unknownIds.size} unknown ID(s)")
                }
                onResult(msg, true)
            } catch (e: CommandParseException) {
                onResult(e.message ?: "Invalid script", false)
            } catch (e: Exception) {
                onResult(e.message ?: "Failed", false)
            }
        }
    }

    fun importFolder(treeUri: android.net.Uri) = launchBusy {
        val r = repo.importFolder(getApplication(), treeUri)
        _messages.tryEmit(
            vmTr(
                "Loaded \"${r.title}\" (${r.total} tracks)",
                "\"${r.title}\" chargée (${r.total} pistes)",
                "تم تحميل \"${r.title}\" (${r.total} مقطع)",
            )
        )
    }

    fun addTrackToOtherPlaylist(playlistId: String, playlistTitle: String, track: kurei.plait.app.data.local.TrackEntity) =
        viewModelScope.launch {
            val added = repo.addTrackEntityToPlaylist(playlistId, track)
            _messages.tryEmit(
                if (added) vmTr("Added to \"$playlistTitle\"", "Ajouté à \"$playlistTitle\"", "تمت الإضافة إلى \"$playlistTitle\"")
                else vmTr("Already in \"$playlistTitle\"", "Déjà dans \"$playlistTitle\"", "موجود بالفعل في \"$playlistTitle\"")
            )
        }

    fun prepareDownloadPlaylist() {
        val title = playlist.value?.title ?: vmTr("Playlist", "Playlist", "قائمة التشغيل")
        val downloaded = downloadedVideoIds.value
        val toDownload = rows.value.map { it.track }
            .filter { !it.videoId.startsWith("local_") && it.videoId !in downloaded }
        if (toDownload.isEmpty()) {
            _messages.tryEmit(
                vmTr(
                    "All tracks are already downloaded",
                    "Toutes les pistes sont déjà téléchargées",
                    "جميع المقاطع محمّلة بالفعل",
                )
            )
        } else {
            downloader.prepare(title, toDownload)
        }
    }

    fun prepareDownloadPlaylists(playlistIds: List<String>) {
        if (playlistIds.isEmpty()) return
        viewModelScope.launch {
            val downloaded = downloadedVideoIds.value
            val seen = HashSet<String>()
            val toDownload = ArrayList<kurei.plait.app.data.local.TrackEntity>()
            val titles = ArrayList<String>()
            val byId = playlists.value.associateBy { it.playlist.playlistId }
            for (pid in playlistIds) {
                byId[pid]?.playlist?.title?.let { titles += it }
                val tracks = repo.getPlayableTracks(pid)
                for (t in tracks) {
                    if (!t.videoId.startsWith("local_") && t.videoId !in downloaded && seen.add(t.videoId)) {
                        toDownload += t
                    }
                }
            }
            if (toDownload.isEmpty()) {
                _messages.tryEmit(
                    vmTr(
                        "All tracks are already downloaded",
                        "Toutes les pistes sont déjà téléchargées",
                        "جميع المقاطع محمّلة بالفعل",
                    )
                )
            } else {
                val label = when {
                    titles.size == 1 -> titles.first()
                    titles.isNotEmpty() -> vmTr(
                        "${titles.size} playlists",
                        "${titles.size} playlists",
                        "${titles.size} قوائم تشغيل",
                    )
                    else -> vmTr("Playlists", "Playlists", "قوائم التشغيل")
                }
                downloader.prepare(label, toDownload)
            }
        }
    }

    fun prepareDownloadTrack(track: kurei.plait.app.data.local.TrackEntity) {
        downloader.prepare(track.title, listOf(track))
    }

    fun deleteDownloadedTracks(videoIds: Collection<String>) {
        if (videoIds.isEmpty()) return
        viewModelScope.launch {
            val count = downloader.deleteDownloadedTracks(videoIds)
            if (count > 0) {
                _messages.tryEmit(
                    vmTr(
                        "Deleted $count downloaded track(s)",
                        "$count titre(s) téléchargé(s) supprimé(s)",
                        "تم حذف $count من المقاطع المحمّلة",
                    )
                )
            }
        }
    }

    fun prepareDownloadSingleVideo(track: kurei.plait.app.data.remote.RemoteTrack) {
        val entity = kurei.plait.app.data.local.TrackEntity(
            id = 0, playlistId = "", videoId = track.videoId, title = track.title,
            channel = track.channel, durationSeconds = track.durationSeconds, thumbnailUrl = track.thumbnailUrl,
        )
        viewModelScope.launch {
            runCatching {
                if (repo.getPlaylistsForVideoId(track.videoId).isEmpty()) {
                    repo.ensureTrackSavedForDownload(
                        entity,
                        kurei.plait.app.data.DownloadSaveMode.DOWNLOADS_PLAYLIST,
                        null,
                    )
                }
            }
        }
        downloader.prepare(track.title, listOf(entity))
    }

    fun play(index: Int, shuffle: Boolean? = null) {
        val downloaded = downloadedVideoIds.value
        val effectiveOffline = _offlineMode.value || !settings.hasInternet()
        val tracks = rows.value.filter { !it.isHidden }
            .map { it.track }
            .filter { !effectiveOffline || it.localUri != null || it.videoId in downloaded }
        if (tracks.isEmpty() && effectiveOffline) {
            _messages.tryEmit(
                vmTr(
                    "No downloaded tracks available offline",
                    "Aucune piste téléchargée disponible hors ligne",
                    "لا توجد مقاطع محمّلة متاحة بدون إنترنت",
                )
            )
            return
        }
        if (index in tracks.indices || index == 0) connection.playQueue(tracks, index, shuffle)
    }

    fun playPlaylistFromStart(playlistId: String, offline: Boolean = false) {
        viewModelScope.launch {
            val downloaded = repo.getAllDownloadedVideoIds().toSet()
            val effectiveOffline = offline || !settings.hasInternet()
            val tracks = repo.getPlayableTracks(playlistId)
                .filter { !effectiveOffline || it.localUri != null || it.videoId in downloaded }
            if (tracks.isNotEmpty()) {
                connection.playQueue(tracks, 0)
            } else {
                _messages.tryEmit(
                    if (effectiveOffline) vmTr("No downloaded tracks in this playlist", "Aucune piste téléchargée dans cette playlist", "لا توجد مقاطع محمّلة في هذه القائمة")
                    else vmTr("Playlist has no playable tracks", "Cette playlist ne contient aucune piste lisible", "لا توجد مقاطع قابلة للتشغيل في هذه القائمة")
                )
            }
        }
    }

    fun playTrack(row: PresetTrackRow) {
        val downloaded = downloadedVideoIds.value
        val effectiveOffline = _offlineMode.value || !settings.hasInternet()
        val visible = rows.value.filter { !it.isHidden }
            .filter { !effectiveOffline || it.track.localUri != null || it.track.videoId in downloaded }
        val idx = visible.indexOfFirst { it.track.id == row.track.id }
        if (idx >= 0) connection.playQueue(visible.map { it.track }, idx)
    }
}
