package kurei.plait.app.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.data.remote.PlaitUpdateManager
import kurei.plait.app.data.remote.RemoteNotificationItem
import kurei.plait.app.data.remote.UpdateDownloadState
import kurei.plait.app.ui.LocalAppLanguage
import kurei.plait.app.ui.resolvedLanguage
import kurei.plait.app.ui.tr
import kurei.plait.app.ui.trLang
import java.text.SimpleDateFormat
import java.util.*

val NeonCyan = Color(0xFF38BDF8)
val NeonRed = Color(0xFFFF3366)
val NeonGreen = Color(0xFF00E676)
val NeonAmber = Color(0xFFFFAB00)

@Composable
fun NotificationsDialog(
    notifications: List<RemoteNotificationItem>,
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    onDeleteNotification: (String) -> Unit,
    onClearAll: () -> Unit,
    onNotificationClick: ((RemoteNotificationItem) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.82f),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isMuted) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                            contentDescription = tr("Notifications", "Notifications", "الإشعارات"),
                            tint = if (isMuted) MaterialTheme.colorScheme.onSurfaceVariant else NeonCyan,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = tr("Notifications", "Notifications", "الإشعارات"),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Mute / Unmute Toggle Button
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = if (isMuted) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                                contentDescription = if (isMuted) {
                                    tr("Unmute", "Réactiver le son", "إلغاء الكتم")
                                } else {
                                    tr("Mute", "Couper le son", "كتم")
                                },
                                tint = if (isMuted) NeonRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        // Close Button
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = tr("Close", "Fermer", "إغلاق"),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Subtitle / Clear All Action
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isMuted) {
                            tr("Toast alerts are muted", "Les alertes Toast sont désactivées", "تم كتم التنبيهات المنبثقة")
                        } else {
                            tr(
                                "Alerts active for new announcements",
                                "Alertes actives pour les annonces",
                                "التنبيهات مفعلة للإعلانات الجديدة",
                            )
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )

                    if (notifications.isNotEmpty()) {
                        Text(
                            text = tr("Clear All", "Tout effacer", "مسح الكل"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = NeonRed,
                            modifier = Modifier.clickable { onClearAll() },
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                Spacer(modifier = Modifier.height(12.dp))

                // Notifications List
                if (notifications.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Outlined.Notifications,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.size(48.dp),
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = tr(
                                    "No notifications yet",
                                    "Aucune notification pour le moment",
                                    "لا توجد إشعارات حتى الآن",
                                ),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(notifications, key = { it.id }) { item ->
                            NotificationCard(
                                item = item,
                                onDelete = { onDeleteNotification(item.id) },
                                onCardClick = { onNotificationClick?.invoke(item) },
                                onActionClick = { url ->
                                    if (url.isNotBlank()) {
                                        try {
                                            val targetUrl = url.trim()
                                            val validUrl = if (!targetUrl.startsWith("http://", ignoreCase = true) && !targetUrl.startsWith("https://", ignoreCase = true)) {
                                                "https://$targetUrl"
                                            } else targetUrl
                                            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(validUrl)).apply {
                                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                            }
                                            context.startActivity(browserIntent)
                                        } catch (_: Exception) {}
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NotificationCard(
    item: RemoteNotificationItem,
    onDelete: () -> Unit,
    onCardClick: (() -> Unit)? = null,
    onActionClick: (String) -> Unit,
) {
    Surface(
        onClick = { onCardClick?.invoke() },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
    ) {
        val appLang = LocalAppLanguage.current
        val displayTitle = item.localizedTitle(appLang)
        val displayMessage = item.localizedMessage(appLang)
        val displayActionLabel = item.localizedActionLabel(appLang)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            // Top Row: Title (left) & Delete button (right)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = displayTitle,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = tr("Delete", "Supprimer", "حذف"),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Message text
            if (displayMessage.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = displayMessage,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    lineHeight = 17.sp,
                )
            }

            // Bottom Row: Action button (left) and Date in bottom-right corner
            Spacer(modifier = Modifier.height(10.dp))
            val ctx = LocalContext.current
            val scope = rememberCoroutineScope()
            val updateState by PlaitUpdateManager.state.collectAsState()
            val isUpdateNotif = item.actionType.equals("UPDATE", ignoreCase = true)

            if (isUpdateNotif) {
                val currentVer = remember { PlaitUpdateManager.getCurrentAppVersion(ctx) }
                val targetVer = remember(item.version, item.title, item.actionUrl) {
                    PlaitUpdateManager.extractTargetVersion(item.version, item.title, item.actionUrl)
                }
                val needsUpdate = targetVer.isBlank() || PlaitUpdateManager.isNewerVersion(targetVer, currentVer)
                val cachedApk = remember(targetVer, updateState) {
                    if (needsUpdate) PlaitUpdateManager.findCachedApk(ctx, targetVer) else null
                }
                val isResolving = (updateState as? UpdateDownloadState.Resolving)?.notifId == item.id
                val dlState = (updateState as? UpdateDownloadState.Downloading)?.takeIf { it.notifId == item.id }
                val readyState = (updateState as? UpdateDownloadState.ReadyToInstall)?.takeIf { it.notifId == item.id }
                val errState = (updateState as? UpdateDownloadState.Error)?.takeIf { it.notifId == item.id }

                if (dlState != null) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = tr(
                                    "Downloading ${dlState.percentage}% · ${dlState.formattedDownloaded} / ${dlState.formattedTotal}",
                                    "Téléchargement ${dlState.percentage}% · ${dlState.formattedDownloaded} / ${dlState.formattedTotal}",
                                    "جارٍ التحميل ${dlState.percentage}% · ${dlState.formattedDownloaded} / ${dlState.formattedTotal}",
                                ),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = NeonGreen,
                            )
                            Text(
                                text = tr("Cancel", "Annuler", "إلغاء"),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = NeonRed,
                                modifier = Modifier.clickable { PlaitUpdateManager.cancelDownload() },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { dlState.progressFraction },
                            modifier = Modifier.fillMaxWidth().height(5.dp),
                            color = NeonGreen,
                            trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                } else if (errState != null) {
                    Text(
                        text = errState.message,
                        fontSize = 11.5.sp,
                        color = NeonRed,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    when {
                        !needsUpdate -> {
                            // Already on this version or newer -> View Release Page
                            val releaseUrl = item.actionUrl.ifBlank { "https://github.com/Kurei1/PlaiT/releases" }
                            Button(
                                onClick = { onActionClick(releaseUrl) },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    tr("View Release Page", "Voir la page de version", "عرض صفحة الإصدار"),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.Black,
                                )
                            }
                        }
                        dlState != null -> {
                            Spacer(Modifier.width(1.dp))
                        }
                        isResolving -> {
                            Button(
                                onClick = {},
                                enabled = false,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = NeonGreen.copy(alpha = 0.5f)),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp),
                            ) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.Black)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    tr("Preparing...", "Préparation...", "جارٍ التحضير..."),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.Black,
                                )
                            }
                        }
                        readyState != null || cachedApk != null -> {
                            // Downloaded -> Update button launches APK installer directly
                            val apkFile = readyState?.apkFile ?: cachedApk!!
                            Button(
                                onClick = { PlaitUpdateManager.installApk(ctx, apkFile) },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp),
                            ) {
                                Icon(Icons.Outlined.SystemUpdate, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    tr("Update", "Mettre à jour", "تحديث"),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.Black,
                                )
                            }
                        }
                        else -> {
                            // Older version -> Download button downloads APK in-app
                            Button(
                                onClick = {
                                    scope.launch {
                                        PlaitUpdateManager.downloadFromNotification(
                                            context = ctx,
                                            notifId = item.id,
                                            targetVersion = targetVer,
                                            actionUrl = item.actionUrl,
                                            fallbackNotes = displayMessage,
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp),
                            ) {
                                Icon(Icons.Outlined.Download, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = localizedNotifActionLabel(
                                        raw = displayActionLabel,
                                        defaultEn = "Download",
                                        defaultFr = "Télécharger",
                                        defaultAr = "تحميل",
                                    ),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.Black,
                                )
                            }
                        }
                    }

                    Text(
                        text = formatTimestamp(item.timestamp, appLang),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    val isInternalRoute = item.actionType.lowercase() in setOf("feedback_reply", "playlist_update", "creator_upload")
                    if (item.actionUrl.isNotBlank() && !isInternalRoute) {
                        val isSupport = item.actionType.equals("SUP", ignoreCase = true) || item.actionType.equals("SUPPORT", ignoreCase = true)
                        val buttonText = if (isSupport) {
                            localizedNotifActionLabel(displayActionLabel, "Support", "Soutenir", "دعم")
                        } else {
                            localizedNotifActionLabel(displayActionLabel, "View Details", "Voir les détails", "عرض التفاصيل")
                        }
                        val iconVector = if (isSupport) Icons.Outlined.FavoriteBorder else Icons.AutoMirrored.Outlined.OpenInNew
                        val btnColor = if (isSupport) Color(0xFFFF5376) else NeonCyan

                        Button(
                            onClick = { onActionClick(item.actionUrl) },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = btnColor),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp),
                        ) {
                            Icon(
                                imageVector = iconVector,
                                contentDescription = null,
                                tint = Color.Black,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = buttonText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.Black,
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    // Date positioned in the bottom right corner
                    Text(
                        text = formatTimestamp(item.timestamp, appLang),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
            }
        }
    }
}

/**
 * 1-time-per-update "What's New" dialog displayed after each app version upgrade.
 */
@Composable
fun WhatsNewDialog(
    versionName: String,
    releaseNotes: String,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.9f),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.35f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = NeonCyan,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = tr("What's New", "Nouveautés", "ما الجديد"),
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "PlaiT v$versionName",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = NeonCyan,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                Spacer(Modifier.height(14.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = releaseNotes.trim(),
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                    )
                }

                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(tr("Got it", "Compris", "حسناً"), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * Dedicated Update Info & Download dialog opened when tapping an "update" notification.
 */
@Composable
fun UpdateInfoDialog(
    item: RemoteNotificationItem,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val updateState by PlaitUpdateManager.state.collectAsState()
    val currentVer = remember { PlaitUpdateManager.getCurrentAppVersion(ctx) }
    val targetVer = remember(item.version, item.title, item.actionUrl) {
        PlaitUpdateManager.extractTargetVersion(item.version, item.title, item.actionUrl)
    }
    val needsUpdate = targetVer.isBlank() || PlaitUpdateManager.isNewerVersion(targetVer, currentVer)
    val cachedApk = remember(targetVer, updateState) {
        if (needsUpdate) PlaitUpdateManager.findCachedApk(ctx, targetVer) else null
    }
    val isResolving = (updateState as? UpdateDownloadState.Resolving)?.notifId == item.id
    val dlState = (updateState as? UpdateDownloadState.Downloading)?.takeIf { it.notifId == item.id }
    val readyState = (updateState as? UpdateDownloadState.ReadyToInstall)?.takeIf { it.notifId == item.id }
    val errState = (updateState as? UpdateDownloadState.Error)?.takeIf { it.notifId == item.id }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.9f),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.4f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.Outlined.SystemUpdate,
                            contentDescription = null,
                            tint = NeonGreen,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            val dlgLang = LocalAppLanguage.current
                            Text(
                                text = item.localizedTitle(dlgLang).ifBlank { tr("Update Available", "Mise à jour disponible", "تحديث متاح") },
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (targetVer.isNotBlank()) {
                                    tr(
                                        "PlaiT v$targetVer · Current v$currentVer",
                                        "PlaiT v$targetVer · Actuelle v$currentVer",
                                        "PlaiT v$targetVer · الحالي v$currentVer",
                                    )
                                } else {
                                    tr("Current v$currentVer", "Actuelle v$currentVer", "الحالي v$currentVer")
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = NeonGreen,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = tr("Close", "Fermer", "إغلاق"),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                Spacer(Modifier.height(14.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    val msgLang = LocalAppLanguage.current
                    Text(
                        text = item.localizedMessage(msgLang).trim().ifBlank {
                            tr(
                                "A new version of PlaiT is ready to download.",
                                "Une nouvelle version de PlaiT est prête à être téléchargée.",
                                "إصدار جديد من PlaiT جاهز للتحميل.",
                            )
                        },
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                    )
                }

                if (dlState != null) {
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = tr(
                                "Downloading ${dlState.percentage}% · ${dlState.formattedDownloaded} / ${dlState.formattedTotal}",
                                "Téléchargement ${dlState.percentage}% · ${dlState.formattedDownloaded} / ${dlState.formattedTotal}",
                                "جارٍ التحميل ${dlState.percentage}% · ${dlState.formattedDownloaded} / ${dlState.formattedTotal}",
                            ),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = NeonGreen,
                        )
                        Text(
                            text = tr("Cancel", "Annuler", "إلغاء"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = NeonRed,
                            modifier = Modifier.clickable { PlaitUpdateManager.cancelDownload() },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { dlState.progressFraction },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = NeonGreen,
                        trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                    )
                } else if (errState != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(text = errState.message, fontSize = 12.sp, color = NeonRed)
                }

                Spacer(Modifier.height(18.dp))

                when {
                    !needsUpdate -> {
                        val releaseUrl = item.actionUrl.ifBlank { "https://github.com/Kurei1/PlaiT/releases" }
                        Button(
                            onClick = {
                                runCatching {
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl)).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    })
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = Color.Black, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tr("View Release Page", "Voir la page de version", "عرض صفحة الإصدار"),
                                fontWeight = FontWeight.Bold,
                                color = Color.Black,
                            )
                        }
                    }
                    dlState != null -> {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(tr("Download in Background", "Télécharger en arrière-plan", "التحميل في الخلفية"))
                        }
                    }
                    isResolving -> {
                        Button(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen.copy(alpha = 0.5f)),
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.Black)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tr("Preparing Download...", "Préparation du téléchargement...", "جارٍ تحضير التحميل..."),
                                fontWeight = FontWeight.Bold,
                                color = Color.Black,
                            )
                        }
                    }
                    readyState != null || cachedApk != null -> {
                        val apkFile = readyState?.apkFile ?: cachedApk!!
                        Button(
                            onClick = { PlaitUpdateManager.installApk(ctx, apkFile) },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                        ) {
                            Icon(Icons.Outlined.SystemUpdate, null, tint = Color.Black, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tr("Install Update", "Installer la mise à jour", "تثبيت التحديث"),
                                fontWeight = FontWeight.Bold,
                                color = Color.Black,
                            )
                        }
                    }
                    else -> {
                        val btnLang = LocalAppLanguage.current
                        Button(
                            onClick = {
                                scope.launch {
                                    PlaitUpdateManager.downloadFromNotification(
                                        context = ctx,
                                        notifId = item.id,
                                        targetVersion = targetVer,
                                        actionUrl = item.actionUrl,
                                        fallbackNotes = item.localizedMessage(btnLang),
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                        ) {
                            Icon(Icons.Outlined.Download, null, tint = Color.Black, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                localizedNotifActionLabel(
                                    raw = item.localizedActionLabel(btnLang),
                                    defaultEn = "Download Update",
                                    defaultFr = "Télécharger la mise à jour",
                                    defaultAr = "تحميل التحديث",
                                ),
                                fontWeight = FontWeight.Bold,
                                color = Color.Black,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
@ReadOnlyComposable
internal fun localizedNotifActionLabel(
    raw: String,
    defaultEn: String,
    defaultFr: String,
    defaultAr: String,
): String {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return tr(defaultEn, defaultFr, defaultAr)
    return when (trimmed.lowercase(Locale.US)) {
        "download" -> tr("Download", "Télécharger", "تحميل")
        "download update" -> tr("Download Update", "Télécharger la mise à jour", "تحميل التحديث")
        "support" -> tr("Support", "Soutenir", "دعم")
        "view details" -> tr("View Details", "Voir les détails", "عرض التفاصيل")
        "view release page" -> tr("View Release Page", "Voir la page de version", "عرض صفحة الإصدار")
        else -> trimmed
    }
}

private fun formatTimestamp(timestamp: Long, lang: AppLanguage): String {
    val diffMs = System.currentTimeMillis() - timestamp
    if (diffMs in 0 until 60_000L) {
        return trLang(lang, "Just now", "À l'instant", "الآن")
    }
    if (diffMs in 60_000L until 3_600_000L) {
        val mins = (diffMs / 60_000L).toInt()
        return trLang(lang, "${mins}m ago", "Il y a ${mins} min", "منذ $mins د")
    }
    if (diffMs in 3_600_000L until 86_400_000L) {
        val hrs = (diffMs / 3_600_000L).toInt()
        return trLang(lang, "${hrs}h ago", "Il y a ${hrs} h", "منذ $hrs س")
    }
    val locale = when (resolvedLanguage(lang)) {
        AppLanguage.AR -> Locale("ar")
        AppLanguage.FR -> Locale.FRENCH
        else -> Locale.ENGLISH
    }
    val sdf = SimpleDateFormat("MMM d, HH:mm", locale)
    return sdf.format(Date(timestamp))
}
