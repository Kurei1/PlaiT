package kurei.plait.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import kurei.plait.app.R
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.data.AppThemeMode
import kotlin.math.roundToInt
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kurei.plait.app.data.DupGroup
import androidx.compose.ui.graphics.drawscope.clipPath
import coil3.request.allowHardware
import coil3.toBitmap
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import kurei.plait.app.data.remote.SourceIds
import kurei.plait.app.ui.components.NotificationsDialog
import kurei.plait.app.ui.components.TopNotificationBannerQueue
import kurei.plait.app.ui.components.NeonRed
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kurei.plait.app.data.local.PresetTrackRow
import kurei.plait.app.domain.command.TracklistExporter
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

// â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ Home â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

private fun looksLikeLink(text: String): Boolean {
    val s = text.trim().lowercase()
    return s.contains("http://") || s.contains("https://") ||
        s.contains("youtube.com") || s.contains("youtu.be") ||
        s.contains("soundcloud.com") || s.contains("snd.sc") ||
        s.contains('/') || s.contains('\\')
}

private fun validatePlaylistName(lang: AppLanguage, name: String): String? =
    if (looksLikeLink(name)) trLang(
        lang,
        "Playlist name can't look like a link (no http, / or \\)",
        "Le nom de la playlist ne peut pas ressembler à un lien (pas de http, / ou \\)",
        "لا يمكن أن يبدو اسم القائمة كرابط (بدون http أو / أو \\)",
    ) else null

@Composable
@ReadOnlyComposable
private fun localizedPlaylistTitle(playlistId: String?, title: String): String =
    if (playlistId == kurei.plait.app.data.PlaitRepository.FAVOURITES_PLAYLIST_ID && title == "Favourites") {
        tr("Favourites", "Favoris", "المفضلة")
    } else title

@Composable
@ReadOnlyComposable
private fun localizedPresetName(isOriginal: Boolean, name: String): String =
    if (isOriginal && name == "Original") tr("Original", "Original", "الأصلي") else name

@Composable
@ReadOnlyComposable
private fun localizedTrackCount(count: Int): String = when (LocalAppLanguage.current) {
    AppLanguage.AR -> when {
        count == 0 -> "0 مقطع"
        count == 1 -> "مقطع واحد"
        count == 2 -> "مقطعان"
        count in 3..10 -> "$count مقاطع"
        else -> "$count مقطع"
    }
    AppLanguage.FR -> if (count <= 1) "$count titre" else "$count titres"
    else -> if (count == 1) "1 track" else "$count tracks"
}

@Composable
@ReadOnlyComposable
private fun localizedFolderLabel(uri: String?, rawLabel: String): String =
    if (uri == null || rawLabel == "App Storage (Default)") {
        tr("App Storage (Default)", "Stockage de l'application (Par défaut)", "تخزين التطبيق (الافتراضي)")
    } else rawLabel

@Composable
@ReadOnlyComposable
private fun localizedDataLimitAction(action: kurei.plait.app.data.DataLimitAction): String = when (action) {
    kurei.plait.app.data.DataLimitAction.PAUSE -> tr("Pause playback", "Mettre en pause", "إيقاف التشغيل مؤقتاً")
    kurei.plait.app.data.DataLimitAction.CLOSE -> tr("Close app", "Fermer l'application", "إغلاق التطبيق")
}

@Composable
private fun SearchSectionDivider(label: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: MainViewModel, playerState: PlayerUiState?, snackbar: SnackbarHostState) {
    val playlists by vm.playlists.collectAsState()
    val busy by vm.busy.collectAsState()
    var showImport by remember { mutableStateOf(false) }
    var prefillUrl by remember { mutableStateOf<String?>(null) }
    var showEmptyPlaylist by remember { mutableStateOf(false) }
    var showBackupImport by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var linkQuery by remember { mutableStateOf("") }
    val homeTab by vm.homeTab.collectAsState()
    var showAbout by remember { mutableStateOf(false) }
    var showSupport by remember { mutableStateOf(false) }
    var showFeedback by remember { mutableStateOf(false) }
    var feedbackInitialTicketId by remember { mutableStateOf<String?>(null) }
    var updateDialogItem by remember { mutableStateOf<kurei.plait.app.data.remote.RemoteNotificationItem?>(null) }
    val appLanguage by vm.settings.language.collectAsState()
    var showDataLimitQuick by remember { mutableStateOf(false) }
    var showNotificationsDialog by remember { mutableStateOf(false) }
    val notifications by vm.notificationRepo.notifications.collectAsState()
    val hasUnreadNotifs by vm.notificationRepo.hasUnreadNotifications.collectAsState()
    val isNotificationsMuted by vm.settings.areNotificationsMuted.collectAsState()
    var selectedPlaylists by remember { mutableStateOf<Set<String>?>(null) }
    var confirmMultiDelete by remember { mutableStateOf(false) }
    val homeScope = rememberCoroutineScope()
    var goToPlaylistTarget by remember { mutableStateOf<Pair<String, List<kurei.plait.app.data.local.TrackPlaylistEntry>>?>(null) }
    val ctxHome = LocalContext.current
    val pickDeviceFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                ctxHome.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            vm.importFolder(uri)
        }
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val s = LocalStrings.current
    val appLang = LocalAppLanguage.current

    // Automatically check for new notifications, stale playlists & followed creators (1h cooldown) on app resume
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        vm.notificationRepo.refreshNotifications(force = false)
        vm.autoSyncStalePlaylists()
        vm.syncFollowedCreators(force = false)
        homeScope.launch {
            val newReplies = kurei.plait.app.data.feedback.FeedbackServerChecker.silentCheckAndCollectNewReplies(ctxHome)
            for ((ticket, adminMsg) in newReplies) {
                vm.notificationRepo.pushLocalNotification(
                    id = "feedback_reply_${ticket.id}_${adminMsg.id}",
                    title = trLang(
                        appLang,
                        "The developer has responded to your feedback",
                        "Le développeur a répondu à votre retour",
                        "ردّ المطور على ملاحظاتك",
                    ),
                    message = "${ticket.id} · ${adminMsg.body.take(120)}",
                    actionType = "feedback_reply",
                    actionUrl = ticket.id,
                    durationSeconds = 8,
                    badgeText = trLang(appLang, "REPLY", "RÉPONSE", "رد"),
                )
            }
        }
    }

    val handleNotificationClick: (kurei.plait.app.data.remote.RemoteNotificationItem) -> Unit = { item ->
        showNotificationsDialog = false
        vm.notificationRepo.markNotificationAsRead(item.id)
        when (item.actionType.lowercase()) {
            "feedback_reply" -> {
                feedbackInitialTicketId = item.actionUrl.ifBlank { null }
                showFeedback = true
            }
            "playlist_update" -> {
                val pid = item.actionUrl.trim()
                if (pid.isNotBlank()) vm.openPlaylist(pid)
            }
            "creator_upload" -> {
                val parts = item.actionUrl.split("|", limit = 3)
                if (parts.size >= 2) {
                    val src = runCatching {
                        kurei.plait.app.data.remote.SearchSource.valueOf(parts[0])
                    }.getOrDefault(kurei.plait.app.data.remote.SearchSource.YOUTUBE)
                    val creatorName = parts[1]
                    val channelUrl = parts.getOrElse(2) { "" }
                    if (creatorName.isNotBlank()) {
                        vm.setHomeTab(1)
                        vm.openCreatorProfile(creatorName, channelUrl, src)
                    }
                }
            }
            "update" -> {
                updateDialogItem = item
            }
        }
    }

    if (showFeedback) {
        FeedbackScreen(
            language = appLanguage,
            initialTicketId = feedbackInitialTicketId,
            onBack = {
                showFeedback = false
                feedbackInitialTicketId = null
            },
        )
        return
    }
    if (homeTab == 2 && showAbout) {
        androidx.activity.compose.BackHandler { showAbout = false }
        AboutPage(onBack = { showAbout = false })
        return
    }
    if (homeTab == 2 && showSupport) {
        SupportPage(
            onBack = { showSupport = false },
            onOpenFeedback = {
                showSupport = false
                showFeedback = true
            },
        )
        return
    }
    if (homeTab == 2 && showBackupImport) {
        ImportExportScreen(vm = vm, onBack = { showBackupImport = false })
        return
    }
    if (homeTab == 0 && selectedPlaylists != null) {
        androidx.activity.compose.BackHandler { selectedPlaylists = null }
    }

    val isLink = looksLikeLink(linkQuery)
    val isSearching = linkQuery.isNotBlank() && !isLink
    val filtered = remember(playlists, linkQuery, isLink) {
        if (linkQuery.isBlank() || isLink) playlists
        else playlists.filter { it.playlist.title.contains(linkQuery.trim(), ignoreCase = true) }
    }
    val audioHits by remember(linkQuery, isSearching) {
        if (isSearching) vm.searchTracks(linkQuery) else kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(emptyList())
    val blurredIds by vm.blurredVideoIds.collectAsState()
    val blurPct by vm.settings.blurPercent.collectAsState()

    val localPlaylists = remember { mutableStateListOf<kurei.plait.app.data.local.PlaylistSummary>() }
    var draggingPlaylist by remember { mutableStateOf(false) }
    LaunchedEffect(filtered) {
        if (!draggingPlaylist) { localPlaylists.clear(); localPlaylists.addAll(filtered) }
    }
    val listState = rememberLazyListState()
    val reorderPlaylists = rememberReorderableLazyListState(listState) { from, to ->
        // Index 0 in LazyColumn is the "hero" item; playlist items start at index 1.
        val fi = from.index - 1
        val ti = to.index - 1
        if (fi in localPlaylists.indices && ti in localPlaylists.indices) {
            localPlaylists.add(ti, localPlaylists.removeAt(fi))
        }
    }
    val showFab by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val canReorder = linkQuery.isBlank() && !isLink

    fun submitLink() {
        val q = linkQuery.trim()
        if (q.isEmpty()) return
        if (looksLikeLink(q)) {
            if (vm.isPlaylistUrl(q)) {
                prefillUrl = q
                showImport = true
            } else {
                vm.lookupVideo(q)
            }
        }
    }

    Scaffold(
        topBar = {
            val sel = selectedPlaylists
            if (homeTab == 0 && sel != null) {
                TopAppBar(
                    title = { Text("${sel.size} / ${playlists.size}", style = MaterialTheme.typography.titleLarge) },
                    navigationIcon = {
                        IconButton({ selectedPlaylists = null }) {
                            Icon(Icons.Default.Close, tr("Cancel selection", "Annuler la sélection", "إلغاء التحديد"))
                        }
                    },
                    actions = {
                        IconButton({
                            selectedPlaylists = if (sel.size == playlists.size) emptySet()
                            else sel + playlists.map { it.playlist.playlistId }
                        }) { Icon(Icons.Default.SelectAll, tr("Select all", "Tout sélectionner", "تحديد الكل")) }
                        IconButton(
                            onClick = {
                                vm.prepareDownloadPlaylists(sel.toList())
                                selectedPlaylists = null
                            },
                            enabled = sel.isNotEmpty(),
                        ) {
                            Icon(Icons.Default.Download, tr("Download selected", "Télécharger la sélection", "تنزيل المحدد"))
                        }
                        IconButton({ confirmMultiDelete = true }, enabled = sel.isNotEmpty()) {
                            Icon(Icons.Default.Delete, tr("Delete selected", "Supprimer la sélection", "حذف المحدد"))
                        }
                    },
                )
            } else if (homeTab != 1) {
                TopAppBar(
                    title = {
                        if (homeTab == 0) {
                            val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                            val titleBrush = remember(isDark) {
                                Brush.horizontalGradient(
                                    if (isDark) listOf(Color.White, Color(0xFFE9D5FF), Color(0xFFC084FC))
                                    else listOf(Color(0xFF1B0B45), Color(0xFF6745D6), Color(0xFF9333EA)),
                                )
                            }
                            Text(
                                text = "PlaiT",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = (-0.5).sp,
                                    brush = titleBrush,
                                ),
                            )
                        } else {
                            Text(
                                s.settings,
                                style = MaterialTheme.typography.headlineSmall,
                            )
                        }
                    },
                    actions = {
                        val limitOn by vm.settings.dataLimitEnabled.collectAsState()
                        val showCons by vm.settings.showConsumption.collectAsState()
                        val dsOn by vm.settings.dataSaverEnabled.collectAsState()
                        val dsAuto by vm.settings.dataSaverAutoOnMobile.collectAsState()
                        val onMob by vm.settings.isOnMobileData.collectAsState()
                        val dsActive = dsOn || (dsAuto && onMob)
                        if ((limitOn || showCons) && homeTab == 0) {
                            val used by vm.settings.dataUsedBytes.collectAsState()
                            val limVal by vm.settings.dataLimitValue.collectAsState()
                            val limUnit by vm.settings.dataLimitUnit.collectAsState()
                            val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                            Surface(
                                onClick = { showDataLimitQuick = true },
                                shape = CircleShape,
                                color = if (isDark) Color(0xFF1B1928) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (dsActive) Color(0xFF4ADE80).copy(alpha = 0.55f) else Color(0xFFA855F7).copy(alpha = 0.35f),
                                ),
                                modifier = Modifier.padding(end = 8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    if (dsActive) {
                                        Icon(
                                            Icons.Default.DataSaverOn,
                                            contentDescription = tr("Data Saver active", "Économiseur de données actif", "موفر البيانات مفعل"),
                                            tint = Color(0xFF4ADE80),
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    Text(
                                        if (limitOn) "${fmtData(used)} / $limVal ${limUnit.label}" else fmtData(used),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = if (isDark) Color(0xFFE9D5FF) else MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }

                        // Notification Bell with Red Dot & Vector Drawables (matching printer)
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                            modifier = Modifier.padding(end = 12.dp).size(34.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable {
                                        vm.notificationRepo.markNotificationsAsRead()
                                        vm.notificationRepo.refreshNotifications(force = false)
                                        showNotificationsDialog = true
                                    },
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
                                            .background(NeonRed),
                                    )
                                }
                            }
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = homeTab == 0 && showFab && selectedPlaylists == null,
                enter = fadeIn() + scaleIn(initialScale = 0.85f) + slideInVertically { it / 2 },
                exit = fadeOut() + scaleOut(targetScale = 0.85f) + slideOutVertically { it / 2 },
            ) {
                ExtendedFloatingActionButton(
                    onClick = { prefillUrl = null; showImport = true },
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text(s.importPlaylist) },
                )
            }
        },
        bottomBar = {
            Column {
                if (homeTab != 2) PlaybackBar(playerState, vm)
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    NavigationBarItem(
                        selected = homeTab == 0,
                        onClick = { vm.setHomeTab(0) },
                        icon = { Icon(Icons.Default.Home, null) },
                        label = { Text(s.home, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                    NavigationBarItem(
                        selected = homeTab == 1,
                        onClick = { vm.setHomeTab(1) },
                        icon = { Icon(Icons.Default.Search, null) },
                        label = { Text(tr("Search", "Recherche", "البحث"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                    NavigationBarItem(
                        selected = homeTab == 2,
                        onClick = { vm.setHomeTab(2) },
                        icon = { Icon(Icons.Default.Settings, null) },
                        label = { Text(s.settings, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (busy && homeTab == 0) LinearProgressIndicator(Modifier.fillMaxWidth())

                when (homeTab) {
                1 -> SearchContentPage(
                    vm = vm,
                    playerState = playerState,
                    hasUnreadNotifs = hasUnreadNotifs,
                    isNotificationsMuted = isNotificationsMuted,
                    onOpenNotifications = {
                        vm.notificationRepo.markNotificationsAsRead()
                        vm.notificationRepo.refreshNotifications(force = false)
                        showNotificationsDialog = true
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                2 -> SettingsPage(
                    vm = vm,
                    onOpenImportShared = { showBackupImport = true },
                    onOpenFeedback = { showFeedback = true },
                    onOpenSupport = { vm.setShowSupportPage(true) },
                    onOpenAbout = { showAbout = true },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                else -> LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .dragSelectOnCheckboxes(
                        enabled = selectedPlaylists != null,
                        listState = listState,
                        fromEnd = true,
                        keyToId = { it as? String },
                        isSelected = { pid -> selectedPlaylists?.contains(pid) == true },
                        onSetSelected = { pid, sel ->
                            val cur = selectedPlaylists ?: return@dragSelectOnCheckboxes
                            selectedPlaylists = if (sel) cur + pid else cur - pid
                        },
                    ),
                contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "hero") {
                    Column(Modifier.fillMaxWidth()) {
                        val waveAnim = rememberInfiniteTransition(label = "wave")
                        val minHeights = remember { listOf(8f, 12f, 9f, 14f, 10f, 12f, 8f) }
                        val maxHeights = remember { listOf(18f, 28f, 20f, 32f, 22f, 27f, 17f) }
                        val durations = remember { listOf(720, 580, 810, 640, 760, 600, 840) }
                        val primaryColor = MaterialTheme.colorScheme.primary
                        val barBrush = remember(primaryColor) {
                            Brush.verticalGradient(listOf(Color(0xFFE7DEFF), primaryColor))
                        }
                        val barStates = minHeights.indices.map { i ->
                            waveAnim.animateFloat(
                                initialValue = minHeights[i],
                                targetValue = maxHeights[i],
                                animationSpec = infiniteRepeatable(
                                    animation = tween(durations[i], easing = FastOutSlowInEasing),
                                    repeatMode = RepeatMode.Reverse,
                                ),
                                label = "bar$i",
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().height(34.dp).padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            for (i in barStates.indices) {
                                val hState = barStates[i]
                                Box(
                                    Modifier
                                        .width(4.dp)
                                        .height(32.dp)
                                        .graphicsLayer {
                                            scaleY = (hState.value / 32f).coerceIn(0.15f, 1f)
                                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                                        }
                                        .clip(CircleShape)
                                        .background(barBrush)
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))

                        Text(
                            text = buildAnnotatedString {
                                when (appLang) {
                                    AppLanguage.AR -> {
                                        append("استورد قائمة تشغيل أو الصق رابط\n")
                                        withStyle(SpanStyle(color = Color(0xFFFF2D46))) { append("YouTube") }
                                        append(" / ")
                                        withStyle(SpanStyle(color = Color(0xFFFF6A00))) { append("SoundCloud") }
                                    }
                                    AppLanguage.FR -> {
                                        append("Importez une playlist ou collez un\nlien ")
                                        withStyle(SpanStyle(color = Color(0xFFFF2D46))) { append("YouTube") }
                                        append(" / ")
                                        withStyle(SpanStyle(color = Color(0xFFFF6A00))) { append("SoundCloud") }
                                    }
                                    else -> {
                                        append("Import a playlist or paste a\n")
                                        withStyle(SpanStyle(color = Color(0xFFFF2D46))) { append("YouTube") }
                                        append(" / ")
                                        withStyle(SpanStyle(color = Color(0xFFFF6A00))) { append("SoundCloud") }
                                        append("\nLink")
                                    }
                                }
                            },
                            fontSize = 22.sp,
                            lineHeight = 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        )

                        Spacer(Modifier.height(14.dp))

                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF1B1B24),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                    if (linkQuery.isEmpty()) {
                                        Text(
                                            tr(
                                                "Paste YouTube or SoundCloud URL, or search",
                                                "Collez un lien YouTube ou SoundCloud, ou recherchez",
                                                "الصق رابط يوتيوب أو ساوند كلاود، أو ابحث",
                                            ),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    BasicTextField(
                                        value = linkQuery,
                                        onValueChange = { linkQuery = it },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                                            imeAction = ImeAction.Search,
                                        ),
                                        keyboardActions = KeyboardActions(onSearch = { submitLink() }),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (linkQuery.isNotEmpty()) {
                                    IconButton({ linkQuery = "" }, Modifier.size(32.dp)) {
                                        Icon(Icons.Default.Close, tr("Clear", "Effacer", "مسح"), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Spacer(Modifier.width(4.dp))
                                Surface(
                                    onClick = { submitLink() },
                                    enabled = linkQuery.isNotBlank() && !busy,
                                    shape = CircleShape,
                                    color = if (linkQuery.isNotBlank()) Color(0xFFF2F0F7) else Color(0xFF2B2B36),
                                    contentColor = if (linkQuery.isNotBlank()) Color(0xFF0E0E12) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(38.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Search, tr("Search", "Recherche", "البحث"), Modifier.size(18.dp))
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        val dashColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .drawBehind {
                                        drawRoundRect(
                                            color = dashColor,
                                            cornerRadius = CornerRadius(18.dp.toPx()),
                                            style = Stroke(
                                                width = 1.5.dp.toPx(),
                                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)),
                                            ),
                                        )
                                    }
                                    .clickable { showEmptyPlaylist = true }
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
                                    Text(
                                        tr("Empty playlist", "Playlist vide", "قائمة فارغة"),
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .drawBehind {
                                        drawRoundRect(
                                            color = dashColor,
                                            cornerRadius = CornerRadius(18.dp.toPx()),
                                            style = Stroke(
                                                width = 1.5.dp.toPx(),
                                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)),
                                            ),
                                        )
                                    }
                                    .clickable { pickDeviceFolder.launch(null) }
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Default.FolderOpen, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
                                    Text(
                                        tr("Load from device", "Charger de l'appareil", "تحميل من الجهاز"),
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(4.dp))
                    }
                }

                if (localPlaylists.isEmpty() && (!isSearching || audioHits.isEmpty())) {
                    item(key = "empty") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                if (isSearching) Icons.Default.SearchOff else Icons.Default.QueueMusic,
                                null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                if (isSearching) tr("Naaah man, u typed it wrong", "Aucun résultat, vérifiez l'orthographe", "لا توجد نتائج، تأكد من الكتابة")
                                else tr("No playlists yet", "Aucune playlist pour l'instant", "لا توجد قوائم تشغيل بعد"),
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            if (isSearching) {
                                Text(
                                    tr(
                                        "(Btw this is a search from your playlists, not from the internet)",
                                        "(Cette recherche porte sur vos playlists locales, pas sur Internet)",
                                        "(هذا البحث ضمن قوائمك المحلية وليس في الإنترنت)",
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            } else if (linkQuery.isBlank()) {
                                Text(
                                    tr(
                                        "Public, unlisted, or Mix URLs work.",
                                        "Les liens publics, non répertoriés ou Mix fonctionnent.",
                                        "تعمل الروابط العامة وغير المدرجة وروابط الميكس.",
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                } else {
                    if (isSearching && localPlaylists.isNotEmpty()) {
                        item(key = "sec_playlists") {
                            SearchSectionDivider(tr("Playlists", "Playlists", "قوائم التشغيل"))
                        }
                    }
                    items(localPlaylists, key = { it.playlist.playlistId }) { item ->
                        val pid = item.playlist.playlistId
                        val inSelect = selectedPlaylists != null
                        val isChecked = selectedPlaylists?.contains(pid) == true
                        fun toggleSelect() {
                            val cur = selectedPlaylists ?: return
                            selectedPlaylists = if (pid in cur) cur - pid else cur + pid
                        }
                        val playingPlaylistId = playerState?.item?.mediaMetadata?.extras?.getString(kurei.plait.app.player.EXTRA_PLAYLIST_ID)
                        val isActivePlaying = playerState?.isPlaying == true
                        ReorderableItem(reorderPlaylists, key = pid) { isDragging ->
                            var holdProgress by remember { mutableFloatStateOf(0f) }
                            SwipeToPlayPlaylist(
                                enabled = !inSelect && !isDragging,
                                onSwipePlay = { vm.playPlaylistFromStart(pid, offline = false) },
                            ) {
                                Card(
                                    shape = RoundedCornerShape(24.dp),
                                    elevation = CardDefaults.cardElevation(if (isDragging) 8.dp else 0.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (isChecked) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainer,
                                    ),
                                    border = if (holdProgress > 0f) {
                                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f + 0.65f * holdProgress))
                                    } else null,
                                    modifier = Modifier
                                        .graphicsLayer {
                                            val sc = 1f - 0.025f * holdProgress
                                            scaleX = sc
                                            scaleY = sc
                                        }
                                        .playingEdgeLed(
                                            active = playingPlaylistId == pid,
                                            isPlaying = isActivePlaying,
                                            cornerDp = 24.dp,
                                            coverUrl = item.coverUrl,
                                        ),
                                ) {
                                Row(
                                    Modifier
                                        .tapOrHold(
                                            key = pid to inSelect,
                                            holdMs = 1000L,
                                            onHoldProgress = { holdProgress = it },
                                            onTap = {
                                                if (inSelect) toggleSelect() else vm.openPlaylist(pid, offline = !vm.settings.hasInternet())
                                            },
                                            onHold = {
                                                if (!inSelect) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    selectedPlaylists = setOf(pid)
                                                }
                                            },
                                        )
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ThumbImage(
                                        model = item.coverUrl,
                                        blurred = false,
                                        blurPercent = 0,
                                        modifier = Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)),
                                    )
                                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                        Text(localizedPlaylistTitle(pid, item.playlist.title), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(localizedTrackCount(item.trackCount), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (inSelect) {
                                        Checkbox(checked = isChecked, onCheckedChange = { toggleSelect() })
                                    } else {
                                        IconButton({ confirmDelete = pid }) { Icon(Icons.Default.DeleteOutline, tr("Delete", "Supprimer", "حذف")) }
                                        if (canReorder) {
                                            IconButton(
                                                onClick = {},
                                                modifier = Modifier.draggableHandle(
                                                    onDragStarted = { draggingPlaylist = true },
                                                    onDragStopped = {
                                                        draggingPlaylist = false
                                                        vm.savePlaylistOrder(localPlaylists.map { it.playlist.playlistId })
                                                    },
                                                ),
                                            ) { Icon(Icons.Default.DragHandle, tr("Reorder", "Réorganiser", "إعادة الترتيب")) }
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }
                    if (isSearching && audioHits.isNotEmpty()) {
                        item(key = "sec_audios") {
                            SearchSectionDivider(tr("Audios", "Pistes audio", "المقاطع الصوتية"))
                        }
                        items(audioHits, key = { "hit_${it.track.playlistId}_${it.track.videoId}" }) { hit ->
                            val t = hit.track
                            val isCurrent = playerState?.item?.mediaId == t.videoId
                            val hitPlaylistTitle = localizedPlaylistTitle(t.playlistId, hit.playlistTitle)
                            Card(
                                onClick = { vm.playSearchHit(hit) },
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
                                ) {
                                    ThumbImage(
                                        model = t.thumbnailUrl,
                                        blurred = t.videoId in blurredIds,
                                        blurPercent = blurPct,
                                        modifier = Modifier.size(50.dp).clip(RoundedCornerShape(12.dp)),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = t.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = buildString {
                                                if (t.channel.isNotBlank()) append("${t.channel} · ")
                                                append(hitPlaylistTitle)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (t.durationSeconds > 0) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = TracklistExporter.formatDuration(t.durationSeconds),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    IconButton(
                                        onClick = {
                                            homeScope.launch {
                                                val entries = vm.getPlaylistsForVideoId(t.videoId)
                                                if (entries.isNotEmpty()) {
                                                    goToPlaylistTarget = t.title to entries
                                                }
                                            }
                                        },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.PlaylistPlay,
                                            contentDescription = tr("Open in playlist", "Ouvrir dans la playlist", "فتح في قائمة التشغيل"),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Floating top notification banner with LED countdown timer & swipe (floats over content, zero layout jump) ---
    TopNotificationBannerQueue(
        notifications = notifications,
        isMuted = isNotificationsMuted,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        onNotificationClick = handleNotificationClick,
        onNotificationDismissed = { notifId ->
            vm.notificationRepo.markNotificationAsRead(notifId)
        },
    )
}
}

    if (confirmMultiDelete) {
        val sel = selectedPlaylists.orEmpty()
        var deleteDeviceFiles by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirmMultiDelete = false },
            title = { Text(tr("Delete ${sel.size} playlist(s)?", "Supprimer ${sel.size} playlist(s) ?", "حذف ${sel.size} قائمة تشغيل؟")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        tr(
                            "Removes them and all their presets from this device. YouTube playlists are untouched.",
                            "Les supprime ainsi que tous leurs préréglages de cet appareil. Les playlists YouTube restent intactes.",
                            "سيتم حذفها مع جميع إعداداتها المسبقة من هذا الجهاز. لن تتأثر قوائم يوتيوب الأصلية.",
                        ),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { deleteDeviceFiles = !deleteDeviceFiles }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = deleteDeviceFiles,
                            onCheckedChange = { deleteDeviceFiles = it },
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = tr(
                                "Also delete downloaded files from the device",
                                "Supprimer aussi les fichiers téléchargés de l'appareil",
                                "حذف الملفات المحمّلة من الجهاز أيضاً",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton({
                    vm.deletePlaylists(sel, deleteDownloadedFiles = deleteDeviceFiles)
                    selectedPlaylists = null
                    confirmMultiDelete = false
                }) { Text(tr("Delete", "Supprimer", "حذف")) }
            },
            dismissButton = { TextButton({ confirmMultiDelete = false }) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
        )
    }

    goToPlaylistTarget?.let { (trackTitle, entries) ->
        AlertDialog(
            onDismissRequest = { goToPlaylistTarget = null },
            title = { Text(tr("Open in playlist", "Ouvrir dans la playlist", "فتح في قائمة التشغيل")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = trackTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(10.dp))
                    entries.forEach { entry ->
                        Surface(
                            onClick = {
                                goToPlaylistTarget = null
                                vm.openTrackInPlaylist(entry.playlistId, entry.trackId)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = if (entry.playlistId == kurei.plait.app.data.PlaitRepository.FAVOURITES_PLAYLIST_ID)
                                        Icons.Default.Favorite
                                    else Icons.AutoMirrored.Filled.PlaylistPlay,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = localizedPlaylistTitle(entry.playlistId, entry.playlistTitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { goToPlaylistTarget = null }) { Text(tr("Cancel", "Annuler", "إلغاء")) }
            },
        )
    }

    if (showEmptyPlaylist) NameDialog(
        s.makeEmptyPlaylist, "", tr("Create", "Créer", "إنشاء"), { showEmptyPlaylist = false },
        validate = { validatePlaylistName(appLang, it) },
    ) {
        vm.createEmptyPlaylist(it)
    }

    if (showDataLimitQuick) {
        MobileDataLimitDialog(vm = vm, isPopupNotice = false, onDone = { showDataLimitQuick = false })
    }

    if (showImport) {
        val urls = remember(prefillUrl) { mutableStateListOf(prefillUrl ?: "") }
        var importError by remember { mutableStateOf<String?>(null) }
        val importProgress by vm.importProgress.collectAsState()
        val ctx = LocalContext.current
        AlertDialog(
            onDismissRequest = { vm.cancelImport(); showImport = false },
            title = { Text(tr("Import playlist", "Importer une playlist", "استيراد قائمة تشغيل")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    urls.forEachIndexed { i, u ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                u, { urls[i] = it }, singleLine = true, modifier = Modifier.weight(1f),
                                label = {
                                    Text(
                                        if (urls.size == 1) tr("YouTube or SoundCloud URL", "Lien YouTube ou SoundCloud", "رابط يوتيوب أو ساوند كلاود")
                                        else tr("Playlist ${i + 1} URL", "Lien de la playlist ${i + 1}", "رابط القائمة ${i + 1}"),
                                    )
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
                                trailingIcon = {
                                    IconButton({ urls[i] = clipboardText(ctx) ?: u }) { Icon(Icons.Default.ContentPaste, tr("Paste", "Coller", "لصق")) }
                                },
                            )
                            if (urls.size > 1) {
                                IconButton({ urls.removeAt(i) }, enabled = !busy) { Icon(Icons.Default.Close, tr("Remove", "Retirer", "إزالة")) }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    TextButton({ urls.add("") }, enabled = !busy) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(tr("One more playlist", "Une playlist de plus", "إضافة قائمة أخرى"))
                    }
                    if (urls.size > 1) {
                        Text(
                            tr(
                                "Songs that appear in more than one of these playlists will be listed so you can pick which copy to keep.",
                                "Les titres présents dans plusieurs de ces playlists seront listés pour vous permettre de choisir quelle copie garder.",
                                "ستظهر المقاطع المتكررة في أكثر من قائمة لتختار النسخة التي تريد الاحتفاظ بها.",
                            ),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    importProgress?.let { prog ->
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            LinearProgressIndicator(
                                progress = { prog.overallPercent / 100f },
                                modifier = Modifier.weight(1f),
                            )
                            Text("${prog.overallPercent}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(8.dp))
                        StepLogRow(tr("Connecting to playlist", "Connexion à la playlist", "جاري الاتصال بالقائمة"), done = prog.connected, statusText = "...")
                        StepLogRow(tr("Fetching elements", "Récupération des éléments", "جاري جلب العناصر"), done = prog.fetchPercent >= 100, statusText = "${prog.fetchPercent}%")
                    }
                    importError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = urls.any { it.isNotBlank() } && !busy, onClick = {
                    importError = null
                    vm.importPlaylists(urls.toList()) { failed ->
                        if (failed.isEmpty()) showImport = false
                        else {
                            // keep only the ones that failed so the user can fix them
                            urls.clear(); failed.forEach { urls.add(it.first) }
                            importError = failed.joinToString("\n") { "• ${it.first.takeLast(40)}: ${it.second}" }
                        }
                    }
                }) { Text(tr("Import", "Importer", "استيراد")) }
            },
            dismissButton = {
                TextButton({ vm.cancelImport(); showImport = false }) { Text(tr("Cancel", "Annuler", "إلغاء")) }
            },
        )
    }

    val dupGroups by vm.dupGroups.collectAsState()
    dupGroups?.let { DuplicatesDialog(it, vm) }
    confirmDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(tr("Delete playlist?", "Supprimer la playlist ?", "حذف قائمة التشغيل؟")) },
            text = {
                Text(
                    tr(
                        "Removes it and all its presets from this device. The YouTube playlist is untouched.",
                        "La supprime ainsi que tous ses préréglages de cet appareil. La playlist YouTube reste intacte.",
                        "سيتم حذفها مع جميع إعداداتها المسبقة من هذا الجهاز. لن تتأثر قائمة يوتيوب الأصلية.",
                    ),
                )
            },
            confirmButton = { TextButton({ vm.deletePlaylist(id); confirmDelete = null }) { Text(tr("Delete", "Supprimer", "حذف")) } },
            dismissButton = { TextButton({ confirmDelete = null }) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
        )
    }

    if (showNotificationsDialog) {
        NotificationsDialog(
            notifications = notifications,
            isMuted = isNotificationsMuted,
            onToggleMute = {
                vm.settings.setNotificationsMuted(!isNotificationsMuted)
            },
            onDeleteNotification = { id ->
                vm.notificationRepo.deleteNotification(id)
            },
            onClearAll = {
                vm.notificationRepo.clearAllNotifications()
            },
            onNotificationClick = handleNotificationClick,
            onDismiss = { showNotificationsDialog = false },
        )
    }

    updateDialogItem?.let { item ->
        kurei.plait.app.ui.components.UpdateInfoDialog(
            item = item,
            onDismiss = { updateDialogItem = null },
        )
    }
}

@Composable
private fun StepLogRow(label: String, done: Boolean, statusText: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (done) {
            Icon(Icons.Default.CheckCircle, tr("Done", "Terminé", "تم"), tint = Color(0xFF4ADE80), modifier = Modifier.size(16.dp))
        } else {
            Text(statusText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun clipboardText(ctx: Context): String? =
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()

@Composable
private fun BackupImportDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            text = runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }
                .getOrNull().orEmpty()
            result = null
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Import shared playlist", "Importer une playlist partagée", "استيراد قائمة مشاركة")) },
        text = {
            Column {
                Text(
                    tr(
                        "Paste an exported PlaiT playlist (with its presets and keyframes) or open an exported file.",
                        "Collez une playlist PlaiT exportée (avec ses préréglages et repères) ou ouvrez un fichier exporté.",
                        "الصق قائمة PlaiT مُصدَّرة (مع إعداداتها المسبقة ونقاطها الزمنية) أو افتح ملفاً مُصدَّراً.",
                    ),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    text, { text = it; result = null },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp),
                    placeholder = { Text("{ \"format\": \"plait.playlist\", ... }") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ clipboardText(ctx)?.let { text = it; result = null } }) { Text(tr("Paste", "Coller", "لصق")) }
                    TextButton({ openFile.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text(tr("Open file", "Ouvrir un fichier", "فتح ملف")) }
                }
                result?.let { (msg, ok) ->
                    Text(msg, color = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = {
                vm.importShared(text) { msg, ok ->
                    result = msg to ok
                    if (ok) { toast(ctx, msg); onDismiss() }
                }
            }) { Text(tr("Import", "Importer", "استيراد")) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
    )
}

// â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ Playlist detail â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(vm: MainViewModel, playerState: PlayerUiState?, snackbar: SnackbarHostState) {
    val playlist by vm.playlist.collectAsState()
    val presets by vm.presets.collectAsState()
    val activeId by vm.activePresetId.collectAsState()
    val rows by vm.rows.collectAsState()
    val busy by vm.busy.collectAsState()
    val offlineMode by vm.offlineMode.collectAsState()
    val downloadedIds by vm.downloadedVideoIds.collectAsState()
    val ctx = LocalContext.current
    val appLang = LocalAppLanguage.current

    var hideDisabled by remember { mutableStateOf(false) }
    var hideUndownloaded by remember(offlineMode) { mutableStateOf(offlineMode) }
    var trackQuery by remember { mutableStateOf("") }
    var selectedTrackIds by remember { mutableStateOf<Set<Long>?>(null) }
    var confirmDeleteDownloads by remember { mutableStateOf<List<kurei.plait.app.data.local.TrackEntity>?>(null) }
    var needDownloadTrack by remember { mutableStateOf<kurei.plait.app.data.local.TrackEntity?>(null) }
    var addTrackToOther by remember { mutableStateOf<kurei.plait.app.data.local.TrackEntity?>(null) }
    val downloadSession by vm.downloader.session.collectAsState()

    var showNewPreset by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showEditPlaylist by remember { mutableStateOf(false) }
    var showCommand by remember { mutableStateOf(false) }
    var presetMenuFor by remember { mutableStateOf<Long?>(null) }
    var showExport by remember { mutableStateOf(false) }
    var showAddElements by remember { mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var topMenu by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<String?>(null) }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = pendingExport
        pendingExport = null
        if (uri != null && json != null) {
            val ok = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) }
            }.isSuccess
            toast(
                ctx,
                if (ok) trLang(appLang, "Playlist export saved", "Export de la playlist enregistré", "تم حفظ تصدير القائمة")
                else trLang(appLang, "Couldn't save the file", "Impossible d'enregistrer le fichier", "تعذر حفظ الملف"),
            )
        }
    }

    Scaffold(
        topBar = {
            val selTracks = selectedTrackIds
            if (selTracks != null) {
                val allSelectableIds = rows.map { it.track.id }
                val selectedNonLocal = rows.filter { it.track.id in selTracks && !it.track.videoId.startsWith("local_") }.map { it.track }
                val undownloadedSelected = selectedNonLocal.filter { it.videoId !in downloadedIds }
                val downloadedSelected = selectedNonLocal.filter { it.videoId in downloadedIds }
                TopAppBar(
                    title = { Text(tr("${selTracks.size} selected", "${selTracks.size} sélectionné(s)", "تم تحديد ${selTracks.size}")) },
                    navigationIcon = {
                        IconButton({ selectedTrackIds = null }) {
                            Icon(Icons.Default.Close, tr("Cancel selection", "Annuler la sélection", "إلغاء التحديد"))
                        }
                    },
                    actions = {
                        IconButton({
                            selectedTrackIds = if (selTracks.size == allSelectableIds.size) emptySet() else allSelectableIds.toSet()
                        }) { Icon(Icons.Default.SelectAll, tr("Select all", "Tout sélectionner", "تحديد الكل")) }
                        if (undownloadedSelected.isNotEmpty()) {
                            IconButton({
                                val queueTitle = playlist?.let {
                                    if (it.playlistId == kurei.plait.app.data.PlaitRepository.FAVOURITES_PLAYLIST_ID && it.title == "Favourites") {
                                        trLang(appLang, "Favourites", "Favoris", "المفضلة")
                                    } else it.title
                                } ?: trLang(appLang, "Selected", "Sélection", "المحدد")
                                vm.downloader.enqueueTracks(queueTitle, undownloadedSelected, openDialog = true)
                                toast(
                                    ctx,
                                    trLang(
                                        appLang,
                                        "Added ${undownloadedSelected.size} track(s) to download queue",
                                        "${undownloadedSelected.size} titre(s) ajouté(s) à la file de téléchargement",
                                        "تمت إضافة ${undownloadedSelected.size} مقاطع إلى قائمة التنزيل",
                                    ),
                                )
                                selectedTrackIds = null
                            }) { Icon(Icons.Default.Download, tr("Download selected", "Télécharger la sélection", "تنزيل المحدد")) }
                        }
                        if (downloadedSelected.isNotEmpty()) {
                            IconButton({
                                confirmDeleteDownloads = downloadedSelected
                            }) {
                                Icon(
                                    Icons.Default.Delete,
                                    tr("Delete downloaded", "Supprimer les téléchargements", "حذف المحمّل"),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = {
                        Text(
                            localizedPlaylistTitle(playlist?.playlistId, playlist?.title.orEmpty()),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { showEditPlaylist = true },
                        )
                    },
                    navigationIcon = { IconButton({ vm.openPlaylist(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back", "Retour", "رجوع")) } },
                    actions = {
                        if (rows.any { !it.track.videoId.startsWith("local_") }) {
                            IconButton({ vm.prepareDownloadPlaylist() }) { Icon(Icons.Default.Download, tr("Download playlist", "Télécharger la playlist", "تنزيل القائمة")) }
                        }
                        if (!offlineMode) {
                            IconButton({ vm.sync() }, enabled = !busy) { Icon(Icons.Default.Sync, tr("Sync", "Synchroniser", "مزامنة")) }
                        }
                        IconButton({ showCommand = true }) { Icon(Icons.Default.AutoAwesome, tr("AI command", "Commande IA", "أمر الذكاء الاصطناعي")) }
                        Box {
                            IconButton({ topMenu = true }) { Icon(Icons.Default.MoreVert, tr("More", "Plus", "المزيد")) }
                            DropdownMenu(topMenu, { topMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(tr("Edit playlist", "Modifier la playlist", "تعديل القائمة")) },
                                    leadingIcon = { Icon(Icons.Default.Edit, null) },
                                    onClick = { topMenu = false; showEditPlaylist = true },
                                )
                                if (rows.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(tr("Add elements", "Ajouter des éléments", "إضافة عناصر")) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                                        onClick = { topMenu = false; showAddElements = true },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(tr("Export playlist", "Exporter la playlist", "تصدير القائمة")) },
                                    leadingIcon = { Icon(Icons.Default.IosShare, null) },
                                    onClick = { topMenu = false; showExport = true },
                                )
                            }
                        }
                    },
                )
            }
        },
        bottomBar = { PlaybackBar(playerState, vm) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            // Vibe tabs
            val selectedIndex = presets.indexOfFirst { it.presetId == activeId }.coerceIn(0, (presets.size - 1).coerceAtLeast(0))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (presets.isNotEmpty()) {
                    // key() rebuilds the tab row when the preset set changes, avoiding a stale tab-position crash
                    key(presets.map { it.presetId }) {
                        ScrollableTabRow(
                            selectedTabIndex = selectedIndex, edgePadding = 12.dp, modifier = Modifier.weight(1f),
                            containerColor = MaterialTheme.colorScheme.surface, divider = {},
                        ) {
                            presets.forEach { p ->
                                val original = vm.isOriginal(p.presetId)
                                Tab(selected = p.presetId == activeId, onClick = {}) {
                                    Box(
                                        Modifier
                                            .tapOrHold(
                                                key = p.presetId to p.name,
                                                onTap = { vm.selectPreset(p.presetId) },
                                                onHold = {
                                                    if (!original) {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        vm.selectPreset(p.presetId)
                                                        presetMenuFor = p.presetId
                                                    }
                                                },
                                            )
                                            .heightIn(min = 48.dp)
                                            .padding(horizontal = 16.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(localizedPresetName(original, p.name), maxLines = 1)
                                        DropdownMenu(presetMenuFor == p.presetId, { presetMenuFor = null }) {
                                            DropdownMenuItem(
                                                text = { Text(tr("Rename", "Renommer", "إعادة تسمية")) },
                                                leadingIcon = { Icon(Icons.Default.Edit, null) },
                                                onClick = { presetMenuFor = null; showRename = true },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(tr("Delete", "Supprimer", "حذف")) },
                                                leadingIcon = { Icon(Icons.Default.Delete, null) },
                                                onClick = { presetMenuFor = null; vm.deleteActivePreset() },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else Spacer(Modifier.weight(1f))
                IconButton({ showNewPreset = true }) { Icon(Icons.Default.Add, tr("New preset", "Nouveau préréglage", "إعداد مسبق جديد")) }
            }
            val isOriginal = vm.isOriginal(activeId)
            LaunchedEffect(isOriginal) { if (isOriginal) hideDisabled = false }

            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val playable = rows.any { !it.isHidden && (!offlineMode || it.track.localUri != null || it.track.videoId in downloadedIds) }
                    Button({ vm.play(0, shuffle = false) }, enabled = playable, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(tr("Play", "Lire", "تشغيل"), maxLines = 1)
                    }
                    FilledTonalButton({ vm.play(0, shuffle = true) }, enabled = playable, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                        Icon(Icons.Default.Shuffle, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(tr("Shuffle", "Aléatoire", "خلط"), maxLines = 1)
                    }
                    // Icon-only Offline-only toggle right next to Shuffle
                    Surface(
                        onClick = { vm.setOfflineMode(!offlineMode) },
                        shape = CircleShape,
                        color = if (offlineMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = if (offlineMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.OfflinePin,
                                contentDescription = if (offlineMode) tr("Offline only enabled", "Mode hors ligne activé", "وضع بدون إنترنت مفعل")
                                else tr("Offline only disabled", "Mode hors ligne désactivé", "وضع بدون إنترنت متوقف"),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (!isOriginal) {
                        if (hideDisabled) {
                            Button({ hideDisabled = false }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                                Icon(Icons.Default.VisibilityOff, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(tr("Hide disabled", "Masquer désactivés", "إخفاء المعطلة"), maxLines = 1)
                            }
                        } else {
                            FilledTonalButton({ hideDisabled = true }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                                Icon(Icons.Default.VisibilityOff, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(tr("Hide disabled", "Masquer désactivés", "إخفاء المعطلة"), maxLines = 1)
                            }
                        }
                    }
                }
                val visible = rows.count {
                    !it.isHidden && (!offlineMode || !hideUndownloaded || it.track.localUri != null || it.track.videoId in downloadedIds)
                }
                Text("$visible / ${rows.size}", maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (rows.isNotEmpty()) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF1B1B24),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 8.dp),
                ) {
                    Row(
                        Modifier.padding(start = 16.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (trackQuery.isEmpty()) {
                                Text(
                                    tr("Search tracks or artists...", "Rechercher des titres ou artistes...", "ابحث عن مقاطع أو فنانين..."),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = trackQuery,
                                onValueChange = { trackQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (trackQuery.isNotEmpty()) {
                            IconButton({ trackQuery = "" }, Modifier.size(24.dp)) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = tr("Clear search", "Effacer la recherche", "مسح البحث"),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (rows.isEmpty() && !busy) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.MusicOff, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        Text(tr("Ayoo this Shi is empty", "Cette playlist est vide", "هذه القائمة فارغة تماماً"), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        Button({ showAddElements = true }) {
                            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null)
                            Spacer(Modifier.width(8.dp))
                            Text(tr("Add some elements to it", "Ajouter des éléments", "أضف بعض العناصر إليها"))
                        }
                    }
                }
            } else {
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
                androidx.activity.compose.BackHandler(enabled = selectedTrackIds != null) {
                    selectedTrackIds = null
                }
                TrackList(
                    rows = rows,
                    presetId = activeId,
                    searchQuery = trackQuery,
                    hideDisabled = hideDisabled,
                    hideUndownloaded = hideUndownloaded,
                    offlineMode = offlineMode,
                    downloadedIds = downloadedIds,
                    activeDownloadIds = activeDownloadIds,
                    selectedTrackIds = selectedTrackIds,
                    onEnterTrackSelect = { tid -> selectedTrackIds = setOf(tid) },
                    onToggleTrackSelect = { tid ->
                        val cur = selectedTrackIds ?: return@TrackList
                        selectedTrackIds = if (tid in cur) cur - tid else cur + tid
                    },
                    onSetTrackSelected = { tid, sel ->
                        val cur = selectedTrackIds ?: return@TrackList
                        selectedTrackIds = if (sel) cur + tid else cur - tid
                    },
                    onDownloadSingle = { track ->
                        if (track.videoId !in downloadedIds && track.videoId !in activeDownloadIds) {
                            val queueTitle = playlist?.let {
                                if (it.playlistId == kurei.plait.app.data.PlaitRepository.FAVOURITES_PLAYLIST_ID && it.title == "Favourites") {
                                    trLang(appLang, "Favourites", "Favoris", "المفضلة")
                                } else it.title
                            } ?: track.title
                            vm.downloader.enqueueTracks(queueTitle, listOf(track))
                            toast(
                                ctx,
                                trLang(
                                    appLang,
                                    "Added \"${track.title}\" to download queue",
                                    "« ${track.title} » ajouté à la file de téléchargement",
                                    "تمت إضافة \"${track.title}\" إلى قائمة التنزيل",
                                ),
                            )
                        }
                    },
                    vm = vm,
                    playerState = playerState,
                    onNeedDownload = { needDownloadTrack = it },
                    onAddToPlaylist = { addTrackToOther = it },
                )
            }
        }
    }

    needDownloadTrack?.let { t ->
        AlertDialog(
            onDismissRequest = { needDownloadTrack = null },
            title = { Text(tr("Not downloaded yet", "Pas encore téléchargé", "لم يتم تنزيله بعد")) },
            text = {
                Text(
                    tr(
                        "Download \"${t.title}\" first to play it offline.",
                        "Téléchargez d'abord « ${t.title} » pour l'écouter hors ligne.",
                        "قم بتنزيل \"${t.title}\" أولاً لتشغيله بدون إنترنت.",
                    ),
                )
            },
            confirmButton = {
                Button({
                    needDownloadTrack = null
                    vm.prepareDownloadTrack(t)
                }) { Text(tr("Download", "Télécharger", "تنزيل")) }
            },
            dismissButton = { TextButton({ needDownloadTrack = null }) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
        )
    }

    confirmDeleteDownloads?.let { tracksToDelete ->
        AlertDialog(
            onDismissRequest = { confirmDeleteDownloads = null },
            title = { Text(tr("Delete downloaded files?", "Supprimer les téléchargements ?", "حذف الملفات المحمّلة؟")) },
            text = {
                Text(
                    tr(
                        "Remove ${tracksToDelete.size} downloaded track(s) from device storage? They will remain in your playlist.",
                        "Supprimer ${tracksToDelete.size} titre(s) téléchargé(s) du stockage de l'appareil ? Ils resteront dans votre playlist.",
                        "إزالة ${tracksToDelete.size} مقاطع محمّلة من ذاكرة الجهاز؟ ستبقى موجودة في قائمة التشغيل.",
                    ),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteDownloadedTracks(tracksToDelete.map { it.videoId })
                        confirmDeleteDownloads = null
                        selectedTrackIds = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(tr("Delete", "Supprimer", "حذف"))
                }
            },
            dismissButton = {
                TextButton({ confirmDeleteDownloads = null }) {
                    Text(tr("Cancel", "Annuler", "إلغاء"))
                }
            },
        )
    }

    addTrackToOther?.let { t ->
        val allPlaylists by vm.playlists.collectAsState()
        val containing by vm.observePlaylistsContaining(t.videoId).collectAsState(emptyList())
        AlertDialog(
            onDismissRequest = { addTrackToOther = null },
            title = { Text(tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل")) },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    allPlaylists.forEach { ps ->
                        val isAdded = ps.playlist.playlistId in containing
                        Surface(
                            onClick = { vm.addTrackToOtherPlaylist(ps.playlist.playlistId, ps.playlist.title, t) },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(localizedPlaylistTitle(ps.playlist.playlistId, ps.playlist.title), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (isAdded) {
                                    Icon(Icons.Default.CheckCircle, tr("Added", "Ajouté", "مضاف"), tint = Color(0xFF4ADE80), modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text("${ps.trackCount}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ addTrackToOther = null }) { Text(tr("Done", "Terminé", "تم")) } },
        )
    }

    if (showAddElements) AddElementsDialog(vm, busy) { showAddElements = false }

    if (showNewPreset) NameDialog(
        tr("New preset", "Nouveau préréglage", "إعداد مسبق جديد"), "", tr("Create", "Créer", "إنشاء"), { showNewPreset = false },
        validate = { n ->
            if (presets.any { it.name.equals(n.trim(), ignoreCase = true) }) {
                trLang(appLang, "A preset with this name already exists", "Un préréglage portant ce nom existe déjà", "يوجد إعداد مسبق بهذا الاسم بالفعل")
            } else null
        },
    ) { vm.createPreset(it) }
    if (showRename) NameDialog(
        tr("Rename preset", "Renommer le préréglage", "إعادة تسمية الإعداد المسبق"),
        presets.firstOrNull { it.presetId == activeId }?.name.orEmpty(),
        tr("Save", "Enregistrer", "حفظ"),
        { showRename = false },
        validate = { n ->
            if (presets.any { it.presetId != activeId && it.name.equals(n.trim(), ignoreCase = true) }) {
                trLang(appLang, "A preset with this name already exists", "Un préréglage portant ce nom existe déjà", "يوجد إعداد مسبق بهذا الاسم بالفعل")
            } else null
        },
    ) { vm.renamePreset(it) }
    if (showExport) ExportDialog(
        onDismiss = { showExport = false },
        onCopy = { include ->
            vm.exportCurrent(include) { json ->
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("PlaiT playlist export", json))
                toast(ctx, trLang(appLang, "Playlist export copied", "Export de la playlist copié", "تم نسخ تصدير القائمة"))
                showExport = false
            }
        },
        onSave = { include ->
            vm.exportCurrent(include) { json ->
                pendingExport = json
                val name = (playlist?.title ?: "playlist").replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "playlist" }
                saveFile.launch("$name.plait.json")
                showExport = false
            }
        },
    )
    if (showCommand) CommandSheet(vm) { showCommand = false }
    if (showEditPlaylist && playlist != null) {
        val p = playlist!!
        val fallbackCover = rows.firstOrNull()?.track?.thumbnailUrl
        EditPlaylistDialog(
            playlistId = p.playlistId,
            isFavourites = p.playlistId == "plait_favourites",
            initialTitle = p.title,
            initialCover = p.customCoverUri,
            fallbackCover = fallbackCover,
            onDismiss = { showEditPlaylist = false },
            onSave = { newTitle, newCover, origCover ->
                vm.updatePlaylistMeta(p.playlistId, newTitle, newCover, origCover)
                showEditPlaylist = false
            },
        )
    }
}

@Composable
private fun EditPlaylistDialog(
    playlistId: String,
    isFavourites: Boolean,
    initialTitle: String,
    initialCover: String?,
    fallbackCover: String?,
    onDismiss: () -> Unit,
    onSave: (title: String, coverUri: String?, originalCoverUri: String?) -> Unit,
) {
    val ctx = LocalContext.current
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    var coverUri by remember(initialCover) { mutableStateOf(initialCover) }

    // Keep track of the original uncropped photo so "Calibrate cover" always edits from the full image
    val savedOrigFile = remember(playlistId) {
        val safeName = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        java.io.File(java.io.File(ctx.filesDir, "playlist_covers"), "${safeName}_orig.jpg")
    }
    var originalSourceUri by remember(initialCover, fallbackCover) {
        mutableStateOf(
            when {
                !initialCover.isNullOrBlank() && savedOrigFile.exists() -> savedOrigFile.toURI().toString()
                !initialCover.isNullOrBlank() -> initialCover
                else -> fallbackCover
            }
        )
    }
    var showCalibrator by remember { mutableStateOf(false) }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val s = uri.toString()
            coverUri = s
            originalSourceUri = s
        }
    }

    val calibratableSource = originalSourceUri ?: coverUri ?: fallbackCover

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Edit playlist", "Modifier la playlist", "تعديل القائمة")) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Cover preview + pick / calibrate / reset buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ThumbImage(
                        model = coverUri ?: fallbackCover,
                        blurred = false,
                        blurPercent = 0,
                        modifier = Modifier
                            .size(76.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { pickImage.launch(arrayOf("image/*")) },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(
                            onClick = { pickImage.launch(arrayOf("image/*")) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp),
                        ) {
                            Icon(Icons.Default.Image, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("Change cover", "Changer la couverture", "تغيير الغلاف"), fontSize = 12.sp)
                        }
                        if (!calibratableSource.isNullOrBlank()) {
                            OutlinedButton(
                                onClick = { showCalibrator = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp),
                            ) {
                                Icon(Icons.Default.Crop, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr("Calibrate cover", "Recadrer la couverture", "ضبط الغلاف"), fontSize = 12.sp)
                            }
                        }
                        if (!coverUri.isNullOrBlank()) {
                            TextButton(
                                onClick = {
                                    coverUri = null
                                    originalSourceUri = fallbackCover
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(28.dp),
                            ) {
                                Text(tr("Reset to default", "Réinitialiser par défaut", "إعادة للافتراضي"), fontSize = 11.5.sp)
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = if (isFavourites) localizedPlaylistTitle(playlistId, title) else title,
                    onValueChange = { if (!isFavourites) title = it },
                    enabled = !isFavourites,
                    singleLine = true,
                    label = { Text(tr("Playlist name", "Nom de la playlist", "اسم القائمة")) },
                    supportingText = if (isFavourites) {
                        {
                            Text(
                                tr(
                                    "Favourites playlist name cannot be changed",
                                    "Le nom de la playlist Favoris ne peut pas être modifié",
                                    "لا يمكن تغيير اسم قائمة المفضلة",
                                ),
                            )
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = isFavourites || title.isNotBlank(),
                onClick = { onSave(if (isFavourites) "Favourites" else title.trim(), coverUri, originalSourceUri) },
            ) { Text(tr("Save", "Enregistrer", "حفظ")) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
    )

    if (showCalibrator && !calibratableSource.isNullOrBlank()) {
        CoverCalibratorDialog(
            playlistId = playlistId,
            sourceUri = calibratableSource,
            onDismiss = { showCalibrator = false },
            onApplied = { calibratedUri ->
                coverUri = calibratedUri
                showCalibrator = false
            },
        )
    }
}

fun toast(ctx: Context, msg: String) = android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()

@Composable
private fun NameDialog(
    title: String, initial: String, confirm: String, onDismiss: () -> Unit,
    validate: (String) -> String? = { null },
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val error = if (text.isBlank()) null else validate(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it }, singleLine = true, label = { Text(tr("Name", "Nom", "الاسم")) },
                isError = error != null, supportingText = { error?.let { Text(it) } },
            )
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank() && error == null, onClick = { onConfirm(text); onDismiss() }) { Text(confirm) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
    )
}
@Composable
private fun TrackList(
    rows: List<PresetTrackRow>,
    presetId: Long?,
    searchQuery: String = "",
    hideDisabled: Boolean,
    hideUndownloaded: Boolean,
    offlineMode: Boolean,
    downloadedIds: Set<String>,
    activeDownloadIds: Set<String>,
    selectedTrackIds: Set<Long>?,
    onEnterTrackSelect: (Long) -> Unit,
    onToggleTrackSelect: (Long) -> Unit,
    onSetTrackSelected: (Long, Boolean) -> Unit,
    onDownloadSingle: (kurei.plait.app.data.local.TrackEntity) -> Unit,
    vm: MainViewModel,
    playerState: PlayerUiState?,
    onNeedDownload: (kurei.plait.app.data.local.TrackEntity) -> Unit,
    onAddToPlaylist: (kurei.plait.app.data.local.TrackEntity) -> Unit,
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val q = searchQuery.trim()
    val shownRows = remember(rows, hideDisabled, hideUndownloaded, offlineMode, downloadedIds, q) {
        rows.filter { r ->
            (!hideDisabled || !r.isHidden) &&
                (!offlineMode || !hideUndownloaded || r.track.localUri != null || r.track.videoId in downloadedIds) &&
                (q.isEmpty() || r.track.title.contains(q, ignoreCase = true) || r.track.channel.contains(q, ignoreCase = true))
        }
    }
    if (shownRows.isEmpty() && q.isNotEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.SearchOff, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Text(
                    tr("No tracks match \"$q\"", "Aucun titre ne correspond à « $q »", "لا توجد مقاطع تطابق \"$q\""),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }
    val local: SnapshotStateList<PresetTrackRow> = remember { mutableStateListOf() }
    var dragging by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var shownPreset by remember { mutableStateOf<Long?>(null) }
    val scrollToTrackId by vm.scrollToTrackId.collectAsState()
    LaunchedEffect(shownRows, scrollToTrackId) {
        if (!dragging) {
            local.clear(); local.addAll(shownRows)
            // New preset: jump to the top (otherwise the list keeps following the old first item's key)
            if (shownPreset != presetId) {
                shownPreset = presetId
                if (scrollToTrackId == null) listState.scrollToItem(0)
            }
            val targetId = scrollToTrackId
            if (targetId != null) {
                val idx = local.indexOfFirst { it.track.id == targetId }
                if (idx >= 0) {
                    listState.animateScrollToItem(idx)
                    vm.consumeScrollToTrack()
                }
            }
        }
    }

    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        local.add(to.index, local.removeAt(from.index))
    }
    val playingId = playerState?.item?.mediaId
    val blurredIds by vm.blurredVideoIds.collectAsState()
    val blurPct by vm.settings.blurPercent.collectAsState()
    val inSelectMode = selectedTrackIds != null

    LazyColumn(
        state = listState,
        modifier = Modifier.dragSelectOnCheckboxes(
            enabled = inSelectMode,
            listState = listState,
            fromEnd = false,
            keyToId = { it as? Long },
            isSelected = { id -> selectedTrackIds?.contains(id) == true },
            onSetSelected = onSetTrackSelected,
        ),
        contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(local, key = { _, r -> r.track.id }) { index, row ->
            ReorderableItem(reorder, key = row.track.id) { isDragging ->
                val isPlaying = row.track.videoId == playingId
                val isBlurred = row.track.videoId in blurredIds
                val isDownloaded = row.track.videoId in downloadedIds
                val isDownloading = row.track.videoId in activeDownloadIds
                val isOfflineAvailable = row.track.localUri != null || isDownloaded
                val lockedOffline = offlineMode && !isOfflineAvailable
                val isChecked = selectedTrackIds?.contains(row.track.id) == true
                var holdProgress by remember { mutableFloatStateOf(0f) }
                Card(
                    shape = RoundedCornerShape(16.dp),
                    elevation = CardDefaults.cardElevation(if (isDragging) 8.dp else 0.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = when {
                            isChecked -> MaterialTheme.colorScheme.primaryContainer
                            !inSelectMode && isPlaying -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainer
                        },
                    ),
                    border = if (holdProgress > 0f) {
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f + 0.65f * holdProgress))
                    } else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            val sc = 1f - 0.025f * holdProgress
                            scaleX = sc
                            scaleY = sc
                        }
                        .alpha(if ((row.isHidden || lockedOffline) && !inSelectMode) 0.45f else 1f),
                ) {
                    Row(
                        Modifier
                            .tapOrHold(
                                key = row.track.id to inSelectMode,
                                holdMs = 1000L,
                                onHoldProgress = { holdProgress = it },
                                onTap = {
                                    if (inSelectMode) {
                                        onToggleTrackSelect(row.track.id)
                                    } else if (!row.isHidden) {
                                        if (lockedOffline) onNeedDownload(row.track) else vm.playTrack(row)
                                    }
                                },
                                onHold = {
                                    if (!inSelectMode) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onEnterTrackSelect(row.track.id)
                                    }
                                },
                            )
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (inSelectMode) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { onToggleTrackSelect(row.track.id) },
                                modifier = Modifier.size(28.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                        } else {
                            Text(
                                "${index + 1}",
                                Modifier.width(28.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ThumbImage(
                            model = row.track.thumbnailUrl,
                            blurred = isBlurred,
                            blurPercent = blurPct,
                            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)),
                        )
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(row.track.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${row.track.channel} · ${TracklistExporter.formatDuration(row.track.durationSeconds)}",
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!inSelectMode) {
                            if (lockedOffline) {
                                IconButton({ onNeedDownload(row.track) }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Default.DownloadForOffline, tr("Download to play offline", "Télécharger pour écouter hors ligne", "تنزيل للتشغيل بدون إنترنت"), modifier = Modifier.size(18.dp))
                                }
                            } else if (row.track.localUri != null) {
                                IconButton({ onAddToPlaylist(row.track) }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل"), modifier = Modifier.size(18.dp))
                                }
                            } else {
                                IconButton(
                                    onClick = { onDownloadSingle(row.track) },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    when {
                                        isDownloading -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        isDownloaded -> Icon(
                                            Icons.Default.DownloadDone,
                                            tr("Downloaded", "Téléchargé", "تم التنزيل"),
                                            tint = Color(0xFF4ADE80),
                                            modifier = Modifier.size(18.dp),
                                        )
                                        else -> Icon(
                                            Icons.Default.Download,
                                            tr("Download track", "Télécharger le titre", "تنزيل المقطع"),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                            IconButton({ vm.toggleHidden(row) }, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    if (row.isHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    tr("Toggle skip", "Ignorer / Inclure", "تبديل التخطي"),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            if (q.isEmpty()) {
                                IconButton(
                                    onClick = {},
                                    modifier = Modifier.size(34.dp).draggableHandle(
                                        onDragStarted = { dragging = true },
                                        onDragStopped = {
                                            dragging = false
                                            val visibleIds = local.map { it.track.id }
                                            val visibleSet = visibleIds.toSet()
                                            val ids = visibleIds + rows.filter { it.track.id !in visibleSet }.map { it.track.id }
                                            vm.saveOrder(ids)
                                        },
                                    ),
                                ) { Icon(Icons.Default.DragHandle, tr("Reorder", "Réorganiser", "إعادة الترتيب"), modifier = Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

// â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ Command sheet â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommandSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    var script by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val ctx = LocalContext.current
    val appLang = LocalAppLanguage.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 24.dp).imePadding().navigationBarsPadding()
        ) {
            Text(tr("AI command", "Commande IA", "أمر الذكاء الاصطناعي"), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            tr(
                                "Let an AI reorder your tracks for you: copy the list, send it to the AI, tell it what you want, then paste its reply below.",
                                "Laissez une IA réorganiser vos titres : copiez la liste, envoyez-la à l'IA, dites-lui ce que vous voulez, puis collez sa réponse ci-dessous.",
                                "دع الذكاء الاصطناعي يعيد ترتيب مقاطعك: انسخ القائمة، أرسلها للذكاء الاصطناعي وأخبره بما تريد، ثم الصق رده أدناه.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    FilledTonalButton({
                        vm.exportText()?.let {
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("PlaiT tracklist", it))
                            toast(ctx, trLang(appLang, "List copied", "Liste copiée", "تم نسخ القائمة"))
                        }
                    }) {
                        Icon(Icons.Default.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(tr("Copy the list", "Copier la liste", "نسخ القائمة"))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(tr("Paste your command here", "Collez votre commande ici", "الصق الأمر هنا"), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                script, { script = it; result = null },
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 300.dp),
                placeholder = { Text("{ \"action\": \"reorder\", \"order\": [...] }") },
            )
            result?.let { (msg, ok) ->
                Spacer(Modifier.height(8.dp))
                Text(msg, color = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ clipboardText(ctx)?.let { script = it; result = null } }) { Text(tr("Paste", "Coller", "لصق")) }
                Button(enabled = script.isNotBlank(), onClick = {
                    vm.applyCommand(script) { msg, ok ->
                        result = msg to ok
                        if (ok) { toast(ctx, msg); onDismiss() }
                    }
                }) { Text(tr("Apply", "Appliquer", "تطبيق")) }
            }
        }
    }
}

/** Triggers [onTap] on quick unconsumed tap or [onHold] after holding still for [holdMs] milliseconds, reporting [onHoldProgress] (0..1) while held. */
private fun Modifier.tapOrHold(
    key: Any?,
    holdMs: Long = 1000L,
    onHoldProgress: (Float) -> Unit = {},
    onTap: () -> Unit,
    onHold: () -> Unit,
): Modifier =
    pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            val slop = viewConfiguration.touchSlop
            val startTime = android.os.SystemClock.uptimeMillis()
            var cancelled = false
            var released = false
            var held = false
            try {
                while (true) {
                    val elapsed = android.os.SystemClock.uptimeMillis() - startTime
                    if (elapsed >= holdMs) {
                        held = true
                        break
                    }
                    if (elapsed >= 110L) {
                        onHoldProgress(((elapsed - 110f) / (holdMs - 110f).coerceAtLeast(1f)).coerceIn(0f, 1f))
                    }
                    val remaining = (holdMs - elapsed).coerceAtMost(20L).coerceAtLeast(1L)
                    val event = withTimeoutOrNull(remaining) { awaitPointerEvent() } ?: continue
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) {
                        cancelled = true
                        break
                    }
                    if (!change.pressed) {
                        released = true
                        break
                    }
                    if ((change.position - down.position).getDistance() > slop) {
                        cancelled = true
                        break
                    }
                }
                onHoldProgress(0f)
                if (held && !cancelled && !released) {
                    onHold()
                } else if (released && !cancelled) {
                    onTap()
                }
            } finally {
                onHoldProgress(0f)
            }
        }
    }

@Composable
private fun ExportDialog(
    onDismiss: () -> Unit,
    onCopy: (Boolean) -> Unit,
    onSave: (Boolean) -> Unit,
) {
    var includeSettings by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Export playlist", "Exporter la playlist", "تصدير القائمة")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Include settings", "Inclure les paramètres", "تضمين الإعدادات"), style = MaterialTheme.typography.titleSmall)
                        Text(
                            tr(
                                "Keyframes, presets, track order, and hidden flags.",
                                "Repères, préréglages, ordre des titres et éléments masqués.",
                                "النقاط الزمنية، الإعدادات المسبقة، ترتيب المقاطع، والعناصر المخفية.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(includeSettings, { includeSettings = it })
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ onCopy(includeSettings) }) { Text(tr("Copy", "Copier", "نسخ")) }
                Button({ onSave(includeSettings) }) { Text(tr("Save file", "Enregistrer le fichier", "حفظ ملف")) }
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
    )
}

@Composable
private fun DuplicatesDialog(groups: List<DupGroup>, vm: MainViewModel) {
    // Map of trackId -> keep (true = keep, false = discard). Default: keep all until user toggles or discards all.
    val keep = remember(groups) {
        mutableStateMapOf<Long, Boolean>().apply {
            groups.flatMap { it.copies }.forEach { put(it.trackId, true) }
        }
    }
    AlertDialog(
        onDismissRequest = { vm.dismissDuplicates() },
        title = { Text(tr("Duplicates found (${groups.size})", "Doublons trouvés (${groups.size})", "تم العثور على مكررات (${groups.size})")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    tr(
                        "These songs appeared in more than one imported playlist. Uncheck copies to discard (hide) them.",
                        "Ces titres apparaissent dans plusieurs playlists importées. Décochez les copies à écarter (masquer).",
                        "ظهرت هذه المقاطع في أكثر من قائمة مستوردة. ألغِ تحديد النسخ التي تريد استبعادها (إخفاءها).",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                groups.forEach { g ->
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            g.copies.forEach { c ->
                                val kept = keep[c.trackId] ?: true
                                val copyPlaylistTitle = localizedPlaylistTitle(c.playlistId, c.playlistTitle)
                                Row(
                                    Modifier.fillMaxWidth().clickable { keep[c.trackId] = !kept }.padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(kept, { keep[c.trackId] = it })
                                    Column(Modifier.weight(1f)) {
                                        Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                        Text("$copyPlaylistTitle · ${c.channel}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({
                    // Auto-keep the first copy of each group and discard the rest
                    val toDiscard = groups.flatMap { g -> g.copies.drop(1).map { it.trackId } }
                    vm.resolveDuplicates(toDiscard)
                }) { Text(tr("Discard all", "Tout écarter", "استبعاد الكل")) }
                Button({
                    val toDiscard = keep.filterValues { !it }.keys.toList()
                    vm.resolveDuplicates(toDiscard)
                }) { Text(tr("Apply", "Appliquer", "تطبيق")) }
            }
        },
        dismissButton = { TextButton({ vm.dismissDuplicates() }) { Text(tr("Keep all", "Tout garder", "الاحتفاظ بالكل")) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoItemScreen(
    track: kurei.plait.app.data.remote.RemoteTrack,
    vm: MainViewModel,
    playerState: PlayerUiState?,
    snackbar: SnackbarHostState,
) {
    val playlists by vm.playlists.collectAsState()
    val containingIds by vm.observePlaylistsContaining(track.videoId).collectAsState(emptyList())
    val blurredIds by vm.blurredVideoIds.collectAsState()
    val blurPct by vm.settings.blurPercent.collectAsState()
    val isBlurred = track.videoId in blurredIds
    val s = LocalStrings.current
    val appLang = LocalAppLanguage.current
    val ctx = LocalContext.current
    var showAddDialog by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tr("Track", "Titre", "مقطع"), maxLines = 1) },
                navigationIcon = {
                    IconButton({ vm.closeVideoPage() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back", "Retour", "رجوع")) }
                },
                actions = {
                    IconButton({
                        val intent = android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(SourceIds.externalWatchUrl(track.videoId)),
                        )
                        runCatching { ctx.startActivity(intent) }
                    }) {
                        val isSc = SourceIds.isSoundCloudId(track.videoId)
                        Icon(
                            if (isSc) Icons.Default.GraphicEq else Icons.Default.SmartDisplay,
                            if (isSc) tr("Open on SoundCloud", "Ouvrir sur SoundCloud", "فتح في ساوند كلاود")
                            else tr("Open on YouTube", "Ouvrir sur YouTube", "فتح في يوتيوب"),
                        )
                    }
                    IconButton({ showAddDialog = true }) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل"))
                    }
                },
            )
        },
        bottomBar = { PlaybackBar(playerState, vm) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(24.dp))
                    .clickable { vm.setBlur(track.videoId, !isBlurred) },
                contentAlignment = Alignment.Center,
            ) {
                ThumbImage(
                    model = track.thumbnailUrl,
                    blurred = isBlurred,
                    blurPercent = blurPct,
                    modifier = Modifier.matchParentSize(),
                )
                if (isBlurred) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                        Icon(Icons.Default.VisibilityOff, null, tint = Color.White, modifier = Modifier.size(44.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(s.clickToShowThumb, color = Color.White, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(track.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Text(
                "${track.channel} · ${TracklistExporter.formatDuration(track.durationSeconds)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button({ vm.playSingleVideo(track) }) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Play", "Lire", "تشغيل"))
                }
                val downloadedIds by vm.downloadedVideoIds.collectAsState()
                val isTrackDownloaded = track.videoId in downloadedIds
                FilledTonalIconButton(
                    onClick = { if (!isTrackDownloaded) vm.prepareDownloadSingleVideo(track) },
                    enabled = !isTrackDownloaded,
                ) {
                    if (isTrackDownloaded) {
                        Icon(
                            Icons.Default.DownloadDone,
                            tr("Downloaded", "Téléchargé", "تم التنزيل"),
                            tint = Color(0xFF4ADE80),
                        )
                    } else {
                        Icon(Icons.Default.Download, tr("Download", "Télécharger", "تنزيل"))
                    }
                }
                FilledTonalIconButton({ showAddDialog = true }) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل"))
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text(tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل")) },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (playlists.isEmpty()) {
                        Text(
                            tr(
                                "No playlists yet. Create one below.",
                                "Aucune playlist pour l'instant. Créez-en une ci-dessous.",
                                "لا توجد قوائم تشغيل بعد. أنشئ واحدة بالأسفل.",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        playlists.forEach { s ->
                            val isAdded = s.playlist.playlistId in containingIds
                            Surface(
                                onClick = {
                                    vm.addVideoToPlaylist(s.playlist.playlistId, s.playlist.title, track)
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(localizedPlaylistTitle(s.playlist.playlistId, s.playlist.title), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (isAdded) {
                                        Icon(Icons.Default.CheckCircle, tr("Added", "Ajouté", "مضاف"), tint = Color(0xFF4ADE80), modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text("${s.trackCount}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({ showAddDialog = false; showCreateDialog = true }) { Text(tr("Create new playlist", "Créer une nouvelle playlist", "إنشاء قائمة جديدة")) }
            },
            dismissButton = { TextButton({ showAddDialog = false }) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
        )
    }

    if (showCreateDialog) {
        NameDialog(
            tr("New playlist", "Nouvelle playlist", "قائمة تشغيل جديدة"),
            "",
            tr("Create & Add", "Créer et ajouter", "إنشاء وإضافة"),
            { showCreateDialog = false },
            validate = { validatePlaylistName(appLang, it) },
        ) { name ->
            vm.createPlaylistWithVideo(name, track)
        }
    }
}

@Composable
private fun AddElementsDialog(vm: MainViewModel, busy: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(tr("Add elements", "Ajouter des éléments", "إضافة عناصر")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    tr(
                        "Paste one or more YouTube or SoundCloud track or playlist links — put each link on its own line (a single link is fine too).",
                        "Collez un ou plusieurs liens de titres ou de playlists YouTube ou SoundCloud — mettez chaque lien sur sa propre ligne (un seul lien fonctionne aussi).",
                        "الصق رابطاً واحداً أو أكثر لمقاطع أو قوائم يوتيوب أو ساوند كلاود — ضع كل رابط في سطر مستقل (يمكن لصق رابط واحد أيضاً).",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    text, { text = it; errors = emptyList() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 240.dp),
                    placeholder = { Text("https://youtu.be/...\nhttps://soundcloud.com/...") },
                )
                TextButton({ clipboardText(ctx)?.let { text = if (text.isBlank()) it else "$text\n$it" } }, enabled = !busy) {
                    Icon(Icons.Default.ContentPaste, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Paste", "Coller", "لصق"))
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (errors.isNotEmpty()) {
                    Text(errors.joinToString("\n"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank() && !busy, onClick = {
                vm.addElementsToCurrent(text) { _, errs ->
                    if (errs.isEmpty()) onDismiss() else errors = errs
                }
            }) { Text(tr("Add", "Ajouter", "إضافة")) }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text(tr("Cancel", "Annuler", "إلغاء")) } },
    )
}

/**
 * Draws the #12 glowing start-edge border when [active], and adds #5 animated equalizer ticks
 * along the start edge when [isPlaying] is true (automatically mirrored for LTR and RTL).
 */
private val DEFAULT_EDGE_PALETTE = listOf(
    Color(0xFFF3E8FF),
    Color(0xFFE9D5FF),
    Color(0xFFD8B4FE),
    Color(0xFFC084FC),
    Color(0xFFA855F7),
    Color(0xFF818CF8),
    Color(0xFF38BDF8),
)

private val ambientEdgeCache = java.util.concurrent.ConcurrentHashMap<String, List<Color>>()

@Composable
private fun rememberAmbientEdgeColors(coverUrl: String?): List<Color> {
    if (coverUrl.isNullOrBlank()) return DEFAULT_EDGE_PALETTE
    val cached = ambientEdgeCache[coverUrl]
    var colors by remember(coverUrl) { mutableStateOf(cached ?: DEFAULT_EDGE_PALETTE) }
    val ctx = LocalContext.current

    LaunchedEffect(coverUrl) {
        if (ambientEdgeCache.containsKey(coverUrl)) {
            colors = ambientEdgeCache[coverUrl]!!
            return@LaunchedEffect
        }
        val sampled = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val resolvedCover = kurei.plait.app.data.remote.ThumbCache.resolve(ctx, coverUrl)
                val req = coil3.request.ImageRequest.Builder(ctx)
                    .data(resolvedCover)
                    .size(48)
                    .allowHardware(false)
                    .build()
                val bmp = coil3.SingletonImageLoader.get(ctx).execute(req).image?.toBitmap()
                    ?: return@runCatching null
                val x = (bmp.width * 0.08f).toInt().coerceIn(0, bmp.width - 1)
                val out = List(7) { i ->
                    val y = (bmp.height * (0.10f + i * 0.133f)).toInt().coerceIn(0, bmp.height - 1)
                    var rSum = 0L; var gSum = 0L; var bSum = 0L; var count = 0
                    for (dx in -1..1) for (dy in -1..1) {
                        val px = bmp.getPixel((x + dx).coerceIn(0, bmp.width - 1), (y + dy).coerceIn(0, bmp.height - 1))
                        rSum += android.graphics.Color.red(px)
                        gSum += android.graphics.Color.green(px)
                        bSum += android.graphics.Color.blue(px)
                        count++
                    }
                    val avg = android.graphics.Color.rgb((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(avg, hsv)
                    // Ensure ambient LED stays luminous on dark cards
                    if (hsv[2] < 0.62f) hsv[2] = 0.78f
                    if (hsv[1] in 0.05f..0.45f) hsv[1] = (hsv[1] * 1.35f).coerceAtMost(0.75f)
                    Color(android.graphics.Color.HSVToColor(hsv))
                }
                out
            }.getOrNull()
        }
        if (sampled != null) {
            ambientEdgeCache[coverUrl] = sampled
            colors = sampled
        }
    }
    return colors
}

@Composable
private fun Modifier.playingEdgeLed(
    active: Boolean,
    isPlaying: Boolean,
    cornerDp: androidx.compose.ui.unit.Dp = 24.dp,
    coverUrl: String? = null,
): Modifier {
    if (!active) return this
    val ambientColors = rememberAmbientEdgeColors(coverUrl)
    val barProgressState = androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "eqBarProgress",
    )
    val smoothDp = remember { FloatArray(7) }
    val velDp = remember { FloatArray(7) }
    val frameTick = remember { mutableIntStateOf(0) }
    LaunchedEffect(isPlaying) {
        var lastNanos = 0L
        while (true) {
            var done = false
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now
                val bands = kurei.plait.app.player.AudioWaveMonitor.bands.value
                var anyMoving = false
                for (i in 0 until 7) {
                    val target = if (isPlaying) 3.0f + bands.getOrElse(i) { 0f } * 19.0f else 0f
                    val cur = smoothDp[i]
                    val diff = target - cur
                    // Critically-damped spring: fast silky attack on beats, fluid liquid glide on release
                    val omega = if (diff >= 0f) 18.0f else 10.5f
                    val accel = (diff * omega * omega) - (2f * omega * velDp[i])
                    val nextVel = velDp[i] + accel * dt
                    val nextVal = (cur + nextVel * dt).coerceIn(0f, 24f)
                    velDp[i] = nextVel
                    smoothDp[i] = nextVal
                    if (nextVal > 0.05f || kotlin.math.abs(nextVel) > 0.05f) anyMoving = true
                }
                frameTick.intValue = frameTick.intValue + 1
                if (!isPlaying && !anyMoving) done = true
            }
            if (done) break
        }
    }

    return this.drawWithContent {
        drawContent()
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick.intValue // subscribe draw phase only (zero recomposition)
        val barProgress = barProgressState.value
        val r = cornerDp.toPx().coerceAtMost(size.height / 2f)
        val isRtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl

        // #12: CSS-style start-edge border (crescent that tapers around the rounded corners) + ambient glow
        val bw = 3.5.dp.toPx()
        val w = size.width
        val h = size.height
        val outer = androidx.compose.ui.graphics.Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, w, h, CornerRadius(r, r)))
        }
        val inner = androidx.compose.ui.graphics.Path().apply {
            val innerR = (r - bw).coerceAtLeast(0f)
            if (!isRtl) {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        left = bw, top = 0f, right = w, bottom = h,
                        topLeftCornerRadius = CornerRadius(innerR, r),
                        topRightCornerRadius = CornerRadius(r, r),
                        bottomRightCornerRadius = CornerRadius(r, r),
                        bottomLeftCornerRadius = CornerRadius(innerR, r),
                    )
                )
            } else {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        left = 0f, top = 0f, right = w - bw, bottom = h,
                        topLeftCornerRadius = CornerRadius(r, r),
                        topRightCornerRadius = CornerRadius(innerR, r),
                        bottomRightCornerRadius = CornerRadius(innerR, r),
                        bottomLeftCornerRadius = CornerRadius(r, r),
                    )
                )
            }
        }
        val crescent = androidx.compose.ui.graphics.Path.combine(
            androidx.compose.ui.graphics.PathOperation.Difference, outer, inner,
        )

        // Outer ambient glow behind the crescent
        drawIntoCanvas { canvas ->
            val glowColors = intArrayOf(
                ambientColors.first().copy(alpha = 0.75f).toArgb(),
                ambientColors[3].copy(alpha = 0.75f).toArgb(),
                ambientColors.last().copy(alpha = 0.75f).toArgb(),
            )
            val glow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, h,
                    glowColors, null, android.graphics.Shader.TileMode.CLAMP,
                )
                maskFilter = android.graphics.BlurMaskFilter(9.dp.toPx(), android.graphics.BlurMaskFilter.Blur.NORMAL)
            }
            canvas.save()
            canvas.translate(if (!isRtl) -4.dp.toPx() else 4.dp.toPx(), 0f)
            canvas.nativeCanvas.drawPath(crescent.asAndroidPath(), glow)
            canvas.restore()
        }

        // Clipped inside the 24dp card so bars never escape the rounded corners
        clipPath(outer) {
            // Subtle ambient edge wash
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(ambientColors[3].copy(alpha = 0.08f), Color.Transparent),
                    startX = if (!isRtl) 0f else w,
                    endX = if (!isRtl) 56.dp.toPx() else w - 56.dp.toPx(),
                ),
            )

            // #5: Animated 7-bar real-time audio spectrum ticks ABOVE cover art, with drop shadow
            if (barProgress > 0.001f) {
                val cy = size.height / 2f
                val tickH = 3.2.dp.toPx()
                val gap = 3.4.dp.toPx()
                val step = tickH + gap
                val radius = tickH / 2f
                for (i in 0 until 7) {
                    val dy = (i - 3) * step
                    val wPx = smoothDp[i].dp.toPx() * barProgress
                    val c = ambientColors[i]
                    val top = cy + dy - tickH / 2f
                    val left = if (!isRtl) 0f else size.width - wPx

                    // Drop shadow under each bar over the cover art
                    drawIntoCanvas { canvas ->
                        val shadowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.Black.copy(alpha = 0.72f * barProgress).toArgb()
                            maskFilter = android.graphics.BlurMaskFilter(3.dp.toPx(), android.graphics.BlurMaskFilter.Blur.NORMAL)
                        }
                        val sRect = android.graphics.RectF(
                            left,
                            top + 1.5.dp.toPx(),
                            left + wPx,
                            top + tickH + 1.5.dp.toPx(),
                        )
                        canvas.nativeCanvas.drawRoundRect(sRect, radius, radius, shadowPaint)
                    }

                    // Subtle ambient halo + crisp bar
                    drawRoundRect(
                        color = c.copy(alpha = 0.30f * barProgress),
                        topLeft = androidx.compose.ui.geometry.Offset(if (!isRtl) 0f else left - 1.dp.toPx(), top - 0.8.dp.toPx()),
                        size = androidx.compose.ui.geometry.Size(wPx + 1.dp.toPx(), tickH + 1.6.dp.toPx()),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius + 1f, radius + 1f),
                    )
                    drawRoundRect(
                        color = c.copy(alpha = c.alpha * barProgress),
                        topLeft = androidx.compose.ui.geometry.Offset(left, top),
                        size = androidx.compose.ui.geometry.Size(wPx, tickH),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius),
                    )
                }
            }
        }

        // Corner LED crescent drawn LAST so it sits cleanly ON TOP of the bar roots
        drawPath(
            path = crescent,
            brush = Brush.verticalGradient(ambientColors),
        )
    }
}

/**
 * Allows swiping a playlist card forward (right in LTR, left in RTL) to start playing from its first track.
 */
@Composable
private fun SwipeToPlayPlaylist(
    enabled: Boolean,
    onSwipePlay: () -> Unit,
    content: @Composable () -> Unit,
) {
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val density = androidx.compose.ui.platform.LocalDensity.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val triggerPx = with(density) { 68.dp.toPx() }
    val maxDragPx = with(density) { 96.dp.toPx() }
    val offsetX = remember { androidx.compose.animation.core.Animatable(0f) }
    val scope = rememberCoroutineScope()

    Box(Modifier.fillMaxWidth()) {
        val progress = (kotlin.math.abs(offsetX.value) / triggerPx).coerceIn(0f, 1f)
        if (progress > 0.02f) {
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f + 0.45f * progress))
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = tr("Play from start", "Lire depuis le début", "التشغيل من البداية"),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size((24f + 8f * progress).dp),
                )
            }
        }
        Box(
            Modifier
                .graphicsLayer { translationX = offsetX.value }
                .pointerInput(enabled, isRtl) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        var totalX = 0f
                        var totalY = 0f
                        var swiping = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val dx = change.position.x - change.previousPosition.x
                            val dy = change.position.y - change.previousPosition.y
                            totalX += dx
                            totalY += dy
                            val isForward = if (isRtl) totalX < 0f else totalX > 0f
                            if (!swiping) {
                                if (kotlin.math.abs(totalY) > slop && kotlin.math.abs(totalY) > kotlin.math.abs(totalX)) {
                                    break
                                }
                                if (kotlin.math.abs(totalX) > slop && isForward && kotlin.math.abs(totalX) > kotlin.math.abs(totalY)) {
                                    swiping = true
                                }
                            }
                            if (swiping) {
                                change.consume()
                                val clamped = if (isRtl) totalX.coerceIn(-maxDragPx, 0f) else totalX.coerceIn(0f, maxDragPx)
                                scope.launch { offsetX.snapTo(clamped) }
                            }
                        }
                        if (swiping) {
                            val triggered = kotlin.math.abs(offsetX.value) >= triggerPx
                            scope.launch {
                                offsetX.animateTo(0f, androidx.compose.animation.core.spring())
                            }
                            if (triggered) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSwipePlay()
                            }
                        }
                    }
                },
        ) {
            content()
        }
    }
}

@Composable
private fun OfflineContentPage(
    vm: MainViewModel,
    playerState: PlayerUiState?,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val offlinePlaylists by vm.offlinePlaylists.collectAsState()
    val busy by vm.busy.collectAsState()
    val playingPlaylistId = playerState?.item?.mediaMetadata?.extras?.getString(kurei.plait.app.player.EXTRA_PLAYLIST_ID)
    val isActivePlaying = playerState?.isPlaying == true
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            vm.importFolder(uri)
        }
    }

    Column(modifier.padding(horizontal = 16.dp)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = { pickFolder.launch(null) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Load folder from device", "Charger un dossier de l'appareil", "تحميل مجلد من الجهاز"))
        }
        Spacer(Modifier.height(12.dp))
        if (offlinePlaylists.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.OfflinePin, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(12.dp))
                    Text(s.offlineTitle, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(6.dp))
                    Text(s.offlineSubtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(offlinePlaylists, key = { it.playlist.playlistId }) { ps ->
                    val pid = ps.playlist.playlistId
                    SwipeToPlayPlaylist(
                        enabled = true,
                        onSwipePlay = { vm.playPlaylistFromStart(pid, offline = true) },
                    ) {
                        Card(
                            onClick = { vm.openPlaylist(pid, offline = true) },
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.playingEdgeLed(
                                active = playingPlaylistId == pid,
                                isPlaying = isActivePlaying,
                                cornerDp = 20.dp,
                                coverUrl = ps.coverUrl,
                            ),
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                ThumbImage(
                                    model = ps.coverUrl,
                                    blurred = false,
                                    blurPercent = 0,
                                    modifier = Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)),
                                )
                                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                    Text(localizedPlaylistTitle(pid, ps.playlist.title), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(localizedTrackCount(ps.trackCount), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                }
                                Icon(Icons.Default.OfflinePin, null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun fmtData(bytes: Long): String = when {
    bytes <= 0L -> "0 MB"
    bytes >= 1024L * 1024L * 1024L * 1024L -> "%.2f TB".format(bytes / (1024.0 * 1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}

private fun fmtMb(bytes: Long): String =
    if (bytes <= 0L) "0 MB" else "%.1f MB".format(bytes / (1024.0 * 1024.0))

private fun fmtSpeed(bytesPerSec: Long): String =
    when {
        bytesPerSec <= 0L -> ""
        bytesPerSec < 1024L * 1024L -> "${bytesPerSec / 1024L} KB/s"
        else -> "%.1f MB/s".format(bytesPerSec / (1024.0 * 1024.0))
    }

@Composable
private fun DownloadProgressRing(fraction: Float, modifier: Modifier = Modifier) {
    val pct = (fraction * 100f).roundToInt().coerceIn(0, 100)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val activeColor = MaterialTheme.colorScheme.primary
    Box(modifier.size(46.dp), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val strokePx = 4.dp.toPx()
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokePx, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
            drawArc(
                color = activeColor,
                startAngle = -90f,
                sweepAngle = 360f * fraction.coerceIn(0f, 1f),
                useCenter = false,
                style = Stroke(width = strokePx, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
        }
        Text(
            "$pct%",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
fun DownloadBackgroundPill(
    session: kurei.plait.app.data.remote.DownloadSession,
    downloader: kurei.plait.app.data.remote.TrackDownloader,
    modifier: Modifier = Modifier,
) {
    val speed = fmtSpeed(session.speedBytesPerSec)
    Surface(
        onClick = { downloader.expand() },
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DownloadProgressRing(session.progressFraction, Modifier.size(40.dp))
            Column(Modifier.weight(1f)) {
                val titleText = if (session.phase == kurei.plait.app.data.remote.DownloadPhase.READY) {
                    tr(
                        "Queued: ${session.title} (${session.activeCount})",
                        "En attente : ${session.title} (${session.activeCount})",
                        "في الانتظار: ${session.title} (${session.activeCount})",
                    )
                } else {
                    tr(
                        "Downloading: ${session.title} (${session.doneCount}/${session.activeCount})",
                        "Téléchargement : ${session.title} (${session.doneCount}/${session.activeCount})",
                        "جاري التنزيل: ${session.title} (${session.doneCount}/${session.activeCount})",
                    )
                }
                Text(
                    titleText,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val readyText = tr("Ready to start", "Prêt à démarrer", "جاهز للبدء")
                val sub = buildString {
                    if (session.phase == kurei.plait.app.data.remote.DownloadPhase.READY) {
                        append(if (session.totalKnownBytes > 0L) fmtMb(session.totalKnownBytes) else readyText)
                    } else {
                        append("${fmtMb(session.totalDownloadedBytes)} / ${fmtMb(session.totalKnownBytes)}")
                        if (speed.isNotEmpty()) append(" · $speed")
                    }
                }
                Text(
                    sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (session.phase == kurei.plait.app.data.remote.DownloadPhase.READY) {
                Button(
                    onClick = { downloader.start() },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(tr("Start", "Démarrer", "بدء"), style = MaterialTheme.typography.labelMedium)
                }
            }
            FilledTonalButton(
                onClick = { downloader.expand() },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text(tr("Open", "Ouvrir", "فتح"), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun fmtGbOrMb(bytes: Long): String = when {
    bytes <= 0L -> "0 MB"
    bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}

@Composable
fun DownloadWindowDialog(
    session: kurei.plait.app.data.remote.DownloadSession,
    downloader: kurei.plait.app.data.remote.TrackDownloader,
    settings: kurei.plait.app.data.AppSettings,
) {
    var query by remember { mutableStateOf("") }
    var selectMode by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateListOf<String>() }

    // Keep selectedIds valid as items change
    LaunchedEffect(session.items) {
        val valid = session.items.map { it.videoId }.toSet()
        selectedIds.removeAll { it !in valid }
    }

    val filteredItems = remember(session.items, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) session.items
        else session.items.filter { it.title.lowercase().contains(q) || it.channel.lowercase().contains(q) }
    }

    val workingItems = remember(filteredItems) {
        filteredItems.filter {
            it.status == kurei.plait.app.data.remote.ItemStatus.DOWNLOADING ||
                it.status == kurei.plait.app.data.remote.ItemStatus.RESOLVING ||
                it.status == kurei.plait.app.data.remote.ItemStatus.PAUSED
        }
    }
    val failedItems = remember(filteredItems) {
        filteredItems.filter { it.status == kurei.plait.app.data.remote.ItemStatus.FAILED }
    }
    val queuedItems = remember(filteredItems) {
        filteredItems.filter { it.status == kurei.plait.app.data.remote.ItemStatus.QUEUED }
    }
    val doneItems = remember(filteredItems) {
        filteredItems.filter { it.status == kurei.plait.app.data.remote.ItemStatus.DONE }
    }
    val skippedItems = remember(filteredItems) {
        filteredItems.filter { it.status == kurei.plait.app.data.remote.ItemStatus.SKIPPED }
    }

    val listState = rememberLazyListState()
    val reorderQueued = rememberReorderableLazyListState(listState) { from, to ->
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState
        if (fromKey.startsWith("q:") && toKey.startsWith("q:")) {
            downloader.reorderQueued(fromKey.removePrefix("q:"), toKey.removePrefix("q:"))
        }
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = {
            if (session.phase == kurei.plait.app.data.remote.DownloadPhase.RUNNING) downloader.minimize()
            else downloader.dismiss()
        },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Header: Title + Stats + #13 Progress Ring
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr("Download: ${session.title}", "Téléchargement : ${session.title}", "تنزيل: ${session.title}"),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val tracksProgress = tr(
                            "${session.doneCount} / ${session.activeCount} tracks",
                            "${session.doneCount} / ${session.activeCount} titres",
                            "${session.doneCount} / ${session.activeCount} مقطع",
                        )
                        val calcText = tr("Calculating…", "Calcul…", "جاري الحساب…")
                        val sizeLabel = if (session.calculatingSize) {
                            if (session.totalKnownBytes > 0L) "$tracksProgress · $calcText (${fmtMb(session.totalKnownBytes)})"
                            else "$tracksProgress · $calcText"
                        } else {
                            "$tracksProgress · ${fmtMb(session.totalDownloadedBytes)} / ${fmtMb(session.totalKnownBytes)}"
                        }
                        Text(
                            sizeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DownloadProgressRing(session.progressFraction)
                }

                // Download Folder + Free Space bar (above search bar)
                val folderUri by settings.downloadFolderUri.collectAsState()
                val folderLabel by settings.downloadFolderLabel.collectAsState()
                val (freeBytes, totalBytes) = remember(folderUri) { settings.storageStats() }
                val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    if (uri != null) settings.setDownloadFolder(uri)
                }
                val usedFraction = if (totalBytes > 0L) ((totalBytes - freeBytes).toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

                Surface(
                    onClick = { pickFolder.launch(null) },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Folder, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(
                                localizedFolderLabel(folderUri, folderLabel),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                tr("${fmtGbOrMb(freeBytes)} free", "${fmtGbOrMb(freeBytes)} libre", "${fmtGbOrMb(freeBytes)} متاح"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (folderUri != null) {
                                IconButton(
                                    onClick = { settings.setDownloadFolder(null) },
                                    modifier = Modifier.size(22.dp),
                                ) {
                                    Icon(Icons.Default.Refresh, tr("Reset to default folder", "Réinitialiser le dossier par défaut", "إعادة إلى المجلد الافتراضي"), modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        LinearProgressIndicator(
                            progress = { usedFraction },
                            modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                }

                // Search bar + clean "Select" pill
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier.weight(1f).height(40.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    ) {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            val searchTracksPlaceholder = tr("Search tracks...", "Rechercher des titres...", "البحث في المقاطع...")
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.weight(1f),
                                decorationBox = { inner ->
                                    if (query.isEmpty()) {
                                        Text(
                                            searchTracksPlaceholder,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    inner()
                                },
                            )
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }, modifier = Modifier.size(24.dp)) {
                                    Icon(Icons.Default.Close, tr("Clear", "Effacer", "مسح"), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    FilterChip(
                        selected = selectMode,
                        onClick = {
                            selectMode = !selectMode
                            if (!selectMode) selectedIds.clear()
                        },
                        label = { Text(if (selectMode) tr("Done", "Terminé", "تم") else tr("Select", "Sélectionner", "تحديد")) },
                        leadingIcon = {
                            Icon(
                                if (selectMode) Icons.Default.Close else Icons.Default.Checklist,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        shape = CircleShape,
                    )
                }

                // Status-grouped track list
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 330.dp)
                        .dragSelectOnCheckboxes(
                            enabled = selectMode,
                            listState = listState,
                            fromEnd = false,
                            keyToId = { k ->
                                val s = k as? String ?: return@dragSelectOnCheckboxes null
                                when {
                                    s.startsWith("q:") -> s.removePrefix("q:")
                                    s.startsWith("f:") -> s.removePrefix("f:")
                                    else -> null
                                }
                            },
                            isSelected = { vid -> vid in selectedIds },
                            onSetSelected = { vid, sel ->
                                if (sel) {
                                    if (vid !in selectedIds) selectedIds.add(vid)
                                } else {
                                    selectedIds.remove(vid)
                                }
                            },
                        ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (workingItems.isNotEmpty()) {
                        item(key = "hdr_working") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    tr("WORKING NOW", "EN COURS", "جاري التنزيل الآن"),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                val spd = fmtSpeed(session.speedBytesPerSec)
                                if (spd.isNotEmpty()) {
                                    Text(
                                        spd,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = Color(0xFF38BDF8),
                                    )
                                }
                            }
                        }
                        items(workingItems, key = { "w:${it.videoId}" }) { item ->
                            DownloadTrackCard(
                                item = item,
                                selectMode = false,
                                checked = false,
                                onToggleCheck = {},
                                onSkipToggle = {},
                                onRetry = {},
                                dragModifier = null,
                            )
                        }
                    }

                    if (failedItems.isNotEmpty()) {
                        item(key = "hdr_failed") {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    tr("FAILED (${failedItems.size})", "ÉCHECS (${failedItems.size})", "فشل (${failedItems.size})"),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Text(
                                    tr("Retry All", "Tout réessayer", "إعادة محاولة الكل"),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.clickable { downloader.retryFailed() }.padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                        items(failedItems, key = { "f:${it.videoId}" }) { item ->
                            val isChecked = item.videoId in selectedIds
                            DownloadTrackCard(
                                item = item,
                                selectMode = selectMode,
                                checked = isChecked,
                                onToggleCheck = {
                                    if (isChecked) selectedIds.remove(item.videoId) else selectedIds.add(item.videoId)
                                },
                                onSkipToggle = { downloader.toggleSkip(item.videoId) },
                                onRetry = { downloader.retryFailed(item.videoId) },
                                dragModifier = null,
                            )
                        }
                    }

                    if (queuedItems.isNotEmpty()) {
                        item(key = "hdr_queued") {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    if (query.isBlank()) tr("QUEUED (Drag ≡ to rearrange)", "EN ATTENTE (Glisser ≡ pour réorganiser)", "في الانتظار (اسحب ≡ للترتيب)")
                                    else tr("QUEUED", "EN ATTENTE", "في الانتظار"),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    "${queuedItems.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        items(queuedItems, key = { "q:${it.videoId}" }) { item ->
                            val isChecked = item.videoId in selectedIds
                            ReorderableItem(reorderQueued, key = "q:${item.videoId}") { _ ->
                                DownloadTrackCard(
                                    item = item,
                                    selectMode = selectMode,
                                    checked = isChecked,
                                    onToggleCheck = {
                                        if (isChecked) selectedIds.remove(item.videoId) else selectedIds.add(item.videoId)
                                    },
                                    onSkipToggle = { downloader.toggleSkip(item.videoId) },
                                    onRetry = {},
                                    dragModifier = if (query.isBlank() && !selectMode) Modifier.draggableHandle() else null,
                                )
                            }
                        }
                    }

                    if (doneItems.isNotEmpty()) {
                        item(key = "hdr_done") {
                            Text(
                                tr("DONE (${doneItems.size})", "TERMINÉS (${doneItems.size})", "مكتمل (${doneItems.size})"),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF4ADE80),
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        items(doneItems, key = { "d:${it.videoId}" }) { item ->
                            DownloadTrackCard(
                                item = item,
                                selectMode = false,
                                checked = false,
                                onToggleCheck = {},
                                onSkipToggle = {},
                                onRetry = {},
                                dragModifier = null,
                            )
                        }
                    }

                    if (skippedItems.isNotEmpty()) {
                        item(key = "hdr_skipped") {
                            Text(
                                tr("SKIPPED (${skippedItems.size})", "IGNORÉS (${skippedItems.size})", "تم تخطيه (${skippedItems.size})"),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        items(skippedItems, key = { "s:${it.videoId}" }) { item ->
                            DownloadTrackCard(
                                item = item,
                                selectMode = false,
                                checked = false,
                                onToggleCheck = {},
                                onSkipToggle = { downloader.toggleSkip(item.videoId) },
                                onRetry = {},
                                dragModifier = null,
                            )
                        }
                    }
                }

                // Footer actions
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                if (selectMode) {
                    val selectableIds = remember(filteredItems) {
                        filteredItems
                            .filter {
                                it.status == kurei.plait.app.data.remote.ItemStatus.QUEUED ||
                                    it.status == kurei.plait.app.data.remote.ItemStatus.FAILED
                            }
                            .map { it.videoId }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val allSelected = selectableIds.isNotEmpty() && selectableIds.all { it in selectedIds }
                        TextButton(
                            onClick = {
                                if (allSelected) selectedIds.clear()
                                else {
                                    selectedIds.clear()
                                    selectedIds.addAll(selectableIds)
                                }
                            },
                        ) {
                            Text(if (allSelected) tr("Clear", "Effacer", "مسح") else tr("Select All", "Tout sélectionner", "تحديد الكل"))
                        }
                        Button(
                            onClick = {
                                downloader.skipSelected(selectedIds.toSet())
                                selectedIds.clear()
                                selectMode = false
                            },
                            enabled = selectedIds.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Text(tr("Skip Selected (${selectedIds.size})", "Ignorer la sélection (${selectedIds.size})", "تخطي المحدد (${selectedIds.size})"))
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (session.phase != kurei.plait.app.data.remote.DownloadPhase.DONE) {
                            TextButton(
                                onClick = { downloader.cancel() },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) {
                                Text(tr("Cancel", "Annuler", "إلغاء"))
                            }
                        } else {
                            Spacer(Modifier.width(1.dp))
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (session.phase == kurei.plait.app.data.remote.DownloadPhase.RUNNING ||
                                session.phase == kurei.plait.app.data.remote.DownloadPhase.PAUSED
                            ) {
                                FilledTonalButton(onClick = { downloader.minimize() }) {
                                    Text(tr("Background", "Arrière-plan", "في الخلفية"))
                                }
                            }
                            when (session.phase) {
                                kurei.plait.app.data.remote.DownloadPhase.READY ->
                                    Button({ downloader.start() }, enabled = session.activeCount > 0) { Text(tr("Start", "Démarrer", "بدء")) }
                                kurei.plait.app.data.remote.DownloadPhase.RUNNING ->
                                    Button({ downloader.pause() }) { Text(tr("Pause", "Pause", "إيقاف مؤقت")) }
                                kurei.plait.app.data.remote.DownloadPhase.PAUSED ->
                                    Button({ downloader.resume() }) { Text(tr("Resume", "Reprendre", "استئناف")) }
                                kurei.plait.app.data.remote.DownloadPhase.DONE ->
                                    Button({ downloader.dismiss() }) { Text(tr("Done", "Terminé", "تم")) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadTrackCard(
    item: kurei.plait.app.data.remote.DownloadItem,
    selectMode: Boolean,
    checked: Boolean,
    onToggleCheck: () -> Unit,
    onSkipToggle: () -> Unit,
    onRetry: () -> Unit,
    dragModifier: Modifier?,
) {
    val status = item.status
    val isSkipped = status == kurei.plait.app.data.remote.ItemStatus.SKIPPED
    val isWorking = status == kurei.plait.app.data.remote.ItemStatus.DOWNLOADING ||
        status == kurei.plait.app.data.remote.ItemStatus.RESOLVING
    val isFailed = status == kurei.plait.app.data.remote.ItemStatus.FAILED
    val isDone = status == kurei.plait.app.data.remote.ItemStatus.DONE

    val bgColor = when {
        isFailed -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
        isWorking -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val border = when {
        isFailed -> BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f))
        isWorking -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        else -> null
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isSkipped) 0.5f else 1f)
            .let { m -> if (selectMode && (status == kurei.plait.app.data.remote.ItemStatus.QUEUED || isFailed)) m.clickable { onToggleCheck() } else m },
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selectMode && (status == kurei.plait.app.data.remote.ItemStatus.QUEUED || isFailed)) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { onToggleCheck() },
                    modifier = Modifier.size(22.dp),
                )
            }
            AsyncImage(
                model = item.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold))
                val failedFallback = tr("Failed", "Échec", "فشل")
                val pendingSizeLabel = tr("Pending size", "Taille en attente", "حجم قيد الانتظار")
                val subtitle = buildString {
                    if (item.channel.isNotBlank()) append("${item.channel} · ")
                    when {
                        isFailed -> {
                            if (item.totalBytes > 0L) append("${fmtMb(item.totalBytes)} · ")
                            append(item.error?.takeIf { it.isNotBlank() } ?: failedFallback)
                        }
                        isWorking && item.totalBytes > 0L -> append("${fmtMb(item.bytesRead)} / ${fmtMb(item.totalBytes)}")
                        isDone -> append(fmtMb(item.bytesRead))
                        item.totalBytes > 0L -> append(fmtMb(item.totalBytes))
                        else -> append(pendingSizeLabel)
                    }
                }
                Text(
                    subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (status == kurei.plait.app.data.remote.ItemStatus.DOWNLOADING && item.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { (item.bytesRead.toFloat() / item.totalBytes).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    )
                } else if (status == kurei.plait.app.data.remote.ItemStatus.RESOLVING) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 2.dp))
                }
            }

            when {
                isFailed -> {
                    FilledTonalButton(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Text(tr("↻ Retry", "↻ Réessayer", "↻ إعادة"), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold))
                    }
                }
                isDone -> Text("✓", color = Color(0xFF4ADE80), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                status == kurei.plait.app.data.remote.ItemStatus.DOWNLOADING -> {
                    val pctText = if (item.totalBytes > 0L) "${(item.bytesRead * 100 / item.totalBytes)}%" else fmtMb(item.bytesRead)
                    Text(pctText, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.primary)
                }
                status == kurei.plait.app.data.remote.ItemStatus.RESOLVING -> {
                    Text("…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                status == kurei.plait.app.data.remote.ItemStatus.PAUSED -> {
                    Text(tr("Paused", "En pause", "متوقف مؤقتاً"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                status == kurei.plait.app.data.remote.ItemStatus.SKIPPED -> {
                    TextButton(onClick = onSkipToggle, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(28.dp)) {
                        Text(tr("Restore", "Restaurer", "استعادة"), style = MaterialTheme.typography.labelSmall)
                    }
                }
                status == kurei.plait.app.data.remote.ItemStatus.QUEUED && !selectMode -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onSkipToggle, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(28.dp)) {
                            Text(tr("Skip", "Ignorer", "تخطي"), style = MaterialTheme.typography.labelSmall)
                        }
                        if (dragModifier != null) {
                            Icon(
                                Icons.Default.DragHandle,
                                contentDescription = tr("Rearrange", "Réorganiser", "إعادة الترتيب"),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = dragModifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(
    vm: MainViewModel,
    onOpenImportShared: () -> Unit,
    onOpenFeedback: () -> Unit,
    onOpenSupport: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val theme by vm.settings.theme.collectAsState()
    val lang by vm.settings.language.collectAsState()
    val blurPct by vm.settings.blurPercent.collectAsState()
    val dataLimitEnabled by vm.settings.dataLimitEnabled.collectAsState()
    val dataLimitVal by vm.settings.dataLimitValue.collectAsState()
    val dataLimitUnit by vm.settings.dataLimitUnit.collectAsState()
    val dataLimitAction by vm.settings.dataLimitAction.collectAsState()
    val runInBg by vm.settings.runInBackground.collectAsState()
    val dsEnabled by vm.settings.dataSaverEnabled.collectAsState()
    val dsAutoMobile by vm.settings.dataSaverAutoOnMobile.collectAsState()
    val isMobileNow by vm.settings.isOnMobileData.collectAsState()
    var showBlurDialog by remember { mutableStateOf(false) }
    var showDataLimitDialog by remember { mutableStateOf(false) }
    var themeMenu by remember { mutableStateOf(false) }
    var langMenu by remember { mutableStateOf(false) }

    val themeLabel = when (theme) {
        AppThemeMode.DARK -> s.dark
        AppThemeMode.LIGHT -> s.light
        AppThemeMode.SYSTEM -> s.system
    }
    val langLabel = if (lang == AppLanguage.SYSTEM) s.system else lang.nativeName

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. App theme (dropdown anchored on the right)
        Surface(
            onClick = { themeMenu = true },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Palette, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Text(s.appTheme, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(themeLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(themeMenu, { themeMenu = false }) {
                        listOf(
                            AppThemeMode.SYSTEM to s.system,
                            AppThemeMode.DARK to s.dark,
                            AppThemeMode.LIGHT to s.light,
                        ).forEach { (mode, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                trailingIcon = { if (theme == mode) Icon(Icons.Default.Check, null) },
                                onClick = { vm.settings.setTheme(mode); themeMenu = false },
                            )
                        }
                    }
                }
            }
        }

        // 2. Language (dropdown anchored on the right)
        Surface(
            onClick = { langMenu = true },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Language, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Text(s.language, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(langLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(langMenu, { langMenu = false }) {
                        AppLanguage.entries.forEach { l ->
                            val label = if (l == AppLanguage.SYSTEM) s.system else l.nativeName
                            DropdownMenuItem(
                                text = { Text(label) },
                                trailingIcon = { if (lang == l) Icon(Icons.Default.Check, null) },
                                onClick = { vm.settings.setLanguage(l); langMenu = false },
                            )
                        }
                    }
                }
            }
        }

        // 3. Thumbnails
        Surface(
            onClick = { showBlurDialog = true },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.BlurOn, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.thumbsBlur, style = MaterialTheme.typography.titleMedium)
                    Text(s.thumbsBlurDesc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("$blurPct%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }

        // 4b. Volume Shortcuts (right under Thumbnails blur)
        Surface(
            onClick = { vm.setShowVolumeShortcuts(true) },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.VolumeUp, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Volume shortcuts", "Raccourcis volume", "اختصارات أزرار الصوت"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr(
                            "Screen-off volume button patterns & actions",
                            "Combinaisons des boutons de volume écran éteint",
                            "أنماط وإجراءات أزرار الصوت عند إغلاق الشاشة",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 5. Downloads (Download folder + Search save destination + prompt preference)
        val dlSaveMode by vm.settings.downloadSaveMode.collectAsState()
        val dlTargetPlId by vm.settings.downloadTargetPlaylistId.collectAsState()
        val dontAskDlDest by vm.settings.dontAskDownloadDest.collectAsState()
        val settingsPlaylists by vm.playlists.collectAsState()
        val dlFolderUri by vm.settings.downloadFolderUri.collectAsState()
        val dlFolderLabel by vm.settings.downloadFolderLabel.collectAsState()
        val (dlFreeBytes, _) = remember(dlFolderUri) { vm.settings.storageStats() }
        val pickSettingsFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) vm.settings.setDownloadFolder(uri)
        }
        val displayFolder = localizedFolderLabel(dlFolderUri, dlFolderLabel)
        val freeStr = tr("${fmtGbOrMb(dlFreeBytes)} free", "${fmtGbOrMb(dlFreeBytes)} libre", "${fmtGbOrMb(dlFreeBytes)} متاح")
        var showDownloadsSettings by remember { mutableStateOf(false) }
        val dlModeSummary = when (dlSaveMode) {
            kurei.plait.app.data.DownloadSaveMode.DOWNLOADS_PLAYLIST ->
                tr("Downloads playlist", "Playlist Downloads", "قائمة Downloads")
            kurei.plait.app.data.DownloadSaveMode.CHANNEL_PLAYLIST ->
                tr("Channel playlist", "Playlist par chaîne", "قائمة لكل قناة")
            kurei.plait.app.data.DownloadSaveMode.EXISTING_PLAYLIST -> {
                settingsPlaylists.firstOrNull { it.playlist.playlistId == dlTargetPlId }?.playlist?.title ?: "Downloads"
            }
        }
        Surface(
            onClick = { showDownloadsSettings = true },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Downloads", "Téléchargements", "التنزيلات"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        "$displayFolder · $dlModeSummary",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (showDownloadsSettings) {
            DownloadDestinationDialog(
                title = tr("Downloads", "Téléchargements", "التنزيلات"),
                channelName = null,
                playlists = settingsPlaylists,
                initialMode = dlSaveMode,
                initialPlaylistId = dlTargetPlId,
                initialDontAsk = dontAskDlDest,
                confirmLabel = tr("Save", "Enregistrer", "حفظ"),
                headerContent = {
                    Surface(
                        onClick = { pickSettingsFolder.launch(null) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    tr("Download folder", "Dossier de téléchargement", "مجلد التنزيل"),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "$displayFolder · $freeStr",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (dlFolderUri != null) {
                                TextButton(
                                    onClick = { vm.settings.setDownloadFolder(null) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(tr("Default", "Par défaut", "الافتراضي"), style = MaterialTheme.typography.labelMedium)
                                }
                            } else {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                },
                onConfirm = { chosenMode, chosenPlId, dontAsk ->
                    vm.settings.setDownloadSaveMode(chosenMode)
                    vm.settings.setDownloadTargetPlaylistId(chosenPlId)
                    vm.settings.setDontAskDownloadDest(dontAsk)
                    showDownloadsSettings = false
                },
                onDismiss = { showDownloadsSettings = false },
            )
        }

        // 4. Mobile data usage (Limiter + Data Saver inside)
        val dsActive = dsEnabled || (dsAutoMobile && isMobileNow)
        Surface(
            onClick = { showDataLimitDialog = true },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.DataUsage,
                    null,
                    tint = if (dsActive) Color(0xFF4ADE80) else MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Mobile data usage", "Données mobiles", "استخدام بيانات الهاتف"), style = MaterialTheme.typography.titleMedium)
                    val actionLbl = localizedDataLimitAction(dataLimitAction)
                    val dsOnLbl = tr("Data Saver on", "Économiseur activé", "موفر البيانات مفعل")
                    val dsAutoLbl = tr("Data Saver auto", "Économiseur auto", "موفر البيانات تلقائي")
                    val offLbl = tr("Off", "Désactivé", "متوقف")
                    val summary = buildList {
                        if (dataLimitEnabled) add("$dataLimitVal ${dataLimitUnit.label} · $actionLbl")
                        if (dsEnabled) add(dsOnLbl)
                        else if (dsAutoMobile) add(dsAutoLbl)
                    }.joinToString(" · ").ifBlank { offLbl }
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 5. Run in background
        val bgCtx = LocalContext.current
        Surface(
            onClick = { openBackgroundRunSettings(bgCtx) },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Headphones, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Run in background", "Exécuter en arrière-plan", "التشغيل في الخلفية"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr(
                            "Keep playing when closed from recents · Tap to open system background settings",
                            "Continuer la lecture même fermé des récents · Appuyez pour ouvrir les paramètres système",
                            "متابعة التشغيل عند إغلاق التطبيق من القائمة الحديثة · اضغط لفتح إعدادات الخلفية للنظام",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = runInBg,
                    onCheckedChange = { enabled ->
                        vm.settings.setRunInBackground(enabled)
                        if (enabled) openBackgroundRunSettings(bgCtx, promptOnlyIfRestricted = true)
                    },
                )
            }
        }

        // 6. Import / Export (selective backup & restore)
        Surface(
            onClick = onOpenImportShared,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.ImportExport, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Import / Export", "Importer / Exporter", "استيراد / تصدير"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr(
                            "Back up or selectively restore playlists, presets, favorites & following",
                            "Sauvegarder ou restaurer sélectivement vos playlists, préréglages, favoris et abonnements",
                            "نسخ احتياطي أو استعادة انتقائية لقوائم التشغيل والإعدادات المسبقة والمفضلة والمتابَعين",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 5. Feedback & Support (opens tickets screen)
        Surface(
            onClick = onOpenFeedback,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Feedback, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        tr("Feedback & Support", "Support & Avis", "الدعم والملاحظات"),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        tr(
                            "Report bugs, request features, or contact support",
                            "Signaler un bug, proposer une idée ou poser une question",
                            "الإبلاغ عن مشكلة أو اقتراح ميزة أو طرح سؤال",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 5b. Support PlaiT (Ko-fi & Project Page / Reviews)
        Surface(
            onClick = onOpenSupport,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF5E5B))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Support", "Soutenir", "دعم التطبيق"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr(
                            "Ko-fi, project page & community reviews",
                            "Ko-fi, page du projet et avis de la communauté",
                            "صفحة المشروع على Ko-fi ومراجعات المجتمع",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 6. About (opens new page)
        Surface(
            onClick = onOpenAbout,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.about, style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr("PlaiT (PLAY + IT) · v1.0", "PlaiT (PLAY + IT) · v1.0", "PlaiT (PLAY + IT) · الإصدار 1.0"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (showDataLimitDialog) {
        MobileDataLimitDialog(
            vm = vm,
            isPopupNotice = false,
            onDone = { showDataLimitDialog = false },
        )
    }

    if (showBlurDialog) {
        AlertDialog(
            onDismissRequest = { showBlurDialog = false },
            title = { Text(s.thumbsBlur) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        ThumbImage(
                            model = R.drawable.maze,
                            blurred = blurPct > 0,
                            blurPercent = blurPct,
                            modifier = Modifier.matchParentSize(),
                        )
                        if (blurPct > 0) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.VisibilityOff, null, tint = Color.White, modifier = Modifier.size(36.dp))
                                Spacer(Modifier.height(4.dp))
                                Text(s.clickToShowThumb, color = Color.White, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Slider(
                            value = blurPct.toFloat(),
                            onValueChange = { vm.settings.setBlurPercent(it.roundToInt()) },
                            valueRange = 0f..100f,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("$blurPct%", style = MaterialTheme.typography.labelLarge)
                    }
                }
            },
            confirmButton = { TextButton({ showBlurDialog = false }) { Text(tr("Done", "Terminé", "تم")) } },
        )
    }
}

@Composable
private fun DataSaverDialog(
    vm: MainViewModel,
    onDismiss: () -> Unit,
) {
    val enabled by vm.settings.dataSaverEnabled.collectAsState()
    val autoMobile by vm.settings.dataSaverAutoOnMobile.collectAsState()
    val lowBitrate by vm.settings.dsLowBitrateAudio.collectAsState()
    val pauseBg by vm.settings.dsPauseBackgroundSync.collectAsState()
    val lighterThumbs by vm.settings.dsLighterThumbnails.collectAsState()
    val cacheOnly by vm.settings.dsCacheOnlyImages.collectAsState()
    val leanBuf by vm.settings.dsLeanBuffering.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.DataSaverOn, null, tint = Color(0xFF4ADE80))
                Text(tr("Data Saver", "Économiseur de données", "موفر البيانات"))
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DataSaverToggleRow(
                    title = tr("Enable Data Saver", "Activer l'économiseur de données", "تفعيل موفر البيانات"),
                    subtitle = tr(
                        "Master switch for all selected methods below",
                        "Interrupteur principal pour toutes les options choisies ci-dessous",
                        "المفتاح الرئيسي لجميع طرق التوفير المحددة أدناه",
                    ),
                    checked = enabled,
                    onCheckedChange = { vm.settings.setDataSaverEnabled(it) },
                )
                DataSaverToggleRow(
                    title = tr("Auto-enable on mobile data", "Activer auto. sur données mobiles", "تفعيل تلقائي على بيانات الهاتف"),
                    subtitle = tr(
                        "Turns on automatically when off Wi-Fi",
                        "S'active automatiquement hors Wi-Fi",
                        "يعمل تلقائياً عند عدم الاتصال بشبكة Wi-Fi",
                    ),
                    checked = autoMobile,
                    onCheckedChange = { vm.settings.setDataSaverAutoOnMobile(it) },
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                Text(
                    tr("DATA SAVING METHODS", "MÉTHODES D'ÉCONOMIE", "طرق توفير البيانات"),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary,
                )

                DataSaverToggleRow(
                    title = tr("Low-bitrate audio", "Audio bas débit", "صوت بمعدل بت منخفض"),
                    subtitle = tr(
                        "Stream ~48–64 kbps Opus (~60% less data)",
                        "Flux Opus ~48–64 kbps (~60 % de données en moins)",
                        "بث صوت Opus بسرعة 48–64 ك.ب/ث (~60% بيانات أقل)",
                    ),
                    checked = lowBitrate,
                    onCheckedChange = { vm.settings.setDsLowBitrateAudio(it) },
                )
                DataSaverToggleRow(
                    title = tr("Pause background sync", "Suspendre la synchro en arrière-plan", "إيقاف المزامنة في الخلفية"),
                    subtitle = tr(
                        "Skip auto playlist, creator & avatar refreshes",
                        "Ignorer l'actualisation auto des playlists, créateurs et avatars",
                        "تخطي التحديث التلقائي للقوائم وصناع المحتوى والصور",
                    ),
                    checked = pauseBg,
                    onCheckedChange = { vm.settings.setDsPauseBackgroundSync(it) },
                )
                DataSaverToggleRow(
                    title = tr("Lighter thumbnails", "Miniatures allégées", "صور مصغرة أخف"),
                    subtitle = tr(
                        "Load smaller cover & thumbnail resolutions",
                        "Charger des couvertures et miniatures en basse résolution",
                        "تحميل الأغلفة والصور المصغرة بدقة أصغر",
                    ),
                    checked = lighterThumbs,
                    onCheckedChange = { vm.settings.setDsLighterThumbnails(it) },
                )
                DataSaverToggleRow(
                    title = tr("Cache-only images (Extreme)", "Images en cache uniquement (Extrême)", "الصور من الذاكرة المؤقتة فقط (قصوى)"),
                    subtitle = tr(
                        "Never download new images; use cached only",
                        "Ne jamais télécharger de nouvelles images ; utiliser uniquement le cache",
                        "عدم تنزيل صور جديدة أبداً والاكتفاء بالمحفوظة مؤقتاً",
                    ),
                    checked = cacheOnly,
                    onCheckedChange = { vm.settings.setDsCacheOnlyImages(it) },
                )
                DataSaverToggleRow(
                    title = tr("Lean audio buffer", "Tampon audio réduit", "تخزين مؤقت خفيف للصوت"),
                    subtitle = tr(
                        "Buffer ~15s ahead so skipping wastes less data",
                        "Précharger ~15 s pour gaspiller moins de données en passant un titre",
                        "تحميل ~15 ثانية مسبقاً لتقليل استهلاك البيانات عند التخطي",
                    ),
                    checked = leanBuf,
                    onCheckedChange = { vm.settings.setDsLeanBuffering(it) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("Done", "Terminé", "تم")) }
        },
    )
}

@Composable
private fun DataSaverToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutPage(onBack: () -> Unit) {
    val s = LocalStrings.current
    val appLang = LocalAppLanguage.current
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val currentVersion = remember { kurei.plait.app.data.remote.PlaitUpdateManager.getCurrentAppVersion(ctx) }
    val downloadState by kurei.plait.app.data.remote.PlaitUpdateManager.state.collectAsState()

    var checkingUpdate by remember { mutableStateOf(false) }
    var updateStatusMsg by remember { mutableStateOf<String?>(null) }
    var updateStatusIsError by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<kurei.plait.app.data.remote.ReleaseCheckResult.UpdateAvailable?>(null) }
    var logoReplayTick by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.about) },
                navigationIcon = {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back", "Retour", "رجوع")) }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. App Identity Hero with Animated Splash Logo
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color(0xFF0E0F14))
                            .clickable { logoReplayTick++ },
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.ui.viewinterop.AndroidView(
                            factory = { context ->
                                android.widget.ImageView(context).apply {
                                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                                    setImageResource(kurei.plait.app.R.drawable.avd_plait_splash)
                                    (drawable as? android.graphics.drawable.Animatable)?.start()
                                }
                            },
                            update = { iv ->
                                if (logoReplayTick > 0) {
                                    iv.setImageResource(kurei.plait.app.R.drawable.avd_plait_splash)
                                    (iv.drawable as? android.graphics.drawable.Animatable)?.start()
                                }
                            },
                            modifier = Modifier.size(84.dp),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("PlaiT", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        tr("PLAY + IT · v$currentVersion", "PLAY + IT · v$currentVersion", "PLAY + IT · الإصدار $currentVersion"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        tr("Built by Kurei · kurei.plait.app", "Conçu par Kurei · kurei.plait.app", "تطوير Kurei · kurei.plait.app"),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        s.aboutDesc,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            // 2. Check for Updates
            Surface(
                onClick = {
                    if (checkingUpdate) return@Surface
                    checkingUpdate = true
                    updateStatusMsg = null
                    updateStatusIsError = false
                    scope.launch {
                        when (val res = kurei.plait.app.data.remote.PlaitUpdateManager.checkLatestRelease(ctx)) {
                            is kurei.plait.app.data.remote.ReleaseCheckResult.UpToDate -> {
                                updateStatusMsg = trLang(
                                    appLang,
                                    "You're on the latest version (v${res.currentVersion})",
                                    "Vous utilisez la dernière version (v${res.currentVersion})",
                                    "أنت تستخدم أحدث إصدار (v${res.currentVersion})",
                                )
                                updateStatusIsError = false
                            }
                            is kurei.plait.app.data.remote.ReleaseCheckResult.UpdateAvailable -> {
                                availableUpdate = res
                                updateStatusMsg = trLang(
                                    appLang,
                                    "Update available: v${res.versionName}",
                                    "Mise à jour disponible : v${res.versionName}",
                                    "يتوفر تحديث: v${res.versionName}",
                                )
                                updateStatusIsError = false
                            }
                            is kurei.plait.app.data.remote.ReleaseCheckResult.Error -> {
                                updateStatusMsg = res.message
                                updateStatusIsError = true
                            }
                        }
                        checkingUpdate = false
                    }
                },
                shape = RoundedCornerShape(18.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(Icons.Default.SystemUpdate, null, tint = colors.primary)
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (checkingUpdate) tr("Checking...", "Vérification...", "جاري التحقق...")
                            else tr("Check for Updates", "Vérifier les mises à jour", "التحقق من التحديثات"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            updateStatusMsg ?: tr("Current version: v$currentVersion", "Version actuelle : v$currentVersion", "الإصدار الحالي: v$currentVersion"),
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                updateStatusIsError -> colors.error
                                updateStatusMsg != null -> Color(0xFF34D399)
                                else -> colors.onSurfaceVariant
                            },
                        )
                    }
                    if (checkingUpdate) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    } else {
                        Icon(Icons.Default.Refresh, null, tint = colors.onSurfaceVariant)
                    }
                }
            }

            // 3. GitHub Source Code
            Surface(
                onClick = {
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(kurei.plait.app.data.remote.PlaitUpdateManager.GITHUB_REPO_URL),
                            )
                        )
                    }
                },
                shape = RoundedCornerShape(18.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(Icons.Default.Code, null, tint = colors.primary)
                    Column(Modifier.weight(1f)) {
                        Text(tr("GitHub Source Code", "Code source GitHub", "الكود المصدري على GitHub"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "github.com/Kurei1/PlaiT",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }

            // 4. Privacy Note
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(Icons.Default.VerifiedUser, null, tint = Color(0xFF34D399))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(tr("Privacy First", "Confidentialité avant tout", "الخصوصية أولاً"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            tr(
                                "No ads, no trackers, no account required. Your playlists and library stay on your device.",
                                "Sans publicité, sans traqueurs, sans compte requis. Vos playlists et votre bibliothèque restent sur votre appareil.",
                                "بدون إعلانات أو تتبع أو حساب. تبقى قوائم التشغيل ومكتبتك محفوظة على جهازك.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }

            // 5. License & Open-Source Credits
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Gavel, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                        Text(tr("License & Open-Source Credits", "Licence et crédits Open Source", "الترخيص وحقوق المصادر المفتوحة"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        tr(
                            "Licensed under the GNU General Public License v3.0 (GPL-3.0).",
                            "Sous licence GNU General Public License v3.0 (GPL-3.0).",
                            "مرخّص بموجب رخصة جنو العمومية الإصدار 3.0 (GPL-3.0).",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        fontWeight = FontWeight.Medium,
                    )
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.25f), modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        tr(
                            "• NewPipeExtractor (TeamNewPipe) — GPL-3.0\n" +
                                "• AndroidX, Jetpack Compose, Media3 & Room — Apache 2.0\n" +
                                "• OkHttp & Coil 3 — Apache 2.0\n" +
                                "• Reorderable & Kotlin Coroutines — Apache 2.0",
                            "• NewPipeExtractor (TeamNewPipe) — GPL-3.0\n" +
                                "• AndroidX, Jetpack Compose, Media3 et Room — Apache 2.0\n" +
                                "• OkHttp et Coil 3 — Apache 2.0\n" +
                                "• Reorderable et Kotlin Coroutines — Apache 2.0",
                            "• NewPipeExtractor (TeamNewPipe) — GPL-3.0\n" +
                                "• AndroidX و Jetpack Compose و Media3 و Room — Apache 2.0\n" +
                                "• OkHttp و Coil 3 — Apache 2.0\n" +
                                "• Reorderable و Kotlin Coroutines — Apache 2.0",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }
            }
        }
    }

    // Update Available Dialog
    availableUpdate?.let { upd ->
        val isDownloading = downloadState is kurei.plait.app.data.remote.UpdateDownloadState.Downloading ||
            downloadState is kurei.plait.app.data.remote.UpdateDownloadState.Resolving
        val readyFile = (downloadState as? kurei.plait.app.data.remote.UpdateDownloadState.ReadyToInstall)?.apkFile
            ?: kurei.plait.app.data.remote.PlaitUpdateManager.findCachedApk(ctx, upd.versionName)

        AlertDialog(
            onDismissRequest = { if (!isDownloading) availableUpdate = null },
            title = {
                Text(
                    tr("Update Available · v${upd.versionName}", "Mise à jour disponible · v${upd.versionName}", "تحديث متاح · v${upd.versionName}"),
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(upd.releaseNotes, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    when (val st = downloadState) {
                        is kurei.plait.app.data.remote.UpdateDownloadState.Resolving -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(tr("Resolving download…", "Préparation du téléchargement…", "جاري تجهيز التنزيل…"), style = MaterialTheme.typography.labelSmall)
                        }
                        is kurei.plait.app.data.remote.UpdateDownloadState.Downloading -> {
                            LinearProgressIndicator(progress = { st.progressFraction }, modifier = Modifier.fillMaxWidth())
                            Text(
                                "${st.percentage}% · ${st.formattedDownloaded} / ${st.formattedTotal}",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.primary,
                            )
                        }
                        is kurei.plait.app.data.remote.UpdateDownloadState.Error -> {
                            Text(st.message, style = MaterialTheme.typography.bodySmall, color = colors.error)
                        }
                        else -> {}
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (readyFile != null) {
                            kurei.plait.app.data.remote.PlaitUpdateManager.installApk(ctx, readyFile)
                        } else {
                            scope.launch {
                                kurei.plait.app.data.remote.PlaitUpdateManager.downloadFromNotification(
                                    context = ctx,
                                    notifId = "about_update_${upd.versionName}",
                                    targetVersion = upd.versionName,
                                    actionUrl = upd.downloadUrl,
                                    fallbackNotes = upd.releaseNotes,
                                )
                            }
                        }
                    },
                    enabled = !isDownloading,
                ) {
                    Text(
                        if (readyFile != null) tr("Install Update", "Installer la mise à jour", "تثبيت التحديث")
                        else tr("Download Update", "Télécharger la mise à jour", "تنزيل التحديث"),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (isDownloading) kurei.plait.app.data.remote.PlaitUpdateManager.cancelDownload()
                        availableUpdate = null
                    },
                ) { Text(tr("Close", "Fermer", "إغلاق")) }
            },
        )
    }
}

@Composable
fun MobileDataLimitDialog(
    vm: MainViewModel,
    isPopupNotice: Boolean,
    onDone: (dontRemindNext: Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val appLang = LocalAppLanguage.current
    val enabled by vm.settings.dataLimitEnabled.collectAsState()
    val showConsumption by vm.settings.showConsumption.collectAsState()
    val savedVal by vm.settings.dataLimitValue.collectAsState()
    val unit by vm.settings.dataLimitUnit.collectAsState()
    val action by vm.settings.dataLimitAction.collectAsState()
    val usedBytes by vm.settings.dataUsedBytes.collectAsState()
    val dsEnabled by vm.settings.dataSaverEnabled.collectAsState()
    val dsAutoMobile by vm.settings.dataSaverAutoOnMobile.collectAsState()

    var numText by remember(savedVal) { mutableStateOf(savedVal.toString()) }
    var unitMenu by remember { mutableStateOf(false) }
    var actionMenu by remember { mutableStateOf(false) }
    var showDataSaverSettings by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!isPopupNotice) onDone(false) },
        title = {
            Text(
                if (isPopupNotice) tr("Using mobile data", "Utilisation des données mobiles", "استخدام بيانات الهاتف")
                else tr("Mobile data usage", "Données mobiles", "استخدام بيانات الهاتف"),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    tr(
                        "Listening online consumes roughly the same data as downloading. You can set a data limit or enable Data Saver below to protect your plan.",
                        "L'écoute en ligne consomme à peu près autant de données que le téléchargement. Vous pouvez définir une limite ou activer l'économiseur de données ci-dessous pour protéger votre forfait.",
                        "الاستماع عبر الإنترنت يستهلك تقريباً نفس كمية البيانات مثل التنزيل. يمكنك تحديد سقف للبيانات أو تفعيل موفر البيانات أدناه لحماية باقتك.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Show data consumption", "Afficher la consommation", "إظهار استهلاك البيانات"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Switch(showConsumption, { vm.settings.setShowConsumption(it) })
                }
                Surface(
                    onClick = { showDataSaverSettings = true },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.DataSaverOn,
                            null,
                            tint = if (dsEnabled || dsAutoMobile) Color(0xFF4ADE80) else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tr("Data Saver", "Économiseur de données", "موفر البيانات"), style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (dsEnabled) tr("On · Tap to customize", "Activé · Appuyez pour personnaliser", "مفعل · اضغط للتخصيص")
                                else if (dsAutoMobile) tr("Auto on mobile · Tap to customize", "Auto sur mobile · Appuyez pour personnaliser", "تلقائي على الهاتف · اضغط للتخصيص")
                                else tr("Off · Tap to customize", "Désactivé · Appuyez pour personnaliser", "متوقف · اضغط للتخصيص"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(dsEnabled, { vm.settings.setDataSaverEnabled(it) })
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Enable data limiter", "Activer le limiteur de données", "تفعيل محدد البيانات"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Switch(enabled, { vm.settings.setDataLimitEnabled(it) })
                }

                if (enabled) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = numText,
                            onValueChange = { raw ->
                                val digits = raw.filter { it.isDigit() }
                                numText = digits
                                digits.toIntOrNull()?.takeIf { it > 0 }?.let { v -> vm.settings.setDataLimit(v, unit) }
                            },
                            singleLine = true,
                            label = { Text(tr("Limit", "Limite", "الحد الأقصى")) },
                            keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        Box {
                            OutlinedButton({ unitMenu = true }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)) {
                                Text(unit.label)
                                Icon(Icons.Default.ArrowDropDown, null)
                            }
                            DropdownMenu(unitMenu, { unitMenu = false }) {
                                kurei.plait.app.data.DataUnit.entries.forEach { u ->
                                    DropdownMenuItem(
                                        text = { Text(u.label) },
                                        onClick = {
                                            unitMenu = false
                                            val v = numText.toIntOrNull()?.takeIf { it > 0 } ?: savedVal
                                            vm.settings.setDataLimit(v, u)
                                            if (u == kurei.plait.app.data.DataUnit.TB) {
                                                toast(ctx, trLang(appLang, "Ayoo Chillllll", "Doucement quand même !", "هدّئ اللعب يا صاحبي!"))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Action when limit is reached
                    Surface(
                        onClick = { actionMenu = true },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("When reached", "Une fois atteinte", "عند بلوغ الحد"), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Box {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(localizedDataLimitAction(action), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                    Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
                                }
                                DropdownMenu(actionMenu, { actionMenu = false }) {
                                    kurei.plait.app.data.DataLimitAction.entries.forEach { a ->
                                        DropdownMenuItem(
                                            text = { Text(localizedDataLimitAction(a)) },
                                            trailingIcon = { if (action == a) Icon(Icons.Default.Check, null) },
                                            onClick = { vm.settings.setDataLimitAction(a); actionMenu = false },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (showConsumption || enabled) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            tr(
                                "Consumed: ${fmtData(usedBytes)}",
                                "Consommé : ${fmtData(usedBytes)}",
                                "المستهلك: \u2066${fmtData(usedBytes)}\u2069",
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton({ vm.settings.resetDataUsed() }) { Text(tr("Reset", "Réinitialiser", "إعادة تعيين")) }
                    }
                }
            }
        },
        confirmButton = {
            Button({ onDone(false) }) { Text(tr("Done", "Terminé", "تم")) }
        },
        dismissButton = {
            if (isPopupNotice) {
                TextButton({ onDone(true) }) { Text(tr("Don't remind me", "Ne plus me rappeler", "لا تذكرني مرة أخرى")) }
            }
        },
    )
    if (showDataSaverSettings) {
        DataSaverDialog(vm = vm, onDismiss = { showDataSaverSettings = false })
    }
}

@android.annotation.SuppressLint("BatteryLife")
private fun openBackgroundRunSettings(ctx: Context, promptOnlyIfRestricted: Boolean = false) {
    val pkg = ctx.packageName
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
    val isIgnoring = pm?.isIgnoringBatteryOptimizations(pkg) == true

    if (promptOnlyIfRestricted) {
        if (isIgnoring) return
        val req = android.content.Intent(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.parse("package:$pkg"),
        ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        if (runCatching { ctx.startActivity(req) }.isSuccess) return
    }

    // Direct tap on the card: if still restricted, offer the one-tap unrestricted prompt first;
    // otherwise open OEM background/battery settings or App Info -> Battery usage on all phones.
    if (!isIgnoring) {
        val req = android.content.Intent(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.parse("package:$pkg"),
        ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        if (runCatching { ctx.startActivity(req) }.isSuccess) return
    }

    // Fallback to App Info page (guaranteed on 100% of Android devices: Samsung, ColorOS, MIUI, Pixel, etc.)
    val appInfo = android.content.Intent(
        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        android.net.Uri.parse("package:$pkg"),
    ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
    runCatching { ctx.startActivity(appInfo) }
}




