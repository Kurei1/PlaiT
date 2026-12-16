package kurei.plait.app.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.data.local.PlaylistSummary
import kurei.plait.app.player.ShortcutActionType
import kurei.plait.app.player.VolumeShortcut
import kurei.plait.app.player.VolumeShortcutRecorderBus
import kurei.plait.app.player.VolumeShortcutStore
import kurei.plait.app.player.VolumeStep

private val RecordingRed = Color(0xFFFF4D6A)
private val EmeraldOk = Color(0xFF10B981)
private val UpAccent = Color(0xFF60A5FA)
private val DownAccent = Color(0xFFF59E0B)

@Composable
fun VolumeShortcutsScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val appLang = LocalAppLanguage.current
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = onBack)

    LaunchedEffect(Unit) {
        VolumeShortcutStore.ensureLoaded(ctx)
    }

    val masterEnabled by VolumeShortcutStore.masterEnabled.collectAsState()
    val screenOffOnly by VolumeShortcutStore.screenOffOnly.collectAsState()
    val maxStepGapMs by VolumeShortcutStore.maxStepGapMs.collectAsState()
    val shortcuts by VolumeShortcutStore.shortcuts.collectAsState()
    val playlists by vm.playlists.collectAsState()

    var editingShortcut by remember { mutableStateOf<VolumeShortcut?>(null) }
    var isAddingPlaylistShortcut by remember { mutableStateOf(false) }

    val builtIns = remember(shortcuts) { shortcuts.filter { it.type.isBuiltIn } }
    val playlistShortcuts = remember(shortcuts) { shortcuts.filter { it.type == ShortcutActionType.PLAY_PLAYLIST } }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = tr("Back", "Retour", "رجوع"),
                        tint = colors.onBackground,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        tr("Volume Shortcuts", "Raccourcis volume", "اختصارات أزرار الصوت"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        tr(
                            "Control playback with custom volume button patterns",
                            "Contrôlez la lecture avec des combinaisons de boutons de volume",
                            "تحكّم في التشغيل عبر أنماط مخصصة لأزرار الصوت",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = {
                    VolumeShortcutStore.resetDefaults(ctx)
                    Toast.makeText(
                        ctx,
                        trLang(
                            appLang,
                            "Shortcuts reset to defaults",
                            "Raccourcis réinitialisés par défaut",
                            "تمت إعادة الاختصارات إلى الإعدادات الافتراضية",
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            ) {
                Icon(
                    Icons.Default.RestartAlt,
                    contentDescription = tr("Reset defaults", "Réinitialiser par défaut", "إعادة الضبط الافتراضي"),
                    tint = colors.onSurfaceVariant,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Master Controls Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                tr("Enable Volume Shortcuts", "Activer les raccourcis volume", "تفعيل اختصارات الصوت"),
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.5.sp,
                            )
                            Text(
                                tr(
                                    "Volume automatically resets to its initial level when a shortcut triggers",
                                    "Le volume revient automatiquement à son niveau initial lorsqu'un raccourci est déclenché",
                                    "يعود مستوى الصوت تلقائياً إلى مستواه الأصلي عند تفعيل أي اختصار",
                                ),
                                fontSize = 11.5.sp,
                                color = colors.onSurfaceVariant,
                                lineHeight = 15.sp,
                            )
                        }
                        Switch(
                            checked = masterEnabled,
                            onCheckedChange = { VolumeShortcutStore.setMasterEnabled(ctx, it) },
                        )
                    }

                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.25f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                tr("Only when screen is off", "Uniquement écran éteint", "فقط عندما تكون الشاشة مغلقة"),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.5.sp,
                            )
                            Text(
                                tr(
                                    "Prevents accidental triggers while using your phone",
                                    "Évite les déclenchements accidentels pendant l'utilisation du téléphone",
                                    "يمنع التفعيل غير المقصود أثناء استخدام الهاتف",
                                ),
                                fontSize = 11.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = screenOffOnly,
                            enabled = masterEnabled,
                            onCheckedChange = { VolumeShortcutStore.setScreenOffOnly(ctx, it) },
                        )
                    }

                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.25f))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            tr("Max delay between clicks", "Délai max entre les clics", "أقصى مهلة بين الضغطات"),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                        Text(
                            tr(
                                "Slow volume taps or holding volume won't trigger shortcuts",
                                "Les appuis lents ou prolongés ne déclencheront pas de raccourcis",
                                "الضغطات البطيئة أو الضغط المطوّل لن يفعّل الاختصارات",
                            ),
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                        )
                        val delayOptions = listOf(
                            450L to tr("Fast (0.45s)", "Rapide (0,45s)", "سريع (0.45ث)"),
                            700L to tr("Normal (0.7s)", "Normal (0,7s)", "عادي (0.7ث)"),
                            1100L to tr("Relaxed (1.1s)", "Souple (1,1s)", "مريح (1.1ث)"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            delayOptions.forEach { (ms, lbl) ->
                                FilterChip(
                                    selected = maxStepGapMs == ms,
                                    enabled = masterEnabled,
                                    onClick = { VolumeShortcutStore.setMaxStepGapMs(ctx, ms) },
                                    label = { Text(lbl, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.primary.copy(alpha = 0.10f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Timer, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                        Text(
                            tr(
                                "Tip: Start patterns with an inverted click (e.g. ↓ ↑ ↑) so everyday volume changes never collide. Finish within 10s; volume auto-resets.",
                                "Astuce : Commencez vos séquences par un clic inversé (ex. ↓ ↑ ↑) pour éviter tout conflit avec le volume habituel. Terminez en 10s ; le volume se réinitialise.",
                                "نصيحة: ابدأ الأنماط بضغطة معاكسة (مثل ↓ ↑ ↑) حتى لا تتعارض مع تغيير الصوت المعتاد. أنهِ النمط خلال 10 ثوانٍ؛ يعود الصوت تلقائياً.",
                            ),
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            lineHeight = 14.sp,
                        )
                    }
                }
            }

            // Built-in Actions Section
            Text(
                tr("PLAYBACK ACTIONS", "ACTIONS DE LECTURE", "إجراءات التشغيل"),
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.85.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )

            builtIns.forEach { sc ->
                ShortcutRowCard(
                    shortcut = sc,
                    masterEnabled = masterEnabled,
                    onToggle = { on ->
                        val updated = sc.copy(enabled = on)
                        VolumeShortcutStore.upsert(ctx, updated)
                        if (on && sc.pattern.isEmpty()) {
                            editingShortcut = updated
                        }
                    },
                    onConfigure = { editingShortcut = sc },
                    onDelete = null,
                )
            }

            // Specific Playlist Shortcuts Section
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp, start = 4.dp, end = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    tr(
                        "PLAY SPECIFIC PLAYLIST (${playlistShortcuts.size})",
                        "LIRE UNE PLAYLIST SPÉCIFIQUE (${playlistShortcuts.size})",
                        "تشغيل قائمة محددة (${playlistShortcuts.size})",
                    ),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.85.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { isAddingPlaylistShortcut = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        tr("Add Playlist", "Ajouter une playlist", "إضافة قائمة"),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            if (playlistShortcuts.isEmpty()) {
                Surface(
                    onClick = { isAddingPlaylistShortcut = true },
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, tint = colors.primary)
                        Column(Modifier.weight(1f)) {
                            Text(
                                tr("Add a playlist shortcut", "Ajouter un raccourci de playlist", "إضافة اختصار لقائمة تشغيل"),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.5.sp,
                            )
                            Text(
                                tr(
                                    "Assign a custom volume pattern to jump straight into any playlist",
                                    "Associez une séquence de volume pour lancer directement n'importe quelle playlist",
                                    "عيّن نمط أزرار صوت مخصصاً لتشغيل أي قائمة مباشرة",
                                ),
                                fontSize = 11.5.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Default.AddCircleOutline, null, tint = colors.primary)
                    }
                }
            } else {
                playlistShortcuts.forEach { sc ->
                    ShortcutRowCard(
                        shortcut = sc,
                        masterEnabled = masterEnabled,
                        onToggle = { on -> VolumeShortcutStore.upsert(ctx, sc.copy(enabled = on)) },
                        onConfigure = { editingShortcut = sc },
                        onDelete = { VolumeShortcutStore.delete(ctx, sc.id) },
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    // Configure & Record Dialog (for editing an existing shortcut)
    editingShortcut?.let { sc ->
        ShortcutEditorDialog(
            initial = sc,
            allShortcuts = shortcuts,
            playlists = playlists,
            onDismiss = { editingShortcut = null },
            onSave = { saved ->
                VolumeShortcutStore.upsert(ctx, saved)
                editingShortcut = null
                Toast.makeText(
                    ctx,
                    trLang(appLang, "Shortcut saved", "Raccourci enregistré", "تم حفظ الاختصار"),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }

    // Add New Playlist Shortcut Dialog
    if (isAddingPlaylistShortcut) {
        val firstPl = playlists.firstOrNull()
        val draft = VolumeShortcutStore.newPlaylistShortcut(
            playlistId = firstPl?.playlist?.playlistId.orEmpty(),
            playlistTitle = firstPl?.playlist?.title.orEmpty(),
            pattern = emptyList(),
        )
        ShortcutEditorDialog(
            initial = draft,
            allShortcuts = shortcuts,
            playlists = playlists,
            onDismiss = { isAddingPlaylistShortcut = false },
            onSave = { saved ->
                if (saved.playlistId.isNullOrBlank()) {
                    Toast.makeText(
                        ctx,
                        trLang(
                            appLang,
                            "Please select a playlist first",
                            "Veuillez d'abord sélectionner une playlist",
                            "يرجى اختيار قائمة تشغيل أولاً",
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@ShortcutEditorDialog
                }
                VolumeShortcutStore.upsert(ctx, saved)
                isAddingPlaylistShortcut = false
                Toast.makeText(
                    ctx,
                    trLang(
                        appLang,
                        "Playlist shortcut added",
                        "Raccourci de playlist ajouté",
                        "تمت إضافة اختصار القائمة",
                    ),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
    }
}

@Composable
private fun ShortcutRowCard(
    shortcut: VolumeShortcut,
    masterEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onConfigure: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val appLang = LocalAppLanguage.current
    val colors = MaterialTheme.colorScheme
    val active = masterEnabled && shortcut.enabled

    Surface(
        onClick = onConfigure,
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (active) colors.primary.copy(alpha = 0.4f) else colors.outlineVariant.copy(alpha = 0.3f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) colors.primary.copy(alpha = 0.16f) else colors.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = iconForShortcut(shortcut.type),
                        contentDescription = null,
                        tint = if (active) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (shortcut.type == ShortcutActionType.PLAY_PLAYLIST) {
                            shortcut.playlistTitle?.takeIf { it.isNotBlank() }
                                ?: tr("Play Playlist", "Lire la playlist", "تشغيل القائمة")
                        } else {
                            shortcut.type.localizedTitle(appLang)
                        },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitleForShortcut(shortcut, appLang),
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            tr("Delete", "Supprimer", "حذف"),
                            tint = RecordingRed,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Switch(
                    checked = shortcut.enabled,
                    enabled = masterEnabled,
                    onCheckedChange = onToggle,
                )
            }

            // Pattern chips + Record/Edit button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (shortcut.pattern.isEmpty()) {
                        Text(
                            tr("No pattern recorded", "Aucune séquence enregistrée", "لم يتم تسجيل نمط"),
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        shortcut.pattern.forEach { step ->
                            PatternArrowChip(step)
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    onClick = onConfigure,
                    shape = RoundedCornerShape(8.dp),
                    color = colors.primary.copy(alpha = 0.14f),
                ) {
                    Text(
                        tr("Record / Edit", "Enregistrer / Modifier", "تسجيل / تعديل"),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PatternArrowChip(step: VolumeStep, large: Boolean = false) {
    val accent = if (step == VolumeStep.UP) UpAccent else DownAccent
    Surface(
        shape = RoundedCornerShape(if (large) 10.dp else 7.dp),
        color = accent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    ) {
        Text(
            text = step.arrow,
            fontSize = if (large) 18.sp else 12.sp,
            fontWeight = FontWeight.ExtraBold,
            color = accent,
            modifier = Modifier.padding(
                horizontal = if (large) 11.dp else 7.dp,
                vertical = if (large) 5.dp else 2.dp,
            ),
        )
    }
}

@Composable
private fun ShortcutEditorDialog(
    initial: VolumeShortcut,
    allShortcuts: List<VolumeShortcut>,
    playlists: List<PlaylistSummary>,
    onDismiss: () -> Unit,
    onSave: (VolumeShortcut) -> Unit,
) {
    val appLang = LocalAppLanguage.current
    val colors = MaterialTheme.colorScheme
    var pattern by remember(initial.id) { mutableStateOf(initial.pattern) }
    var amountSec by remember(initial.id) { mutableIntStateOf(initial.amountSec) }
    var speedVal by remember(initial.id) { mutableFloatStateOf(initial.speedValue) }
    var selectedPlaylistId by remember(initial.id) { mutableStateOf(initial.playlistId.orEmpty()) }
    var selectedPlaylistTitle by remember(initial.id) { mutableStateOf(initial.playlistTitle.orEmpty()) }

    // Recording pad state
    var isRecording by remember { mutableStateOf(false) }
    var timerStarted by remember { mutableStateOf(false) }
    var remainingMs by remember { mutableLongStateOf(VolumeShortcutStore.MAX_WINDOW_MS) }

    // Keep global recorder bus in sync so MainActivity intercepts hardware Volume Up/Down cleanly
    DisposableEffect(isRecording) {
        VolumeShortcutRecorderBus.isRecording = isRecording
        onDispose { VolumeShortcutRecorderBus.isRecording = false }
    }

    // Collect hardware volume presses while recording
    LaunchedEffect(isRecording) {
        if (!isRecording) return@LaunchedEffect
        VolumeShortcutRecorderBus.events.collect { step ->
            if (!isRecording) return@collect
            if (!timerStarted) {
                timerStarted = true
                remainingMs = VolumeShortcutStore.MAX_WINDOW_MS
            }
            if (pattern.size < 12) {
                pattern = pattern + step
            }
        }
    }

    // 10-second countdown timer that starts on the FIRST volume click
    LaunchedEffect(isRecording, timerStarted) {
        if (!isRecording || !timerStarted) return@LaunchedEffect
        val start = System.currentTimeMillis()
        while (isRecording && timerStarted) {
            val left = (VolumeShortcutStore.MAX_WINDOW_MS - (System.currentTimeMillis() - start)).coerceAtLeast(0L)
            remainingMs = left
            if (left == 0L) {
                isRecording = false
                timerStarted = false
                break
            }
            delay(50L)
        }
    }

    val activeConflict = remember(pattern, allShortcuts, initial.id) {
        if (pattern.isEmpty()) null
        else allShortcuts.firstOrNull {
            it.id != initial.id && it.enabled && it.pattern == pattern
        }
    }
    val disabledConflict = remember(pattern, allShortcuts, initial.id) {
        if (pattern.isEmpty()) null
        else allShortcuts.firstOrNull {
            it.id != initial.id && !it.enabled && it.pattern == pattern
        }
    }

    BackHandler {
        isRecording = false
        onDismiss()
    }

    // In-window modal overlay so MainActivity.dispatchKeyEvent intercepts hardware Volume keys cleanly!
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(onClick = {
                isRecording = false
                onDismiss()
            })
            .padding(horizontal = 20.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {},
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (initial.type == ShortcutActionType.PLAY_PLAYLIST) {
                        tr("Playlist Shortcut", "Raccourci de playlist", "اختصار قائمة تشغيل")
                    } else {
                        initial.type.localizedTitle(appLang)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                // Action-specific configuration controls
                when (initial.type) {
                    ShortcutActionType.SKIP_FORWARD, ShortcutActionType.SKIP_BACKWARD -> {
                        Text(
                            tr("Jump amount (seconds)", "Durée du saut (secondes)", "مقدار القفز (بالثواني)"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(5, 10, 15, 30, 45, 60).forEach { sec ->
                                val secLabel = tr("${sec}s", "${sec}s", "${sec} ث")
                                FilterChip(
                                    selected = amountSec == sec,
                                    onClick = { amountSec = sec },
                                    label = { Text(secLabel, fontSize = 12.sp) },
                                )
                            }
                        }
                    }

                    ShortcutActionType.CHANGE_SPEED -> {
                        Text(
                            tr("Target speed", "Vitesse cible", "السرعة المستهدفة"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurfaceVariant,
                        )
                        val speedOptions = listOf(
                            0f to tr("Cycle", "Alterner", "تبديل"),
                            0.75f to "0.75×",
                            1.0f to "1.0×",
                            1.25f to "1.25×",
                            1.5f to "1.5×",
                            2.0f to "2.0×",
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            speedOptions.forEach { (spd, lbl) ->
                                FilterChip(
                                    selected = kotlin.math.abs(speedVal - spd) < 0.01f,
                                    onClick = { speedVal = spd },
                                    label = { Text(lbl, fontSize = 12.sp) },
                                )
                            }
                        }
                    }

                    ShortcutActionType.PLAY_PLAYLIST -> {
                        Text(
                            tr("Choose playlist", "Choisir une playlist", "اختر قائمة التشغيل"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurfaceVariant,
                        )
                        if (playlists.isEmpty()) {
                            Text(
                                tr(
                                    "No playlists in your library yet.",
                                    "Aucune playlist dans votre bibliothèque pour le moment.",
                                    "لا توجد قوائم تشغيل في مكتبتك بعد.",
                                ),
                                fontSize = 12.sp,
                                color = colors.onSurfaceVariant,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                playlists.forEach { ps ->
                                    val sel = ps.playlist.playlistId == selectedPlaylistId
                                    Surface(
                                        onClick = {
                                            selectedPlaylistId = ps.playlist.playlistId
                                            selectedPlaylistTitle = ps.playlist.title
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (sel) colors.primary.copy(alpha = 0.16f) else colors.surfaceContainerHigh,
                                        border = BorderStroke(
                                            1.dp,
                                            if (sel) colors.primary else colors.outlineVariant.copy(alpha = 0.3f),
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                ps.playlist.title,
                                                fontSize = 13.sp,
                                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (sel) Icon(Icons.Default.Check, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {}
                }

                // Screen-like Recording Pad
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF0A0B10),
                    border = BorderStroke(
                        width = if (isRecording) 1.5.dp else 1.dp,
                        color = if (isRecording) RecordingRed else colors.outlineVariant.copy(alpha = 0.5f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(enabled = !isRecording) {
                            pattern = emptyList()
                            timerStarted = false
                            remainingMs = VolumeShortcutStore.MAX_WINDOW_MS
                            isRecording = true
                        },
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (isRecording) {
                            val secsStr = String.format(java.util.Locale.US, "%.1f", remainingMs / 1000f)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(RecordingRed),
                                )
                                Text(
                                    if (!timerStarted) {
                                        tr("Recording! Start now", "Enregistrement ! Commencez", "جارٍ التسجيل! ابدأ الآن")
                                    } else {
                                        tr(
                                            "Recording! ${secsStr}s left",
                                            "Enregistrement ! ${secsStr}s restantes",
                                            "جارٍ التسجيل! متبقي ${secsStr} ث",
                                        )
                                    },
                                    color = RecordingRed,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }

                            if (timerStarted) {
                                LinearProgressIndicator(
                                    progress = { (remainingMs.toFloat() / VolumeShortcutStore.MAX_WINDOW_MS.toFloat()).coerceIn(0f, 1f) },
                                    color = RecordingRed,
                                    trackColor = Color.White.copy(alpha = 0.1f),
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                                )
                            }
                        } else {
                            Text(
                                if (pattern.isEmpty()) {
                                    tr("Tap this screen to Record", "Appuyez ici pour enregistrer", "اضغط هنا لبدء التسجيل")
                                } else {
                                    tr("Tap this screen to Re-record", "Appuyez ici pour réenregistrer", "اضغط هنا لإعادة التسجيل")
                                },
                                color = colors.primary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            )
                        }

                        // Real-time Recorded Arrows Display
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.04f))
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (pattern.isEmpty()) {
                                Text(
                                    if (isRecording) {
                                        tr(
                                            "Press Volume Up (↑) or Volume Down (↓)…",
                                            "Appuyez sur Volume + (↑) ou Volume - (↓)…",
                                            "اضغط على رفع الصوت (↑) أو خفض الصوت (↓)…",
                                        )
                                    } else {
                                        tr("No pattern yet", "Aucune séquence", "لا يوجد نمط بعد")
                                    },
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.45f),
                                )
                            } else {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    pattern.forEach { step ->
                                        PatternArrowChip(step, large = true)
                                    }
                                }
                            }
                        }

                        if (isRecording) {
                            // Optional on-screen Vol Up / Vol Down buttons + Done / Clear
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { VolumeShortcutRecorderBus.emit(VolumeStep.UP) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        tr("↑ Vol Up", "↑ Vol +", "↑ رفع الصوت"),
                                        fontSize = 11.5.sp,
                                        color = UpAccent,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                OutlinedButton(
                                    onClick = { VolumeShortcutRecorderBus.emit(VolumeStep.DOWN) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        tr("↓ Vol Down", "↓ Vol -", "↓ خفض الصوت"),
                                        fontSize = 11.5.sp,
                                        color = DownAccent,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        pattern = emptyList()
                                        timerStarted = false
                                        remainingMs = VolumeShortcutStore.MAX_WINDOW_MS
                                    },
                                    modifier = Modifier.weight(1f),
                                ) { Text(tr("Clear", "Effacer", "مسح"), fontSize = 12.sp) }
                                Button(
                                    onClick = {
                                        isRecording = false
                                        timerStarted = false
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldOk),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text(tr("Done", "Terminé", "تم"), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            }
                        }
                    }
                }

                if (activeConflict != null) {
                    val conflictName = activeConflict.playlistTitle?.takeIf { it.isNotBlank() }
                        ?: activeConflict.type.localizedTitle(appLang)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = RecordingRed.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, RecordingRed.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            tr(
                                "Pattern already exists on active shortcut: \"$conflictName\". Please record a different pattern.",
                                "Cette séquence est déjà utilisée par le raccourci actif « $conflictName ». Veuillez en enregistrer une autre.",
                                "هذا النمط مستخدم بالفعل في الاختصار المفعّل: «$conflictName». يرجى تسجيل نمط مختلف.",
                            ),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = RecordingRed,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                } else if (disabledConflict != null) {
                    val disName = disabledConflict.playlistTitle?.takeIf { it.isNotBlank() }
                        ?: disabledConflict.type.localizedTitle(appLang)
                    Text(
                        tr(
                            "Note: \"$disName\" is OFF — saving will use this pattern and clear it from the disabled one.",
                            "Note : « $disName » est désactivé — enregistrer utilisera cette séquence et l'effacera du raccourci désactivé.",
                            "ملاحظة: الاختصار «$disName» متوقف — الحفظ سيستخدم هذا النمط ويزيله من الاختصار المتوقف.",
                        ),
                        fontSize = 11.sp,
                        color = UpAccent,
                        lineHeight = 14.sp,
                    )
                } else {
                    Text(
                        tr(
                            "Tip: Starting with an inverted press (like ↓ ↑ ↑ instead of ↑ ↑) avoids accidental volume triggers.",
                            "Astuce : Commencer par un appui inversé (ex. ↓ ↑ ↑ au lieu de ↑ ↑) évite les déclenchements accidentels.",
                            "نصيحة: البدء بضغطة معاكسة (مثل ↓ ↑ ↑ بدلاً من ↑ ↑) يمنع التفعيل غير المقصود.",
                        ),
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                        lineHeight = 14.sp,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            isRecording = false
                            onDismiss()
                        },
                    ) {
                        Text(tr("Cancel", "Annuler", "إلغاء"))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            isRecording = false
                            onSave(
                                initial.copy(
                                    pattern = pattern,
                                    amountSec = amountSec,
                                    speedValue = speedVal,
                                    playlistId = selectedPlaylistId.ifBlank { null },
                                    playlistTitle = selectedPlaylistTitle.ifBlank { null },
                                )
                            )
                        },
                        enabled = pattern.size >= 2 && !isRecording && activeConflict == null,
                    ) {
                        Text(tr("Save", "Enregistrer", "حفظ"), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun iconForShortcut(type: ShortcutActionType): ImageVector = when (type) {
    ShortcutActionType.NEXT -> Icons.Default.SkipNext
    ShortcutActionType.PREVIOUS -> Icons.Default.SkipPrevious
    ShortcutActionType.PLAY_PAUSE -> Icons.Default.PlayArrow
    ShortcutActionType.SKIP_FORWARD -> Icons.Default.Forward10
    ShortcutActionType.SKIP_BACKWARD -> Icons.Default.Replay10
    ShortcutActionType.CHANGE_SPEED -> Icons.Default.Speed
    ShortcutActionType.TOGGLE_SHUFFLE -> Icons.Default.Shuffle
    ShortcutActionType.TOGGLE_LOOP -> Icons.Default.Repeat
    ShortcutActionType.PLAY_PLAYLIST -> Icons.AutoMirrored.Filled.PlaylistPlay
}

private fun subtitleForShortcut(sc: VolumeShortcut, lang: AppLanguage): String = when (sc.type) {
    ShortcutActionType.SKIP_FORWARD -> trLang(lang, "Jump forward +${sc.amountSec}s", "Avancer de +${sc.amountSec}s", "تقديم +${sc.amountSec} ث")
    ShortcutActionType.SKIP_BACKWARD -> trLang(lang, "Go back -${sc.amountSec}s", "Reculer de -${sc.amountSec}s", "إرجاع -${sc.amountSec} ث")
    ShortcutActionType.CHANGE_SPEED -> if (sc.speedValue > 0.1f) {
        trLang(lang, "Set speed to ${sc.speedValue}×", "Régler la vitesse sur ${sc.speedValue}×", "ضبط السرعة على ${sc.speedValue}×")
    } else {
        trLang(lang, "Cycle playback speeds", "Alterner les vitesses de lecture", "التبديل بين سرعات التشغيل")
    }
    ShortcutActionType.PLAY_PLAYLIST -> trLang(lang, "Play this playlist immediately", "Lancer cette playlist immédiatement", "تشغيل هذه القائمة فوراً")
    else -> sc.type.localizedDescription(lang)
}
