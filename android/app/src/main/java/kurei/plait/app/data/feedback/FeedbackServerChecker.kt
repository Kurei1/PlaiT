package kurei.plait.app.data.feedback

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import kurei.plait.app.BuildConfig
import kurei.plait.app.data.remote.PlaitNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/**
 * Feedback & Tickets client for PlaiT:
 * - Primary DB/Chat: Supabase Postgres (unlimited free-tier API reads/writes, app_id = "plait")
 * - Automatic Fallback/Overflow: Firebase Firestore (apps/plait/{bug|feature|question|review}/{ticketId})
 * - Attachment Storage: Supabase Storage bucket "Mello-tickts" under "plait/{ticketId}/..." (max 5 MB)
 * - Silent 24-hour response check: avoids live listeners and avoids reading DB on every open.
 *   Only checks active tickets once every 24h (1 row/doc read per open ticket; only reads messages if updated).
 */
object FeedbackServerChecker {

    const val APP_ID = "plait"
    const val FIRESTORE_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L // 24 hours (quota saver)
    const val SUPABASE_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L   // 6 hours (+ every app launch)

    @Volatile
    private var checkedSupabaseThisProcess = false

    private const val PREFS_NAME = "plait_feedback_cache"
    private const val KEY_OWNER_ID = "owner_id"
    private const val KEY_TICKETS_JSON = "cached_tickets_v1"
    private const val KEY_DELETED_TICKET_IDS = "deleted_ticket_ids_v1"
    private const val KEY_MESSAGES_PREFIX = "cached_msgs_v1_"
    private const val KEY_LAST_CHECK_MS = "last_response_check_ms_v1"
    private const val KEY_LAST_SUPA_CHECK_MS = "last_supa_response_check_ms_v1"
    private const val KEY_NOTIFIED_ADMIN_MSG_IDS = "notified_admin_msg_ids_v1"
    private const val KEY_SUPA_ACCESS_TOKEN = "supa_access_token"
    private const val KEY_SUPA_REFRESH_TOKEN = "supa_refresh_token"
    private const val KEY_SUPA_USER_ID = "supa_user_id"
    private const val BUCKET_NAME = "Mello-tickts"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    // Accept up to 6 MB (Supabase bucket limit) while keeping UI note at 5 MB
    const val MAX_ATTACHMENT_BYTES = 6L * 1024L * 1024L

    @Volatile
    private var supabaseDegradedUntilMs: Long = 0L

    private fun isSupabaseDegraded(): Boolean = System.currentTimeMillis() < supabaseDegradedUntilMs

    /** Server detector: true when Supabase is configured & healthy (primary), false when fallen back to Firestore. */
    fun isUsingSupabasePrimary(): Boolean =
        BuildConfig.SUPABASE_URL.isNotBlank() &&
            BuildConfig.SUPABASE_PUBLISHABLE_KEY.isNotBlank() &&
            !isSupabaseDegraded()

    private fun markSupabaseDegraded() {
        supabaseDegradedUntilMs = System.currentTimeMillis() + 10L * 60L * 1000L
    }

    private fun projectId(): String =
        runCatching { FirebaseApp.getInstance().options.projectId }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "tickets-dfc9e"

    private fun firestoreBaseUrl(): String =
        "https://firestore.googleapis.com/v1/projects/${projectId()}/databases/(default)/documents"

    private fun collectionFor(category: TicketCategory): String = "apps/$APP_ID/${category.code}"

    // --- Auth helpers ---

    private suspend fun getFirebaseIdToken(): String? = withContext(Dispatchers.IO) {
        try {
            val auth = FirebaseAuth.getInstance()
            val user = auth.currentUser ?: auth.signInAnonymously().await().user
            user?.getIdToken(false)?.await()?.token
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getOrCreateFirebaseOwnerId(context: Context): String = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cached = prefs.getString(KEY_OWNER_ID, "").orEmpty()

        try {
            val auth = FirebaseAuth.getInstance()
            val uid = auth.currentUser?.uid ?: auth.signInAnonymously().await().user?.uid
            if (!uid.isNullOrBlank()) {
                if (cached != uid) prefs.edit().putString(KEY_OWNER_ID, uid).apply()
                return@withContext uid
            }
        } catch (_: Exception) {
        }

        if (cached.isNotBlank()) return@withContext cached
        val generated = "u_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        prefs.edit().putString(KEY_OWNER_ID, generated).apply()
        generated
    }

    /**
     * Ensures a valid Supabase Anonymous Auth session and returns (userId, accessToken).
     * Automatically refreshes expired JWTs if [forceRefresh] is true.
     */
    private suspend fun ensureSupabaseSession(
        context: Context,
        forceRefresh: Boolean = false
    ): Pair<String, String>? = withContext(Dispatchers.IO) {
        val supaUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val supaKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (supaUrl.isBlank() || supaKey.isBlank()) return@withContext null

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedToken = prefs.getString(KEY_SUPA_ACCESS_TOKEN, "").orEmpty()
        val cachedUid = prefs.getString(KEY_SUPA_USER_ID, "").orEmpty()
        val cachedRefresh = prefs.getString(KEY_SUPA_REFRESH_TOKEN, "").orEmpty()

        if (!forceRefresh && cachedToken.isNotBlank() && cachedUid.isNotBlank()) {
            return@withContext cachedUid to cachedToken
        }

        // Try refreshing existing anonymous session first
        if (cachedRefresh.isNotBlank()) {
            try {
                val payload = JSONObject().put("refresh_token", cachedRefresh)
                val req = Request.Builder()
                    .url("$supaUrl/auth/v1/token?grant_type=refresh_token")
                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                    .header("apikey", supaKey)
                    .build()
                PlaitNetwork.client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val obj = JSONObject(resp.body?.string().orEmpty())
                        val token = obj.optString("access_token", "")
                        val refresh = obj.optString("refresh_token", cachedRefresh)
                        val uid = obj.optJSONObject("user")?.optString("id", "").orEmpty().ifBlank { cachedUid }
                        if (token.isNotBlank() && uid.isNotBlank()) {
                            prefs.edit()
                                .putString(KEY_SUPA_ACCESS_TOKEN, token)
                                .putString(KEY_SUPA_REFRESH_TOKEN, refresh)
                                .putString(KEY_SUPA_USER_ID, uid)
                                .apply()
                            return@withContext uid to token
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Create a fresh anonymous session
        try {
            val req = Request.Builder()
                .url("$supaUrl/auth/v1/signup")
                .post("{}".toRequestBody(JSON_MEDIA))
                .header("apikey", supaKey)
                .build()
            PlaitNetwork.client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val token = obj.optString("access_token", "")
                    val refresh = obj.optString("refresh_token", "")
                    val uid = obj.optJSONObject("user")?.optString("id", "").orEmpty()
                    if (token.isNotBlank() && uid.isNotBlank()) {
                        prefs.edit()
                            .putString(KEY_SUPA_ACCESS_TOKEN, token)
                            .putString(KEY_SUPA_REFRESH_TOKEN, refresh)
                            .putString(KEY_SUPA_USER_ID, uid)
                            .apply()
                        return@withContext uid to token
                    }
                }
            }
        } catch (_: Exception) {
        }

        null
    }

    /**
     * Uploads an attachment (<= 5 MB UI / 6 MB hard) to Supabase Storage under plait/{ticketId}/...
     */
    suspend fun uploadAttachment(
        context: Context,
        ticketId: String,
        uri: Uri
    ): Result<Triple<String, String, Long>> = withContext(Dispatchers.IO) {
        try {
            val supaUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
            val supaKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
            if (supaUrl.isBlank() || supaKey.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Attachment storage is not configured."))
            }

            var displayName = "attachment"
            var reportedSize = -1L
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: "attachment"
                    if (sizeIdx >= 0) reportedSize = cursor.getLong(sizeIdx)
                }
            }

            if (reportedSize > MAX_ATTACHMENT_BYTES) {
                return@withContext Result.failure(IllegalArgumentException("File exceeds 5 MB limit."))
            }

            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext Result.failure(IllegalStateException("Unable to read selected file."))

            if (bytes.size.toLong() > MAX_ATTACHMENT_BYTES) {
                return@withContext Result.failure(IllegalArgumentException("File exceeds 5 MB limit."))
            }

            val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val objectPath = "$APP_ID/$ticketId/${UUID.randomUUID().toString().take(8)}_$safeName"
            val bearer = ensureSupabaseSession(context)?.second ?: supaKey

            val uploadUrl = "$supaUrl/storage/v1/object/$BUCKET_NAME/$objectPath"
            val req = Request.Builder()
                .url(uploadUrl)
                .post(bytes.toRequestBody(mimeType.toMediaType()))
                .header("apikey", supaKey)
                .header("Authorization", "Bearer $bearer")
                .header("x-upsert", "true")
                .build()

            PlaitNetwork.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string() ?: "HTTP ${resp.code}"
                    return@withContext Result.failure(IllegalStateException("Upload failed (${resp.code}): $err"))
                }
            }

            val publicUrl = "$supaUrl/storage/v1/object/public/$BUCKET_NAME/$objectPath"
            Result.success(Triple(publicUrl, displayName, bytes.size.toLong()))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Creates a new ticket:
     * 1. Tries Supabase Postgres FIRST (unlimited API reads/writes, app_id = "plait").
     * 2. Automatically falls back to Firebase Firestore (apps/plait/{category}/{ticketId}) on any error.
     */
    suspend fun createTicket(
        context: Context,
        category: TicketCategory,
        subject: String,
        messageText: String,
        attachmentUri: Uri? = null,
        rating: Float? = null
    ): Result<FeedbackTicket> = withContext(Dispatchers.IO) {
        val cleanSubject = subject.trim().take(120)
        val ticketId = "PT-" + UUID.randomUUID().toString().replace("-", "").take(6).uppercase()
        val now = System.currentTimeMillis()
        val normalizedRating = if (category == TicketCategory.REVIEW && rating != null) {
            (Math.round(rating.coerceIn(0.5f, 5.0f) * 2f) / 2f)
        } else null
        val deviceInfo = if (category == TicketCategory.REVIEW) {
            normalizedRating?.let { String.format(java.util.Locale.US, "rating:%.1f", it) } ?: ""
        } else {
            DeviceInfoHelper.currentDeviceSummary()
        }
        val col = collectionFor(category)

        var attUrl: String? = null
        var attName: String? = null
        var attSize: Long? = null
        if (attachmentUri != null) {
            val up = uploadAttachment(context, ticketId, attachmentUri)
            if (up.isFailure) return@withContext Result.failure(up.exceptionOrNull()!!)
            val (u, n, s) = up.getOrThrow()
            attUrl = u
            attName = n
            attSize = s
        }

        val msg = FeedbackMessage(
            id = "msg_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            ticketId = ticketId,
            sender = "user",
            body = messageText.trim(),
            attachmentUrl = attUrl,
            attachmentName = attName,
            attachmentSize = attSize,
            createdAt = now
        )

        // 1. Primary: Supabase Postgres
        if (!isSupabaseDegraded()) {
            try {
                val (supaUid, supaToken) = ensureSupabaseSession(context)
                    ?: throw IllegalStateException("Supabase anonymous auth unavailable")
                val supaTicket = FeedbackTicket(
                    id = ticketId,
                    ownerId = supaUid,
                    subject = cleanSubject,
                    category = category,
                    deviceInfo = deviceInfo,
                    status = TicketStatus.OPEN,
                    createdAt = now,
                    updatedAt = now,
                    lastMessage = messageText.trim(),
                    backend = FeedbackBackend.SUPABASE_POSTGRES,
                    collection = col,
                    rating = normalizedRating
                )
                try {
                    createTicketInSupabase(supaToken, supaTicket, msg)
                } catch (authErr: Exception) {
                    if (isAuthError(authErr)) {
                        val (refreshedUid, refreshedToken) = ensureSupabaseSession(context, forceRefresh = true)
                            ?: throw authErr
                        val retryTicket = supaTicket.copy(ownerId = refreshedUid)
                        createTicketInSupabase(refreshedToken, retryTicket, msg)
                        cacheTicketLocally(context, retryTicket)
                        saveCachedMessages(context, retryTicket.id, listOf(msg))
                        markCheckedNow(context, now)
                        return@withContext Result.success(retryTicket)
                    } else {
                        throw authErr
                    }
                }
                cacheTicketLocally(context, supaTicket)
                saveCachedMessages(context, supaTicket.id, listOf(msg))
                markCheckedNow(context, now)
                return@withContext Result.success(supaTicket)
            } catch (_: Exception) {
                markSupabaseDegraded()
            }
        }

        // 2. Fallback / Overflow: Firebase Firestore
        return@withContext try {
            val fbOwnerId = getOrCreateFirebaseOwnerId(context)
            val fbTicket = FeedbackTicket(
                id = ticketId,
                ownerId = fbOwnerId,
                subject = cleanSubject,
                category = category,
                deviceInfo = deviceInfo,
                status = TicketStatus.OPEN,
                createdAt = now,
                updatedAt = now,
                lastMessage = messageText.trim(),
                backend = FeedbackBackend.FIREBASE_FIRESTORE,
                collection = col,
                rating = normalizedRating
            )
            createTicketInFirestore(fbTicket, msg)
            cacheTicketLocally(context, fbTicket)
            saveCachedMessages(context, fbTicket.id, listOf(msg))
            markCheckedNow(context, now)
            Result.success(fbTicket)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Sends a follow-up user reply on the ticket's active backend and updates local cache immediately.
     */
    suspend fun sendReply(
        context: Context,
        ticket: FeedbackTicket,
        messageText: String,
        attachmentUri: Uri? = null
    ): Result<FeedbackMessage> = withContext(Dispatchers.IO) {
        if (ticket.status == TicketStatus.CLOSED) {
            return@withContext Result.failure(IllegalStateException("Ticket is closed."))
        }

        var attUrl: String? = null
        var attName: String? = null
        var attSize: Long? = null
        if (attachmentUri != null) {
            val up = uploadAttachment(context, ticket.id, attachmentUri)
            if (up.isFailure) return@withContext Result.failure(up.exceptionOrNull()!!)
            val (u, n, s) = up.getOrThrow()
            attUrl = u
            attName = n
            attSize = s
        }

        val now = System.currentTimeMillis()
        val msg = FeedbackMessage(
            id = "msg_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            ticketId = ticket.id,
            sender = "user",
            body = messageText.trim(),
            attachmentUrl = attUrl,
            attachmentName = attName,
            attachmentSize = attSize,
            createdAt = now
        )
        val updatedTicket = ticket.copy(status = TicketStatus.OPEN, updatedAt = now, lastMessage = msg.body)

        if (ticket.backend == FeedbackBackend.SUPABASE_POSTGRES) {
            return@withContext try {
                val (_, token) = ensureSupabaseSession(context)
                    ?: throw IllegalStateException("Supabase session unavailable")
                try {
                    sendReplyInSupabase(token, ticket.id, msg)
                } catch (authErr: Exception) {
                    if (isAuthError(authErr)) {
                        val (_, refreshed) = ensureSupabaseSession(context, forceRefresh = true) ?: throw authErr
                        sendReplyInSupabase(refreshed, ticket.id, msg)
                    } else {
                        throw authErr
                    }
                }
                appendMessageLocally(context, ticket.id, msg)
                cacheTicketLocally(context, updatedTicket)
                Result.success(msg)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        return@withContext try {
            sendReplyInFirestore(ticket, msg)
            appendMessageLocally(context, ticket.id, msg)
            cacheTicketLocally(context, updatedTicket)
            Result.success(msg)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getCachedTickets(context: Context): List<FeedbackTicket> {
        val deleted = getDeletedTicketIds(context)
        return loadCachedTickets(context)
            .filterNot { it.id in deleted }
            .sortedByDescending { it.updatedAt }
    }

    fun getCachedMessages(context: Context, ticketId: String): List<FeedbackMessage> =
        loadCachedMessages(context, ticketId)

    fun getLastCheckMs(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK_MS, 0L)

    private fun markCheckedNow(context: Context, nowMs: Long = System.currentTimeMillis()) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_CHECK_MS, nowMs).apply()
    }

    /**
     * Backend-aware response checker:
     * - Supabase tickets: checks on every fresh app launch AND every 6 hours (unlimited free-tier API).
     * - Firestore tickets: checks silently only once every 24 hours (protects Firestore daily read quota).
     */
    suspend fun silentCheckForResponsesIfDue(
        context: Context,
        force: Boolean = false
    ): List<FeedbackTicket> = withContext(Dispatchers.IO) {
        val localTickets = getCachedTickets(context)
        val candidateTickets = if (force) localTickets else localTickets.filter { it.status != TicketStatus.CLOSED }
        if (candidateTickets.isEmpty()) return@withContext localTickets

        val now = System.currentTimeMillis()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastFbCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        val lastSupaCheck = prefs.getLong(KEY_LAST_SUPA_CHECK_MS, 0L)

        val supaDue = force || !checkedSupabaseThisProcess || lastSupaCheck == 0L || (now - lastSupaCheck) >= SUPABASE_CHECK_INTERVAL_MS
        val fbDue = force || lastFbCheck == 0L || (now - lastFbCheck) >= FIRESTORE_CHECK_INTERVAL_MS

        val toCheck = candidateTickets.filter { t ->
            if (t.backend == FeedbackBackend.SUPABASE_POSTGRES) supaDue else fbDue
        }
        if (toCheck.isEmpty()) return@withContext localTickets

        val edit = prefs.edit()
        if (toCheck.any { it.backend == FeedbackBackend.SUPABASE_POSTGRES }) {
            checkedSupabaseThisProcess = true
            edit.putLong(KEY_LAST_SUPA_CHECK_MS, now)
        }
        if (toCheck.any { it.backend == FeedbackBackend.FIREBASE_FIRESTORE }) {
            edit.putLong(KEY_LAST_CHECK_MS, now)
        }
        edit.apply()

        val updatedMap = linkedMapOf<String, FeedbackTicket>()
        for (t in localTickets) updatedMap[t.id] = t

        coroutineScope {
            toCheck.map { local ->
                async {
                    withTimeoutOrNull(6000L) {
                        checkSingleTicketForResponse(context, local, force = force)
                    }
                }
            }.awaitAll().filterNotNull().forEach { refreshed ->
                updatedMap[refreshed.id] = refreshed
            }
        }

        val sorted = updatedMap.values.sortedByDescending { it.updatedAt }
        saveCachedTickets(context, sorted)
        sorted
    }

    /**
     * Runs the silent 24h check and returns any tickets that received a new admin reply
     * which hasn't been notified in-app yet, marking those admin message IDs as notified.
     */
    suspend fun silentCheckAndCollectNewReplies(
        context: Context,
        force: Boolean = false
    ): List<Pair<FeedbackTicket, FeedbackMessage>> = withContext(Dispatchers.IO) {
        val tickets = silentCheckForResponsesIfDue(context, force)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val alreadyNotified = (prefs.getStringSet(KEY_NOTIFIED_ADMIN_MSG_IDS, emptySet()) ?: emptySet()).toMutableSet()
        val newReplies = mutableListOf<Pair<FeedbackTicket, FeedbackMessage>>()

        for (t in tickets) {
            val msgs = loadCachedMessages(context, t.id)
            val latestAdmin = msgs.lastOrNull { it.sender == "admin" } ?: continue
            if (latestAdmin.id !in alreadyNotified) {
                alreadyNotified.add(latestAdmin.id)
                newReplies.add(t to latestAdmin)
            }
        }

        if (newReplies.isNotEmpty()) {
            prefs.edit().putStringSet(KEY_NOTIFIED_ADMIN_MSG_IDS, alreadyNotified).apply()
        }
        newReplies
    }

    private suspend fun checkSingleTicketForResponse(
        context: Context,
        local: FeedbackTicket,
        force: Boolean = false
    ): FeedbackTicket? {
        if (local.backend == FeedbackBackend.SUPABASE_POSTGRES) {
            return try {
                var token = ensureSupabaseSession(context)?.second ?: return null
                val supaUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
                val supaKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
                val encodedId = URLEncoder.encode(local.id, "UTF-8")
                val ticketUrl = "$supaUrl/rest/v1/tickets?id=eq.$encodedId&select=*"
                val raw = try {
                    getJson(ticketUrl, supaKey, token)
                } catch (authErr: Exception) {
                    if (isAuthError(authErr)) {
                        token = ensureSupabaseSession(context, forceRefresh = true)?.second ?: return null
                        getJson(ticketUrl, supaKey, token)
                    } else {
                        throw authErr
                    }
                }
                val arr = JSONArray(raw)
                if (arr.length() == 0) return null
                val row = arr.getJSONObject(0)
                val remoteStatus = TicketStatus.fromCode(row.optString("status", local.status.code))
                val remoteUpdatedAt = row.optLong("updated_at", local.updatedAt)
                val remoteLastMessage = row.optString("last_message", local.lastMessage)
                val remoteSubject = row.optString("subject", "").ifBlank { local.subject }

                val changed = remoteUpdatedAt > local.updatedAt ||
                    remoteStatus != local.status ||
                    remoteLastMessage != local.lastMessage ||
                    remoteSubject != local.subject

                val updated = local.copy(
                    subject = remoteSubject,
                    status = remoteStatus,
                    updatedAt = maxOf(remoteUpdatedAt, local.updatedAt),
                    lastMessage = remoteLastMessage
                )

                if (force || changed || loadCachedMessages(context, local.id).isEmpty()) {
                    val msgs = fetchMessagesFromSupabase(token, local.id)
                    if (msgs.isNotEmpty()) saveCachedMessages(context, local.id, msgs)
                }
                updated
            } catch (_: Exception) {
                null
            }
        }

        // Firestore check (overflow / legacy tickets)
        return try {
            val token = getFirebaseIdToken()
            val docUrl = "${firestoreBaseUrl()}/${local.effectiveCollection()}/${local.id}"
            val docJson = firestoreGet(docUrl, token) ?: return null
            val fields = docJson.optJSONObject("fields") ?: return null

            val remoteStatus = TicketStatus.fromCode(fsStr(fields, "status").ifBlank { local.status.code })
            val remoteUpdatedAt = fsLong(fields, "updatedAt").takeIf { it > 0L } ?: local.updatedAt
            val remoteLastMessage = fsStr(fields, "lastMessage").ifBlank { local.lastMessage }
            val remoteSubject = fsStr(fields, "subject").ifBlank { local.subject }

            val changed = remoteUpdatedAt > local.updatedAt ||
                remoteStatus != local.status ||
                remoteLastMessage != local.lastMessage ||
                remoteSubject != local.subject

            val updated = local.copy(
                subject = remoteSubject,
                status = remoteStatus,
                updatedAt = maxOf(remoteUpdatedAt, local.updatedAt),
                lastMessage = remoteLastMessage
            )

            if (changed || loadCachedMessages(context, local.id).isEmpty()) {
                val msgs = fetchMessagesFromFirestore(updated, token)
                if (msgs.isNotEmpty()) saveCachedMessages(context, local.id, msgs)
            }
            updated
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Soft-deletes a ticket on the server (`deleted_by_user = true`, `tag = "deleted"`)
     * while removing it completely from the user's device.
     */
    suspend fun deleteTicket(context: Context, ticket: FeedbackTicket) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val deleted = (prefs.getStringSet(KEY_DELETED_TICKET_IDS, emptySet()) ?: emptySet()).toMutableSet()
        deleted.add(ticket.id)
        prefs.edit()
            .putStringSet(KEY_DELETED_TICKET_IDS, deleted)
            .remove(KEY_MESSAGES_PREFIX + ticket.id)
            .apply()
        val remaining = loadCachedTickets(context).filterNot { it.id == ticket.id }
        saveCachedTickets(context, remaining)

        val now = System.currentTimeMillis()
        if (ticket.backend == FeedbackBackend.SUPABASE_POSTGRES) {
            runCatching {
                val supaUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
                val supaKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
                val token = ensureSupabaseSession(context)?.second ?: return@runCatching
                val encodedId = URLEncoder.encode(ticket.id, "UTF-8")
                val patch = JSONObject()
                    .put("deleted_by_user", true)
                    .put("tag", "deleted")
                    .put("deleted_at", now)
                patchJson("$supaUrl/rest/v1/tickets?id=eq.$encodedId", supaKey, token, patch)
            }
        } else {
            runCatching {
                val token = getFirebaseIdToken()
                val url = "${firestoreBaseUrl()}/${ticket.effectiveCollection()}/${ticket.id}" +
                    "?updateMask.fieldPaths=deletedByUser&updateMask.fieldPaths=tag&updateMask.fieldPaths=deletedAt"
                val fields = JSONObject()
                    .put("deletedByUser", fsBoolVal(true))
                    .put("tag", fsStringVal("deleted"))
                    .put("deletedAt", fsIntVal(now))
                firestorePatch(url, fields, token)
            }
        }
    }

    private fun isAuthError(t: Throwable): Boolean {
        val m = (t.message ?: "").lowercase()
        return m.contains("401") || m.contains("jwt") || m.contains("expired")
    }

    // --- Supabase REST helpers (Primary) ---

    private fun createTicketInSupabase(bearer: String, ticket: FeedbackTicket, firstMsg: FeedbackMessage) {
        val supaUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val supaKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY

        val tJson = JSONObject().apply {
            put("id", ticket.id)
            put("app_id", APP_ID)
            put("owner_id", ticket.ownerId)
            if (ticket.subject.isNotBlank()) put("subject", ticket.subject)
            put("category", ticket.category.code)
            put("device_info", ticket.deviceInfo)
            put("status", ticket.status.code)
            put("last_message", ticket.lastMessage)
            put("deleted_by_user", false)
            put("created_at", ticket.createdAt)
            put("updated_at", ticket.updatedAt)
        }
        try {
            postJson("$supaUrl/rest/v1/tickets", supaKey, bearer, tJson)
        } catch (err: Exception) {
            val msgStr = (err.message ?: "")
            if (ticket.subject.isNotBlank() && (msgStr.contains("PGRST204") || msgStr.contains("subject"))) {
                tJson.remove("subject")
                postJson("$supaUrl/rest/v1/tickets", supaKey, bearer, tJson)
            } else {
                throw err
            }
        }
        sendReplyInSupabase(bearer, ticket.id, firstMsg)
    }

    private fun sendReplyInSupabase(bearer: String, ticketId: String, msg: FeedbackMessage) {
        val supaUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val supaKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY

        val mJson = JSONObject().apply {
            put("id", msg.id)
            put("ticket_id", ticketId)
            put("sender", msg.sender)
            put("body", msg.body)
            if (msg.attachmentUrl != null) put("attachment_url", msg.attachmentUrl)
            if (msg.attachmentName != null) put("attachment_name", msg.attachmentName)
            if (msg.attachmentSize != null) put("attachment_size", msg.attachmentSize)
            put("created_at", msg.createdAt)
        }
        postJson("$supaUrl/rest/v1/ticket_messages", supaKey, bearer, mJson)

        val encodedId = URLEncoder.encode(ticketId, "UTF-8")
        val patch = JSONObject()
            .put("status", TicketStatus.OPEN.code)
            .put("updated_at", msg.createdAt)
            .put("last_message", msg.body.take(120))
        patchJson("$supaUrl/rest/v1/tickets?id=eq.$encodedId", supaKey, bearer, patch)
    }

    private fun fetchMessagesFromSupabase(bearer: String, ticketId: String): List<FeedbackMessage> {
        val supaUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val supaKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (supaUrl.isBlank() || supaKey.isBlank()) return emptyList()
        val encodedId = URLEncoder.encode(ticketId, "UTF-8")
        val url = "$supaUrl/rest/v1/ticket_messages?ticket_id=eq.$encodedId&order=created_at.asc"
        val body = getJson(url, supaKey, bearer)
        val arr = JSONArray(body)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            FeedbackMessage(
                id = o.getString("id"),
                ticketId = ticketId,
                sender = o.optString("sender", "user"),
                body = o.optString("body", ""),
                attachmentUrl = o.optString("attachment_url", "").ifBlank { null },
                attachmentName = o.optString("attachment_name", "").ifBlank { null },
                attachmentSize = if (o.has("attachment_size") && !o.isNull("attachment_size")) o.optLong("attachment_size") else null,
                createdAt = o.optLong("created_at", 0L)
            )
        }
    }

    private fun postJson(urlStr: String, apiKey: String, bearer: String, payload: JSONObject) {
        val req = Request.Builder()
            .url(urlStr)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $bearer")
            .header("Prefer", "return=minimal")
            .build()
        PlaitNetwork.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string() ?: "HTTP ${resp.code}"
                throw IllegalStateException("Supabase HTTP ${resp.code}: $err")
            }
        }
    }

    private fun patchJson(urlStr: String, apiKey: String, bearer: String, payload: JSONObject) {
        val req = Request.Builder()
            .url(urlStr)
            .patch(payload.toString().toRequestBody(JSON_MEDIA))
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $bearer")
            .header("Prefer", "return=minimal")
            .build()
        PlaitNetwork.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string() ?: "HTTP ${resp.code}"
                throw IllegalStateException("Supabase HTTP ${resp.code}: $err")
            }
        }
    }

    private fun getJson(urlStr: String, apiKey: String, bearer: String): String {
        val req = Request.Builder()
            .url(urlStr)
            .get()
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $bearer")
            .build()
        PlaitNetwork.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string() ?: "HTTP ${resp.code}"
                throw IllegalStateException("Supabase HTTP ${resp.code}: $err")
            }
            return resp.body?.string().orEmpty()
        }
    }

    // --- Firestore REST v1 helpers (Automatic Fallback / Overflow) ---

    private fun fsStringVal(v: String) = JSONObject().put("stringValue", v)
    private fun fsIntVal(v: Long) = JSONObject().put("integerValue", v.toString())
    private fun fsBoolVal(v: Boolean) = JSONObject().put("booleanValue", v)
    private fun fsNullVal() = JSONObject().put("nullValue", JSONObject.NULL)

    private fun fsStr(fields: JSONObject, key: String): String =
        fields.optJSONObject(key)?.optString("stringValue", "").orEmpty()

    private fun fsOptStr(fields: JSONObject, key: String): String? =
        fields.optJSONObject(key)?.optString("stringValue", "")?.takeIf { it.isNotBlank() }

    private fun fsLong(fields: JSONObject, key: String): Long {
        val obj = fields.optJSONObject(key) ?: return 0L
        return obj.optString("integerValue", "").toLongOrNull()
            ?: obj.optLong("integerValue", 0L)
    }

    private fun firestorePatch(url: String, fields: JSONObject, idToken: String?) {
        val payload = JSONObject().put("fields", fields)
        val req = Request.Builder()
            .url(url)
            .patch(payload.toString().toRequestBody(JSON_MEDIA))
            .apply { if (!idToken.isNullOrBlank()) header("Authorization", "Bearer $idToken") }
            .build()
        PlaitNetwork.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string() ?: "HTTP ${resp.code}"
                throw IllegalStateException("Firestore HTTP ${resp.code}: $err")
            }
        }
    }

    private fun firestoreGet(url: String, idToken: String?): JSONObject? {
        val req = Request.Builder()
            .url(url)
            .get()
            .apply { if (!idToken.isNullOrBlank()) header("Authorization", "Bearer $idToken") }
            .build()
        PlaitNetwork.client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) {
                val err = resp.body?.string() ?: "HTTP ${resp.code}"
                throw IllegalStateException("Firestore HTTP ${resp.code}: $err")
            }
            return JSONObject(resp.body?.string().orEmpty())
        }
    }

    private suspend fun createTicketInFirestore(ticket: FeedbackTicket, firstMsg: FeedbackMessage) {
        val token = getFirebaseIdToken()
        val base = firestoreBaseUrl()

        runCatching {
            val appFields = JSONObject()
                .put("appId", fsStringVal(APP_ID))
                .put("name", fsStringVal("PlaiT"))
                .put("updatedAt", fsIntVal(ticket.updatedAt))
            firestorePatch(
                "$base/apps/$APP_ID?updateMask.fieldPaths=appId&updateMask.fieldPaths=name&updateMask.fieldPaths=updatedAt",
                appFields,
                token
            )
        }

        val ticketFields = JSONObject()
            .put("id", fsStringVal(ticket.id))
            .put("appId", fsStringVal(APP_ID))
            .put("ownerId", fsStringVal(ticket.ownerId))
            .put("subject", fsStringVal(ticket.subject))
            .put("category", fsStringVal(ticket.category.code))
            .put("deviceInfo", fsStringVal(ticket.deviceInfo))
            .put("status", fsStringVal(ticket.status.code))
            .put("createdAt", fsIntVal(ticket.createdAt))
            .put("updatedAt", fsIntVal(ticket.updatedAt))
            .put("lastMessage", fsStringVal(ticket.lastMessage))

        firestorePatch("$base/${ticket.effectiveCollection()}/${ticket.id}", ticketFields, token)
        sendReplyInFirestore(ticket, firstMsg, token)
    }

    private suspend fun sendReplyInFirestore(
        ticket: FeedbackTicket,
        msg: FeedbackMessage,
        existingToken: String? = null
    ) {
        val token = existingToken ?: getFirebaseIdToken()
        val base = firestoreBaseUrl()
        val col = ticket.effectiveCollection()

        val msgFields = JSONObject()
            .put("id", fsStringVal(msg.id))
            .put("ticketId", fsStringVal(msg.ticketId))
            .put("sender", fsStringVal(msg.sender))
            .put("body", fsStringVal(msg.body))
            .put("attachmentUrl", if (msg.attachmentUrl != null) fsStringVal(msg.attachmentUrl) else fsNullVal())
            .put("attachmentName", if (msg.attachmentName != null) fsStringVal(msg.attachmentName) else fsNullVal())
            .put("attachmentSize", if (msg.attachmentSize != null) fsIntVal(msg.attachmentSize) else fsNullVal())
            .put("createdAt", fsIntVal(msg.createdAt))

        firestorePatch("$base/$col/${ticket.id}/messages/${msg.id}", msgFields, token)

        val updateFields = JSONObject()
            .put("status", fsStringVal(TicketStatus.OPEN.code))
            .put("updatedAt", fsIntVal(msg.createdAt))
            .put("lastMessage", fsStringVal(msg.body))
        firestorePatch(
            "$base/$col/${ticket.id}?updateMask.fieldPaths=status&updateMask.fieldPaths=updatedAt&updateMask.fieldPaths=lastMessage",
            updateFields,
            token
        )
    }

    private fun fetchMessagesFromFirestore(ticket: FeedbackTicket, idToken: String?): List<FeedbackMessage> {
        val url = "${firestoreBaseUrl()}/${ticket.effectiveCollection()}/${ticket.id}/messages?pageSize=200"
        val json = firestoreGet(url, idToken) ?: return emptyList()
        val docs = json.optJSONArray("documents") ?: return emptyList()
        val list = mutableListOf<FeedbackMessage>()
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val fields = doc.optJSONObject("fields") ?: continue
            val name = doc.optString("name", "")
            val id = fsStr(fields, "id").ifBlank { name.substringAfterLast('/') }
            val sz = fsLong(fields, "attachmentSize").takeIf { it > 0L }
            list.add(
                FeedbackMessage(
                    id = id,
                    ticketId = ticket.id,
                    sender = fsStr(fields, "sender").ifBlank { "user" },
                    body = fsStr(fields, "body"),
                    attachmentUrl = fsOptStr(fields, "attachmentUrl"),
                    attachmentName = fsOptStr(fields, "attachmentName"),
                    attachmentSize = sz,
                    createdAt = fsLong(fields, "createdAt")
                )
            )
        }
        return list.sortedBy { it.createdAt }
    }

    // --- Local cache helpers ---

    private fun cacheTicketLocally(context: Context, ticket: FeedbackTicket) {
        val current = loadCachedTickets(context).filter { it.id != ticket.id } + ticket
        saveCachedTickets(context, current.sortedByDescending { it.updatedAt })
    }

    private fun appendMessageLocally(context: Context, ticketId: String, msg: FeedbackMessage) {
        val current = loadCachedMessages(context, ticketId).filterNot { it.id == msg.id } + msg
        saveCachedMessages(context, ticketId, current.sortedBy { it.createdAt })
    }

    private fun getDeletedTicketIds(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_DELETED_TICKET_IDS, emptySet()) ?: emptySet()

    private fun saveCachedMessages(context: Context, ticketId: String, list: List<FeedbackMessage>) {
        val arr = JSONArray()
        for (m in list) {
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("ticketId", m.ticketId)
                put("sender", m.sender)
                put("body", m.body)
                put("attachmentUrl", m.attachmentUrl ?: JSONObject.NULL)
                put("attachmentName", m.attachmentName ?: JSONObject.NULL)
                put("attachmentSize", m.attachmentSize ?: JSONObject.NULL)
                put("createdAt", m.createdAt)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_MESSAGES_PREFIX + ticketId, arr.toString()).apply()
    }

    private fun loadCachedMessages(context: Context, ticketId: String): List<FeedbackMessage> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MESSAGES_PREFIX + ticketId, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                FeedbackMessage(
                    id = o.getString("id"),
                    ticketId = o.optString("ticketId", ticketId),
                    sender = o.optString("sender", "user"),
                    body = o.optString("body", ""),
                    attachmentUrl = o.optString("attachmentUrl", "").takeIf { it.isNotBlank() && it != "null" },
                    attachmentName = o.optString("attachmentName", "").takeIf { it.isNotBlank() && it != "null" },
                    attachmentSize = if (o.isNull("attachmentSize")) null else o.optLong("attachmentSize"),
                    createdAt = o.optLong("createdAt", 0L)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveCachedTickets(context: Context, list: List<FeedbackTicket>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("ownerId", t.ownerId)
                put("subject", t.subject)
                put("category", t.category.code)
                put("deviceInfo", t.deviceInfo)
                put("status", t.status.code)
                put("createdAt", t.createdAt)
                put("updatedAt", t.updatedAt)
                put("lastMessage", t.lastMessage)
                put("backend", t.backend.name)
                put("collection", t.collection)
                t.effectiveRating()?.let { put("rating", it.toDouble()) }
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_TICKETS_JSON, arr.toString()).apply()
    }

    private fun loadCachedTickets(context: Context): List<FeedbackTicket> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TICKETS_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val di = o.optString("deviceInfo", "")
                val storedRating = if (o.has("rating") && !o.isNull("rating")) {
                    o.optDouble("rating", 0.0).toFloat().takeIf { it in 0.5f..5.0f }
                } else null
                FeedbackTicket(
                    id = o.getString("id"),
                    ownerId = o.optString("ownerId", ""),
                    subject = o.optString("subject", ""),
                    category = TicketCategory.fromCode(o.optString("category", "question")),
                    deviceInfo = di,
                    status = TicketStatus.fromCode(o.optString("status", "open")),
                    createdAt = o.optLong("createdAt", 0L),
                    updatedAt = o.optLong("updatedAt", 0L),
                    lastMessage = o.optString("lastMessage", ""),
                    backend = runCatching { FeedbackBackend.valueOf(o.optString("backend", "SUPABASE_POSTGRES")) }
                        .getOrDefault(FeedbackBackend.SUPABASE_POSTGRES),
                    collection = o.optString("collection", ""),
                    rating = storedRating ?: FeedbackTicket.parseRatingFromDeviceInfo(di)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
