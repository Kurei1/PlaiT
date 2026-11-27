package kurei.plait.app.data.remote

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

sealed class UpdateDownloadState {
    object Idle : UpdateDownloadState()
    data class Resolving(val notifId: String) : UpdateDownloadState()
    data class Downloading(
        val notifId: String,
        val versionName: String,
        val progressFraction: Float,
        val percentage: Int,
        val formattedDownloaded: String,
        val formattedTotal: String,
    ) : UpdateDownloadState()
    data class ReadyToInstall(
        val notifId: String,
        val apkFile: File,
        val versionName: String,
    ) : UpdateDownloadState()
    data class Error(val notifId: String, val message: String) : UpdateDownloadState()
}

sealed class ReleaseCheckResult {
    data class UpToDate(val currentVersion: String) : ReleaseCheckResult()
    data class UpdateAvailable(val versionName: String, val releaseNotes: String, val downloadUrl: String) : ReleaseCheckResult()
    data class Error(val message: String) : ReleaseCheckResult()
}

/**
 * In-app APK updater + 1-time-per-version "What's New" manager for PlaiT.
 */
object PlaitUpdateManager {
    const val GITHUB_REPO_URL = "https://github.com/Kurei1/PlaiT"
    private const val DEFAULT_RELEASES_API = "https://api.github.com/repos/Kurei1/PlaiT/releases/latest"
    private const val PREFS_NAME = "plait_update_prefs"
    private const val KEY_LAST_SEEN_VERSION = "last_seen_whats_new_version"
    private const val KEY_PENDING_NOTES_VERSION = "pending_whats_new_version"
    private const val KEY_PENDING_NOTES_TEXT = "pending_whats_new_text"

    private val DEFAULT_WHATS_NEW = """
        • New Aurora Borealis player sheet with Ambient Mode & live cover-art colors
        • Animated Previous/Next wave-triangle buttons + -5s / +5s quick skip controls
        • Favourites Heart button & upward Playback Speed selector (0.5× – 2.0×)
        • Ultra-smooth VSync spring equalizer bars on playlist cards
        • Persistent Notifications inbox with 24h auto-expiry & in-app APK updater
    """.trimIndent()

    private val _state = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val state: StateFlow<UpdateDownloadState> = _state.asStateFlow()

    @Volatile private var cancelled = false

    fun getCurrentAppVersion(context: Context): String {
        return runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName?.trim().orEmpty().ifBlank { "1.0" }
        }.getOrDefault("1.0")
    }

    /** Extracts a version string from [explicitVersion], or falls back to finding `vX.Y(.Z)` in [title]/[url]. */
    fun extractTargetVersion(explicitVersion: String, title: String, url: String): String {
        val clean = explicitVersion.trim().removePrefix("v").removePrefix("V")
        if (clean.isNotBlank()) return clean
        val regex = Regex("""\bv?(\d+\.\d+(?:\.\d+)?)\b""", RegexOption.IGNORE_CASE)
        regex.find(title)?.groupValues?.getOrNull(1)?.let { return it }
        regex.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        return ""
    }

    /** Returns true iff [remoteVersion] is strictly newer than [currentVersion]. */
    fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
        val r = remoteVersion.trim().removePrefix("v").removePrefix("V")
        val c = currentVersion.trim().removePrefix("v").removePrefix("V")
        if (r.isBlank() || c.isBlank()) return false
        val rParts = r.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val cParts = c.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val len = maxOf(rParts.size, cParts.size)
        for (i in 0 until len) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    /** Returns an already-downloaded APK file for [versionName] if present on disk. */
    fun findCachedApk(context: Context, versionName: String): File? {
        val clean = versionName.trim().removePrefix("v").removePrefix("V").ifBlank { "latest" }
        val f = File(File(context.cacheDir, "updates"), "plait_update_$clean.apk")
        return if (f.exists() && f.length() > 100_000L) f else null
    }

    fun cancelDownload() {
        cancelled = true
        _state.value = UpdateDownloadState.Idle
    }

    suspend fun checkLatestRelease(context: Context): ReleaseCheckResult = withContext(Dispatchers.IO) {
        val current = getCurrentAppVersion(context)
        try {
            val conn = (URL(DEFAULT_RELEASES_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "PlaiT/$current")
            }
            val code = conn.responseCode
            if (code == 404) {
                conn.disconnect()
                return@withContext ReleaseCheckResult.UpToDate(current)
            }
            if (code !in 200..299) {
                conn.disconnect()
                return@withContext ReleaseCheckResult.Error("Could not check updates (HTTP $code)")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()
            val obj = JSONObject(body)
            val tag = obj.optString("tag_name", "").trim()
            val notes = obj.optString("body", "").trim().ifBlank { DEFAULT_WHATS_NEW }
            val htmlUrl = obj.optString("html_url", GITHUB_REPO_URL)
            var apkUrl = ""
            val assets = obj.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val dl = a.optString("browser_download_url", "")
                    if (dl.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = dl
                        break
                    }
                }
            }
            if (tag.isNotBlank() && isNewerVersion(tag, current)) {
                ReleaseCheckResult.UpdateAvailable(
                    versionName = tag.removePrefix("v").removePrefix("V"),
                    releaseNotes = notes,
                    downloadUrl = apkUrl.ifBlank { htmlUrl },
                )
            } else {
                ReleaseCheckResult.UpToDate(current)
            }
        } catch (e: Exception) {
            ReleaseCheckResult.Error("Unable to reach GitHub. Check your internet connection.")
        }
    }

    /**
     * Resolves an APK download URL (either direct `.apk` link or GitHub Releases API)
     * and downloads it inside PlaiT with live progress.
     */
    suspend fun downloadFromNotification(
        context: Context,
        notifId: String,
        targetVersion: String,
        actionUrl: String,
        fallbackNotes: String,
    ) = withContext(Dispatchers.IO) {
        cancelled = false
        _state.value = UpdateDownloadState.Resolving(notifId)

        var apkUrl = ""
        var resolvedVersion = targetVersion.trim().removePrefix("v").removePrefix("V")
        var releaseNotes = fallbackNotes

        try {
            val trimmedUrl = actionUrl.trim()
            if (trimmedUrl.endsWith(".apk", ignoreCase = true) || trimmedUrl.contains("/releases/download/", ignoreCase = true)) {
                apkUrl = trimmedUrl
            } else {
                // Query GitHub Releases API (extract repo from URL if present, else default PlaiT repo)
                val apiUrl = resolveReleasesApiUrl(trimmedUrl)
                val apiReq = okhttp3.Request.Builder()
                    .url(apiUrl)
                    .header("Accept", "application/vnd.github.v3+json")
                    .header("User-Agent", "PlaiT-Android")
                    .build()
                PlaitNetwork.client.newCall(apiReq).execute().use { resp ->
                    if (resp.code == 200) {
                        val body = resp.body?.string().orEmpty()
                        val json = JSONObject(body)
                        val tag = json.optString("tag_name", "").removePrefix("v").removePrefix("V").trim()
                        if (tag.isNotBlank()) resolvedVersion = tag
                        val notes = json.optString("body", "").trim()
                        if (notes.isNotBlank()) releaseNotes = notes
                        val assets = json.optJSONArray("assets")
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val asset = assets.optJSONObject(i) ?: continue
                                val name = asset.optString("name", "")
                                if (name.endsWith(".apk", ignoreCase = true)) {
                                    apkUrl = asset.optString("browser_download_url", "")
                                    break
                                }
                            }
                        }
                    }
                }
            }

            if (apkUrl.isBlank()) {
                _state.value = UpdateDownloadState.Error(notifId, "No APK asset found for this release.")
                return@withContext
            }

            val verLabel = resolvedVersion.ifBlank { "latest" }
            val dlReq = okhttp3.Request.Builder()
                .url(apkUrl)
                .header("User-Agent", "PlaiT-Android")
                .build()
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val tmpFile = File(updatesDir, "plait_update_$verLabel.apk.tmp")
            val finalFile = File(updatesDir, "plait_update_$verLabel.apk")

            PlaitNetwork.client.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _state.value = UpdateDownloadState.Error(notifId, "Download failed (${resp.code})")
                    return@withContext
                }
                val body = resp.body ?: run {
                    _state.value = UpdateDownloadState.Error(notifId, "Empty response")
                    return@withContext
                }
                val totalBytes = body.contentLength().coerceAtLeast(1L)
                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(16_384)
                        var downloaded = 0L
                        var lastEmit = 0L
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            if (cancelled) {
                                tmpFile.delete()
                                _state.value = UpdateDownloadState.Idle
                                return@withContext
                            }
                            if (PlaitNetwork.isLimitBlocked()) {
                                tmpFile.delete()
                                throw DataLimitExceededException()
                            }
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L || downloaded >= totalBytes) {
                                lastEmit = now
                                PlaitNetwork.syncNow()
                                val frac = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                _state.value = UpdateDownloadState.Downloading(
                                    notifId = notifId,
                                    versionName = verLabel,
                                    progressFraction = frac,
                                    percentage = (frac * 100f).toInt(),
                                    formattedDownloaded = formatBytes(downloaded),
                                    formattedTotal = formatBytes(totalBytes),
                                )
                            }
                        }
                    }
                }
            }

            if (finalFile.exists()) finalFile.delete()
            tmpFile.renameTo(finalFile)

            // Save release notes so the next app launch after install displays "What's New" once
            if (releaseNotes.isNotBlank()) {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(KEY_PENDING_NOTES_VERSION, verLabel)
                    .putString(KEY_PENDING_NOTES_TEXT, releaseNotes)
                    .apply()
            }

            _state.value = UpdateDownloadState.ReadyToInstall(notifId, finalFile, verLabel)
        } catch (e: Exception) {
            _state.value = UpdateDownloadState.Error(notifId, e.message ?: "Download error")
        }
    }

    fun installApk(context: Context, apkFile: File) {
        if (!apkFile.exists()) {
            Toast.makeText(context, "Update file not found. Please download again.", Toast.LENGTH_SHORT).show()
            _state.value = UpdateDownloadState.Idle
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, "Allow \"Install unknown apps\" for PlaiT, then tap Update again.", Toast.LENGTH_LONG).show()
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(permIntent) }
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, "Could not open installer: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Returns `(versionName, notes)` if the user hasn't seen the "What's New" window for the
     * current app version yet, or `null` if already shown for this version.
     */
    fun getUnseenWhatsNew(context: Context): Pair<String, String>? {
        val current = getCurrentAppVersion(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastSeen = prefs.getString(KEY_LAST_SEEN_VERSION, "") ?: ""
        if (lastSeen == current) return null

        // Skip "What's New" on a brand-new install so it only appears after an actual update
        if (lastSeen.isBlank()) {
            prefs.edit().putString(KEY_LAST_SEEN_VERSION, current).apply()
            return null
        }

        val pendingVer = prefs.getString(KEY_PENDING_NOTES_VERSION, "") ?: ""
        val pendingText = prefs.getString(KEY_PENDING_NOTES_TEXT, "") ?: ""
        if (pendingVer.equals(current, ignoreCase = true) && pendingText.isNotBlank()) {
            return current to pendingText
        }
        prefs.edit().putString(KEY_LAST_SEEN_VERSION, current).apply()
        return null
    }

    fun markWhatsNewSeen(context: Context) {
        val current = getCurrentAppVersion(context)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_SEEN_VERSION, current)
            .apply()
    }

    private fun resolveReleasesApiUrl(url: String): String {
        val m = Regex("""github\.com/([^/]+)/([^/]+)""", RegexOption.IGNORE_CASE).find(url)
        return if (m != null) {
            "https://api.github.com/repos/${m.groupValues[1]}/${m.groupValues[2]}/releases/latest"
        } else {
            DEFAULT_RELEASES_API
        }
    }

    private fun formatBytes(bytes: Long): String {
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb)
        else String.format(Locale.US, "%.0f KB", kb)
    }
}
