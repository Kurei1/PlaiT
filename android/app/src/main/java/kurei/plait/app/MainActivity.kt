package kurei.plait.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.ui.*

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 31) {
            val startMs = android.os.SystemClock.uptimeMillis()
            val contentView = findViewById<android.view.View>(android.R.id.content)
            contentView.viewTreeObserver.addOnPreDrawListener(
                object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        return if (android.os.SystemClock.uptimeMillis() - startMs >= 1900L) {
                            contentView.viewTreeObserver.removeOnPreDrawListener(this)
                            true
                        } else {
                            false
                        }
                    }
                },
            )
        }
        enableEdgeToEdge()
        setContent {
            val themeMode by vm.settings.theme.collectAsState()
            val lang by vm.settings.language.collectAsState()
            val resolvedLang = resolvedLanguage(lang)
            val dir = if (resolvedLang == AppLanguage.AR) LayoutDirection.Rtl else LayoutDirection.Ltr

            PlaiTTheme(themeMode) {
                CompositionLocalProvider(
                    LocalAppLanguage provides resolvedLang,
                    LocalStrings provides stringsFor(lang),
                    LocalLayoutDirection provides dir,
                ) {
                var termsAccepted by remember {
                    androidx.compose.runtime.mutableStateOf(
                        TermsStore.isAccepted(this@MainActivity)
                    )
                }
                if (!termsAccepted) {
                    TermsDisclaimerScreen(
                        onLanguageSelected = { chosenLang ->
                            vm.settings.setLanguage(chosenLang)
                        },
                        onAgree = { chosenLang ->
                            vm.settings.setLanguage(chosenLang)
                            TermsStore.setAccepted(this@MainActivity)
                            termsAccepted = true
                        },
                        onDisagreeAndClose = {
                            finishAndRemoveTask()
                        },
                    )
                    return@CompositionLocalProvider
                }

                val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                LaunchedEffect(termsAccepted) {
                    if (termsAccepted) TermsStore.registerMemberIfNeeded(this@MainActivity)
                }

                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
                LaunchedEffect(Unit) {
                    vm.settings.limitReached.collect { action ->
                        if (action == kurei.plait.app.data.DataLimitAction.CLOSE) finishAndRemoveTask()
                    }
                }

                val isOnMobileData by vm.settings.isOnMobileData.collectAsState()
                val dontRemind by vm.settings.dontRemindMobileData.collectAsState()
                val dsAutoMobile by vm.settings.dataSaverAutoOnMobile.collectAsState()
                val dsEnabled by vm.settings.dataSaverEnabled.collectAsState()
                var dismissedMobileDialog by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                val showMobileNotice = isOnMobileData && !dontRemind && !dismissedMobileDialog && !dsAutoMobile && !dsEnabled

                var whatsNew by remember {
                    androidx.compose.runtime.mutableStateOf(
                        kurei.plait.app.data.remote.PlaitUpdateManager.getUnseenWhatsNew(this@MainActivity)
                    )
                }
                var showTenDaySupport by remember {
                    androidx.compose.runtime.mutableStateOf(
                        SupportPromptTracker.shouldShowNow(this@MainActivity)
                    )
                }
                var showThreeDayWish by remember {
                    androidx.compose.runtime.mutableStateOf(
                        FeatureWishPromptTracker.shouldShowNow(this@MainActivity)
                    )
                }
                var openFeedbackFromSupport by remember { androidx.compose.runtime.mutableStateOf(false) }
                var feedbackInitialCategory by remember {
                    androidx.compose.runtime.mutableStateOf<kurei.plait.app.data.feedback.TicketCategory?>(null)
                }

                val player by vm.connection.player.collectAsState()
                val playerState = rememberPlayerUiState(player)
                val playlist by vm.playlist.collectAsState()
                val lookedUpVideo by vm.lookedUpVideo.collectAsState()
                val downloadSession by vm.downloader.session.collectAsState()
                val showVolumeShortcuts by vm.showVolumeShortcuts.collectAsState()
                val showSupportPage by vm.showSupportPage.collectAsState()

                BackHandler(enabled = playlist != null || lookedUpVideo != null) {
                    if (playlist != null) vm.openPlaylist(null)
                    else vm.closeVideoPage()
                }

                Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                    when {
                        showVolumeShortcuts -> VolumeShortcutsScreen(vm = vm, onBack = { vm.setShowVolumeShortcuts(false) })
                        openFeedbackFromSupport -> FeedbackScreen(
                            language = lang,
                            initialCategory = feedbackInitialCategory,
                            onBack = {
                                openFeedbackFromSupport = false
                                feedbackInitialCategory = null
                            },
                        )
                        showSupportPage -> SupportPage(
                            onBack = { vm.setShowSupportPage(false) },
                            onOpenFeedback = {
                                vm.setShowSupportPage(false)
                                openFeedbackFromSupport = true
                            },
                        )
                        playlist != null -> PlaylistScreen(vm, playerState, snackbar)
                        lookedUpVideo != null -> VideoItemScreen(lookedUpVideo!!, vm, playerState, snackbar)
                        else -> HomeScreen(vm, playerState, snackbar)
                    }
                }
                downloadSession?.let { ds ->
                    if (ds.minimized) {
                        androidx.compose.foundation.layout.Box(
                            modifier = androidx.compose.ui.Modifier
                                .fillMaxSize()
                                .padding(bottom = 84.dp),
                            contentAlignment = androidx.compose.ui.Alignment.BottomCenter,
                        ) {
                            DownloadBackgroundPill(ds, vm.downloader)
                        }
                    } else {
                        DownloadWindowDialog(ds, vm.downloader, vm.settings)
                    }
                }
                if (showMobileNotice) {
                    MobileDataLimitDialog(
                        vm = vm,
                        isPopupNotice = true,
                        onDone = { dontRemindNext ->
                            if (dontRemindNext) vm.settings.setDontRemindMobileData(true)
                            dismissedMobileDialog = true
                            toast(
                                this@MainActivity,
                                trLang(
                                    lang,
                                    "You can always change this from Settings",
                                    "Vous pouvez toujours modifier cela dans les Paramètres",
                                    "يمكنك تغيير هذا دائماً من الإعدادات",
                                ),
                            )
                        },
                    )
                } else {
                    whatsNew?.let { (ver, notes) ->
                        kurei.plait.app.ui.components.WhatsNewDialog(
                            versionName = ver,
                            releaseNotes = notes,
                            onDismiss = {
                                kurei.plait.app.data.remote.PlaitUpdateManager.markWhatsNewSeen(this@MainActivity)
                                whatsNew = null
                            },
                        )
                    } ?: if (showTenDaySupport) {
                        SupportTenDayDialog(
                            onOpenSupport = {
                                SupportPromptTracker.markShownForever(this@MainActivity)
                                showTenDaySupport = false
                                vm.setShowSupportPage(true)
                            },
                            onDismiss = {
                                SupportPromptTracker.markShownForever(this@MainActivity)
                                showTenDaySupport = false
                            },
                        )
                    } else if (showThreeDayWish) {
                        FeatureWishThreeDayDialog(
                            onSuggestFeature = {
                                FeatureWishPromptTracker.markShownForever(this@MainActivity)
                                showThreeDayWish = false
                                feedbackInitialCategory = kurei.plait.app.data.feedback.TicketCategory.FEATURE
                                openFeedbackFromSupport = true
                            },
                            onDismiss = {
                                FeatureWishPromptTracker.markShownForever(this@MainActivity)
                                showThreeDayWish = false
                            },
                        )
                    } else Unit
                }
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // While recording a shortcut, swallow the volume keys (no volume change) and feed the recorder.
        if (kurei.plait.app.player.VolumeShortcutRecorderBus.isRecording) {
            val step = when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_VOLUME_UP -> kurei.plait.app.player.VolumeStep.UP
                android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> kurei.plait.app.player.VolumeStep.DOWN
                else -> null
            }
            if (step != null) {
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    kurei.plait.app.player.VolumeShortcutRecorderBus.emit(step)
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
