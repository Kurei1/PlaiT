package kurei.plait.app.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.transformations
import kotlinx.coroutines.launch
import kurei.plait.app.data.remote.RemoteNotificationItem
import kurei.plait.app.ui.tr
import kotlin.math.abs
import kotlin.math.roundToInt

private val AuroraViolet = Color(0xFFB692FF)
private val AuroraCyan = Color(0xFF38BDF8)

/**
 * Top-mounted sequential notification banner (Style #01: Frosted Aurora + Centered Square Cover)
 * with smooth gradient countdown bar and swipe-to-dismiss gesture support.
 */
@Composable
fun TopNotificationBannerQueue(
    notifications: List<RemoteNotificationItem>,
    isMuted: Boolean,
    modifier: Modifier = Modifier,
    onActionClick: ((actionType: String, url: String) -> Unit)? = null,
    onNotificationClick: ((RemoteNotificationItem) -> Unit)? = null,
    onNotificationDismissed: ((String) -> Unit)? = null,
) {
    if (isMuted) return

    val dismissedIds = remember { mutableStateListOf<String>() }
    val activeQueue = remember(notifications, dismissedIds.toList()) {
        notifications.filter { it.id !in dismissedIds && !it.isRead }.sortedBy { it.timestamp }
    }

    val currentNotif = activeQueue.firstOrNull()

    AnimatedContent(
        targetState = currentNotif,
        transitionSpec = {
            (slideInVertically { -it } + fadeIn(tween(250))).togetherWith(
                slideOutVertically { -it } + fadeOut(tween(200))
            )
        },
        label = "TopNotificationBannerTransition",
        modifier = modifier.fillMaxWidth(),
    ) { notif ->
        if (notif != null) {
            TopNotificationBanner(
                notification = notif,
                onDismiss = {
                    dismissedIds.add(notif.id)
                    onNotificationDismissed?.invoke(notif.id)
                },
                onActionClick = onActionClick,
                onNotificationClick = onNotificationClick,
            )
        }
    }
}

@Composable
fun TopNotificationBanner(
    notification: RemoteNotificationItem,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onActionClick: ((actionType: String, url: String) -> Unit)? = null,
    onNotificationClick: ((RemoteNotificationItem) -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()

    val progress = remember(notification.id) { Animatable(1f) }
    val offsetX = remember(notification.id) { Animatable(0f) }

    val durationSec = notification.durationSeconds.coerceAtLeast(2)
    val durationMillis = durationSec * 1000L

    LaunchedEffect(notification.id) {
        progress.snapTo(1f)
        progress.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = durationMillis.toInt(), easing = LinearEasing),
        )
        onDismiss()
    }

    val (accentColor, accentSecondary, iconVector) = remember(notification.actionType) {
        when (notification.actionType.lowercase()) {
            "update" -> Triple(NeonGreen, AuroraCyan, Icons.Outlined.SystemUpdate)
            "feedback_reply" -> Triple(Color(0xFF10B981), AuroraViolet, Icons.Outlined.MarkChatRead)
            "tip", "warning" -> Triple(NeonAmber, AuroraViolet, Icons.Outlined.TipsAndUpdates)
            "sup", "support" -> Triple(Color(0xFFFF5376), AuroraViolet, Icons.Outlined.FavoriteBorder)
            else -> Triple(AuroraViolet, AuroraCyan, Icons.Outlined.Campaign)
        }
    }

    val swipeThresholdPx = with(density) { 90.dp.toPx() }
    val dismissOffscreenPx = with(density) { 400.dp.toPx() }

    Surface(
        onClick = {
            if (onNotificationClick != null) {
                onNotificationClick(notification)
                onDismiss()
            }
        },
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF161324),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.36f)),
        shadowElevation = 14.dp,
        modifier = modifier
            .fillMaxWidth()
            .offset { IntOffset(x = offsetX.value.roundToInt(), y = 0) }
            .pointerInput(notification.id) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (abs(offsetX.value) > swipeThresholdPx) {
                            coroutineScope.launch {
                                val target = if (offsetX.value > 0) dismissOffscreenPx else -dismissOffscreenPx
                                offsetX.animateTo(target, animationSpec = tween(140))
                                onDismiss()
                            }
                        } else {
                            coroutineScope.launch {
                                offsetX.animateTo(0f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
                            }
                        }
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        coroutineScope.launch {
                            offsetX.snapTo(offsetX.value + dragAmount)
                        }
                    },
                )
            },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left 48dp Square Centered Cover (or Frosted Aurora Icon fallback)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(accentColor.copy(alpha = 0.28f), accentSecondary.copy(alpha = 0.18f))
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!notification.coverUrl.isNullOrBlank()) {
                        val imgReq = remember(notification.coverUrl) {
                            coil3.request.ImageRequest.Builder(context)
                                .data(kurei.plait.app.data.remote.ThumbCache.resolve(context, notification.coverUrl))
                                .size(coil3.size.Size(480, 480))
                                .allowHardware(false)
                                .transformations(kurei.plait.app.ui.SmartSquareCropTransformation())
                                .build()
                        }
                        AsyncImage(
                            model = imgReq,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.Center,
                            modifier = Modifier.matchParentSize(),
                        )
                    } else {
                        Icon(
                            imageVector = iconVector,
                            contentDescription = null,
                            tint = Color(0xFFE6D6FF),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    if (notification.badgeText.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(2.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(Color(0xD90B0B10))
                                .border(0.8.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(5.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = notification.badgeText,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Black,
                                color = Color(0xFFE4D2FF),
                                lineHeight = 9.sp,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(11.dp))

                // Middle Text Content
                val bannerLang = kurei.plait.app.ui.LocalAppLanguage.current
                val bannerTitle = notification.localizedTitle(bannerLang)
                val bannerMsg = notification.localizedMessage(bannerLang)
                val bannerActionLabel = notification.localizedActionLabel(bannerLang)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bannerTitle,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = bannerMsg,
                        fontSize = 11.8.sp,
                        fontWeight = FontWeight.Normal,
                        color = Color(0xFFB2ADC9),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 15.5.sp,
                    )

                    val isInAppRoute = notification.actionType.lowercase() in setOf(
                        "feedback_reply", "playlist_update", "creator_upload", "update"
                    )
                    if (notification.actionUrl.isNotBlank() && !isInAppRoute) {
                        val buttonText = when {
                            notification.actionType.equals("update", ignoreCase = true) ->
                                localizedNotifActionLabel(
                                    raw = bannerActionLabel,
                                    defaultEn = "Download Update",
                                    defaultFr = "Télécharger la mise à jour",
                                    defaultAr = "تحميل التحديث",
                                )
                            notification.actionType.equals("sup", ignoreCase = true) ||
                                notification.actionType.equals("support", ignoreCase = true) ->
                                localizedNotifActionLabel(
                                    raw = bannerActionLabel,
                                    defaultEn = "Support",
                                    defaultFr = "Soutenir",
                                    defaultAr = "دعم",
                                )
                            else ->
                                localizedNotifActionLabel(
                                    raw = bannerActionLabel,
                                    defaultEn = "View Details",
                                    defaultFr = "Voir les détails",
                                    defaultAr = "عرض التفاصيل",
                                )
                        }
                        Spacer(modifier = Modifier.height(5.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(accentColor.copy(alpha = 0.16f))
                                .clickable {
                                    if (onActionClick != null) {
                                        onActionClick(notification.actionType, notification.actionUrl)
                                    } else {
                                        try {
                                            val targetUrl = notification.actionUrl.trim()
                                            val validUrl = if (!targetUrl.startsWith("http://", ignoreCase = true) && !targetUrl.startsWith("https://", ignoreCase = true)) {
                                                "https://$targetUrl"
                                            } else targetUrl
                                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(validUrl)).apply {
                                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                            }
                                            context.startActivity(intent)
                                        } catch (_: Exception) {}
                                    }
                                    onDismiss()
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = buttonText,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor,
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Icon(
                                imageVector = if (notification.actionType.equals("sup", ignoreCase = true) || notification.actionType.equals("support", ignoreCase = true)) Icons.Outlined.FavoriteBorder else Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(11.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))

                // Circular Dismiss '✕' button
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.07f))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = tr("Dismiss", "Ignorer", "إغلاق"),
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            // Bottom Frosted Aurora Gradient Progress Bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(Color.White.copy(alpha = 0.08f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.value.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(
                            Brush.horizontalGradient(
                                listOf(accentColor, accentSecondary)
                            )
                        ),
                )
            }
        }
    }
}
