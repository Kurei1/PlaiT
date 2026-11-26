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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.onBackground)
                }
                Column {
                    Text("Volume Shortcuts", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "Control playback with custom volume button patterns",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = {
                    VolumeShortcutStore.resetDefaults(ctx)
                    Toast.makeText(ctx, "Shortcuts reset to defaults", Toast.LENGTH_SHORT).show()
                },
            ) {
                Icon(Icons.Default.RestartAlt, contentDescription = "Reset defaults", tint = colors.onSurfaceVariant)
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
                            Text("Enable Volume Shortcuts", fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                            Text(
                                "Volume automatically resets to its initial level when a shortcut triggers",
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
                            Text("Only when screen is off", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                            Text(
                                "Prevents accidental triggers while using your phone",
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
                        Text("Max delay between clicks", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(
                            "Slow volume taps or holding volume won't trigger shortcuts",
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(450L to "Fast (0.45s)", 700L to "Normal (0.7s)", 1100L to "Relaxed (1.1s)").forEach { (ms, lbl) ->
                                FilterChip(
                                    selected = maxStepGapMs == ms,
                                    enabled = masterEnabled,
                                    onClick = { VolumeShortcutStore.setMaxStepGapMs(ctx, ms) },
                                    label = { Text(lbl, fontSize = 11.sp) },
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
                            "Tip: Start patterns with an inverted click (e.g. ↓ ↑ ↑) so everyday volume changes never collide. Finish within 10s; volume auto-resets.",
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            lineHeight = 14.sp,
                        )
                    }
                }
            }

            // Built-in Actions Section
            Text(
                "PLAYBACK ACTIONS",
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
                    "PLAY SPECIFIC PLAYLIST (${playlistShortcuts.size})",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.85.sp,
                    color = colors.onSurfaceVariant,
                )
                TextButton(
                    onClick = { isAddingPlaylistShortcut = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Playlist", fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
                            Text("Add a playlist shortcut", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                            Text(
                                "Assign a custom volume pattern to jump straight into any playlist",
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
                Toast.makeText(ctx, "Shortcut saved", Toast.LENGTH_SHORT).show()
            },
        )
    }

    // Add New Playlist Shortcut Dialog
    if (isAddingPlaylistShortcut) {
        val firstPl = playlists.firstOrNull()
        val draft = VolumeShortcutStore.newPlaylistShortcut(
            playlistId = firstPl?.playlist?.playlistId.orEmpty(),
            playlistTitle = firstPl?.playlist?.title ?: "Select a playlist",
            pattern = emptyList(),
        )
        ShortcutEditorDialog(
            initial = draft,
            allShortcuts = shortcuts,
            playlists = playlists,
            onDismiss = { isAddingPlaylistShortcut = false },
            onSave = { saved ->
                if (saved.playlistId.isNullOrBlank()) {
                    Toast.makeText(ctx, "Please select a playlist first", Toast.LENGTH_SHORT).show()
                    return@ShortcutEditorDialog
                }
                VolumeShortcutStore.upsert(ctx, saved)
                isAddingPlaylistShortcut = false
                Toast.makeText(ctx, "Playlist shortcut added", Toast.LENGTH_SHORT).show()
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
                            shortcut.playlistTitle?.takeIf { it.isNotBlank() } ?: "Play Playlist"
                        } else {
                            shortcut.type.title
                        },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitleForShortcut(shortcut),
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.DeleteOutline, "Delete", tint = RecordingRed, modifier = Modifier.size(18.dp))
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
                        Text("No pattern recorded", fontSize = 11.sp, color = colors.onSurfaceVariant)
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
                        "Record / Edit",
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
                    if (initial.type == ShortcutActionType.PLAY_PLAYLIST) "Playlist Shortcut"
                    else initial.type.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                // Action-specific configuration controls
                when (initial.type) {
                    ShortcutActionType.SKIP_FORWARD, ShortcutActionType.SKIP_BACKWARD -> {
                        Text("Jump amount (seconds)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(5, 10, 15, 30, 45, 60).forEach { sec ->
                                FilterChip(
                                    selected = amountSec == sec,
                                    onClick = { amountSec = sec },
                                    label = { Text("${sec}s", fontSize = 12.sp) },
                                )
                            }
                        }
                    }

                    ShortcutActionType.CHANGE_SPEED -> {
                        Text("Target speed", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(0f to "Cycle", 0.75f to "0.75×", 1.0f to "1.0×", 1.25f to "1.25×", 1.5f to "1.5×", 2.0f to "2.0×").forEach { (spd, lbl) ->
                                FilterChip(
                                    selected = kotlin.math.abs(speedVal - spd) < 0.01f,
                                    onClick = { speedVal = spd },
                                    label = { Text(lbl, fontSize = 12.sp) },
                                )
                            }
                        }
                    }

                    ShortcutActionType.PLAY_PLAYLIST -> {
                        Text("Choose playlist", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                        if (playlists.isEmpty()) {
                            Text("No playlists in your library yet.", fontSize = 12.sp, color = colors.onSurfaceVariant)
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
                                    if (!timerStarted) "Recording! Start now"
                                    else String.format(java.util.Locale.US, "Recording! %.1fs left", remainingMs / 1000f),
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
                                if (pattern.isEmpty()) "Tap this screen to Record" else "Tap this screen to Re-record",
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
                                    if (isRecording) "Press Volume Up (↑) or Volume Down (↓)…"
                                    else "No pattern yet",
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
                                    Text("↑ Vol Up", fontSize = 11.5.sp, color = UpAccent, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = { VolumeShortcutRecorderBus.emit(VolumeStep.DOWN) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("↓ Vol Down", fontSize = 11.5.sp, color = DownAccent, fontWeight = FontWeight.Bold)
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
                                ) { Text("Clear", fontSize = 12.sp) }
                                Button(
                                    onClick = {
                                        isRecording = false
                                        timerStarted = false
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldOk),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text("Done", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            }
                        }
                    }
                }

                if (activeConflict != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = RecordingRed.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, RecordingRed.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Pattern already exists on active shortcut: \"${activeConflict.playlistTitle ?: activeConflict.type.title}\". Please record a different pattern.",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = RecordingRed,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                } else if (disabledConflict != null) {
                    Text(
                        "Note: \"${disabledConflict.playlistTitle ?: disabledConflict.type.title}\" is OFF — saving will use this pattern and clear it from the disabled one.",
                        fontSize = 11.sp,
                        color = UpAccent,
                        lineHeight = 14.sp,
                    )
                } else {
                    Text(
                        "Tip: Starting with an inverted press (like ↓ ↑ ↑ instead of ↑ ↑) avoids accidental volume triggers.",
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
                        Text("Cancel")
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
                        Text("Save", fontWeight = FontWeight.Bold)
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

private fun subtitleForShortcut(sc: VolumeShortcut): String = when (sc.type) {
    ShortcutActionType.SKIP_FORWARD -> "Jump forward +${sc.amountSec}s"
    ShortcutActionType.SKIP_BACKWARD -> "Go back -${sc.amountSec}s"
    ShortcutActionType.CHANGE_SPEED -> if (sc.speedValue > 0.1f) "Set speed to ${sc.speedValue}×" else "Cycle playback speeds"
    ShortcutActionType.PLAY_PLAYLIST -> "Play this playlist immediately"
    else -> sc.type.description
}
