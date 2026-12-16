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
    val appLang = LocalAppLanguage.current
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
            Toast.makeText(
                ctx,
                trLang(
                    appLang,
                    "Backup exported successfully",
                    "Sauvegarde exportée avec succès",
                    "تم تصدير النسخة الاحتياطية بنجاح",
                ),
                Toast.LENGTH_LONG,
            ).show()
        }.onFailure { err ->
            Toast.makeText(
                ctx,
                err.message ?: trLang(
                    appLang,
                    "Failed to save file",
                    "Échec de l'enregistrement du fichier",
                    "فشل حفظ الملف",
                ),
                Toast.LENGTH_LONG,
            ).show()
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
                parseError = err.message ?: trLang(
                    appLang,
                    "Unable to read backup file.",
                    "Impossible de lire le fichier de sauvegarde.",
                    "تعذّرت قراءة ملف النسخة الاحتياطية.",
                )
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
            parseError = trLang(
                appLang,
                "Could not read selected file.",
                "Impossible de lire le fichier sélectionné.",
                "تعذّرت قراءة الملف المحدد.",
            )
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
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = tr("Back", "Retour", "رجوع"),
                    tint = colors.onBackground,
                )
            }
            Column {
                Text(
                    tr("Import / Export", "Importer / Exporter", "استيراد / تصدير"),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    tr(
                        "Choose exactly what to back up or restore",
                        "Choisissez exactement quoi sauvegarder ou restaurer",
                        "اختر بدقة ما تريد نسخه احتياطياً أو استعادته",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        // Two-tab Segmented Switcher (Export / Import)
        val tabItems = listOf(
            tr("Export", "Exporter", "تصدير") to Icons.Default.FileUpload,
            tr("Import", "Importer", "استيراد") to Icons.Default.FileDownload,
        )
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                tabItems.forEachIndexed { idx, (label, icon) ->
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
                        tr("INCLUDE IN BACKUP", "INCLURE DANS LA SAUVEGARDE", "تضمين في النسخة الاحتياطية"),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        if (expSel.playlists && expSel.presets && expSel.favourites && expSel.following && expSel.keyframesAndBlurs) {
                            tr("Clear all", "Tout désélectionner", "إلغاء تحديد الكل")
                        } else {
                            tr("Select all", "Tout sélectionner", "تحديد الكل")
                        },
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
                    title = tr("Playlists", "Playlists", "قوائم التشغيل"),
                    subtitle = tr("All playlists and their tracks", "Toutes les playlists et leurs pistes", "جميع قوائم التشغيل ومقاطعها"),
                    countLabel = "${counts.playlists}",
                    checked = expSel.playlists,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(playlists = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.Tune,
                    title = tr("Presets", "Préréglages", "الإعدادات المسبقة"),
                    subtitle = tr("Custom playlist orders & hidden tracks", "Ordres personnalisés et pistes masquées", "الترتيب المخصص للقوائم والمقاطع المخفية"),
                    countLabel = "${counts.presets}",
                    checked = expSel.presets,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(presets = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.Favorite,
                    title = tr("Favorites", "Favoris", "المفضلة"),
                    subtitle = tr("Your liked / favourite tracks", "Vos pistes aimées / favorites", "مقاطعك المفضلة والتي أعجبتك"),
                    countLabel = "${counts.favourites}",
                    checked = expSel.favourites,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(favourites = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.PersonAdd,
                    title = tr("Following", "Abonnements", "المتابَعون"),
                    subtitle = tr("Followed creators & channels", "Créateurs et chaînes suivis", "صنّاع المحتوى والقنوات المتابَعة"),
                    countLabel = "${counts.following}",
                    checked = expSel.following,
                    enabled = true,
                    onCheckedChange = { expSel = expSel.copy(following = it) },
                )
                BackupToggleCard(
                    icon = Icons.Default.AutoFixHigh,
                    title = tr("Keyframes & Blurs", "Repères & Flous", "نقاط التلاشي والتمويه"),
                    subtitle = tr("Start/stop fades & thumbnail blur flags", "Fondus début/fin et options de flou des miniatures", "تلاشي البداية/النهاية وإعدادات تمويه الصور"),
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
                                cm.setPrimaryClip(
                                    ClipData.newPlainText(
                                        trLang(appLang, "PlaiT Backup", "Sauvegarde PlaiT", "نسخة PlaiT الاحتياطية"),
                                        json,
                                    )
                                )
                                Toast.makeText(
                                    ctx,
                                    trLang(
                                        appLang,
                                        "Backup JSON copied to clipboard",
                                        "JSON de sauvegarde copié dans le presse-papiers",
                                        "تم نسخ بيانات النسخة الاحتياطية إلى الحافظة",
                                    ),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                Toast.makeText(
                                    ctx,
                                    err ?: trLang(appLang, "Export failed", "Échec de l'exportation", "فشل التصدير"),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    },
                    enabled = expSel.anySelected && !isExporting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Copy", "Copier", "نسخ"), fontWeight = FontWeight.SemiBold)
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
                                Toast.makeText(
                                    ctx,
                                    err ?: trLang(appLang, "Export failed", "Échec de l'exportation", "فشل التصدير"),
                                    Toast.LENGTH_LONG,
                                ).show()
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
                        Text(tr("Export Selected", "Exporter la sélection", "تصدير المحدد"), fontWeight = FontWeight.Bold)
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
                        Text(tr("Choose File", "Choisir un fichier", "اختيار ملف"), fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                            if (txt.isBlank()) {
                                parseError = trLang(
                                    appLang,
                                    "Clipboard is empty.",
                                    "Le presse-papiers est vide.",
                                    "الحافظة فارغة.",
                                )
                            } else {
                                loadBackupText(
                                    txt,
                                    trLang(appLang, "Clipboard JSON", "JSON du presse-papiers", "بيانات من الحافظة"),
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(46.dp),
                    ) {
                        Icon(Icons.Default.ContentPaste, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Paste", "Coller", "لصق"), fontWeight = FontWeight.SemiBold)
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
                            Text(
                                tr(
                                    "Select a PlaiT backup or shared playlist file",
                                    "Sélectionnez une sauvegarde PlaiT ou une playlist partagée",
                                    "اختر ملف نسخة احتياطية أو قائمة تشغيل مشتركة لـ PlaiT",
                                ),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                            Text(
                                tr(
                                    "After loading a file, you can toggle individual sections (Playlists, Presets, Favorites, Following, Keyframes) ON or OFF before importing.",
                                    "Après avoir chargé un fichier, vous pourrez activer ou désactiver chaque section (Playlists, Préréglages, Favoris, Abonnements, Repères) avant l'importation.",
                                    "بعد تحميل الملف، يمكنك تفعيل أو إيقاف كل قسم على حدة (قوائم التشغيل، الإعدادات المسبقة، المفضلة، المتابَعون، نقاط التلاشي) قبل الاستيراد.",
                                ),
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
                                        loadedFileName ?: tr("Backup loaded", "Sauvegarde chargée", "تم تحميل النسخة الاحتياطية"),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (parsed.isLegacySinglePlaylist) {
                                            tr(
                                                "Single shared playlist file",
                                                "Fichier d'une seule playlist partagée",
                                                "ملف قائمة تشغيل مشتركة واحدة",
                                            )
                                        } else {
                                            tr(
                                                "PlaiT full backup file",
                                                "Fichier de sauvegarde complète PlaiT",
                                                "ملف نسخة احتياطية كاملة لـ PlaiT",
                                            )
                                        },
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
                                Icon(
                                    Icons.Default.Close,
                                    tr("Clear file", "Effacer le fichier", "إزالة الملف"),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    Text(
                        tr("CHOOSE WHAT TO IMPORT", "CHOISIR QUOI IMPORTER", "اختر ما تريد استيراده"),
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
                    val notIncluded = tr("Not included in this file", "Non inclus dans ce fichier", "غير متضمن في هذا الملف")
                    val totalTracks = parsed.playlists.sumOf { it.tracks.size }
                    val plCount = parsed.playlists.size

                    BackupToggleCard(
                        icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                        title = tr("Playlists", "Playlists", "قوائم التشغيل"),
                        subtitle = if (hasPlaylists) {
                            tr(
                                "$totalTracks tracks across $plCount playlist(s)",
                                "$totalTracks pistes dans $plCount playlist(s)",
                                "$totalTracks مقطعاً عبر $plCount قائمة تشغيل",
                            )
                        } else notIncluded,
                        countLabel = "$plCount",
                        checked = impSel.playlists && hasPlaylists,
                        enabled = hasPlaylists,
                        onCheckedChange = { impSel = impSel.copy(playlists = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.Tune,
                        title = tr("Presets", "Préréglages", "الإعدادات المسبقة"),
                        subtitle = if (hasPresets) {
                            tr("Custom orders & hidden tracks", "Ordres personnalisés et pistes masquées", "الترتيب المخصص والمقاطع المخفية")
                        } else notIncluded,
                        countLabel = "${parsed.totalPresetCount}",
                        checked = impSel.presets && hasPresets,
                        enabled = hasPresets,
                        onCheckedChange = { impSel = impSel.copy(presets = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.Favorite,
                        title = tr("Favorites", "Favoris", "المفضلة"),
                        subtitle = if (hasFavs) {
                            tr("Merge into your Favourites", "Fusionner avec vos Favoris", "دمج مع مقاطعك المفضلة")
                        } else notIncluded,
                        countLabel = "${parsed.favouriteTrackCount}",
                        checked = impSel.favourites && hasFavs,
                        enabled = hasFavs,
                        onCheckedChange = { impSel = impSel.copy(favourites = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.PersonAdd,
                        title = tr("Following", "Abonnements", "المتابَعون"),
                        subtitle = if (hasFollowing) {
                            tr("Merge followed creators", "Fusionner les créateurs suivis", "دمج صنّاع المحتوى المتابَعين")
                        } else notIncluded,
                        countLabel = "${parsed.following.size}",
                        checked = impSel.following && hasFollowing,
                        enabled = hasFollowing,
                        onCheckedChange = { impSel = impSel.copy(following = it) },
                    )
                    BackupToggleCard(
                        icon = Icons.Default.AutoFixHigh,
                        title = tr("Keyframes & Blurs", "Repères & Flous", "نقاط التلاشي والتمويه"),
                        subtitle = if (hasKfs) {
                            tr("Start/stop fades & blur flags", "Fondus début/fin et options de flou", "تلاشي البداية/النهاية وإعدادات التمويه")
                        } else notIncluded,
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
                        Text(tr("Import Selected", "Importer la sélection", "استيراد المحدد"), fontWeight = FontWeight.Bold)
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
