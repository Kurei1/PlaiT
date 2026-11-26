package kurei.plait.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kurei.plait.app.domain.share.BackupCounts
import kurei.plait.app.domain.share.BackupSelection
import kurei.plait.app.domain.share.FullBackup
import kurei.plait.app.domain.share.ParsedBackup
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ImportExportScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = onBack)

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Export, 1 = Import
    var counts by remember { mutableStateOf(BackupCounts()) }
    LaunchedEffect(Unit) {
        counts = vm.getBackupCounts()
    }

    // Export state
    var expSel by remember { mutableStateOf(BackupSelection()) }
    var pendingExportJson by remember { mutableStateOf<String?>(null) }
    var isExporting by remember { mutableStateOf(false) }

    val saveDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val json = pendingExportJson
        pendingExportJson = null
        if (uri == null || json == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }.onSuccess {
            Toast.makeText(ctx, "Backup exported successfully", Toast.LENGTH_LONG).show()
        }.onFailure { err ->
            Toast.makeText(ctx, err.message ?: "Failed to save file", Toast.LENGTH_LONG).show()
        }
    }

    // Import state
    var loadedFileName by remember { mutableStateOf<String?>(null) }
    var parsedBackup by remember { mutableStateOf<ParsedBackup?>(null) }
    var parseError by remember { mutableStateOf<String?>(null) }
    var impSel by remember { mutableStateOf(BackupSelection()) }
    var isImporting by remember { mutableStateOf(false) }
    var importResultBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun loadBackupText(raw: String, sourceLabel: String) {
        parseError = null
        importResultBanner = null
        runCatching { FullBackup.parse(raw) }
            .onSuccess { parsed ->
                parsedBackup = parsed
                loadedFileName = sourceLabel
                impSel = BackupSelection(
                    playlists = parsed.playlists.isNotEmpty(),
                    presets = parsed.totalPresetCount > 0,
                    favourites = parsed.favouriteTrackCount > 0,
                    following = parsed.following.isNotEmpty(),
                    keyframesAndBlurs = parsed.keyframeCount > 0,
                )
            }
            .onFailure { err ->
                parsedBackup = null
                loadedFileName = null
                parseError = err.message ?: "Unable to read backup file."
            }
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        var name = "backup.json"
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) name = c.getString(idx) ?: name
        }
        val text = runCatching {
            ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            parseError = "Could not read selected file."
        } else {
            loadBackupText(text, name)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.onBackground)
            }
            Column {
                Text("Import / Export", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Choose exactly what to back up or restore",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        // Two-tab Segmented Switcher (Export / Import)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Export" to Icons.Default.FileUpload, "Import" to Icons.Default.FileDownload).forEachIndexed { idx, (label, icon) ->
                    val selected = activeTab == idx
                    Surface(
                        onClick = { activeTab = idx },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) colors.primary else colors.surfaceContainer,
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                label,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.5.sp,
                                color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (activeTab == 0) {
            // ================= EXPORT TAB =================
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "INCLUDE IN BACKUP",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        if (expSel.playlists && expSel.presets && expSel.favourites && expSel.following && expSel.keyframesAndBlurs) "Clear all" else "Select all",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.primary,
                        modifier = Modifier.clickable {
                            val allOn = expSel.playlists && expSel.presets && expSel.favourites && expSel.following && expSel.keyframesAndBlurs
                            expSel = if (allOn) {
                                BackupSelection(false, false, false, false, false)
                            } else {
                                BackupSelection(true, true, true, true, true)
                            }
                        }.padding(4.dp),
                    )
                }

                BackupToggleCard(
                    icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                    title = "Playlists",
                    subtitle = "All playlists and their tracks",
                    countLabel = "${counts.playlists}",
                    checked = expSel.playlists,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(playlists = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.Tune,
                    title = "Presets",
                    subtitle = "Custom playlist orders & hidden tracks",
                    countLabel = "${counts.presets}",
                    checked = expSel.presets,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(presets = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.Favorite,
                    title = "Favorites",
                    subtitle = "Your liked / favourite tracks",
                    countLabel = "${counts.favourites}",
                    checked = expSel.favourites,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(favourites = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.PersonAdd,
                    title = "Following",
                    subtitle = "Followed creators & channels",
                    countLabel = "${counts.following}",
                    checked = expSel.following,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(following = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.AutoFixHigh,
                    title = "Keyframes & Blurs",
                    subtitle = "Start/stop fades & thumbnail blur flags",
                    countLabel = "${counts.keyframesAndBlurs}",
                    checked = expSel.keyframesAndBlurs,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(keyframesAndBlurs = it) },
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (!expSel.anySelected || isExporting) return@OutlinedButton
                        isExporting = true
                        vm.exportSelectiveBackup(expSel) { json, err ->
                            isExporting = false
                            if (json != null) {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("PlaiT Backup", json))
                                Toast.makeText(ctx, "Backup JSON copied to clipboard", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(ctx, err ?: "Export failed", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    enabled = expSel.anySelected && !isExporting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy", fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = {
                        if (!expSel.anySelected || isExporting) return@Button
                        isExporting = true
                        vm.exportSelectiveBackup(expSel) { json, err ->
                            isExporting = false
                            if (json != null) {
                                pendingExportJson = json
                                val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                                saveDocLauncher.launch("plait_backup_$stamp.json")
                            } else {
                                Toast.makeText(ctx, err ?: "Export failed", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    enabled = expSel.anySelected && !isExporting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(color = colors.onPrimary, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(Icons.Default.FileUpload, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Export Selected", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            // ================= IMPORT TAB =================
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // File / Clipboard picker buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { openDocLauncher.launch(arrayOf("application/json", "text/*", "*/*")) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Choose File", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                            if (txt.isBlank()) {
                                parseError = "Clipboard is empty."
                            } else {
                                loadBackupText(txt, "Clipboard JSON")
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(46.dp),
                    ) {
                        Icon(Icons.Default.ContentPaste, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste", fontWeight = FontWeight.SemiBold)
                    }
                }

                parseError?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(err, color = colors.onErrorContainer, fontSize = 12.5.sp, modifier = Modifier.padding(12.dp))
                    }
                }

                importResultBanner?.let { (msg, ok) ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (ok) colors.primary.copy(alpha = 0.14f) else colors.errorContainer,
                        border = if (ok) BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)) else null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(12.dp),
                        ) {
                            Icon(
                                if (ok) Icons.Default.CheckCircle else Icons.Default.Error,
                                contentDescription = null,
                                tint = if (ok) colors.primary else colors.error,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(msg, fontSize = 12.5.sp, color = colors.onSurface)
                        }
                    }
                }

                val parsed = parsedBackup
                if (parsed == null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("Select a PlaiT backup or shared playlist file", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                "After loading a file, you can toggle individual sections (Playlists, Presets, Favorites, Following, Keyframes) ON or OFF before importing.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    // Loaded file header
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.primary.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Description, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                Column {
                                    Text(
                                        loadedFileName ?: "Backup loaded",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (parsed.isLegacySinglePlaylist) "Single shared playlist file" else "PlaiT full backup file",
                                        fontSize = 11.sp,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    parsedBackup = null
                                    loadedFileName = null
                                    importResultBanner = null
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.Close, "Clear file", modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    Text(
                        "CHOOSE WHAT TO IMPORT",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                    )

                    val hasPlaylists = parsed.playlists.isNotEmpty()
                    val hasPresets = parsed.totalPresetCount > 0
                    val hasFavs = parsed.favouriteTrackCount > 0
                    val hasFollowing = parsed.following.isNotEmpty()
                    val hasKfs = parsed.keyframeCount > 0

                    BackupToggleCard(
                        icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                        title = "Playlists",
                        subtitle = if (hasPlaylists) "${parsed.playlists.sumOf { it.tracks.size }} tracks across ${parsed.playlists.size} playlist(s)" else "Not included in this file",
                        countLabel = "${parsed.playlists.size}",
                        checked = impSel.playlists && hasPlaylists,
                        enabled = hasPlaylists,
                        onCheckedChange = { impSel = impSel.copy(playlists = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.Tune,
                        title = "Presets",
                        subtitle = if (hasPresets) "Custom orders & hidden tracks" else "Not included in this file",
                        countLabel = "${parsed.totalPresetCount}",
                        checked = impSel.presets && hasPresets,
                        enabled = hasPresets,
                        onCheckedChange = { impSel = impSel.copy(presets = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.Favorite,
                        title = "Favorites",
                        subtitle = if (hasFavs) "Merge into your Favourites" else "Not included in this file",
                        countLabel = "${parsed.favouriteTrackCount}",
                        checked = impSel.favourites && hasFavs,
                        enabled = hasFavs,
                        onCheckedChange = { impSel = impSel.copy(favourites = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.PersonAdd,
                        title = "Following",
                        subtitle = if (hasFollowing) "Merge followed creators" else "Not included in this file",
                        countLabel = "${parsed.following.size}",
                        checked = impSel.following && hasFollowing,
                        enabled = hasFollowing,
                        onCheckedChange = { impSel = impSel.copy(following = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.AutoFixHigh,
                        title = "Keyframes & Blurs",
                        subtitle = if (hasKfs) "Start/stop fades & blur flags" else "Not included in this file",
                        countLabel = "${parsed.keyframeCount}",
                        checked = impSel.keyframesAndBlurs && hasKfs,
                        enabled = hasKfs,
                        onCheckedChange = { impSel = impSel.copy(keyframesAndBlurs = it) },
                    )
                }
            }

            if (parsedBackup != null) {
                Spacer(Modifier.height(12.dp))
                val parsed = parsedBackup!!
                val effectiveSelection = BackupSelection(
                    playlists = impSel.playlists && parsed.playlists.isNotEmpty(),
                    presets = impSel.presets && parsed.totalPresetCount > 0,
                    favourites = impSel.favourites && parsed.favouriteTrackCount > 0,
                    following = impSel.following && parsed.following.isNotEmpty(),
                    keyframesAndBlurs = impSel.keyframesAndBlurs && parsed.keyframeCount > 0,
                )
                Button(
                    onClick = {
                        if (!effectiveSelection.anySelected || isImporting) return@Button
                        isImporting = true
                        vm.importSelectiveBackup(parsed, effectiveSelection) { msg, ok ->
                            isImporting = false
                            importResultBanner = msg to ok
                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                    enabled = effectiveSelection.anySelected && !isImporting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    if (isImporting) {
                        CircularProgressIndicator(color = colors.onPrimary, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(Icons.Default.FileDownload, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Import Selected", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupToggleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    countLabel: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (checked && enabled) colors.primary.copy(alpha = 0.4f) else colors.outlineVariant.copy(alpha = 0.3f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.48f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (checked && enabled) colors.primary.copy(alpha = 0.16f) else colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (checked && enabled) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = colors.onSurface)
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = colors.surfaceContainerHighest,
                    ) {
                        Text(
                            countLabel,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                        )
                    }
                }
                Text(subtitle, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            }
            Switch(
                checked = checked,
                onCheckedChange = if (enabled) onCheckedChange else null,
                enabled = enabled,
            )
        }
    }
}
