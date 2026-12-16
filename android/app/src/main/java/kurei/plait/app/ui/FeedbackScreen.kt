package kurei.plait.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.StarHalf
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.data.feedback.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

private val EmeraldAccent = Color(0xFF10B981)
private val EmeraldLight = Color(0xFF34D399)
private val EmeraldSubtle = Color(0xFF10B981).copy(alpha = 0.16f)
private val RedError = Color(0xFFEF4444)

private enum class FeedbackView {
    List, NewTicket, Chat
}

@Composable
fun FeedbackScreen(
    language: AppLanguage,
    initialTicketId: String? = null,
    initialCategory: TicketCategory? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lang = remember(language) {
        when (language) {
            AppLanguage.AR -> "ar"
            AppLanguage.FR -> "fr"
            AppLanguage.EN -> "en"
            AppLanguage.SYSTEM -> Locale.getDefault().language.lowercase(Locale.US)
        }
    }
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    val cachedInitial = remember { FeedbackServerChecker.getCachedTickets(context) }
    val initialMatch = remember(initialTicketId, cachedInitial) {
        initialTicketId?.let { tid -> cachedInitial.firstOrNull { it.id == tid } }
    }
    var view by remember {
        mutableStateOf(
            when {
                initialMatch != null -> FeedbackView.Chat
                initialCategory != null -> FeedbackView.NewTicket
                cachedInitial.isEmpty() -> FeedbackView.NewTicket
                else -> FeedbackView.List
            }
        )
    }
    var tickets by remember { mutableStateOf(cachedInitial) }
    var selectedTicket by remember { mutableStateOf<FeedbackTicket?>(initialMatch) }
    var selectedIds by remember { mutableStateOf<Set<String>?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    // Always fetch latest ticket statuses & messages whenever the user enters the Feedback page
    LaunchedEffect(Unit) {
        val checked = FeedbackServerChecker.silentCheckForResponsesIfDue(context, force = true)
        tickets = checked
        selectedTicket?.let { cur ->
            checked.firstOrNull { it.id == cur.id }?.let { selectedTicket = it }
        }
        if (checked.isEmpty() && view == FeedbackView.List) {
            view = FeedbackView.NewTicket
        }
    }

    BackHandler {
        when {
            view == FeedbackView.List && selectedIds != null -> selectedIds = null
            view == FeedbackView.Chat -> {
                selectedTicket = null
                view = FeedbackView.List
            }
            view == FeedbackView.NewTicket -> {
                if (tickets.isEmpty()) onBack() else view = FeedbackView.List
            }
            else -> onBack()
        }
    }

    val titleFeedback = when (lang) {
        "ar" -> "الدعم والملاحظات"
        "fr" -> "Support & Avis"
        else -> "Feedback & Tickets"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp)
    ) {
        when (view) {
            FeedbackView.List -> {
                val activeSelection = selectedIds
                if (activeSelection != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { selectedIds = null }, modifier = Modifier.size(36.dp)) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = when (lang) { "ar" -> "إلغاء"; "fr" -> "Annuler"; else -> "Cancel" },
                                    tint = colors.onBackground
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                when (lang) {
                                    "ar" -> "تم تحديد ${activeSelection.size}"
                                    "fr" -> "${activeSelection.size} sélectionné(s)"
                                    else -> "${activeSelection.size} selected"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                color = colors.onBackground
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(
                                onClick = {
                                    selectedIds = if (activeSelection.size == tickets.size) {
                                        null
                                    } else {
                                        tickets.map { it.id }.toSet()
                                    }
                                },
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(
                                    Icons.Default.SelectAll,
                                    contentDescription = when (lang) { "ar" -> "تحديد الكل"; "fr" -> "Tout sélectionner"; else -> "Select all" },
                                    tint = colors.onBackground
                                )
                            }
                            IconButton(
                                onClick = { if (activeSelection.isNotEmpty()) showDeleteConfirm = true },
                                enabled = activeSelection.isNotEmpty() && !isDeleting,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(RedError.copy(alpha = 0.14f))
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = when (lang) { "ar" -> "حذف المحدد"; "fr" -> "Supprimer la sélection"; else -> "Delete selected" },
                                    tint = RedError,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = when (lang) { "ar" -> "رجوع"; "fr" -> "Retour"; else -> "Back" },
                                    tint = colors.onBackground
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(titleFeedback, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = colors.onBackground)
                        }
                        Button(
                            onClick = { view = FeedbackView.NewTicket },
                            colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                when (lang) { "ar" -> "تذكرة جديدة"; "fr" -> "Nouveau"; else -> "New Ticket" },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (tickets.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            when (lang) { "ar" -> "لا توجد تذاكر بعد"; "fr" -> "Aucun ticket"; else -> "No tickets yet" },
                            color = colors.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(tickets, key = { it.id }) { ticket ->
                            val inSelectionMode = selectedIds != null
                            val isSelected = selectedIds?.contains(ticket.id) == true
                            TicketSummaryCard(
                                ticket = ticket,
                                lang = lang,
                                colors = colors,
                                inSelectionMode = inSelectionMode,
                                isSelected = isSelected,
                                onClick = {
                                    if (inSelectionMode) {
                                        val next = selectedIds.orEmpty().let { cur ->
                                            if (ticket.id in cur) cur - ticket.id else cur + ticket.id
                                        }
                                        selectedIds = next.takeIf { it.isNotEmpty() }
                                    } else {
                                        selectedTicket = ticket
                                        view = FeedbackView.Chat
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    val cur = selectedIds.orEmpty()
                                    val next = if (ticket.id in cur) cur - ticket.id else cur + ticket.id
                                    selectedIds = next.takeIf { it.isNotEmpty() }
                                }
                            )
                        }
                    }
                }
            }

            FeedbackView.NewTicket -> {
                NewTicketView(
                    lang = lang,
                    colors = colors,
                    initialCategory = initialCategory,
                    onBack = {
                        if (tickets.isEmpty()) onBack() else view = FeedbackView.List
                    },
                    onCreated = { created ->
                        tickets = listOf(created) + tickets.filter { it.id != created.id }
                        selectedTicket = created
                        view = FeedbackView.Chat
                    }
                )
            }

            FeedbackView.Chat -> {
                val activeTicket = selectedTicket
                if (activeTicket != null) {
                    TicketChatView(
                        ticket = activeTicket,
                        lang = lang,
                        colors = colors,
                        onTicketUpdated = { updated ->
                            selectedTicket = updated
                            tickets = listOf(updated) + tickets.filter { it.id != updated.id }
                        },
                        onBack = {
                            selectedTicket = null
                            view = FeedbackView.List
                            tickets = FeedbackServerChecker.getCachedTickets(context)
                        },
                        onDeleted = {
                            tickets = tickets.filterNot { it.id == activeTicket.id }
                            selectedTicket = null
                            view = FeedbackView.List
                        }
                    )
                }
            }
        }
    }

    if (showDeleteConfirm) {
        val toDeleteIds = selectedIds.orEmpty()
        val count = toDeleteIds.size
        AlertDialog(
            onDismissRequest = { if (!isDeleting) showDeleteConfirm = false },
            title = {
                Text(
                    when (lang) {
                        "ar" -> "حذف التذاكر؟"
                        "fr" -> "Supprimer les tickets ?"
                        else -> if (count == 1) "Delete ticket?" else "Delete $count tickets?"
                    }
                )
            },
            text = {
                Text(
                    when (lang) {
                        "ar" -> "سيتم حذف $count تذكرة نهائياً."
                        "fr" -> "Supprimer définitivement $count ticket(s) ?"
                        else -> "This will permanently delete $count selected ticket${if (count == 1) "" else "s"}."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        isDeleting = true
                        val targets = tickets.filter { it.id in toDeleteIds }
                        scope.launch {
                            for (t in targets) {
                                FeedbackServerChecker.deleteTicket(context, t)
                            }
                            tickets = tickets.filterNot { it.id in toDeleteIds }
                            selectedIds = null
                            isDeleting = false
                            showDeleteConfirm = false
                        }
                    }
                ) {
                    Text(
                        when (lang) { "ar" -> "حذف"; "fr" -> "Supprimer"; else -> "Delete" },
                        color = RedError,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !isDeleting, onClick = { showDeleteConfirm = false }) {
                    Text(when (lang) { "ar" -> "إلغاء"; "fr" -> "Annuler"; else -> "Cancel" })
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TicketSummaryCard(
    ticket: FeedbackTicket,
    lang: String,
    colors: ColorScheme,
    inSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val statusColor = when (ticket.status) {
        TicketStatus.OPEN -> colors.primary
        TicketStatus.REPLIED -> EmeraldLight
        TicketStatus.CLOSED -> colors.onSurfaceVariant
    }
    val statusBg = when (ticket.status) {
        TicketStatus.OPEN -> colors.primary.copy(alpha = 0.16f)
        TicketStatus.REPLIED -> EmeraldSubtle
        TicketStatus.CLOSED -> colors.surfaceVariant
    }
    val dateStr = remember(ticket.updatedAt, lang) {
        val loc = when (lang) {
            "ar" -> Locale("ar")
            "fr" -> Locale.FRENCH
            else -> Locale.ENGLISH
        }
        SimpleDateFormat("dd MMM, HH:mm", loc).format(Date(ticket.updatedAt))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isSelected) colors.primary.copy(alpha = 0.14f) else colors.surfaceContainer)
            .border(
                BorderStroke(
                    if (isSelected) 1.5.dp else 1.dp,
                    if (isSelected) colors.primary else colors.outlineVariant.copy(alpha = 0.45f)
                ),
                RoundedCornerShape(14.dp)
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (inSelectionMode) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) colors.primary else Color.Transparent)
                            .border(
                                BorderStroke(2.dp, if (isSelected) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.6f)),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                tint = colors.onPrimary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
                Text(
                    ticket.subject.ifBlank { ticket.id },
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.surfaceContainerHighest)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(ticket.category.label(lang), fontSize = 10.5.sp, color = colors.onSurface)
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(statusBg)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(ticket.status.label(lang), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = statusColor)
            }
        }
        if (ticket.lastMessage.isNotBlank()) {
            Text(
                ticket.lastMessage,
                fontSize = 12.5.sp,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (ticket.subject.isNotBlank()) "${ticket.id} • $dateStr" else dateStr,
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant
            )
            if (ticket.status == TicketStatus.OPEN && ticket.backend == FeedbackBackend.FIREBASE_FIRESTORE) {
                Text(
                    when (lang) {
                        "ar" -> "الرد خلال 3 أيام عمل"
                        "fr" -> "Réponse sous 3 jours ouvrés"
                        else -> "Response within 3 business days"
                    },
                    fontSize = 10.5.sp,
                    color = colors.primary.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun NewTicketView(
    lang: String,
    colors: ColorScheme,
    initialCategory: TicketCategory? = null,
    onBack: () -> Unit,
    onCreated: (FeedbackTicket) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deviceSummary = remember { DeviceInfoHelper.currentDeviceSummary() }

    var category by remember(initialCategory) { mutableStateOf(initialCategory ?: TicketCategory.BUG) }
    var subject by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var attachmentUri by remember { mutableStateOf<Uri?>(null) }
    var attachmentLabel by remember { mutableStateOf("") }
    var reviewRating by remember { mutableStateOf(0f) }
    var isSubmitting by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
        if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
            Toast.makeText(
                context,
                when (lang) {
                    "ar" -> "يُسمح بالصور والفيديوهات فقط"
                    "fr" -> "Images et vidéos uniquement"
                    else -> "Only images and videos are allowed"
                },
                Toast.LENGTH_LONG
            ).show()
            return@rememberLauncherForActivityResult
        }
        var name = "media"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val si = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (ni >= 0) name = c.getString(ni) ?: "media"
                if (si >= 0) size = c.getLong(si)
            }
        }
        if (size > FeedbackServerChecker.MAX_ATTACHMENT_BYTES) {
            Toast.makeText(
                context,
                when (lang) {
                    "ar" -> "الحد الأقصى للملف هو 5 ميغابايت"
                    "fr" -> "Taille max : 5 Mo"
                    else -> "File must be 5 MB or smaller"
                },
                Toast.LENGTH_LONG
            ).show()
            return@rememberLauncherForActivityResult
        }
        attachmentUri = uri
        val mbText = if (size > 0) String.format(Locale.US, " (%.2f MB)", size / (1024f * 1024f)) else ""
        attachmentLabel = "$name$mbText"
    }

    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = when (lang) { "ar" -> "رجوع"; "fr" -> "Retour"; else -> "Back" },
                    tint = colors.onBackground
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                when (lang) { "ar" -> "إنشاء تذكرة جديدة"; "fr" -> "Nouveau ticket"; else -> "New Feedback Ticket" },
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                color = colors.onBackground
            )
        }

        Text(
            when (lang) { "ar" -> "نوع الرسالة"; "fr" -> "Catégorie"; else -> "Category" },
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.5.sp,
            color = colors.onSurfaceVariant
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TicketCategory.entries.forEach { cat ->
                val selected = cat == category
                val smallDetail = when (cat) {
                    TicketCategory.BUG -> when (lang) {
                        "ar" -> "الإبلاغ عن خطأ أو مشكلة في التشغيل أو التطبيق (مع إمكانية إرفاق ملف)"
                        "fr" -> "Signaler un crash ou un bug (fichier joint possible)"
                        else -> "Report a crash, playback glitch, or bug (supports file)"
                    }
                    TicketCategory.FEATURE -> when (lang) {
                        "ar" -> "اقتراح ميزة جديدة أو تحسين للتطبيق"
                        "fr" -> "Proposer une nouvelle fonctionnalité"
                        else -> "Suggest a new feature or improvement"
                    }
                    TicketCategory.QUESTION -> when (lang) {
                        "ar" -> "استفسار حول كيفية عمل التطبيق أو الميزات"
                        "fr" -> "Poser une question sur le fonctionnement"
                        else -> "Ask a question about how PlaiT works"
                    }
                    TicketCategory.REVIEW -> when (lang) {
                        "ar" -> "شاركنا رأيك وتجربتك مع التطبيق"
                        "fr" -> "Partager votre avis sur l'application"
                        else -> "Share your feedback or review about PlaiT"
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) colors.primary.copy(alpha = 0.14f) else colors.surfaceContainer)
                        .border(
                            BorderStroke(
                                1.dp,
                                if (selected) colors.primary.copy(alpha = 0.7f) else colors.outlineVariant.copy(alpha = 0.45f)
                            ),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { category = cat }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            cat.label(lang),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) colors.primary else colors.onSurface
                        )
                        Text(
                            smallDetail,
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            lineHeight = 14.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .border(
                                BorderStroke(2.dp, if (selected) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.5f)),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(colors.primary)
                            )
                        }
                    }
                }
            }
        }

        val isReview = category == TicketCategory.REVIEW

        // Auto-detected read-only Device Info (hidden for Review to save space)
        if (!isReview) {
            OutlinedTextField(
                value = deviceSummary,
                onValueChange = {},
                readOnly = true,
                enabled = false,
                label = {
                    Text(when (lang) { "ar" -> "معلومات الجهاز (تلقائي)"; "fr" -> "Appareil (auto)"; else -> "Device Info (Auto)" })
                },
                leadingIcon = { Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = colors.primary) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Subject (or Display Name when category == REVIEW)
        OutlinedTextField(
            value = subject,
            onValueChange = { if (it.length <= (if (isReview) 40 else 120)) subject = it },
            label = {
                Text(
                    if (isReview) {
                        when (lang) { "ar" -> "الاسم الظاهر"; "fr" -> "Nom affiché"; else -> "Display Name" }
                    } else {
                        when (lang) { "ar" -> "الموضوع"; "fr" -> "Sujet"; else -> "Subject" }
                    }
                )
            },
            placeholder = {
                Text(
                    if (isReview) {
                        when (lang) {
                            "ar" -> "اسمك (سيظهر علناً مع تقييمك)"
                            "fr" -> "Votre nom (affiché publiquement avec votre avis)"
                            else -> "Your name (shown publicly with your review)"
                        }
                    } else {
                        when (lang) {
                            "ar" -> "مثال: توقف التطبيق عند تشغيل الصوت"
                            "fr" -> "Ex : Crash lors de la lecture audio"
                            else -> "Short title for your ticket..."
                        }
                    },
                    fontSize = 13.sp
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.primary,
                unfocusedBorderColor = colors.outlineVariant
            ),
            modifier = Modifier.fillMaxWidth()
        )

        // Required 5-star rating (with half-star support) for Review
        if (isReview) {
            ReviewStarRatingCard(
                rating = reviewRating,
                onRatingChange = { reviewRating = it },
                lang = lang,
                colors = colors
            )
        }

        // Message input
        OutlinedTextField(
            value = message,
            onValueChange = { message = it },
            label = {
                Text(
                    if (isReview) {
                        when (lang) { "ar" -> "اكتب تقييمك هنا..."; "fr" -> "Écrivez votre avis..."; else -> "Write your review..." }
                    } else {
                        when (lang) { "ar" -> "اكتب رسالتك هنا..."; "fr" -> "Votre message..."; else -> "Describe your feedback..." }
                    }
                )
            },
            minLines = 4,
            maxLines = 8,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.primary,
                unfocusedBorderColor = colors.outlineVariant
            ),
            modifier = Modifier.fillMaxWidth()
        )

        // Optional attachment (images & videos, max 5 MB)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceContainer)
                .border(BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)), RoundedCornerShape(12.dp))
                .clickable { filePicker.launch(arrayOf("image/*", "video/*")) }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.AttachFile, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
                Text(
                    attachmentLabel.ifBlank {
                        when (lang) {
                            "ar" -> "إرفاق صورة أو فيديو (اختياري • حد 5 MB)"
                            "fr" -> "Joindre image/vidéo (optionnel • max 5 Mo)"
                            else -> "Attach image or video (optional • max 5 MB)"
                        }
                    },
                    fontSize = 12.sp,
                    color = if (attachmentLabel.isNotBlank()) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (attachmentUri != null) {
                IconButton(
                    onClick = {
                        attachmentUri = null
                        attachmentLabel = ""
                    },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = when (lang) { "ar" -> "إزالة"; "fr" -> "Retirer"; else -> "Remove" },
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Response SLA notice (3 business days) — shown only when on Firestore fallback
        if (!FeedbackServerChecker.isUsingSupabasePrimary()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.primary.copy(alpha = 0.10f))
                    .border(BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Schedule, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
                Text(
                    when (lang) {
                        "ar" -> "سيتم الرد على تذكرتك خلال 3 أيام عمل."
                        "fr" -> "Votre ticket recevra une réponse sous 3 jours ouvrés."
                        else -> "Your ticket will be responded to within 3 business days."
                    },
                    fontSize = 11.5.sp,
                    color = colors.onSurface,
                    lineHeight = 15.sp
                )
            }
        }

        val canSubmit = subject.isNotBlank() && message.isNotBlank() && (!isReview || reviewRating >= 0.5f) && !isSubmitting

        Button(
            onClick = {
                if (!canSubmit) return@Button
                isSubmitting = true
                scope.launch {
                    val res = FeedbackServerChecker.createTicket(
                        context = context,
                        category = category,
                        subject = subject,
                        messageText = message,
                        attachmentUri = attachmentUri,
                        rating = if (isReview) reviewRating else null
                    )
                    isSubmitting = false
                    res.onSuccess { onCreated(it) }
                        .onFailure { err ->
                            val fallbackErr = when (lang) {
                                "ar" -> "فشل الإرسال"
                                "fr" -> "Échec de l'envoi"
                                else -> "Failed to send"
                            }
                            Toast.makeText(context, err.message ?: fallbackErr, Toast.LENGTH_LONG).show()
                        }
                }
            },
            enabled = canSubmit,
            colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            if (isSubmitting) {
                CircularProgressIndicator(color = colors.onPrimary, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            } else {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (isReview) {
                        when (lang) { "ar" -> "إرسال التقييم"; "fr" -> "Publier l'avis"; else -> "Submit Review" }
                    } else {
                        when (lang) { "ar" -> "إرسال التذكرة"; "fr" -> "Envoyer le ticket"; else -> "Submit Ticket" }
                    },
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun ReviewStarRatingCard(
    rating: Float,
    onRatingChange: (Float) -> Unit,
    lang: String,
    colors: ColorScheme
) {
    val starGold = Color(0xFFFBBF24)
    val layoutDir = LocalLayoutDirection.current
    val haptic = LocalHapticFeedback.current
    val latestRating by rememberUpdatedState(rating)
    val latestOnChange by rememberUpdatedState(onRatingChange)

    fun computeHalfStar(x: Float, totalWidthPx: Float): Float {
        if (totalWidthPx <= 0f) return 0.5f
        val normX = if (layoutDir == LayoutDirection.Rtl) (totalWidthPx - x) else x
        val fraction = (normX / totalWidthPx).coerceIn(0.01f, 1f)
        val halfSteps = ceil(fraction * 10f).toInt().coerceIn(1, 10)
        return halfSteps * 0.5f
    }

    val formattedRating = if (rating <= 0f) {
        when (lang) { "ar" -> "مطلوب"; "fr" -> "Requis"; else -> "Required" }
    } else if (rating % 1f == 0f) {
        "${rating.toInt()} / 5"
    } else {
        String.format(Locale.US, "%.1f / 5", rating)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainer)
            .border(
                BorderStroke(
                    1.dp,
                    if (rating > 0f) starGold.copy(alpha = 0.55f) else colors.outlineVariant.copy(alpha = 0.5f)
                ),
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                when (lang) { "ar" -> "التقييم *"; "fr" -> "Note *"; else -> "Rating *" },
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                color = colors.onSurface
            )
            Text(
                formattedRating,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (rating > 0f) starGold else colors.onSurfaceVariant
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(layoutDir) {
                    detectTapGestures { offset ->
                        val next = computeHalfStar(offset.x, size.width.toFloat())
                        if (next != latestRating) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnChange(next)
                    }
                }
                .pointerInput(layoutDir) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val next = computeHalfStar(change.position.x, size.width.toFloat())
                        if (next != latestRating) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnChange(next)
                        }
                    }
                }
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (i in 1..5) {
                val icon = when {
                    rating >= i -> Icons.Default.Star
                    rating >= i - 0.5f -> Icons.AutoMirrored.Filled.StarHalf
                    else -> Icons.Default.StarOutline
                }
                Icon(
                    imageVector = icon,
                    contentDescription = "$i",
                    tint = if (rating >= i - 0.5f) starGold else colors.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(38.dp)
                )
            }
        }

        Text(
            when (lang) {
                "ar" -> "اضغط أو اسحب لاختيار النجوم (يدعم نصف نجمة)"
                "fr" -> "Appuyez ou glissez pour noter (demi-étoiles prises en charge)"
                else -> "Tap or slide to rate (half-stars supported)"
            },
            fontSize = 11.sp,
            color = colors.onSurfaceVariant
        )
    }
}

@Composable
private fun TicketChatView(
    ticket: FeedbackTicket,
    lang: String,
    colors: ColorScheme,
    onTicketUpdated: (FeedbackTicket) -> Unit,
    onBack: () -> Unit,
    onDeleted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    // Instant local cache — 0 Firestore reads on open unless 24h silent check is due!
    var messages by remember(ticket.id) {
        mutableStateOf(FeedbackServerChecker.getCachedMessages(context, ticket.id))
    }
    var currentTicket by remember(ticket.id) { mutableStateOf(ticket) }

    LaunchedEffect(ticket.id) {
        val checkedList = FeedbackServerChecker.silentCheckForResponsesIfDue(context, force = true)
        val refreshed = checkedList.firstOrNull { it.id == ticket.id }
        if (refreshed != null && refreshed != currentTicket) {
            currentTicket = refreshed
            onTicketUpdated(refreshed)
        }
        messages = FeedbackServerChecker.getCachedMessages(context, ticket.id)
    }

    var replyText by remember { mutableStateOf("") }
    var attachmentUri by remember { mutableStateOf<Uri?>(null) }
    var attachmentLabel by remember { mutableStateOf("") }
    var isSending by remember { mutableStateOf(false) }
    var viewingMedia by remember { mutableStateOf<Pair<String, String>?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
        if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
            Toast.makeText(
                context,
                when (lang) {
                    "ar" -> "يُسمح بالصور والفيديوهات فقط"
                    "fr" -> "Images et vidéos uniquement"
                    else -> "Only images and videos are allowed"
                },
                Toast.LENGTH_LONG
            ).show()
            return@rememberLauncherForActivityResult
        }
        var name = "media"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val si = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (ni >= 0) name = c.getString(ni) ?: "media"
                if (si >= 0) size = c.getLong(si)
            }
        }
        if (size > FeedbackServerChecker.MAX_ATTACHMENT_BYTES) {
            Toast.makeText(
                context,
                when (lang) {
                    "ar" -> "الحد الأقصى للملف هو 5 ميغابايت"
                    "fr" -> "Taille max : 5 Mo"
                    else -> "Max file size is 5 MB"
                },
                Toast.LENGTH_LONG
            ).show()
            return@rememberLauncherForActivityResult
        }
        attachmentUri = uri
        attachmentLabel = name
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = when (lang) { "ar" -> "رجوع"; "fr" -> "Retour"; else -> "Back" },
                        tint = colors.onBackground
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        currentTicket.subject.ifBlank { "${currentTicket.id} • ${currentTicket.category.label(lang)}" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = colors.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (currentTicket.subject.isNotBlank()) {
                            "${currentTicket.id} • ${currentTicket.category.label(lang)} • ${currentTicket.deviceInfo}"
                        } else {
                            currentTicket.deviceInfo
                        },
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (currentTicket.status == TicketStatus.CLOSED) {
                IconButton(
                    onClick = {
                        scope.launch {
                            FeedbackServerChecker.deleteTicket(context, currentTicket)
                            onDeleted()
                        }
                    },
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(RedError.copy(alpha = 0.14f))
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = when (lang) { "ar" -> "حذف التذكرة"; "fr" -> "Supprimer le ticket"; else -> "Delete Ticket" },
                        tint = RedError,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Waiting banner (3 business days notice) when OPEN on Firestore fallback
        if (currentTicket.status == TicketStatus.OPEN && currentTicket.backend == FeedbackBackend.FIREBASE_FIRESTORE) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.primary.copy(alpha = 0.10f))
                    .border(BorderStroke(1.dp, colors.primary.copy(alpha = 0.25f)), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Schedule, contentDescription = null, tint = colors.primary, modifier = Modifier.size(15.dp))
                Text(
                    when (lang) {
                        "ar" -> "سيتم الرد خلال 3 أيام عمل. يتم التحقق من الردود تلقائياً كل 24 ساعة."
                        "fr" -> "Réponse sous 3 jours ouvrés. Vérification automatique toutes les 24h."
                        else -> "Will be responded within 3 business days. Checked automatically every 24h."
                    },
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    lineHeight = 14.sp
                )
            }
        }

        // Messages
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                val isUser = msg.sender == "user"
                val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(msg.createdAt))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 280.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isUser) colors.primary else colors.surfaceContainer)
                            .then(
                                if (!isUser) Modifier.border(BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.45f)), RoundedCornerShape(14.dp))
                                else Modifier
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (!isUser) {
                            Text(
                                when (lang) { "ar" -> "دعم PlaiT"; "fr" -> "Support PlaiT"; else -> "PlaiT Support" },
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = EmeraldLight
                            )
                        }
                        Text(
                            msg.body,
                            fontSize = 13.sp,
                            color = if (isUser) colors.onPrimary else colors.onSurface
                        )
                        if (!msg.attachmentUrl.isNullOrBlank()) {
                            val defaultMediaTitle = when (lang) { "ar" -> "وسائط"; "fr" -> "Média"; else -> "Media" }
                            val defaultAttLabel = when (lang) { "ar" -> "مرفق"; "fr" -> "Pièce jointe"; else -> "Attachment" }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.22f))
                                    .clickable {
                                        viewingMedia = msg.attachmentUrl to (msg.attachmentName ?: defaultMediaTitle)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.AttachFile, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                Text(msg.attachmentName ?: defaultAttLabel, fontSize = 11.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Text(
                            timeStr,
                            fontSize = 10.sp,
                            color = if (isUser) colors.onPrimary.copy(alpha = 0.72f) else colors.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.End)
                        )
                    }
                }
            }
        }

        // Bottom reply bar or Closed banner
        if (currentTicket.status == TicketStatus.CLOSED) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceContainerHigh)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    when (lang) {
                        "ar" -> "تم إغلاق هذه التذكرة"
                        "fr" -> "Ce ticket est fermé"
                        else -> "This ticket is closed"
                    },
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurfaceVariant
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (attachmentLabel.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.AttachFile, contentDescription = null, tint = colors.primary, modifier = Modifier.size(14.dp))
                        Text(attachmentLabel, fontSize = 11.sp, color = colors.primary)
                        Icon(
                            Icons.Default.Close,
                            contentDescription = when (lang) { "ar" -> "مسح"; "fr" -> "Effacer"; else -> "Clear" },
                            tint = colors.primary,
                            modifier = Modifier.size(14.dp).clickable {
                                attachmentUri = null
                                attachmentLabel = ""
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = { filePicker.launch(arrayOf("image/*", "video/*")) },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceContainer)
                            .border(BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)), CircleShape)
                    ) {
                        Icon(
                            Icons.Default.AttachFile,
                            contentDescription = when (lang) { "ar" -> "إرفاق"; "fr" -> "Joindre"; else -> "Attach" },
                            tint = colors.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    OutlinedTextField(
                        value = replyText,
                        onValueChange = { replyText = it },
                        placeholder = {
                            Text(
                                when (lang) { "ar" -> "اكتب رداً..."; "fr" -> "Répondre..."; else -> "Write a reply..." },
                                fontSize = 13.sp
                            )
                        },
                        maxLines = 4,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = {
                            if ((replyText.isBlank() && attachmentUri == null) || isSending) return@IconButton
                            isSending = true
                            val txt = replyText.ifBlank { attachmentLabel }
                            val att = attachmentUri
                            scope.launch {
                                val res = FeedbackServerChecker.sendReply(context, currentTicket, txt, att)
                                isSending = false
                                res.onSuccess { sent ->
                                    replyText = ""
                                    attachmentUri = null
                                    attachmentLabel = ""
                                    messages = messages + sent
                                    val updated = currentTicket.copy(status = TicketStatus.OPEN, updatedAt = sent.createdAt, lastMessage = sent.body)
                                    currentTicket = updated
                                    onTicketUpdated(updated)
                                }.onFailure { err ->
                                    val fallbackErr = when (lang) { "ar" -> "فشل الإرسال"; "fr" -> "Échec"; else -> "Failed" }
                                    Toast.makeText(context, err.message ?: fallbackErr, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(colors.primary)
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(color = colors.onPrimary, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = when (lang) { "ar" -> "إرسال"; "fr" -> "Envoyer"; else -> "Send" },
                                tint = colors.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    viewingMedia?.let { (mediaUrl, mediaName) ->
        MediaViewerDialog(
            url = mediaUrl,
            name = mediaName,
            lang = lang,
            onDismiss = { viewingMedia = null }
        )
    }
}

@Composable
private fun MediaViewerDialog(
    url: String,
    name: String,
    lang: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lower = (url + " " + name).lowercase(Locale.US)
    val isVideo = lower.contains(".mp4") || lower.contains(".mov") || lower.contains(".mkv") ||
        lower.contains(".webm") || lower.contains(".3gp") || lower.contains(".avi")

    var bitmap by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var isLoading by remember(url) { mutableStateOf(!isVideo) }
    var loadError by remember(url) { mutableStateOf(false) }

    if (!isVideo) {
        LaunchedEffect(url) {
            isLoading = true
            loadError = false
            val bmp = withContext(Dispatchers.IO) {
                try {
                    URL(url).openStream().use { BitmapFactory.decodeStream(it) }
                } catch (_: Exception) {
                    null
                }
            }
            bitmap = bmp
            loadError = bmp == null
            isLoading = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0A0E17)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF111827))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = when (lang) { "ar" -> "إغلاق"; "fr" -> "Fermer"; else -> "Close" },
                                tint = Color.White
                            )
                        }
                        Text(
                            text = name,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } catch (_: Exception) {}
                    }) {
                        Icon(
                            Icons.Default.OpenInBrowser,
                            contentDescription = when (lang) { "ar" -> "فتح خارجياً"; "fr" -> "Ouvrir en externe"; else -> "Open Externally" },
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isVideo) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    val controller = MediaController(ctx)
                                    controller.setAnchorView(this)
                                    setMediaController(controller)
                                    setVideoURI(Uri.parse(url))
                                    setOnPreparedListener { mp ->
                                        mp.isLooping = true
                                        start()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (isLoading) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    } else if (bitmap != null) {
                        Image(
                            bitmap = bitmap!!.asImageBitmap(),
                            contentDescription = name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (loadError) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                when (lang) {
                                    "ar" -> "تعذّر تحميل المعاينة داخل التطبيق"
                                    "fr" -> "Impossible de charger l'aperçu dans l'application"
                                    else -> "Could not load preview in-app"
                                },
                                color = Color.White.copy(alpha = 0.7f),
                                fontSize = 13.sp
                            )
                            Button(onClick = {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                } catch (_: Exception) {}
                            }) {
                                Text(when (lang) { "ar" -> "فتح خارجياً"; "fr" -> "Ouvrir en externe"; else -> "Open Externally" })
                            }
                        }
                    }
                }
            }
        }
    }
}
