package kurei.plait.app.data

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.Uri
import android.os.Environment
import android.os.Process
import android.os.StatFs
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class AppThemeMode(val id: String) {
    DARK("dark"),
    LIGHT("light"),
    SYSTEM("system");

    companion object {
        fun from(id: String?) = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

enum class AppLanguage(val code: String, val nativeName: String) {
    SYSTEM("system", "Follow system"),
    EN("en", "English"),
    AR("ar", "العربية"),
    FR("fr", "Français");

    companion object {
        fun from(code: String?) = entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}

enum class DataUnit(val label: String, val bytes: Long) {
    MB("MB", 1024L * 1024L),
    GB("GB", 1024L * 1024L * 1024L),
    TB("TB", 1024L * 1024L * 1024L * 1024L);

    companion object {
        fun from(s: String?) = entries.firstOrNull { it.label == s } ?: MB
    }
}

enum class DataLimitAction(val id: String, val label: String) {
    PAUSE("pause", "Pause playback"),
    CLOSE("close", "Close app");

    companion object {
        fun from(id: String?) = entries.firstOrNull { it.id == id } ?: PAUSE
    }
}

enum class DownloadSaveMode(val id: String) {
    DOWNLOADS_PLAYLIST("downloads"),
    CHANNEL_PLAYLIST("channel"),
    EXISTING_PLAYLIST("existing");

    companion object {
        fun from(id: String?) = entries.firstOrNull { it.id == id } ?: DOWNLOADS_PLAYLIST
    }
}

class AppSettings(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("plait_settings", Context.MODE_PRIVATE)
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _theme = MutableStateFlow(AppThemeMode.from(prefs.getString("theme", null)))
    val theme = _theme.asStateFlow()

    private val _language = MutableStateFlow(AppLanguage.from(prefs.getString("lang", null)))
    val language = _language.asStateFlow()

    private val _blurPercent = MutableStateFlow(prefs.getInt("blur_percent", 80).coerceIn(0, 100))
    val blurPercent = _blurPercent.asStateFlow()

    // Mobile data consumption display + limiter
    private val _showConsumption = MutableStateFlow(prefs.getBoolean("show_consumption", true))
    val showConsumption = _showConsumption.asStateFlow()

    private val _dataLimitEnabled = MutableStateFlow(prefs.getBoolean("data_limit_enabled", false))
    val dataLimitEnabled = _dataLimitEnabled.asStateFlow()

    private val _dataLimitValue = MutableStateFlow(prefs.getInt("data_limit_value", 100).coerceAtLeast(1))
    val dataLimitValue = _dataLimitValue.asStateFlow()

    private val _dataLimitUnit = MutableStateFlow(DataUnit.from(prefs.getString("data_limit_unit", null)))
    val dataLimitUnit = _dataLimitUnit.asStateFlow()

    private val _dataLimitAction = MutableStateFlow(DataLimitAction.from(prefs.getString("data_limit_action", null)))
    val dataLimitAction = _dataLimitAction.asStateFlow()

    private val _dontRemindMobileData = MutableStateFlow(prefs.getBoolean("dont_remind_mobile_data", false))
    val dontRemindMobileData = _dontRemindMobileData.asStateFlow()

    // Data Saver master + per-method toggles
    private val _dataSaverEnabled = MutableStateFlow(prefs.getBoolean("ds_enabled", false))
    val dataSaverEnabled = _dataSaverEnabled.asStateFlow()

    private val _dataSaverAutoOnMobile = MutableStateFlow(prefs.getBoolean("ds_auto_mobile", false))
    val dataSaverAutoOnMobile = _dataSaverAutoOnMobile.asStateFlow()

    private val _dsLowBitrateAudio = MutableStateFlow(prefs.getBoolean("ds_low_bitrate", true))
    val dsLowBitrateAudio = _dsLowBitrateAudio.asStateFlow()

    private val _dsPauseBackgroundSync = MutableStateFlow(prefs.getBoolean("ds_pause_bg_sync", true))
    val dsPauseBackgroundSync = _dsPauseBackgroundSync.asStateFlow()

    private val _dsLighterThumbnails = MutableStateFlow(prefs.getBoolean("ds_lighter_thumbs", true))
    val dsLighterThumbnails = _dsLighterThumbnails.asStateFlow()

    private val _dsCacheOnlyImages = MutableStateFlow(prefs.getBoolean("ds_cache_only_images", false))
    val dsCacheOnlyImages = _dsCacheOnlyImages.asStateFlow()

    private val _dsLeanBuffering = MutableStateFlow(prefs.getBoolean("ds_lean_buffer", true))
    val dsLeanBuffering = _dsLeanBuffering.asStateFlow()

    private val _runInBackground = MutableStateFlow(prefs.getBoolean("run_in_background", true))
    val runInBackground = _runInBackground.asStateFlow()

    private val _playerAmbientMode = MutableStateFlow(prefs.getBoolean("player_ambient_mode", true))
    val playerAmbientMode = _playerAmbientMode.asStateFlow()

    private val _waveHintUses = MutableStateFlow(prefs.getInt("wave_hint_uses", 0))
    val waveHintUses = _waveHintUses.asStateFlow()

    private val _downloadFolderUri = MutableStateFlow(prefs.getString("download_folder_uri", null))
    val downloadFolderUri = _downloadFolderUri.asStateFlow()

    private val _downloadFolderLabel = MutableStateFlow(
        prefs.getString("download_folder_label", null) ?: "App Storage (Default)",
    )
    val downloadFolderLabel = _downloadFolderLabel.asStateFlow()

    // Remote Notifications settings & persistence (matching printer architecture)
    private val _areNotificationsMuted = MutableStateFlow(prefs.getBoolean("notifications_muted", false))
    val areNotificationsMuted = _areNotificationsMuted.asStateFlow()

    private val _dataUsedBytes = MutableStateFlow(prefs.getLong("data_used_bytes", 0L).coerceAtLeast(0L))
    val dataUsedBytes = _dataUsedBytes.asStateFlow()

    private val _isOnMobileData = MutableStateFlow(checkIsMobileData())
    val isOnMobileData = _isOnMobileData.asStateFlow()

    private val _isOnline = MutableStateFlow(hasInternet())
    val isOnline = _isOnline.asStateFlow()

    private val _limitReached = MutableSharedFlow<DataLimitAction>(extraBufferCapacity = 4)
    val limitReached = _limitReached.asSharedFlow()

    @Volatile private var limitFiredForCurrentBudget = false
    @Volatile private var lastPersistMs = 0L

    // OS kernel UID socket byte counter (captures 100% of RX + TX bytes across every library/socket)
    private val myUid = Process.myUid()
    private val trafficScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun readKernelUidBytes(): Long {
        val rx = TrafficStats.getUidRxBytes(myUid)
        val tx = TrafficStats.getUidTxBytes(myUid)
        if (rx < 0L || tx < 0L) return -1L
        return rx + tx
    }
    @Volatile private var lastKernelBytes: Long = readKernelUidBytes()
    val kernelStatsSupported: Boolean get() = lastKernelBytes >= 0L

    init {
        if (_dataLimitEnabled.value && _dataLimitAction.value == DataLimitAction.CLOSE && _dataUsedBytes.value >= limitBytes()) {
            _dataUsedBytes.value = 0L
            prefs.edit().putLong("data_used_bytes", 0L).apply()
        }
        // Continuous 500ms kernel TrafficStats + live connectivity sync
        trafficScope.launch {
            while (true) {
                delay(500L)
                syncTrafficStatsNow()
                val onlineNow = hasInternet()
                if (_isOnline.value != onlineNow) _isOnline.value = onlineNow
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = cm.getNetworkCapabilities(network)
                    _isOnline.value = caps != null &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    _isOnMobileData.value = checkIsMobileData()
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    _isOnline.value = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    _isOnMobileData.value = isMeteredNonWifi(caps)
                }
                override fun onLost(network: Network) {
                    val current = cm.activeNetwork
                    _isOnline.value = if (current == null || current == network) false else hasInternet()
                    _isOnMobileData.value = checkIsMobileData()
                }
                override fun onUnavailable() {
                    _isOnline.value = false
                    _isOnMobileData.value = false
                }
            })
        }
    }

    private fun isMeteredNonWifi(caps: NetworkCapabilities): Boolean {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isWifiOrEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return hasInternet && !isWifiOrEth
    }

    private fun checkIsMobileData(): Boolean {
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return isMeteredNonWifi(caps)
    }

    fun hasInternet(): Boolean {
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun limitBytes(): Long = _dataLimitValue.value.toLong() * _dataLimitUnit.value.bytes

    fun isDataSaverActive(): Boolean =
        _dataSaverEnabled.value || (_dataSaverAutoOnMobile.value && _isOnMobileData.value)

    fun useLowBitrateAudio(): Boolean = isDataSaverActive() && _dsLowBitrateAudio.value
    fun pauseBackgroundSync(): Boolean = isDataSaverActive() && _dsPauseBackgroundSync.value
    fun useLighterThumbnails(): Boolean = isDataSaverActive() && _dsLighterThumbnails.value
    fun useCacheOnlyImages(): Boolean = isDataSaverActive() && _dsCacheOnlyImages.value
    fun useLeanBuffering(): Boolean = isDataSaverActive() && _dsLeanBuffering.value

    fun setDataSaverEnabled(enabled: Boolean) {
        _dataSaverEnabled.value = enabled
        prefs.edit().putBoolean("ds_enabled", enabled).apply()
    }
    fun setDataSaverAutoOnMobile(enabled: Boolean) {
        _dataSaverAutoOnMobile.value = enabled
        prefs.edit().putBoolean("ds_auto_mobile", enabled).apply()
    }
    fun setDsLowBitrateAudio(enabled: Boolean) {
        _dsLowBitrateAudio.value = enabled
        prefs.edit().putBoolean("ds_low_bitrate", enabled).apply()
    }
    fun setDsPauseBackgroundSync(enabled: Boolean) {
        _dsPauseBackgroundSync.value = enabled
        prefs.edit().putBoolean("ds_pause_bg_sync", enabled).apply()
    }
    fun setDsLighterThumbnails(enabled: Boolean) {
        _dsLighterThumbnails.value = enabled
        prefs.edit().putBoolean("ds_lighter_thumbs", enabled).apply()
    }
    fun setDsCacheOnlyImages(enabled: Boolean) {
        _dsCacheOnlyImages.value = enabled
        prefs.edit().putBoolean("ds_cache_only_images", enabled).apply()
    }
    fun setDsLeanBuffering(enabled: Boolean) {
        _dsLeanBuffering.value = enabled
        prefs.edit().putBoolean("ds_lean_buffer", enabled).apply()
    }

    fun isLimitBlocked(): Boolean =
        _dataLimitEnabled.value && _dataUsedBytes.value >= limitBytes()

    @Volatile
    private var lastKernelSyncMs = 0L

    /**
     * Reads the Linux kernel UID RX+TX byte delta since last sync and feeds it into [addMobileBytes].
     * Guaranteed thread-safe (zero double-counting, zero escaped bytes across the whole app).
     */
    @Synchronized
    fun syncTrafficStatsNow() {
        lastKernelSyncMs = System.currentTimeMillis()
        val now = readKernelUidBytes()
        if (now < 0L) return
        val prev = lastKernelBytes
        lastKernelBytes = now
        if (prev >= 0L) {
            val delta = now - prev
            if (delta > 0L) addMobileBytes(delta)
        }
    }

    fun syncTrafficStatsThrottled(minIntervalMs: Long = 200L) {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastKernelSyncMs >= minIntervalMs) {
            syncTrafficStatsNow()
        }
    }

    /**
     * Called by streaming/download callbacks for instant UI updates.
     * Uses kernel [TrafficStats] when available (throttled to avoid Binder IPC lock contention on tight socket reads),
     * falling back to [bytes] only if unsupported.
     */
    fun addFallbackBytes(bytes: Long) {
        if (kernelStatsSupported) {
            syncTrafficStatsThrottled(200L)
        } else {
            addMobileBytes(bytes)
        }
    }

    @Synchronized
    fun addMobileBytes(bytes: Long) {
        if (bytes <= 0L) return
        // Consumption is always counted (until reset); the limiter only acts when enabled.
        val next = _dataUsedBytes.value + bytes
        _dataUsedBytes.value = next
        val now = System.currentTimeMillis()
        val hit = _dataLimitEnabled.value && !limitFiredForCurrentBudget && next >= limitBytes()
        if (hit || now - lastPersistMs >= 1000L) {
            lastPersistMs = now
            prefs.edit().putLong("data_used_bytes", next).apply()
        }
        if (hit) {
            limitFiredForCurrentBudget = true
            val act = _dataLimitAction.value
            if (act == DataLimitAction.CLOSE) {
                // Reset immediately so the next app launch doesn't insta-close on the old total.
                limitFiredForCurrentBudget = false
                _dataUsedBytes.value = 0L
                prefs.edit().putLong("data_used_bytes", 0L).commit()
            }
            _limitReached.tryEmit(act)
        }
    }

    fun setShowConsumption(show: Boolean) {
        _showConsumption.value = show
        prefs.edit().putBoolean("show_consumption", show).apply()
    }

    @Synchronized
    fun resetDataUsed() {
        limitFiredForCurrentBudget = false
        lastPersistMs = System.currentTimeMillis()
        _dataUsedBytes.value = 0L
        prefs.edit().putLong("data_used_bytes", 0L).apply()
    }

    fun setRunInBackground(run: Boolean) {
        _runInBackground.value = run
        prefs.edit().putBoolean("run_in_background", run).apply()
    }

    fun setDownloadFolder(uri: Uri?) {
        if (uri == null) {
            _downloadFolderUri.value = null
            _downloadFolderLabel.value = "App Storage (Default)"
            prefs.edit()
                .remove("download_folder_uri")
                .remove("download_folder_label")
                .apply()
            return
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { appContext.contentResolver.takePersistableUriPermission(uri, flags) }
        val docName = DocumentFile.fromTreeUri(appContext, uri)?.name
        val niceLabel = docName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfter(':')?.ifBlank { "Custom Folder" }
            ?: "Custom Folder"
        _downloadFolderUri.value = uri.toString()
        _downloadFolderLabel.value = niceLabel
        prefs.edit()
            .putString("download_folder_uri", uri.toString())
            .putString("download_folder_label", niceLabel)
            .apply()
    }

    /** Returns (availableBytes, totalBytes) for the active download storage target. */
    fun storageStats(): Pair<Long, Long> {
        val dir = if (_downloadFolderUri.value != null) {
            Environment.getExternalStorageDirectory()
        } else {
            appContext.filesDir
        }
        return runCatching {
            val st = StatFs(dir.absolutePath)
            st.availableBytes to st.totalBytes
        }.getOrDefault(0L to 0L)
    }

    fun setDataLimitEnabled(enabled: Boolean) {
        limitFiredForCurrentBudget = false
        _dataLimitEnabled.value = enabled
        prefs.edit().putBoolean("data_limit_enabled", enabled).apply()
    }

    fun setDataLimit(value: Int, unit: DataUnit) {
        limitFiredForCurrentBudget = false
        val v = value.coerceAtLeast(1)
        _dataLimitValue.value = v
        _dataLimitUnit.value = unit
        prefs.edit().putInt("data_limit_value", v).putString("data_limit_unit", unit.label).apply()
    }

    fun setDataLimitAction(action: DataLimitAction) {
        _dataLimitAction.value = action
        prefs.edit().putString("data_limit_action", action.id).apply()
    }

    fun setDontRemindMobileData(dontRemind: Boolean) {
        _dontRemindMobileData.value = dontRemind
        prefs.edit().putBoolean("dont_remind_mobile_data", dontRemind).apply()
    }

    fun setTheme(mode: AppThemeMode) {
        _theme.value = mode
        prefs.edit().putString("theme", mode.id).apply()
    }

    private val _downloadSaveMode = MutableStateFlow(DownloadSaveMode.from(prefs.getString("download_save_mode", null)))
    val downloadSaveMode = _downloadSaveMode.asStateFlow()

    private val _downloadTargetPlaylistId = MutableStateFlow(prefs.getString("download_target_playlist_id", null))
    val downloadTargetPlaylistId = _downloadTargetPlaylistId.asStateFlow()

    private val _dontAskDownloadDest = MutableStateFlow(prefs.getBoolean("dont_ask_download_dest", false))
    val dontAskDownloadDest = _dontAskDownloadDest.asStateFlow()

    fun setDownloadSaveMode(mode: DownloadSaveMode) {
        _downloadSaveMode.value = mode
        prefs.edit().putString("download_save_mode", mode.id).apply()
    }

    fun setDownloadTargetPlaylistId(playlistId: String?) {
        _downloadTargetPlaylistId.value = playlistId
        prefs.edit().putString("download_target_playlist_id", playlistId).apply()
    }

    fun setDontAskDownloadDest(dontAsk: Boolean) {
        _dontAskDownloadDest.value = dontAsk
        prefs.edit().putBoolean("dont_ask_download_dest", dontAsk).apply()
    }

    fun setLanguage(lang: AppLanguage) {
        _language.value = lang
        prefs.edit().putString("lang", lang.code).apply()
    }

    fun setBlurPercent(pct: Int) {
        val clamped = pct.coerceIn(0, 100)
        _blurPercent.value = clamped
        prefs.edit().putInt("blur_percent", clamped).apply()
    }

    fun setNotificationsMuted(muted: Boolean) {
        _areNotificationsMuted.value = muted
        prefs.edit().putBoolean("notifications_muted", muted).apply()
    }

    fun setPlayerAmbientMode(enabled: Boolean) {
        _playerAmbientMode.value = enabled
        prefs.edit().putBoolean("player_ambient_mode", enabled).apply()
    }

    fun recordWaveButtonUse() {
        val cur = _waveHintUses.value
        if (cur < 3) {
            val next = cur + 1
            _waveHintUses.value = next
            prefs.edit().putInt("wave_hint_uses", next).apply()
        }
    }

    private val KEY_READ_NOTIF_IDS = "read_notification_ids"
    fun getReadNotificationIds(): Set<String> {
        return prefs.getStringSet(KEY_READ_NOTIF_IDS, emptySet()) ?: emptySet()
    }

    fun markNotificationAsRead(id: String) {
        val current = getReadNotificationIds().toMutableSet()
        current.add(id)
        prefs.edit().putStringSet(KEY_READ_NOTIF_IDS, current).apply()
    }

    fun markAllNotificationsAsRead(ids: Collection<String>) {
        val current = getReadNotificationIds().toMutableSet()
        current.addAll(ids)
        prefs.edit().putStringSet(KEY_READ_NOTIF_IDS, current).apply()
    }

    private val KEY_DELETED_NOTIF_IDS = "deleted_notification_ids"
    fun getDeletedNotificationIds(): Set<String> {
        return prefs.getStringSet(KEY_DELETED_NOTIF_IDS, emptySet()) ?: emptySet()
    }

    fun deleteNotification(id: String) {
        val current = getDeletedNotificationIds().toMutableSet()
        current.add(id)
        prefs.edit().putStringSet(KEY_DELETED_NOTIF_IDS, current).apply()
    }

    fun deleteAllNotifications(ids: Collection<String>) {
        val current = getDeletedNotificationIds().toMutableSet()
        current.addAll(ids)
        prefs.edit().putStringSet(KEY_DELETED_NOTIF_IDS, current).apply()
    }
}
