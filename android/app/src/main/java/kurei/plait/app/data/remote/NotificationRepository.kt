package kurei.plait.app.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kurei.plait.app.data.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Dual-source notification repository following the Mello/MealBooker architecture:
 * 1. GitHub notifications (fetched from Kurei1/Notifications/Plait/notifications.json):
 *    - Supports `//` comments in JSON, `"date"` parsing, `"sticky": true`, and 24-hour expiry
 *      for non-evergreen notifications (evergreen types: welcome, tip, update).
 *    - Cached to disk so announcements are available offline immediately on startup.
 * 2. User/local notifications (e.g., new items synced to a playlist):
 *    - Persisted to disk with their real timestamp so they survive restarts.
 * Both sources are merged and sorted strictly by timestamp descending (newest first).
 */
class NotificationRepository(
    private val context: Context,
    private val settings: AppSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cachePrefs = context.getSharedPreferences(CACHE_PREFS_NAME, Context.MODE_PRIVATE)

    private val _notifications = MutableStateFlow<List<RemoteNotificationItem>>(emptyList())
    val notifications: StateFlow<List<RemoteNotificationItem>> = _notifications.asStateFlow()

    private val _hasUnreadNotifications = MutableStateFlow(false)
    val hasUnreadNotifications: StateFlow<Boolean> = _hasUnreadNotifications.asStateFlow()

    @Volatile private var githubNotifs: List<RemoteNotificationItem> = emptyList()
    @Volatile private var userNotifs: MutableList<RemoteNotificationItem> = mutableListOf()
    @Volatile private var lastFetchTimeMs = 0L

    companion object {
        private const val TAG = "NotificationRepo"
        private const val FETCH_COOLDOWN_MS = 30_000L
        private const val MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val MAX_USER_NOTIFS = 100

        private const val PRIMARY_RAW_FEED = "https://raw.githubusercontent.com/Kurei1/Notifications/main/Plait/notifications.json"
        private const val PRIMARY_NOTIF_API = "https://api.github.com/repos/Kurei1/Notifications/contents/Plait/notifications.json"

        private const val CACHE_PREFS_NAME = "plait_notifs_store"
        private const val KEY_CACHED_GITHUB_JSON = "cached_github_notifs_json"
        private const val KEY_SAVED_USER_JSON = "saved_user_notifs_json"

        private val EVERGREEN_TYPES = setOf("welcome", "tip", "update")
        private val DATE_PATTERNS = listOf(
            "yy/MM/dd/HH/mm",
            "yyyy/MM/dd/HH/mm",
            "yy/MM/dd HH:mm",
            "yyyy-MM-dd HH:mm",
        )

        @Volatile
        private var instance: NotificationRepository? = null

        fun getInstance(context: Context, settings: AppSettings): NotificationRepository {
            return instance ?: synchronized(this) {
                instance ?: NotificationRepository(context.applicationContext, settings).also {
                    instance = it
                    it.initialize()
                }
            }
        }
    }

    private fun initialize() {
        // 1. Load persisted user notifications + cached GitHub feed immediately (works offline)
        loadFromDisk()

        // 2. Fetch live remote notifications from GitHub
        refreshNotifications(force = true)

        // 3. Automatically refetch when network connection is restored
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    refreshNotifications(force = false)
                }
            })
        }
    }

    @Synchronized
    private fun loadFromDisk() {
        userNotifs = loadSavedUserNotifs().toMutableList()
        cachePrefs.getString(KEY_CACHED_GITHUB_JSON, null)?.let { cached ->
            githubNotifs = parseGithubNotificationsJson(cached)
        }
        rebuildMergedList()
    }

    fun refreshNotifications(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastFetchTimeMs < FETCH_COOLDOWN_MS)) return
        lastFetchTimeMs = now
        scope.launch {
            fetchRemoteNotifications()
        }
    }

    suspend fun fetchRemoteNotifications(): Boolean = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        val rawUrl = "$PRIMARY_RAW_FEED?t=$nowMs"
        try {
            val req = okhttp3.Request.Builder()
                .url(rawUrl)
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .header("User-Agent", "PlaiT-Android")
                .build()
            PlaitNetwork.client.newCall(req).execute().use { resp ->
                if (resp.code == 200) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        applyGithubFeed(body)
                        Log.d(TAG, "Loaded GitHub notifications from $rawUrl")
                        return@withContext true
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed raw feed $rawUrl: ${e.message}")
        }

        // Fallback: GitHub API endpoint
        try {
            val req = okhttp3.Request.Builder()
                .url(PRIMARY_NOTIF_API)
                .header("Accept", "application/vnd.github.v3+json")
                .header("User-Agent", "PlaiT-Android")
                .build()
            PlaitNetwork.client.newCall(req).execute().use { resp ->
                if (resp.code == 200) {
                    val body = resp.body?.string().orEmpty()
                    val obj = JSONObject(body)
                    val contentBase64 = obj.optString("content", "").replace("\n", "").replace("\r", "")
                    if (contentBase64.isNotBlank()) {
                        val decoded = String(Base64.decode(contentBase64, Base64.DEFAULT), Charsets.UTF_8)
                        applyGithubFeed(decoded)
                        Log.d(TAG, "Loaded GitHub notifications from API")
                        return@withContext true
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed GitHub API: ${e.message}")
        }

        false
    }

    @Synchronized
    private fun applyGithubFeed(rawBody: String) {
        cachePrefs.edit().putString(KEY_CACHED_GITHUB_JSON, rawBody).apply()
        githubNotifs = parseGithubNotificationsJson(rawBody)
        rebuildMergedList()
    }

    private fun parseDateMillis(rawDate: String): Long? {
        val trimmed = rawDate.trim()
        if (trimmed.isEmpty()) return null
        for (pattern in DATE_PATTERNS) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
                sdf.parse(trimmed)?.let { return it.time }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun parseGithubNotificationsJson(rawJson: String): List<RemoteNotificationItem> {
        val result = mutableListOf<RemoteNotificationItem>()
        try {
            val cleanBody = rawJson
                .removePrefix("\uFEFF")
                .lines()
                .filterNot { it.trimStart().startsWith("//") }
                .joinToString("\n")
                .trim()
            if (cleanBody.isEmpty()) return emptyList()

            val arr = when {
                cleanBody.startsWith("[") -> JSONArray(cleanBody)
                cleanBody.startsWith("{") -> JSONObject(cleanBody).optJSONArray("notifications") ?: JSONArray()
                else -> return emptyList()
            }

            val nowMs = System.currentTimeMillis()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "gh_notif_$i")
                val type = item.optString("type", item.optString("action_type", "info"))
                val sticky = item.optBoolean("sticky", false)
                val durationSec = item.optInt("duration_seconds", item.optInt("duration", 6))

                val dateStr = item.optString("date", "")
                val parsedDateTs = parseDateMillis(dateStr) ?: item.optLong("timestamp", 0L).takeIf { it > 0L }
                val ts = parsedDateTs ?: nowMs

                // Drop non-evergreen, non-sticky announcements older than 24 hours
                val isEvergreen = sticky || type.lowercase(Locale.US) in EVERGREEN_TYPES
                if (!isEvergreen && parsedDateTs != null && (nowMs - parsedDateTs) > MAX_AGE_MS) {
                    continue
                }

                val rawAction = item.optString("action", "").trim()
                val rawUrl = item.optString("url", item.optString("action_url", item.optString("link", ""))).trim()

                val actionUrl = when {
                    rawUrl.isNotBlank() -> rawUrl
                    rawAction.startsWith("http://", ignoreCase = true) || rawAction.startsWith("https://", ignoreCase = true) -> rawAction
                    else -> ""
                }

                val rawLabel = item.optString(
                    "action_label",
                    item.optString(
                        "action_text",
                        item.optString(
                            "button",
                            item.optString(
                                "btn",
                                if (!rawAction.startsWith("http://", ignoreCase = true) && !rawAction.startsWith("https://", ignoreCase = true)) rawAction else ""
                            )
                        )
                    )
                ).trim()

                val rawVersion = item.optString(
                    "version",
                    item.optString("ver", item.optString("tag", "")),
                ).trim()

                val rawCover = item.optString("cover", item.optString("image", item.optString("thumbnail", ""))).trim().ifBlank { null }
                val rawBadge = item.optString("badge", "").trim()

                val enBlock = item.optJSONObject("en")
                val frBlock = item.optJSONObject("fr")
                val arBlock = item.optJSONObject("ar")

                fun pickLocalized(field: String, fallback: String): Triple<String, String, String> {
                    val obj = item.optJSONObject(field)
                    val enVal = obj?.optString("en", "")?.takeIf { it.isNotBlank() }
                        ?: enBlock?.optString(field, "")?.takeIf { it.isNotBlank() }
                        ?: item.optString("${field}_en", "").takeIf { it.isNotBlank() }
                        ?: (if (obj == null) item.optString(field, "").takeIf { it.isNotBlank() } else null)
                        ?: fallback
                    val frVal = obj?.optString("fr", "")?.takeIf { it.isNotBlank() }
                        ?: frBlock?.optString(field, "")?.takeIf { it.isNotBlank() }
                        ?: item.optString("${field}_fr", "").takeIf { it.isNotBlank() }
                        ?: ""
                    val arVal = obj?.optString("ar", "")?.takeIf { it.isNotBlank() }
                        ?: arBlock?.optString(field, "")?.takeIf { it.isNotBlank() }
                        ?: item.optString("${field}_ar", "").takeIf { it.isNotBlank() }
                        ?: ""
                    return Triple(enVal, frVal, arVal)
                }

                val (titleEn, titleFr, titleAr) = pickLocalized("title", "PlaiT")
                val (msgEn, msgFr, msgAr) = pickLocalized("message", "")
                val (lblEn, lblFr, lblAr) = pickLocalized("action_label", rawLabel)

                result.add(
                    RemoteNotificationItem(
                        id = id,
                        timestamp = ts,
                        title = titleEn,
                        message = msgEn,
                        actionType = type,
                        actionLabel = lblEn,
                        actionUrl = actionUrl,
                        version = rawVersion,
                        durationSeconds = durationSec,
                        coverUrl = rawCover,
                        badgeText = rawBadge,
                        titleFr = titleFr,
                        titleAr = titleAr,
                        messageFr = msgFr,
                        messageAr = msgAr,
                        actionLabelFr = lblFr,
                        actionLabelAr = lblAr,
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed parsing GitHub notifications JSON: ${e.message}")
        }
        return result
    }

    /**
     * Pushes a user/local notification (e.g. "1 new item added to playlist") and persists it to disk
     * so it stays visible in the Notifications window in exact chronological order across restarts.
     */
    @Synchronized
    fun pushLocalNotification(
        id: String,
        title: String,
        message: String,
        actionType: String = "info",
        actionUrl: String = "",
        durationSeconds: Int = 6,
        coverUrl: String? = null,
        badgeText: String = "",
    ) {
        val item = RemoteNotificationItem(
            id = id,
            timestamp = System.currentTimeMillis(),
            title = title,
            message = message,
            actionType = actionType,
            actionUrl = actionUrl,
            durationSeconds = durationSeconds,
            isRead = false,
            coverUrl = coverUrl?.takeIf { it.isNotBlank() },
            badgeText = badgeText,
        )
        val idx = userNotifs.indexOfFirst { it.id == id }
        if (idx >= 0) userNotifs[idx] = item else userNotifs.add(item)
        if (userNotifs.size > MAX_USER_NOTIFS) {
            userNotifs = userNotifs.sortedByDescending { it.timestamp }.take(MAX_USER_NOTIFS).toMutableList()
        }
        persistUserNotifs()
        rebuildMergedList()
    }

    private fun loadSavedUserNotifs(): List<RemoteNotificationItem> {
        val raw = cachePrefs.getString(KEY_SAVED_USER_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id", "").ifBlank { return@mapNotNull null }
                RemoteNotificationItem(
                    id = id,
                    timestamp = o.optLong("timestamp", 0L),
                    title = o.optString("title", "PlaiT"),
                    message = o.optString("message", ""),
                    actionType = o.optString("actionType", "info"),
                    actionLabel = o.optString("actionLabel", ""),
                    actionUrl = o.optString("actionUrl", ""),
                    durationSeconds = o.optInt("durationSeconds", 6),
                    coverUrl = o.optString("coverUrl", "").ifBlank { null },
                    badgeText = o.optString("badgeText", ""),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun persistUserNotifs() {
        val arr = JSONArray()
        for (n in userNotifs) {
            arr.put(
                JSONObject().apply {
                    put("id", n.id)
                    put("timestamp", n.timestamp)
                    put("title", n.title)
                    put("message", n.message)
                    put("actionType", n.actionType)
                    put("actionLabel", n.actionLabel)
                    put("actionUrl", n.actionUrl)
                    put("durationSeconds", n.durationSeconds)
                    put("coverUrl", n.coverUrl.orEmpty())
                    put("badgeText", n.badgeText)
                }
            )
        }
        cachePrefs.edit().putString(KEY_SAVED_USER_JSON, arr.toString()).apply()
    }

    @Synchronized
    private fun rebuildMergedList() {
        val readIds = settings.getReadNotificationIds()
        val deletedIds = settings.getDeletedNotificationIds()
        val byId = LinkedHashMap<String, RemoteNotificationItem>()

        for (n in githubNotifs) {
            if (n.id in deletedIds) continue
            byId[n.id] = n.copy(isRead = n.id in readIds)
        }
        for (n in userNotifs) {
            if (n.id in deletedIds) continue
            byId[n.id] = n.copy(isRead = n.id in readIds)
        }

        val sorted = byId.values.sortedByDescending { it.timestamp }
        _notifications.value = sorted
        _hasUnreadNotifications.value = sorted.any { !it.isRead }
    }

    @Synchronized
    fun markNotificationAsRead(id: String) {
        settings.markNotificationAsRead(id)
        rebuildMergedList()
    }

    @Synchronized
    fun markNotificationsAsRead() {
        val allIds = _notifications.value.map { it.id }
        settings.markAllNotificationsAsRead(allIds)
        rebuildMergedList()
    }

    @Synchronized
    fun deleteNotification(id: String) {
        settings.deleteNotification(id)
        if (userNotifs.removeAll { it.id == id }) {
            persistUserNotifs()
        }
        rebuildMergedList()
    }

    @Synchronized
    fun clearAllNotifications() {
        val allIds = _notifications.value.map { it.id }
        settings.deleteAllNotifications(allIds)
        if (userNotifs.isNotEmpty()) {
            userNotifs.clear()
            persistUserNotifs()
        }
        rebuildMergedList()
    }
}
