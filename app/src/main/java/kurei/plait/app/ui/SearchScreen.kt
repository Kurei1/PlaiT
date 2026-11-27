package kurei.plait.app.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.data.local.LibraryCreatorRow
import kurei.plait.app.data.remote.FollowedCreator
import kurei.plait.app.data.remote.ListeningHistoryEntry
import kurei.plait.app.data.remote.SearchAudioResult
import kurei.plait.app.data.remote.SearchContentType
import kurei.plait.app.data.remote.SearchPlaylistResult
import kurei.plait.app.data.remote.SearchProfileResult
import kurei.plait.app.data.remote.SearchSource
import kurei.plait.app.data.remote.SourceIds
import kurei.plait.app.domain.command.TracklistExporter
import kotlin.math.abs

private val YtRed = Color(0xFFFF2D46)
private val ScOrange = Color(0xFFFF6A00)
private val AccentViolet = Color(0xFFB692FF)

private val AvatarGradients = listOf(
    listOf(Color(0xFF6366F1), Color(0xFF312E81)),
    listOf(Color(0xFF10B981), Color(0xFF064E3B)),
    listOf(Color(0xFFF97316), Color(0xFF9A3412)),
    listOf(Color(0xFF0EA5E9), Color(0xFF0C4A6E)),
    listOf(Color(0xFFE11D48), Color(0xFF881337)),
    listOf(Color(0xFF8B5CF6), Color(0xFF4C1D95)),
)

private fun initialsOf(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> "${parts[0].first()}${parts[1].first()}".uppercase()
    }
}

private fun gradientFor(name: String): Brush {
    val idx = abs(name.hashCode()) % AvatarGradients.size
    return Brush.linearGradient(AvatarGradients[idx])
}

@Composable
@ReadOnlyComposable
private fun sourceLabel(source: SearchSource): String = when (source) {
    SearchSource.ALL -> tr("All", "Tout", "الكل")
    SearchSource.YOUTUBE -> tr("YouTube", "YouTube", "يوتيوب")
    SearchSource.SOUNDCLOUD -> tr("SoundCloud", "SoundCloud", "ساوند كلاود")
}

@Composable
@ReadOnlyComposable
private fun contentTypeLabel(type: SearchContentType): String = when (type) {
    SearchContentType.AUDIO -> tr("Audio", "Audio", "صوتيات")
    SearchContentType.PLAYLISTS -> tr("Playlists", "Playlists", "قوائم التشغيل")
    SearchContentType.PROFILES -> tr("Profiles", "Profils", "الحسابات")
}

@Composable
@ReadOnlyComposable
private fun localizeSearchError(err: String): String = when (err) {
    "No internet connection" -> tr("No internet connection", "Aucune connexion Internet", "لا يوجد اتصال بالإنترنت")
    "No results found" -> tr("No results found", "Aucun résultat trouvé", "لم يتم العثور على نتائج")
    "No audio results found" -> tr("No audio results found", "Aucun résultat audio trouvé", "لم يتم العثور على نتائج صوتية")
    "No playlists found" -> tr("No playlists found", "Aucune playlist trouvée", "لم يتم العثور على قوائم تشغيل")
    "No profiles found" -> tr("No profiles found", "Aucun profil trouvé", "لم يتم العثور على حسابات")
    "Search failed" -> tr("Search failed", "Échec de la recherche", "فشل البحث")
    else -> err
}

@Composable
@ReadOnlyComposable
private fun localizeTotalUploads(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return when (LocalAppLanguage.current) {
        AppLanguage.FR -> trimmed
            .replace(Regex("(?i)\\bvideos\\b"), "vidéos")
            .replace(Regex("(?i)\\bvideo\\b"), "vidéo")
            .replace(Regex("(?i)\\btracks\\b"), "pistes")
            .replace(Regex("(?i)\\btrack\\b"), "piste")
            .uppercase()
        AppLanguage.AR -> trimmed
            .replace(Regex("(?i)\\bvideos?\\b"), "فيديو")
            .replace(Regex("(?i)\\btracks?\\b"), "مقطع")
        else -> trimmed.uppercase()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchContentPage(
    vm: MainViewModel,
    playerState: PlayerUiState?,
    hasUnreadNotifs: Boolean = false,
    isNotificationsMuted: Boolean = false,
    onOpenNotifications: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val sectionPrefs = remember(context) {
        context.getSharedPreferences("plait_search_sections", Context.MODE_PRIVATE)
    }
    var hideFollowingSection by remember { mutableStateOf(sectionPrefs.getBoolean("hide_following", false)) }
    var hideLibrarySection by remember { mutableStateOf(sectionPrefs.getBoolean("hide_library_creators", false)) }
    var hideLatestSection by remember { mutableStateOf(sectionPrefs.getBoolean("hide_latest_feed", false)) }

    var searchOpen by remember { mutableStateOf(false) }
    var showListeningHistory by remember { mutableStateOf(false) }
    var showAllLibraryCreators by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }
    var showManageSheet by remember { mutableStateOf(false) }
    var addToPlaylistItem by remember { mutableStateOf<SearchAudioResult?>(null) }

    val searchSource by vm.searchSource.collectAsState()
    val contentType by vm.searchContentType.collectAsState()
    val history by vm.searchStore.history.collectAsState()
    val followed by vm.searchStore.followed.collectAsState()
    val latestFeed by vm.searchStore.latestFeed.collectAsState()
    val creatorMeta by vm.searchStore.creatorMeta.collectAsState()
    val visitedIds by vm.searchStore.visitedVideoIds.collectAsState()
    val listeningHistory by vm.searchStore.listeningHistory.collectAsState()
    val listeningHistoryEnabled by vm.searchStore.listeningHistoryEnabled.collectAsState()
    val libraryCreators by vm.libraryCreators.collectAsState()
    val openedCreator by vm.openedCreatorName.collectAsState()
    val creatorProfile by vm.creatorProfile.collectAsState()
    val creatorProfileLoading by vm.creatorProfileLoading.collectAsState()
    val creatorLoadingMore by vm.creatorLoadingMore.collectAsState()
    val creatorHasMore by vm.creatorHasMore.collectAsState()
    val creatorSearchResults by vm.creatorSearchResults.collectAsState()
    val creatorSearching by vm.creatorSearching.collectAsState()
    val audioResults by vm.onlineAudioResults.collectAsState()
    val playlistResults by vm.onlinePlaylistResults.collectAsState()
    val profileResults by vm.onlineProfileResults.collectAsState()
    val isLoading by vm.onlineSearching.collectAsState()
    val searchError by vm.onlineSearchError.collectAsState()
    val blurredIds by vm.blurredVideoIds.collectAsState()
    val blurPct by vm.settings.blurPercent.collectAsState()
    val isOnline by vm.settings.isOnline.collectAsState()
    val downloadedIds by vm.downloadedVideoIds.collectAsState()
    val downloadSession by vm.downloader.session.collectAsState()
    val activeDownloadIds = remember(downloadSession) {
        downloadSession?.items
            ?.filter {
                it.status == kurei.plait.app.data.remote.ItemStatus.QUEUED ||
                    it.status == kurei.plait.app.data.remote.ItemStatus.RESOLVING ||
                    it.status == kurei.plait.app.data.remote.ItemStatus.DOWNLOADING
            }
            ?.map { it.videoId }
            ?.toSet()
            ?: emptySet()
    }
    val dontAskDownloadDest by vm.settings.dontAskDownloadDest.collectAsState()
    val allPlaylists by vm.playlists.collectAsState()
    var downloadPromptItem by remember { mutableStateOf<SearchAudioResult?>(null) }

    fun requestDownload(item: SearchAudioResult) {
        if (item.videoId in downloadedIds || item.videoId in activeDownloadIds) return
        if (dontAskDownloadDest) {
            vm.downloadOnlineAudio(item)
        } else {
            downloadPromptItem = item
        }
    }

    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        vm.syncFollowedCreators(force = false)
    }

    // Lazily load & cache real PFPs for visible Followed & Library creators (first 10)
    LaunchedEffect(followed, libraryCreators) {
        val batch = buildList {
            followed.forEach { add(Triple(it.name, it.channelUrl, it.source)) }
            libraryCreators.filter { row ->
                followed.none { it.name.equals(row.name, ignoreCase = true) }
            }.take(10).forEach { row ->
                val isSc = SourceIds.isSoundCloudId(row.sampleVideoId)
                val src = if (isSc) SearchSource.SOUNDCLOUD else SearchSource.YOUTUBE
                val url = if (isSc) SourceIds.soundCloudUserUrlFromTrackId(row.sampleVideoId) else ""
                add(Triple(row.name, url, src))
            }
        }
        vm.prefetchCreatorAvatars(batch)
    }

    BackHandler(enabled = openedCreator != null) {
        vm.closeCreatorProfile()
    }

    BackHandler(enabled = openedCreator == null && (showListeningHistory || showAllLibraryCreators)) {
        showListeningHistory = false
        showAllLibraryCreators = false
    }

    BackHandler(enabled = openedCreator == null && !showListeningHistory && !showAllLibraryCreators && searchOpen) {
        searchOpen = false
        query = ""
        submittedQuery = ""
        vm.clearOnlineSearchResults()
    }

    fun executeSearch(q: String) {
        val clean = q.trim()
        if (clean.isEmpty()) return
        query = clean
        submittedQuery = clean
        searchOpen = true
        vm.runOnlineSearch(clean, recordHistory = true)
    }

    // Re-run search automatically if source or content-type filter changes while viewing results
    LaunchedEffect(searchSource, contentType) {
        if (searchOpen && submittedQuery.isNotBlank()) {
            vm.runOnlineSearch(submittedQuery, recordHistory = false)
        }
    }

    if (openedCreator != null) {
        val followedEntry = followed.firstOrNull {
            it.name.equals(creatorProfile?.name ?: openedCreator, ignoreCase = true)
        }
        CreatorProfileView(
            profile = creatorProfile,
            loading = creatorProfileLoading,
            loadingMore = creatorLoadingMore,
            hasMore = creatorHasMore,
            followedEntry = followedEntry,
            remoteSearchResults = creatorSearchResults,
            remoteSearching = creatorSearching,
            playerState = playerState,
            blurredIds = blurredIds,
            blurPct = blurPct,
            downloadedIds = downloadedIds,
            activeDownloadIds = activeDownloadIds,
            onBack = { vm.closeCreatorProfile() },
            onLoadMore = { vm.loadMoreCreatorUploads() },
            onToggleFollow = {
                val p = creatorProfile
                vm.toggleFollowCreator(
                    name = p?.name ?: openedCreator.orEmpty(),
                    channelUrl = p?.channelUrl.orEmpty(),
                    source = p?.source ?: SearchSource.YOUTUBE,
                )
            },
            onSetNotifyEnabled = { enabled ->
                if (followedEntry != null) {
                    vm.setCreatorNotifyEnabled(followedEntry.id, followedEntry.name, enabled)
                }
            },
            onSearchChannel = { q ->
                val p = creatorProfile
                vm.searchCreatorUploads(
                    creatorName = p?.name ?: openedCreator.orEmpty(),
                    query = q,
                    source = p?.source ?: SearchSource.YOUTUBE,
                )
            },
            onClearChannelSearch = { vm.clearCreatorSearch() },
            onPlay = { item, list -> vm.playOnlineAudio(item, list) },
            onAddToPlaylist = { addToPlaylistItem = it },
            onDownload = { requestDownload(it) },
            modifier = modifier,
        )
    } else if (showListeningHistory) {
        ListeningHistoryView(
            entries = listeningHistory,
            enabled = listeningHistoryEnabled,
            currentMediaId = playerState?.item?.mediaId,
            blurredIds = blurredIds,
            blurPct = blurPct,
            onBack = { showListeningHistory = false },
            onToggleEnabled = { vm.searchStore.setListeningHistoryEnabled(it) },
            onClear = { vm.searchStore.clearListeningHistory() },
            onRemove = { vm.searchStore.removeListeningHistoryItem(it) },
            onResume = { vm.resumeFromListeningHistory(it) },
            modifier = modifier,
        )
    } else if (showAllLibraryCreators) {
        AllLibraryCreatorsView(
            creators = libraryCreators,
            followed = followed,
            creatorMeta = creatorMeta,
            metaKeyOf = { n, s -> vm.searchStore.metaKey(n, s) },
            onBack = { showAllLibraryCreators = false },
            onPrefetch = { rows ->
                vm.prefetchCreatorAvatars(
                    rows.map { r ->
                        val isSc = SourceIds.isSoundCloudId(r.sampleVideoId)
                        val src = if (isSc) SearchSource.SOUNDCLOUD else SearchSource.YOUTUBE
                        val url = if (isSc) SourceIds.soundCloudUserUrlFromTrackId(r.sampleVideoId) else ""
                        Triple(r.name, url, src)
                    }
                )
            },
            onOpenCreator = { name, url, src ->
                vm.openCreatorProfile(name, url, src)
            },
            onToggleFollow = { name, url, src ->
                vm.toggleFollowCreator(name = name, channelUrl = url, source = src)
            },
            modifier = modifier,
        )
    } else Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        if (!searchOpen) {
            // ── IDLE VIEW A (Search Closed) ──
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Scrollable Search Header (scrolls naturally away, no sticky top bar)
                item(key = "search_page_header") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 2.dp),
                    ) {
                        Text(
                            text = tr("Search", "Rechercher", "البحث"),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.CenterStart),
                        )
                        if (!isOnline) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xFFFF5C7C).copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, Color(0xFFFF5C7C).copy(alpha = 0.35f)),
                                modifier = Modifier.align(Alignment.Center),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WifiOff,
                                        contentDescription = tr("Offline", "Hors ligne", "بدون إنترنت"),
                                        tint = Color(0xFFFF6B87),
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = tr("Offline", "Hors ligne", "بدون إنترنت"),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFFF8A9F),
                                    )
                                }
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .size(34.dp)
                                .align(Alignment.CenterEnd),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable(onClick = onOpenNotifications),
                            ) {
                                Icon(
                                    imageVector = if (isNotificationsMuted) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                                    contentDescription = tr("Notifications", "Notifications", "الإشعارات"),
                                    tint = if (isNotificationsMuted) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f) else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                                if (hasUnreadNotifs) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 3.dp, end = 3.dp)
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(YtRed),
                                    )
                                }
                            }
                        }
                    }
                }
                // Tappable Search Bar
                item(key = "idle_search_bar") {
                    Surface(
                        onClick = { searchOpen = true },
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                            Text(
                                tr(
                                    "Search podcasts, stories, audio...",
                                    "Rechercher podcasts, histoires, audio...",
                                    "ابحث عن بودكاست، قصص، صوتيات...",
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Continue Listening Card + History button
                val curItem = playerState?.item
                val fallbackHist = listeningHistory.firstOrNull()
                if (curItem != null || fallbackHist != null) {
                    item(key = "continue_listening") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeaderRow(
                                title = tr("CONTINUE LISTENING", "CONTINUER L'ÉCOUTE", "متابعة الاستماع"),
                                actionLabel = tr("History", "Historique", "السجل"),
                                onAction = { showListeningHistory = true },
                            )
                            if (curItem != null) {
                                val md = curItem.mediaMetadata
                                val dur = playerState.durationMs.coerceAtLeast(1L)
                                val frac = (playerState.positionMs.toFloat() / dur).coerceIn(0f, 1f)
                                val remSec = ((dur - playerState.positionMs).coerceAtLeast(0L)) / 1000L

                                Surface(
                                    onClick = {
                                        if (playerState.player.isPlaying) playerState.player.pause()
                                        else playerState.player.play()
                                    },
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.28f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        ThumbImage(
                                            model = md.artworkUri,
                                            blurred = curItem.mediaId in blurredIds,
                                            blurPercent = blurPct,
                                            modifier = Modifier.size(54.dp).clip(RoundedCornerShape(14.dp)),
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = md.title?.toString().orEmpty(),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            val artist = md.artist?.toString().orEmpty()
                                            val remLabel = if (remSec > 0) {
                                                val remFmt = TracklistExporter.formatDuration(remSec)
                                                tr("$remFmt left", "$remFmt restant", "متبقي $remFmt")
                                            } else {
                                                tr("Paused", "En pause", "متوقف مؤقتاً")
                                            }
                                            Text(
                                                text = if (artist.isNotBlank()) "$artist · $remLabel" else remLabel,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(7.dp))
                                            LinearProgressIndicator(
                                                progress = { frac },
                                                modifier = Modifier.fillMaxWidth().height(3.5.dp).clip(CircleShape),
                                                color = AccentViolet,
                                                trackColor = Color.White.copy(alpha = 0.12f),
                                            )
                                        }
                                        FilledIconButton(
                                            onClick = {
                                                if (playerState.player.isPlaying) playerState.player.pause()
                                                else playerState.player.play()
                                            },
                                            modifier = Modifier.size(40.dp),
                                        ) {
                                            Icon(
                                                if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                contentDescription = if (playerState.isPlaying) tr("Pause", "Pause", "إيقاف مؤقت") else tr("Play", "Lecture", "تشغيل"),
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                }
                            } else if (fallbackHist != null) {
                                val dur = fallbackHist.durationMs.coerceAtLeast(1L)
                                val frac = (fallbackHist.positionMs.toFloat() / dur).coerceIn(0f, 1f)
                                val remSec = ((dur - fallbackHist.positionMs).coerceAtLeast(0L)) / 1000L
                                Surface(
                                    onClick = { vm.resumeFromListeningHistory(fallbackHist) },
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.28f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        ThumbImage(
                                            model = fallbackHist.thumbnailUrl,
                                            blurred = fallbackHist.videoId in blurredIds,
                                            blurPercent = blurPct,
                                            modifier = Modifier.size(54.dp).clip(RoundedCornerShape(14.dp)),
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = fallbackHist.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            val remLabel = if (remSec > 0) {
                                                val remFmt = TracklistExporter.formatDuration(remSec)
                                                tr("$remFmt left", "$remFmt restant", "متبقي $remFmt")
                                            } else {
                                                tr("Resume", "Reprendre", "استئناف")
                                            }
                                            Text(
                                                text = if (fallbackHist.channel.isNotBlank()) "${fallbackHist.channel} · $remLabel" else remLabel,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(7.dp))
                                            LinearProgressIndicator(
                                                progress = { frac },
                                                modifier = Modifier.fillMaxWidth().height(3.5.dp).clip(CircleShape),
                                                color = AccentViolet,
                                                trackColor = Color.White.copy(alpha = 0.12f),
                                            )
                                        }
                                        FilledIconButton(
                                            onClick = { vm.resumeFromListeningHistory(fallbackHist) },
                                            modifier = Modifier.size(40.dp),
                                        ) {
                                            Icon(Icons.Default.PlayArrow, tr("Resume", "Reprendre", "استئناف"), modifier = Modifier.size(20.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Following Row + Manage Button
                item(key = "following_row") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeaderRow(
                            title = tr(
                                "FOLLOWING (${followed.size})",
                                "ABONNEMENTS (${followed.size})",
                                "المتابَعون (${followed.size})",
                            ),
                            actionLabel = if (followed.isNotEmpty()) tr("Manage", "Gérer", "إدارة") else null,
                            onAction = { showManageSheet = true },
                            isHidden = hideFollowingSection,
                            onToggleHidden = {
                                hideFollowingSection = !hideFollowingSection
                                sectionPrefs.edit().putBoolean("hide_following", hideFollowingSection).apply()
                            },
                        )
                        if (!hideFollowingSection) {
                            if (followed.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        tr(
                                            "Follow any channel or creator to see their latest uploads here and get notified.",
                                            "Suivez une chaîne ou un créateur pour voir ses dernières publications ici et recevoir des notifications.",
                                            "تابع أي قناة أو صانع محتوى لرؤية أحدث منشوراته هنا وتلقي الإشعارات.",
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(14.dp),
                                    )
                                }
                            } else {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(followed, key = { it.id }) { creator ->
                                        val av = creator.avatarUrl.ifBlank {
                                            creatorMeta[vm.searchStore.metaKey(creator.name, creator.source)]?.first.orEmpty()
                                        }.ifBlank { null }
                                        CreatorAvatarCard(
                                            name = creator.name,
                                            avatarUrl = av,
                                            source = creator.source,
                                            isFollowed = true,
                                            showFollowPill = false,
                                            onClick = {
                                                vm.openCreatorProfile(creator.name, creator.channelUrl, creator.source)
                                            },
                                            onToggleFollow = { vm.unfollowCreator(creator.id, creator.name) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // From Your Library Creators (capped at 10 + Show more page with search bar)
                val allUnfollowedLib = libraryCreators.filter { row ->
                    followed.none { it.name.equals(row.name, ignoreCase = true) }
                }
                val visibleLib = allUnfollowedLib.take(10)
                if (visibleLib.isNotEmpty() || libraryCreators.size > 10) {
                    item(key = "library_creators") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeaderRow(
                                title = tr("FROM YOUR LIBRARY", "DE VOTRE BIBLIOTHÈQUE", "من مكتبتك"),
                                actionLabel = if (libraryCreators.size > 10 || allUnfollowedLib.size > 10) tr("Show more", "Voir plus", "عرض المزيد") else null,
                                onAction = { showAllLibraryCreators = true },
                                isHidden = hideLibrarySection,
                                onToggleHidden = {
                                    hideLibrarySection = !hideLibrarySection
                                    sectionPrefs.edit().putBoolean("hide_library_creators", hideLibrarySection).apply()
                                },
                            )
                            if (!hideLibrarySection) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(visibleLib, key = { "lib_${it.name}_${it.sampleVideoId}" }) { row ->
                                        val isSc = SourceIds.isSoundCloudId(row.sampleVideoId)
                                        val src = if (isSc) SearchSource.SOUNDCLOUD else SearchSource.YOUTUBE
                                        val meta = creatorMeta[vm.searchStore.metaKey(row.name, src)]
                                        val derivedUrl = if (isSc) SourceIds.soundCloudUserUrlFromTrackId(row.sampleVideoId) else ""
                                        val targetUrl = derivedUrl.ifBlank { meta?.second.orEmpty() }
                                        CreatorAvatarCard(
                                            name = row.name,
                                            avatarUrl = meta?.first?.ifBlank { null },
                                            source = src,
                                            isFollowed = false,
                                            showFollowPill = true,
                                            onClick = {
                                                vm.openCreatorProfile(row.name, targetUrl, src)
                                            },
                                            onToggleFollow = {
                                                vm.toggleFollowCreator(
                                                    name = row.name,
                                                    channelUrl = targetUrl,
                                                    source = src,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Latest from Following Feed (Eye icon instead of bell)
                if (latestFeed.isNotEmpty()) {
                    item(key = "latest_header") {
                        SectionHeaderRow(
                            title = tr("LATEST FROM FOLLOWING", "DERNIÈRES PUBLICATIONS", "الأحدث ممن تتابعهم"),
                            actionLabel = tr("Refresh", "Actualiser", "تحديث"),
                            onAction = { vm.syncFollowedCreators(force = true) },
                            isHidden = hideLatestSection,
                            onToggleHidden = {
                                hideLatestSection = !hideLatestSection
                                sectionPrefs.edit().putBoolean("hide_latest_feed", hideLatestSection).apply()
                            },
                        )
                    }
                    if (!hideLatestSection) {
                        items(latestFeed, key = { "feed_${it.videoId}" }) { item ->
                            AudioResultCard(
                                item = item,
                                isCurrent = playerState?.item?.mediaId == item.videoId,
                                blurred = item.videoId in blurredIds,
                                blurPct = blurPct,
                                isFollowed = followed.any { it.name.equals(item.channel, ignoreCase = true) },
                                showVisitedEye = true,
                                isVisited = item.videoId in visitedIds,
                                onToggleVisited = { vm.searchStore.toggleVisited(item.videoId) },
                                onPlay = { vm.playOnlineAudio(item, latestFeed) },
                                onAddToPlaylist = { addToPlaylistItem = item },
                                isDownloaded = item.videoId in downloadedIds,
                                isDownloading = item.videoId in activeDownloadIds,
                                onDownload = { requestDownload(item) },
                                onToggleFollow = {
                                    if (item.channel.isNotBlank()) {
                                        vm.toggleFollowCreator(item.channel, item.channelUrl, item.source)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        } else {
            // ── ACTIVE SEARCH (#07 Compact Pro) ──
            LaunchedEffect(Unit) {
                runCatching { focusRequester.requestFocus() }
            }

            Spacer(Modifier.height(6.dp))

            // Focused Search Bar
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.5.dp, AccentViolet),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            searchOpen = false
                            query = ""
                            submittedQuery = ""
                            vm.clearOnlineSearchResults()
                        },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            tr("Back", "Retour", "رجوع"),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                tr(
                                    "Search YouTube & SoundCloud...",
                                    "Rechercher sur YouTube et SoundCloud...",
                                    "ابحث في يوتيوب وساوند كلاود...",
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = {
                                query = it
                                if (it.isBlank()) {
                                    submittedQuery = ""
                                    vm.clearOnlineSearchResults()
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(AccentViolet),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { executeSearch(query) }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        )
                    }
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                query = ""
                                submittedQuery = ""
                                vm.clearOnlineSearchResults()
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Icons.Default.Close, tr("Clear", "Effacer", "مسح"), modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(
                        onClick = { executeSearch(query) },
                        enabled = query.isNotBlank(),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            Icons.Default.Search,
                            tr("Search", "Rechercher", "بحث"),
                            tint = if (query.isNotBlank()) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Filter Strip: All | YouTube | SoundCloud  |  Audio | Playlists | Profiles
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SearchSource.entries.forEach { src ->
                    val active = searchSource == src
                    val activeBorder = when (src) {
                        SearchSource.YOUTUBE -> YtRed
                        SearchSource.SOUNDCLOUD -> ScOrange
                        SearchSource.ALL -> AccentViolet
                    }
                    FilterPill(
                        label = sourceLabel(src),
                        active = active,
                        accent = activeBorder,
                        onClick = { vm.setSearchSource(src) },
                    )
                }
                Box(
                    Modifier
                        .padding(horizontal = 2.dp)
                        .width(2.dp)
                        .height(16.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                )
                SearchContentType.entries.forEach { type ->
                    FilterPill(
                        label = contentTypeLabel(type),
                        active = contentType == type,
                        accent = AccentViolet,
                        onClick = { vm.setSearchContentType(if (contentType == type) null else type) },
                    )
                }
            }

            if (submittedQuery.isBlank()) {
                // Search History (#07)
                SectionHeaderRow(
                    title = tr("SEARCH HISTORY", "HISTORIQUE DE RECHERCHE", "سجل البحث"),
                    actionLabel = if (history.isNotEmpty()) tr("Clear", "Effacer", "مسح") else null,
                    actionDanger = true,
                    onAction = { vm.searchStore.clearHistory() },
                )
                Spacer(Modifier.height(6.dp))
                if (history.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            tr("No recent searches yet", "Aucune recherche récente", "لا توجد عمليات بحث حديثة بعد"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                    ) {
                        items(history, key = { "hist_${it.query}_${it.source.id}" }) { h ->
                            Surface(
                                onClick = {
                                    vm.setSearchSource(h.source)
                                    executeSearch(h.query)
                                },
                                shape = RoundedCornerShape(13.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = h.query,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    SourceMiniTag(h.source)
                                    IconButton(
                                        onClick = { vm.searchStore.removeHistory(h.query) },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            tr("Remove", "Supprimer", "إزالة"),
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Live Search Results
                val resultsEmpty = when (contentType) {
                    null -> audioResults.isEmpty() && playlistResults.isEmpty() && profileResults.isEmpty()
                    SearchContentType.AUDIO -> audioResults.isEmpty()
                    SearchContentType.PLAYLISTS -> playlistResults.isEmpty()
                    SearchContentType.PROFILES -> profileResults.isEmpty()
                }
                if (isLoading) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (resultsEmpty) {
                    val emptyMsg = localizeSearchError(searchError ?: "No results found")
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.SearchOff, null, modifier = Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(emptyMsg, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else when (contentType) {
                    null -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 24.dp),
                        ) {
                            if (profileResults.isNotEmpty()) {
                                item(key = "all_prof_header") {
                                    SectionHeaderRow(
                                        title = tr("PROFILES", "PROFILS", "الحسابات"),
                                        actionLabel = if (profileResults.size > 3) tr("See all", "Voir tout", "عرض الكل") else null,
                                        onAction = { vm.setSearchContentType(SearchContentType.PROFILES) },
                                    )
                                }
                                items(profileResults.take(3), key = { "all_prof_${it.channelUrl}" }) { prof ->
                                    val isFol = followed.any { it.name.equals(prof.name, ignoreCase = true) }
                                    ProfileResultCard(
                                        item = prof,
                                        isFollowed = isFol,
                                        onOpen = {
                                            vm.searchStore.cacheCreatorMeta(prof.name, prof.source, prof.avatarUrl, prof.channelUrl)
                                            vm.openCreatorProfile(prof.name, prof.channelUrl, prof.source)
                                        },
                                        onToggleFollow = {
                                            vm.searchStore.cacheCreatorMeta(prof.name, prof.source, prof.avatarUrl, prof.channelUrl)
                                            vm.toggleFollowCreator(prof.name, prof.channelUrl, prof.source)
                                        },
                                    )
                                }
                            }
                            if (playlistResults.isNotEmpty()) {
                                item(key = "all_pl_header") {
                                    Spacer(Modifier.height(4.dp))
                                    SectionHeaderRow(
                                        title = tr("PLAYLISTS", "PLAYLISTS", "قوائم التشغيل"),
                                        actionLabel = if (playlistResults.size > 3) tr("See all", "Voir tout", "عرض الكل") else null,
                                        onAction = { vm.setSearchContentType(SearchContentType.PLAYLISTS) },
                                    )
                                }
                                items(playlistResults.take(3), key = { "all_pl_${it.playlistUrl}" }) { pl ->
                                    PlaylistResultCard(
                                        item = pl,
                                        onImport = {
                                            vm.importPlaylists(listOf(pl.playlistUrl)) {}
                                        },
                                    )
                                }
                            }
                            if (audioResults.isNotEmpty()) {
                                item(key = "all_audio_header") {
                                    Spacer(Modifier.height(4.dp))
                                    SectionHeaderRow(
                                        title = tr("AUDIO", "AUDIO", "صوتيات"),
                                        actionLabel = null,
                                    )
                                }
                                items(audioResults, key = { "all_res_${it.videoId}" }) { item ->
                                    AudioResultCard(
                                        item = item,
                                        isCurrent = playerState?.item?.mediaId == item.videoId,
                                        blurred = item.videoId in blurredIds,
                                        blurPct = blurPct,
                                        isFollowed = followed.any { it.name.equals(item.channel, ignoreCase = true) },
                                        onPlay = { vm.playOnlineAudio(item, audioResults) },
                                        onAddToPlaylist = { addToPlaylistItem = item },
                                        isDownloaded = item.videoId in downloadedIds,
                                        isDownloading = item.videoId in activeDownloadIds,
                                        onDownload = { requestDownload(item) },
                                        onToggleFollow = {
                                            if (item.channel.isNotBlank()) {
                                                vm.toggleFollowCreator(item.channel, item.channelUrl, item.source)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    SearchContentType.AUDIO -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 24.dp),
                        ) {
                            items(audioResults, key = { "res_${it.videoId}" }) { item ->
                                AudioResultCard(
                                    item = item,
                                    isCurrent = playerState?.item?.mediaId == item.videoId,
                                    blurred = item.videoId in blurredIds,
                                    blurPct = blurPct,
                                    isFollowed = followed.any { it.name.equals(item.channel, ignoreCase = true) },
                                    onPlay = { vm.playOnlineAudio(item, audioResults) },
                                    onAddToPlaylist = { addToPlaylistItem = item },
                                    isDownloaded = item.videoId in downloadedIds,
                                    isDownloading = item.videoId in activeDownloadIds,
                                    onDownload = { requestDownload(item) },
                                    onToggleFollow = {
                                        if (item.channel.isNotBlank()) {
                                            vm.toggleFollowCreator(item.channel, item.channelUrl, item.source)
                                        }
                                    },
                                )
                            }
                        }
                    }
                    SearchContentType.PLAYLISTS -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 24.dp),
                        ) {
                            items(playlistResults, key = { "pl_${it.playlistUrl}" }) { pl ->
                                PlaylistResultCard(
                                    item = pl,
                                    onImport = {
                                        vm.importPlaylists(listOf(pl.playlistUrl)) {}
                                    },
                                )
                            }
                        }
                    }
                    SearchContentType.PROFILES -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 24.dp),
                        ) {
                            items(profileResults, key = { "prof_${it.channelUrl}" }) { prof ->
                                val isFol = followed.any { it.name.equals(prof.name, ignoreCase = true) }
                                ProfileResultCard(
                                    item = prof,
                                    isFollowed = isFol,
                                    onOpen = {
                                        vm.searchStore.cacheCreatorMeta(prof.name, prof.source, prof.avatarUrl, prof.channelUrl)
                                        vm.openCreatorProfile(prof.name, prof.channelUrl, prof.source)
                                    },
                                    onToggleFollow = {
                                        vm.searchStore.cacheCreatorMeta(prof.name, prof.source, prof.avatarUrl, prof.channelUrl)
                                        vm.toggleFollowCreator(prof.name, prof.channelUrl, prof.source)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Where-to-save dialog when downloading from Search
    downloadPromptItem?.let { dlItem ->
        DownloadDestinationDialog(
            title = tr("Save download to…", "Enregistrer dans…", "حفظ التنزيل في…"),
            channelName = dlItem.channel,
            playlists = allPlaylists,
            initialMode = vm.settings.downloadSaveMode.collectAsState().value,
            initialPlaylistId = vm.settings.downloadTargetPlaylistId.collectAsState().value,
            initialDontAsk = dontAskDownloadDest,
            confirmLabel = tr("Download", "Télécharger", "تنزيل"),
            onConfirm = { chosenMode, chosenPlId, dontAsk ->
                vm.settings.setDownloadSaveMode(chosenMode)
                if (chosenMode == kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST) {
                    vm.settings.setDownloadTargetPlaylistId(chosenPlId)
                }
                vm.settings.setDontAskDownloadDest(dontAsk)
                downloadPromptItem = null
                vm.downloadOnlineAudio(dlItem, chosenMode, chosenPlId)
            },
            onDismiss = { downloadPromptItem = null },
        )
    }

    // Manage Followed Channels Bottom Sheet
    if (showManageSheet) {
        ModalBottomSheet(
            onDismissRequest = { showManageSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
                    .navigationBarsPadding(),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tr(
                            "Following (${followed.size})",
                            "Abonnements (${followed.size})",
                            "المتابَعون (${followed.size})",
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton({ showManageSheet = false }) { Text(tr("Done", "Terminé", "تم")) }
                }
                Spacer(Modifier.height(8.dp))
                if (followed.isEmpty()) {
                    Text(
                        tr(
                            "You aren't following any channels yet.",
                            "Vous ne suivez encore aucune chaîne.",
                            "أنت لا تتابع أي قنوات بعد.",
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                } else {
                    Column(
                        Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        followed.forEach { c ->
                            val av = c.avatarUrl.ifBlank { creatorMeta[vm.searchStore.metaKey(c.name, c.source)]?.first.orEmpty() }.ifBlank { null }
                            Surface(
                                onClick = {
                                    showManageSheet = false
                                    vm.openCreatorProfile(c.name, c.channelUrl, c.source)
                                },
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(gradientFor(c.name)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (av != null) {
                                            ThumbImage(model = av, blurred = false, blurPercent = 0, modifier = Modifier.matchParentSize())
                                        } else {
                                            Text(initialsOf(c.name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        }
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(c.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            SourceMiniTag(c.source)
                                            Text(
                                                if (c.notifyEnabled) tr("Notifications on", "Notifications activées", "الإشعارات مفعّلة")
                                                else tr("Notifications off", "Notifications désactivées", "الإشعارات متوقفة"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { vm.setCreatorNotifyEnabled(c.id, c.name, !c.notifyEnabled) },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            if (c.notifyEnabled) Icons.Default.NotificationsActive else Icons.Outlined.NotificationsOff,
                                            contentDescription = tr("Toggle notifications", "Activer/désactiver les notifications", "تبديل الإشعارات"),
                                            tint = if (c.notifyEnabled) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { vm.unfollowCreator(c.id, c.name) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp),
                                    ) {
                                        Text(tr("Unfollow", "Se désabonner", "إلغاء المتابعة"), fontSize = 11.5.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Add to Playlist Dialog for any online audio result
    val targetAdd = addToPlaylistItem
    if (targetAdd != null) {
        val allPlaylists by vm.playlists.collectAsState()
        val containing by vm.observePlaylistsContaining(targetAdd.videoId).collectAsState(emptyList())
        val trackEntity = remember(targetAdd) { targetAdd.toTrackEntity() }
        AlertDialog(
            onDismissRequest = { addToPlaylistItem = null },
            title = { Text(tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل")) },
            text = {
                if (allPlaylists.isEmpty()) {
                    Text(
                        tr("No playlists yet", "Aucune playlist pour le moment", "لا توجد قوائم تشغيل بعد"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        allPlaylists.forEach { ps ->
                            val isAdded = ps.playlist.playlistId in containing
                            Surface(
                                onClick = { vm.addTrackToOtherPlaylist(ps.playlist.playlistId, ps.playlist.title, trackEntity) },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(ps.playlist.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (isAdded) {
                                        Icon(Icons.Default.CheckCircle, tr("Added", "Ajouté", "تمت الإضافة"), tint = Color(0xFF4ADE80), modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text("${ps.trackCount}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ addToPlaylistItem = null }) { Text(tr("Done", "Terminé", "تم")) } },
        )
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    actionLabel: String? = null,
    actionDanger: Boolean = false,
    onAction: (() -> Unit)? = null,
    isHidden: Boolean? = null,
    onToggleHidden: (() -> Unit)? = null,
) {
    val isArabic = LocalAppLanguage.current == AppLanguage.AR
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = if (isArabic) 0.sp else 0.85.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isHidden != null && onToggleHidden != null) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onToggleHidden)
                        .padding(4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isHidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (isHidden) tr("Show section", "Afficher la section", "إظهار القسم")
                        else tr("Hide section", "Masquer la section", "إخفاء القسم"),
                        tint = if (isHidden) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        if (actionLabel != null && onAction != null) {
            Text(
                text = actionLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (actionDanger) Color(0xFFFF5C7C) else AccentViolet,
                modifier = Modifier.clickable(onClick = onAction).padding(vertical = 2.dp, horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(11.dp),
        color = if (active) accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, if (active) accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun SourceMiniTag(source: SearchSource) {
    val bg = when (source) {
        SearchSource.YOUTUBE -> YtRed.copy(alpha = 0.22f)
        SearchSource.SOUNDCLOUD -> ScOrange.copy(alpha = 0.22f)
        SearchSource.ALL -> AccentViolet.copy(alpha = 0.22f)
    }
    val fg = when (source) {
        SearchSource.YOUTUBE -> Color(0xFFFF8090)
        SearchSource.SOUNDCLOUD -> Color(0xFFFFAA66)
        SearchSource.ALL -> Color(0xFFD8C2FF)
    }
    val tagText = if (source == SearchSource.ALL) tr("ALL", "TOUT", "الكل") else source.shortTag
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(tagText, fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, color = fg)
    }
}

@Composable
private fun CreatorAvatarCard(
    name: String,
    avatarUrl: String?,
    source: SearchSource,
    isFollowed: Boolean,
    showFollowPill: Boolean,
    onClick: () -> Unit,
    onToggleFollow: () -> Unit,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(
        modifier = Modifier.width(78.dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(gradientFor(name))
                    .border(
                        width = if (isFollowed) 1.5.dp else 1.dp,
                        color = if (isFollowed) AccentViolet else Color.White.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(20.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (!avatarUrl.isNullOrBlank()) {
                    ThumbImage(
                        model = avatarUrl,
                        blurred = false,
                        blurPercent = 0,
                        modifier = Modifier.matchParentSize(),
                    )
                } else {
                    Text(initialsOf(name), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = if (isRtl) (-2).dp else 2.dp, y = 2.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (source == SearchSource.SOUNDCLOUD) ScOrange else YtRed)
                    .border(1.5.dp, MaterialTheme.colorScheme.background, RoundedCornerShape(6.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text(source.shortTag, fontSize = 8.sp, fontWeight = FontWeight.Black, color = Color.White)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = name,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showFollowPill) {
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(AccentViolet.copy(alpha = 0.18f))
                    .clickable(onClick = onToggleFollow)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                Text(
                    tr("+ Follow", "+ Suivre", "+ متابعة"),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFD8C2FF),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun AudioResultCard(
    item: SearchAudioResult,
    isCurrent: Boolean,
    blurred: Boolean,
    blurPct: Int,
    isFollowed: Boolean,
    showVisitedEye: Boolean = false,
    isVisited: Boolean = false,
    onToggleVisited: (() -> Unit)? = null,
    onPlay: () -> Unit,
    onAddToPlaylist: () -> Unit,
    isDownloaded: Boolean = false,
    isDownloading: Boolean = false,
    onDownload: () -> Unit,
    onToggleFollow: () -> Unit,
) {
    Card(
        onClick = onPlay,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            else MaterialTheme.colorScheme.surfaceContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))) {
                ThumbImage(
                    model = item.thumbnailUrl,
                    blurred = blurred,
                    blurPercent = blurPct,
                    modifier = Modifier.matchParentSize(),
                )
                if (item.durationSeconds > 0) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.78f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            TracklistExporter.formatDuration(item.durationSeconds),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = item.channel.ifBlank { sourceLabel(item.source) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SourceMiniTag(item.source)
                }
            }
            if (showVisitedEye) {
                IconButton(
                    onClick = { onToggleVisited?.invoke() },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = if (isVisited) Icons.Default.Visibility else Icons.Outlined.Visibility,
                        contentDescription = if (isVisited) tr("Visited", "Déjà écouté", "تمت مشاهدته")
                        else tr("Not visited", "Non écouté", "لم تتم مشاهدته"),
                        tint = if (isVisited) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.size(19.dp),
                    )
                }
            } else if (item.channel.isNotBlank()) {
                IconButton(onClick = onToggleFollow, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (isFollowed) Icons.Default.NotificationsActive else Icons.Default.PersonAdd,
                        contentDescription = if (isFollowed) tr("Unfollow", "Se désabonner", "إلغاء المتابعة")
                        else tr("Follow", "Suivre", "متابعة"),
                        tint = if (isFollowed) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(onClick = onAddToPlaylist, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.PlaylistAdd,
                    tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل"),
                    modifier = Modifier.size(19.dp),
                )
            }
            IconButton(
                onClick = onDownload,
                enabled = !isDownloaded && !isDownloading,
                modifier = Modifier.size(32.dp),
            ) {
                when {
                    isDownloading -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    isDownloaded -> Icon(
                        Icons.Default.DownloadDone,
                        tr("Downloaded", "Téléchargé", "تم التنزيل"),
                        tint = Color(0xFF4ADE80),
                        modifier = Modifier.size(19.dp),
                    )
                    else -> Icon(
                        Icons.Default.Download,
                        tr("Download", "Télécharger", "تنزيل"),
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistResultCard(
    item: SearchPlaylistResult,
    onImport: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))) {
                ThumbImage(
                    model = item.thumbnailUrl,
                    blurred = false,
                    blurPercent = 0,
                    modifier = Modifier.matchParentSize(),
                )
                if (item.itemCount > 0) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.78f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text("${item.itemCount}", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = item.uploader.ifBlank { sourceLabel(item.source) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SourceMiniTag(item.source)
                }
            }
            FilledTonalButton(
                onClick = onImport,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text(tr("Import", "Importer", "استيراد"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ProfileResultCard(
    item: SearchProfileResult,
    isFollowed: Boolean,
    onOpen: () -> Unit,
    onToggleFollow: () -> Unit,
) {
    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(gradientFor(item.name)),
                contentAlignment = Alignment.Center,
            ) {
                if (!item.avatarUrl.isNullOrBlank()) {
                    ThumbImage(
                        model = item.avatarUrl,
                        blurred = false,
                        blurPercent = 0,
                        modifier = Modifier.matchParentSize(),
                    )
                } else {
                    Text(initialsOf(item.name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourceMiniTag(item.source)
                    val subs = formatSubs(item.subscriberCount, item.source)
                    if (subs.isNotBlank()) {
                        Text(
                            text = subs,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (isFollowed) {
                OutlinedButton(
                    onClick = onToggleFollow,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr("Following", "Abonné", "متابَع"), fontSize = 11.5.sp)
                }
            } else {
                FilledTonalButton(
                    onClick = onToggleFollow,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text(tr("+ Follow", "+ Suivre", "+ متابعة"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
@ReadOnlyComposable
private fun formatSubs(count: Long, source: SearchSource = SearchSource.YOUTUBE): String {
    if (count <= 0L) return ""
    val isSc = source == SearchSource.SOUNDCLOUD
    return when {
        count >= 1_000_000L -> {
            val num = String.format(java.util.Locale.US, "%.1f", count / 1_000_000.0)
            if (isSc) tr("${num}M followers", "${num}M abonnés", "$num مليون متابع")
            else tr("${num}M subscribers", "${num}M abonnés", "$num مليون مشترك")
        }
        count >= 1_000L -> {
            val num = String.format(java.util.Locale.US, "%.1f", count / 1_000.0)
            if (isSc) tr("${num}K followers", "${num}k abonnés", "$num ألف متابع")
            else tr("${num}K subscribers", "${num}k abonnés", "$num ألف مشترك")
        }
        else -> {
            if (isSc) tr("$count followers", "$count abonnés", "$count متابع")
            else tr("$count subscribers", "$count abonnés", "$count مشترك")
        }
    }
}

@Composable
private fun CreatorProfileView(
    profile: kurei.plait.app.data.remote.CreatorProfileData?,
    loading: Boolean,
    loadingMore: Boolean,
    hasMore: Boolean,
    followedEntry: FollowedCreator?,
    remoteSearchResults: List<SearchAudioResult>?,
    remoteSearching: Boolean,
    playerState: PlayerUiState?,
    blurredIds: Set<String>,
    blurPct: Int,
    downloadedIds: Set<String> = emptySet(),
    activeDownloadIds: Set<String> = emptySet(),
    onBack: () -> Unit,
    onLoadMore: () -> Unit,
    onToggleFollow: () -> Unit,
    onSetNotifyEnabled: (Boolean) -> Unit,
    onSearchChannel: (String) -> Unit,
    onClearChannelSearch: () -> Unit,
    onPlay: (SearchAudioResult, List<SearchAudioResult>) -> Unit,
    onAddToPlaylist: (SearchAudioResult) -> Unit,
    onDownload: (SearchAudioResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = profile?.name.orEmpty()
    val src = profile?.source ?: SearchSource.YOUTUBE
    val uploads = profile?.uploads.orEmpty()
    val isFollowed = followedEntry != null
    val notifyEnabled = followedEntry?.notifyEnabled ?: true

    var showNotifyMenu by remember { mutableStateOf(false) }
    var channelQuery by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val displayedUploads = remember(uploads, remoteSearchResults, channelQuery) {
        val q = channelQuery.trim()
        if (q.isEmpty()) {
            uploads
        } else if (remoteSearchResults != null) {
            // Merge local instant matches + deeper remote channel matches
            val local = uploads.filter { it.title.contains(q, ignoreCase = true) }
            (local + remoteSearchResults).distinctBy { it.videoId }
        } else {
            uploads.filter { it.title.contains(q, ignoreCase = true) }
        }
    }

    // YouTube-style auto-loading infinite scroll: fetch next page 6 items before hitting the bottom
    LaunchedEffect(listState, displayedUploads.size, hasMore, loadingMore, channelQuery) {
        if (channelQuery.isNotBlank() || !hasMore) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) to info.totalItemsCount
        }.collect { (lastVisible, total) ->
            if (total > 2 && lastVisible >= total - 6 && hasMore && !loadingMore) {
                onLoadMore()
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Compact Profile Header (no broken banner) + Follow + Notification Bell + Channel Search Bar
        item(key = "profile_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Back button row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            tr("Back", "Retour", "رجوع"),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // PFP + Name + Subs
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(gradientFor(name))
                            .border(1.5.dp, AccentViolet.copy(alpha = 0.45f), RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!profile?.avatarUrl.isNullOrBlank()) {
                            ThumbImage(
                                model = profile?.avatarUrl,
                                blurred = false,
                                blurPercent = 0,
                                modifier = Modifier.matchParentSize(),
                            )
                        } else {
                            Text(initialsOf(name), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
                        }
                    }

                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SourceMiniTag(src)
                            val subs = formatSubs(profile?.subscriberCount ?: -1L, src)
                            if (subs.isNotBlank()) {
                                Text(subs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                // Follow Button + Notification Bell Dropdown (appears after following)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onToggleFollow,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isFollowed) MaterialTheme.colorScheme.surfaceContainerHighest else AccentViolet,
                            contentColor = if (isFollowed) MaterialTheme.colorScheme.onSurface else Color(0xFF140B24),
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) {
                        Icon(
                            if (isFollowed) Icons.Default.Check else Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (isFollowed) tr("Following", "Abonné", "متابَع") else tr("Follow", "Suivre", "متابعة"),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    if (isFollowed) {
                        Box {
                            Surface(
                                onClick = { showNotifyMenu = true },
                                shape = RoundedCornerShape(14.dp),
                                color = if (notifyEnabled) AccentViolet.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (notifyEnabled) AccentViolet.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                ),
                                modifier = Modifier.height(40.dp),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = if (notifyEnabled) Icons.Default.NotificationsActive else Icons.Outlined.NotificationsOff,
                                        contentDescription = tr("Notification settings", "Paramètres de notification", "إعدادات الإشعارات"),
                                        tint = if (notifyEnabled) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(19.dp),
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ArrowDropDown,
                                        contentDescription = null,
                                        tint = if (notifyEnabled) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = showNotifyMenu,
                                onDismissRequest = { showNotifyMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(tr("Enabled (Default)", "Activées (par défaut)", "مفعّلة (افتراضي)")) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.NotificationsActive,
                                            null,
                                            tint = if (notifyEnabled) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    trailingIcon = if (notifyEnabled) {
                                        { Icon(Icons.Default.Check, null, tint = AccentViolet, modifier = Modifier.size(18.dp)) }
                                    } else null,
                                    onClick = {
                                        showNotifyMenu = false
                                        onSetNotifyEnabled(true)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(tr("Disabled", "Désactivées", "معطّلة")) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.NotificationsOff,
                                            null,
                                            tint = if (!notifyEnabled) AccentViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    trailingIcon = if (!notifyEnabled) {
                                        { Icon(Icons.Default.Check, null, tint = AccentViolet, modifier = Modifier.size(18.dp)) }
                                    } else null,
                                    onClick = {
                                        showNotifyMenu = false
                                        onSetNotifyEnabled(false)
                                    },
                                )
                            }
                        }
                    }
                }

                // Channel Video Search Bar (right under the follow button)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(
                        1.dp,
                        if (channelQuery.isNotBlank()) AccentViolet.copy(alpha = 0.65f)
                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    ),
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                ) {
                    Row(
                        Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Default.Search,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (channelQuery.isEmpty()) {
                                val chDisplay = name.ifBlank { tr("channel", "la chaîne", "القناة") }
                                val placeholder = if (src == SearchSource.SOUNDCLOUD) {
                                    tr(
                                        "Search tracks in $chDisplay...",
                                        "Rechercher des pistes dans $chDisplay...",
                                        "ابحث عن المقاطع في $chDisplay...",
                                    )
                                } else {
                                    tr(
                                        "Search videos in $chDisplay...",
                                        "Rechercher des vidéos dans $chDisplay...",
                                        "ابحث عن الفيديوهات في $chDisplay...",
                                    )
                                }
                                Text(
                                    placeholder,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = channelQuery,
                                onValueChange = {
                                    channelQuery = it
                                    if (it.isBlank()) onClearChannelSearch()
                                },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                                cursorBrush = SolidColor(AccentViolet),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    if (channelQuery.isNotBlank()) onSearchChannel(channelQuery)
                                }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (channelQuery.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    channelQuery = ""
                                    onClearChannelSearch()
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.Close, tr("Clear", "Effacer", "مسح"), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        if ((loading && uploads.isEmpty()) || remoteSearching) {
            item(key = "profile_loading") {
                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        } else if (displayedUploads.isEmpty()) {
            item(key = "profile_empty") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val emptyUploadsMsg = if (channelQuery.isNotBlank()) {
                        if (src == SearchSource.SOUNDCLOUD) {
                            tr(
                                "No loaded tracks matched \"$channelQuery\"",
                                "Aucune piste chargée ne correspond à « $channelQuery »",
                                "لا توجد مقاطع محمّلة تطابق \"$channelQuery\"",
                            )
                        } else {
                            tr(
                                "No loaded videos matched \"$channelQuery\"",
                                "Aucune vidéo chargée ne correspond à « $channelQuery »",
                                "لا توجد فيديوهات محمّلة تطابق \"$channelQuery\"",
                            )
                        }
                    } else {
                        tr(
                            "No uploads found for this channel",
                            "Aucune publication trouvée pour cette chaîne",
                            "لم يتم العثور على منشورات لهذه القناة",
                        )
                    }
                    Text(
                        emptyUploadsMsg,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (channelQuery.isNotBlank() && remoteSearchResults == null) {
                        FilledTonalButton(onClick = { onSearchChannel(channelQuery) }) {
                            Icon(Icons.Default.Search, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                tr(
                                    "Search all uploads online",
                                    "Rechercher dans toutes les publications en ligne",
                                    "البحث في جميع المنشورات عبر الإنترنت",
                                ),
                            )
                        }
                    }
                }
            }
        } else {
            item(key = "profile_uploads_lbl") {
                val totalLbl = localizeTotalUploads(profile?.totalUploadsLabel.orEmpty())
                val headerTitle = when {
                    channelQuery.isNotBlank() -> tr(
                        "MATCHING (${displayedUploads.size})",
                        "RÉSULTATS (${displayedUploads.size})",
                        "المطابقة (${displayedUploads.size})",
                    )
                    totalLbl.isNotBlank() -> tr(
                        "UPLOADS · $totalLbl",
                        "PUBLICATIONS · $totalLbl",
                        "المنشورات · $totalLbl",
                    )
                    hasMore -> tr(
                        "UPLOADS (${displayedUploads.size}+)",
                        "PUBLICATIONS (${displayedUploads.size}+)",
                        "المنشورات (+${displayedUploads.size})",
                    )
                    else -> tr(
                        "UPLOADS (${displayedUploads.size})",
                        "PUBLICATIONS (${displayedUploads.size})",
                        "المنشورات (${displayedUploads.size})",
                    )
                }
                Box(Modifier.padding(horizontal = 16.dp)) {
                    SectionHeaderRow(
                        title = headerTitle,
                        actionLabel = if (channelQuery.isNotBlank() && remoteSearchResults == null) tr("Search deeper", "Recherche approfondie", "بحث أعمق") else null,
                        onAction = { onSearchChannel(channelQuery) },
                    )
                }
            }
            items(displayedUploads, key = { "up_${it.videoId}" }) { item ->
                val isCurrent = playerState?.item?.mediaId == item.videoId
                Card(
                    onClick = { onPlay(item, displayedUploads) },
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                        else MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    Row(
                        Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // 16:9 widescreen thumbnail for YouTube, crisp 1:1 square artwork for SoundCloud
                        Box(
                            if (src == SearchSource.SOUNDCLOUD) {
                                Modifier.size(58.dp).clip(RoundedCornerShape(12.dp))
                            } else {
                                Modifier.width(106.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(11.dp))
                            },
                        ) {
                            ThumbImage(
                                model = item.thumbnailUrl,
                                blurred = item.videoId in blurredIds,
                                blurPercent = blurPct,
                                smartCrop = (src == SearchSource.SOUNDCLOUD),
                                modifier = Modifier.matchParentSize(),
                            )
                            if (item.durationSeconds > 0) {
                                Box(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(4.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color.Black.copy(alpha = 0.80f))
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        TracklistExporter.formatDuration(item.durationSeconds),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            IconButton(onClick = { onAddToPlaylist(item) }, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.AutoMirrored.Filled.PlaylistAdd,
                                    tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل"),
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            val isDlDone = item.videoId in downloadedIds
                            val isDlActive = item.videoId in activeDownloadIds
                            IconButton(
                                onClick = { onDownload(item) },
                                enabled = !isDlDone && !isDlActive,
                                modifier = Modifier.size(32.dp),
                            ) {
                                when {
                                    isDlActive -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    isDlDone -> Icon(
                                        Icons.Default.DownloadDone,
                                        tr("Downloaded", "Téléchargé", "تم التنزيل"),
                                        tint = Color(0xFF4ADE80),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    else -> Icon(
                                        Icons.Default.Download,
                                        tr("Download", "Télécharger", "تنزيل"),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (loadingMore && channelQuery.isBlank()) {
                item(key = "profile_loading_more") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningHistoryView(
    entries: List<ListeningHistoryEntry>,
    enabled: Boolean,
    currentMediaId: String?,
    blurredIds: Set<String>,
    blurPct: Int,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onClear: () -> Unit,
    onRemove: (String) -> Unit,
    onResume: (ListeningHistoryEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        // Header row: Back + Title + Clear
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    tr("Back", "Retour", "رجوع"),
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = tr("Listening History", "Historique d'écoute", "سجل الاستماع"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (entries.isNotEmpty()) {
                TextButton(onClick = onClear) {
                    Text(
                        tr("Clear", "Effacer", "مسح"),
                        color = Color(0xFFFF5C7C),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Toggle switch card to turn listening history on/off
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        tr("Save listening history", "Enregistrer l'historique d'écoute", "حفظ سجل الاستماع"),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (enabled) tr(
                            "Resume older tracks right where you left off",
                            "Reprenez vos anciennes pistes là où vous vous êtes arrêté",
                            "استأنف المقاطع السابقة من حيث توقفت",
                        ) else tr(
                            "Paused — new plays won't be recorded",
                            "En pause — les nouvelles écoutes ne seront pas enregistrées",
                            "متوقف مؤقتاً — لن يتم تسجيل التشغيلات الجديدة",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggleEnabled)
            }
        }

        Spacer(Modifier.height(12.dp))

        if (entries.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    if (enabled) tr(
                        "No listening history yet",
                        "Aucun historique d'écoute pour le moment",
                        "لا يوجد سجل استماع بعد",
                    ) else tr(
                        "Listening history is off",
                        "L'historique d'écoute est désactivé",
                        "سجل الاستماع متوقف",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(entries, key = { "lhist_${it.videoId}" }) { e ->
                    val isCurrent = currentMediaId == e.videoId
                    val dur = e.durationMs.coerceAtLeast(1L)
                    val frac = if (e.durationMs > 0L) (e.positionMs.toFloat() / dur).coerceIn(0f, 1f) else 0f
                    val remSec = ((dur - e.positionMs).coerceAtLeast(0L)) / 1000L

                    Card(
                        onClick = { onResume(e) },
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            else MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ThumbImage(
                                model = e.thumbnailUrl,
                                blurred = e.videoId in blurredIds,
                                blurPercent = blurPct,
                                modifier = Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = e.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                val statusPart = if (e.durationMs > 0L && remSec > 3L) {
                                    val remFmt = TracklistExporter.formatDuration(remSec)
                                    tr("$remFmt left", "$remFmt restant", "متبقي $remFmt")
                                } else if (e.positionMs > 0L) {
                                    val posFmt = TracklistExporter.formatDuration(e.positionMs / 1000L)
                                    tr("At $posFmt", "À $posFmt", "عند $posFmt")
                                } else {
                                    tr("Tap to play", "Appuyer pour lire", "اضغط للتشغيل")
                                }
                                Text(
                                    text = if (e.channel.isNotBlank()) "${e.channel} · $statusPart" else statusPart,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (e.durationMs > 0L) {
                                    Spacer(Modifier.height(6.dp))
                                    LinearProgressIndicator(
                                        progress = { frac },
                                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                                        color = AccentViolet,
                                        trackColor = Color.White.copy(alpha = 0.12f),
                                    )
                                }
                            }
                            IconButton(onClick = { onRemove(e.videoId) }, modifier = Modifier.size(30.dp)) {
                                Icon(
                                    Icons.Default.Close,
                                    tr("Remove", "Supprimer", "إزالة"),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DownloadDestinationDialog(
    title: String,
    channelName: String? = null,
    playlists: List<kurei.plait.app.data.local.PlaylistSummary>,
    initialMode: kurei.plait.app.data.DownloadSaveMode,
    initialPlaylistId: String?,
    initialDontAsk: Boolean,
    confirmLabel: String,
    headerContent: (@Composable () -> Unit)? = null,
    onConfirm: (kurei.plait.app.data.DownloadSaveMode, String?, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by remember(initialMode) { mutableStateOf(initialMode) }
    val selectablePlaylists = remember(playlists) {
        playlists.filter { it.playlist.playlistId != kurei.plait.app.data.PlaitRepository.FAVOURITES_PLAYLIST_ID }
    }
    var selectedPlId by remember(initialPlaylistId, selectablePlaylists) {
        mutableStateOf(
            initialPlaylistId?.takeIf { id -> selectablePlaylists.any { it.playlist.playlistId == id } }
                ?: selectablePlaylists.firstOrNull()?.playlist?.playlistId
        )
    }
    var dontAsk by remember(initialDontAsk) { mutableStateOf(initialDontAsk) }

    val channelDesc = if (!channelName.isNullOrBlank()) {
        tr(
            "Save to \"$channelName\" playlist (auto-created per channel)",
            "Enregistrer dans la playlist « $channelName » (créée par chaîne)",
            "حفظ في قائمة \"$channelName\" (تُنشأ تلقائياً لكل قناة)",
        )
    } else {
        tr(
            "Create a playlist with each channel's name (Search downloads)",
            "Créer une playlist au nom de chaque chaîne (depuis Recherche)",
            "إنشاء قائمة باسم كل قناة وحفظ مقاطعها فيها (من البحث)",
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (headerContent != null) {
                    headerContent()
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                }
                // Option 1: Downloads playlist
                Surface(
                    onClick = { mode = kurei.plait.app.data.DownloadSaveMode.DOWNLOADS_PLAYLIST },
                    shape = RoundedCornerShape(14.dp),
                    color = if (mode == kurei.plait.app.data.DownloadSaveMode.DOWNLOADS_PLAYLIST)
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = mode == kurei.plait.app.data.DownloadSaveMode.DOWNLOADS_PLAYLIST,
                            onClick = { mode = kurei.plait.app.data.DownloadSaveMode.DOWNLOADS_PLAYLIST },
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                tr("Downloads playlist", "Playlist Téléchargements", "قائمة التنزيلات (Downloads)"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                tr(
                                    "Save all single downloads into a \"Downloads\" playlist",
                                    "Enregistrer dans une playlist « Downloads »",
                                    "حفظ جميع التنزيلات الفردية في قائمة \"Downloads\"",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Option 2: Channel playlist
                Surface(
                    onClick = { mode = kurei.plait.app.data.DownloadSaveMode.CHANNEL_PLAYLIST },
                    shape = RoundedCornerShape(14.dp),
                    color = if (mode == kurei.plait.app.data.DownloadSaveMode.CHANNEL_PLAYLIST)
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = mode == kurei.plait.app.data.DownloadSaveMode.CHANNEL_PLAYLIST,
                            onClick = { mode = kurei.plait.app.data.DownloadSaveMode.CHANNEL_PLAYLIST },
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                tr("Channel playlist", "Playlist par chaîne", "قائمة باسم القناة"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                channelDesc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Option 3: Existing playlist
                Surface(
                    onClick = {
                        if (selectablePlaylists.isNotEmpty()) {
                            mode = kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    color = if (mode == kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST)
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = mode == kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST,
                                enabled = selectablePlaylists.isNotEmpty(),
                                onClick = {
                                    if (selectablePlaylists.isNotEmpty()) {
                                        mode = kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST
                                    }
                                },
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    tr("Existing playlist", "Playlist existante", "قائمة تشغيل موجودة"),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    if (selectablePlaylists.isEmpty()) {
                                        tr("No playlists yet", "Aucune playlist pour l'instant", "لا توجد قوائم تشغيل بعد")
                                    } else {
                                        tr(
                                            "Pick one of your existing playlists",
                                            "Choisir une de vos playlists",
                                            "اختر إحدى قوائم التشغيل الموجودة",
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (mode == kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST && selectablePlaylists.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 160.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                selectablePlaylists.forEach { summary ->
                                    val pl = summary.playlist
                                    val isSel = selectedPlId == pl.playlistId
                                    Surface(
                                        onClick = { selectedPlId = pl.playlistId },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isSel) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                        else MaterialTheme.colorScheme.surfaceContainer,
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                if (isSel) Icons.Default.CheckCircle else Icons.AutoMirrored.Filled.PlaylistAdd,
                                                contentDescription = null,
                                                tint = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                pl.title,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Text(
                                                "${summary.trackCount}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { dontAsk = !dontAsk }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = dontAsk, onCheckedChange = { dontAsk = it })
                    Spacer(Modifier.width(6.dp))
                    Text(
                        tr(
                            "Don't show every time",
                            "Ne plus demander à chaque fois",
                            "عدم الإظهار في كل مرة",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val finalPlId = if (mode == kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST) selectedPlId else null
                    onConfirm(mode, finalPlId, dontAsk)
                },
                enabled = mode != kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST || selectedPlId != null,
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("Cancel", "Annuler", "إلغاء"))
            }
        },
    )
}

@Composable
private fun AllLibraryCreatorsView(
    creators: List<LibraryCreatorRow>,
    followed: List<FollowedCreator>,
    creatorMeta: Map<String, Pair<String, String>>,
    metaKeyOf: (String, SearchSource) -> String,
    onBack: () -> Unit,
    onPrefetch: (List<LibraryCreatorRow>) -> Unit,
    onOpenCreator: (String, String, SearchSource) -> Unit,
    onToggleFollow: (String, String, SearchSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    var filter by remember { mutableStateOf("") }
    val filtered = remember(creators, filter) {
        val q = filter.trim()
        if (q.isEmpty()) creators
        else creators.filter { it.name.contains(q, ignoreCase = true) }
    }

    LaunchedEffect(filtered) {
        onPrefetch(filtered.take(24))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        // Header row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    tr("Back", "Retour", "رجوع"),
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = tr(
                    "From Your Library (${creators.size})",
                    "De votre bibliothèque (${creators.size})",
                    "من مكتبتك (${creators.size})",
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        // Search bar
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                1.dp,
                if (filter.isNotBlank()) AccentViolet.copy(alpha = 0.65f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            ),
            modifier = Modifier.fillMaxWidth().height(44.dp),
        ) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (filter.isEmpty()) {
                        Text(
                            tr(
                                "Search creators in your library...",
                                "Rechercher des créateurs dans votre bibliothèque...",
                                "ابحث عن صناع المحتوى في مكتبتك...",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(AccentViolet),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (filter.isNotEmpty()) {
                    IconButton(onClick = { filter = "" }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, tr("Clear", "Effacer", "مسح"), modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    tr(
                        "No creators match \"$filter\"",
                        "Aucun créateur ne correspond à « $filter »",
                        "لا يوجد صانع محتوى يطابق \"$filter\"",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(filtered, key = { "all_lib_${it.name}_${it.sampleVideoId}" }) { row ->
                    val name = row.name
                    val isSc = SourceIds.isSoundCloudId(row.sampleVideoId)
                    val src = if (isSc) SearchSource.SOUNDCLOUD else SearchSource.YOUTUBE
                    val meta = creatorMeta[metaKeyOf(name, src)]
                    val av = meta?.first?.ifBlank { null }
                    val derivedUrl = if (isSc) SourceIds.soundCloudUserUrlFromTrackId(row.sampleVideoId) else ""
                    val url = derivedUrl.ifBlank { meta?.second.orEmpty() }
                    val isFollowed = followed.any { it.name.equals(name, ignoreCase = true) }

                    Surface(
                        onClick = { onOpenCreator(name, url, src) },
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(gradientFor(name)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (av != null) {
                                    ThumbImage(model = av, blurred = false, blurPercent = 0, modifier = Modifier.matchParentSize())
                                } else {
                                    Text(initialsOf(name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                SourceMiniTag(src)
                            }
                            if (isFollowed) {
                                OutlinedButton(
                                    onClick = { onToggleFollow(name, url, src) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.height(32.dp),
                                ) {
                                    Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr("Following", "Abonné", "متابَع"), fontSize = 11.5.sp)
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { onToggleFollow(name, url, src) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.height(32.dp),
                                ) {
                                    Text(tr("+ Follow", "+ Suivre", "+ متابعة"), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
