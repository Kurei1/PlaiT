package kurei.plait.app.player

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.ui.trLang
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class VolumeStep(val code: String, val arrow: String) {
    UP("U", "↑"),
    DOWN("D", "↓");

    companion object {
        fun fromCode(code: String): VolumeStep? = when (code.uppercase()) {
            "U", "UP" -> UP
            "D", "DOWN" -> DOWN
            else -> null
        }
    }
}

enum class ShortcutActionType(
    val code: String,
    val title: String,
    val description: String,
    val isBuiltIn: Boolean = true,
) {
    NEXT("next", "Next Track", "Skip to the next track in queue"),
    PREVIOUS("previous", "Previous Track", "Go back to the previous track"),
    PLAY_PAUSE("play_pause", "Play / Pause", "Toggle audio playback"),
    SKIP_FORWARD("skip_forward", "Skip Forward", "Jump forward by a custom number of seconds"),
    SKIP_BACKWARD("skip_backward", "Go Back", "Rewind by a custom number of seconds"),
    CHANGE_SPEED("change_speed", "Change Speed", "Cycle or set a specific playback speed"),
    TOGGLE_SHUFFLE("toggle_shuffle", "Toggle Shuffle", "Turn shuffle mode on or off"),
    TOGGLE_LOOP("toggle_loop", "Toggle Loop", "Cycle repeat mode (Off / All / One)"),
    PLAY_PLAYLIST("play_playlist", "Play Specific Playlist", "Start playing a chosen playlist", isBuiltIn = false);

    fun localizedTitle(lang: AppLanguage): String = when (this) {
        NEXT -> trLang(lang, "Next Track", "Piste suivante", "المقطع التالي")
        PREVIOUS -> trLang(lang, "Previous Track", "Piste précédente", "المقطع السابق")
        PLAY_PAUSE -> trLang(lang, "Play / Pause", "Lecture / Pause", "تشغيل / إيقاف مؤقت")
        SKIP_FORWARD -> trLang(lang, "Skip Forward", "Avancer", "تقديم للأمام")
        SKIP_BACKWARD -> trLang(lang, "Go Back", "Reculer", "إرجاع للخلف")
        CHANGE_SPEED -> trLang(lang, "Change Speed", "Changer la vitesse", "تغيير السرعة")
        TOGGLE_SHUFFLE -> trLang(lang, "Toggle Shuffle", "Mode aléatoire", "تبديل التشغيل العشوائي")
        TOGGLE_LOOP -> trLang(lang, "Toggle Loop", "Mode répétition", "تبديل التكرار")
        PLAY_PLAYLIST -> trLang(lang, "Play Specific Playlist", "Lire une playlist spécifique", "تشغيل قائمة محددة")
    }

    fun localizedDescription(lang: AppLanguage): String = when (this) {
        NEXT -> trLang(lang, "Skip to the next track in queue", "Passer à la piste suivante dans la file", "الانتقال إلى المقطع التالي في قائمة الانتظار")
        PREVIOUS -> trLang(lang, "Go back to the previous track", "Revenir à la piste précédente", "العودة إلى المقطع السابق")
        PLAY_PAUSE -> trLang(lang, "Toggle audio playback", "Basculer la lecture audio", "تبديل تشغيل أو إيقاف الصوت")
        SKIP_FORWARD -> trLang(lang, "Jump forward by a custom number of seconds", "Avancer d'un nombre de secondes personnalisé", "القفز للأمام بعدد مخصص من الثواني")
        SKIP_BACKWARD -> trLang(lang, "Rewind by a custom number of seconds", "Reculer d'un nombre de secondes personnalisé", "الرجوع للخلف بعدد مخصص من الثواني")
        CHANGE_SPEED -> trLang(lang, "Cycle or set a specific playback speed", "Alterner ou définir une vitesse de lecture", "التبديل بين سرعات التشغيل أو تحديد سرعة معينة")
        TOGGLE_SHUFFLE -> trLang(lang, "Turn shuffle mode on or off", "Activer ou désactiver le mode aléatoire", "تفعيل أو إيقاف الوضع العشوائي")
        TOGGLE_LOOP -> trLang(lang, "Cycle repeat mode (Off / All / One)", "Alterner le mode de répétition (Désactivé / Tout / Un)", "التبديل بين أوضاع التكرار (إيقاف / الكل / واحد)")
        PLAY_PLAYLIST -> trLang(lang, "Start playing a chosen playlist", "Lancer la lecture d'une playlist choisie", "بدء تشغيل قائمة تشغيل مختارة")
    }

    companion object {
        fun fromCode(code: String): ShortcutActionType? =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
    }
}

data class VolumeShortcut(
    val id: String,
    val type: ShortcutActionType,
    val enabled: Boolean,
    val pattern: List<VolumeStep>,
    val amountSec: Int = 15,
    val speedValue: Float = 0f, // 0f = cycle speeds
    val playlistId: String? = null,
    val playlistTitle: String? = null,
) {
    fun patternKey(): String = pattern.joinToString("") { it.code }
}

/**
 * In-process bridge so MainActivity.dispatchKeyEvent can intercept hardware Volume Up/Down
 * without changing device volume while the user is recording a shortcut pattern.
 */
object VolumeShortcutRecorderBus {
    @Volatile
    var isRecording: Boolean = false

    val events = MutableSharedFlow<VolumeStep>(extraBufferCapacity = 32)

    fun emit(step: VolumeStep) {
        events.tryEmit(step)
    }
}


object VolumeShortcutStore {
    const val MAX_WINDOW_MS = 10_000L
    const val DEFAULT_STEP_GAP_MS = 700L
    private const val PREFS_NAME = "plait_volume_shortcuts"
    private const val KEY_MASTER_ENABLED = "master_enabled"
    private const val KEY_SCREEN_OFF_ONLY = "screen_off_only"
    private const val KEY_STEP_GAP_MS = "step_gap_ms"
    private const val KEY_SHORTCUTS_JSON = "shortcuts_json_v1"
    private const val KEY_MIGRATED_INVERTED_V2 = "migrated_inverted_v2"

    private val _masterEnabled = MutableStateFlow(true)
    val masterEnabled: StateFlow<Boolean> = _masterEnabled.asStateFlow()

    private val _screenOffOnly = MutableStateFlow(true)
    val screenOffOnly: StateFlow<Boolean> = _screenOffOnly.asStateFlow()

    private val _maxStepGapMs = MutableStateFlow(DEFAULT_STEP_GAP_MS)
    val maxStepGapMs: StateFlow<Long> = _maxStepGapMs.asStateFlow()

    private val _shortcuts = MutableStateFlow<List<VolumeShortcut>>(emptyList())
    val shortcuts: StateFlow<List<VolumeShortcut>> = _shortcuts.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _masterEnabled.value = prefs.getBoolean(KEY_MASTER_ENABLED, true)
            _screenOffOnly.value = prefs.getBoolean(KEY_SCREEN_OFF_ONLY, true)
            _maxStepGapMs.value = prefs.getLong(KEY_STEP_GAP_MS, DEFAULT_STEP_GAP_MS).coerceIn(300L, 2500L)
            val raw = prefs.getString(KEY_SHORTCUTS_JSON, null)
            var loaded = if (raw.isNullOrBlank()) {
                defaultShortcuts().also { saveList(context, it) }
            } else {
                parseList(raw).ifEmpty { defaultShortcuts() }
            }
            // One-time upgrade of untouched v1 2-click defaults (UU / DD / UD) to safer inverted-start patterns
            if (!prefs.getBoolean(KEY_MIGRATED_INVERTED_V2, false)) {
                val defaultsById = defaultShortcuts().associateBy { it.id }
                val oldV1 = mapOf(
                    "builtin_next" to "UU",
                    "builtin_previous" to "DD",
                    "builtin_play_pause" to "UD",
                    "builtin_skip_forward" to "UUD",
                    "builtin_skip_backward" to "DDU",
                )
                loaded = loaded.map { sc ->
                    val oldKey = oldV1[sc.id]
                    val newDef = defaultsById[sc.id]
                    if (oldKey != null && newDef != null && sc.patternKey() == oldKey) {
                        sc.copy(pattern = newDef.pattern)
                    } else sc
                }
                saveList(context, loaded)
                prefs.edit().putBoolean(KEY_MIGRATED_INVERTED_V2, true).apply()
            }
            _shortcuts.value = loaded
            initialized = true
        }
    }

    fun setMasterEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        _masterEnabled.value = enabled
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    }

    fun setScreenOffOnly(context: Context, screenOffOnly: Boolean) {
        ensureLoaded(context)
        _screenOffOnly.value = screenOffOnly
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SCREEN_OFF_ONLY, screenOffOnly).apply()
    }

    fun setMaxStepGapMs(context: Context, gapMs: Long) {
        ensureLoaded(context)
        val clamped = gapMs.coerceIn(300L, 2500L)
        _maxStepGapMs.value = clamped
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_STEP_GAP_MS, clamped).apply()
    }

    fun upsert(context: Context, shortcut: VolumeShortcut) {
        ensureLoaded(context)
        val cur = _shortcuts.value.toMutableList()
        // If this shortcut has a pattern that collides with any DISABLED shortcut, erase the pattern from the disabled one
        if (shortcut.pattern.isNotEmpty()) {
            for (i in cur.indices) {
                val other = cur[i]
                if (other.id != shortcut.id && !other.enabled && other.pattern == shortcut.pattern) {
                    cur[i] = other.copy(pattern = emptyList())
                }
            }
        }
        val idx = cur.indexOfFirst { it.id == shortcut.id }
        if (idx >= 0) cur[idx] = shortcut else cur.add(shortcut)
        _shortcuts.value = cur
        saveList(context, cur)
    }

    fun delete(context: Context, id: String) {
        ensureLoaded(context)
        val next = _shortcuts.value.filterNot { it.id == id }
        _shortcuts.value = next
        saveList(context, next)
    }

    fun resetDefaults(context: Context) {
        val defs = defaultShortcuts()
        _shortcuts.value = defs
        saveList(context, defs)
    }

    fun newPlaylistShortcut(
        playlistId: String,
        playlistTitle: String,
        pattern: List<VolumeStep>,
    ): VolumeShortcut = VolumeShortcut(
        id = "pl_" + UUID.randomUUID().toString().replace("-", "").take(8),
        type = ShortcutActionType.PLAY_PLAYLIST,
        enabled = true,
        pattern = pattern,
        playlistId = playlistId,
        playlistTitle = playlistTitle,
    )

    fun defaultShortcuts(): List<VolumeShortcut> = listOf(
        VolumeShortcut(
            id = "builtin_next",
            type = ShortcutActionType.NEXT,
            enabled = true,
            pattern = listOf(VolumeStep.DOWN, VolumeStep.UP, VolumeStep.UP),
        ),
        VolumeShortcut(
            id = "builtin_previous",
            type = ShortcutActionType.PREVIOUS,
            enabled = true,
            pattern = listOf(VolumeStep.UP, VolumeStep.DOWN, VolumeStep.DOWN),
        ),
        VolumeShortcut(
            id = "builtin_play_pause",
            type = ShortcutActionType.PLAY_PAUSE,
            enabled = true,
            pattern = listOf(VolumeStep.DOWN, VolumeStep.UP, VolumeStep.DOWN),
        ),
        VolumeShortcut(
            id = "builtin_skip_forward",
            type = ShortcutActionType.SKIP_FORWARD,
            enabled = false,
            pattern = listOf(VolumeStep.DOWN, VolumeStep.UP, VolumeStep.UP, VolumeStep.UP),
            amountSec = 15,
        ),
        VolumeShortcut(
            id = "builtin_skip_backward",
            type = ShortcutActionType.SKIP_BACKWARD,
            enabled = false,
            pattern = listOf(VolumeStep.UP, VolumeStep.DOWN, VolumeStep.DOWN, VolumeStep.DOWN),
            amountSec = 15,
        ),
        VolumeShortcut(
            id = "builtin_speed",
            type = ShortcutActionType.CHANGE_SPEED,
            enabled = false,
            pattern = listOf(VolumeStep.DOWN, VolumeStep.UP, VolumeStep.DOWN, VolumeStep.UP),
            speedValue = 0f,
        ),
        VolumeShortcut(
            id = "builtin_shuffle",
            type = ShortcutActionType.TOGGLE_SHUFFLE,
            enabled = false,
            pattern = listOf(VolumeStep.DOWN, VolumeStep.DOWN, VolumeStep.UP, VolumeStep.UP),
        ),
        VolumeShortcut(
            id = "builtin_loop",
            type = ShortcutActionType.TOGGLE_LOOP,
            enabled = false,
            pattern = listOf(VolumeStep.UP, VolumeStep.UP, VolumeStep.DOWN, VolumeStep.DOWN),
        ),
    )

    private fun saveList(context: Context, list: List<VolumeShortcut>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("type", s.type.code)
                    put("enabled", s.enabled)
                    put("pattern", s.pattern.joinToString(",") { it.code })
                    put("amountSec", s.amountSec)
                    put("speedValue", s.speedValue.toDouble())
                    put("playlistId", s.playlistId ?: JSONObject.NULL)
                    put("playlistTitle", s.playlistTitle ?: JSONObject.NULL)
                }
            )
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SHORTCUTS_JSON, arr.toString()).apply()
    }

    private fun parseList(raw: String): List<VolumeShortcut> = runCatching {
        val arr = JSONArray(raw)
        val out = mutableListOf<VolumeShortcut>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val type = ShortcutActionType.fromCode(o.optString("type", "")) ?: continue
            val pat = o.optString("pattern", "")
                .split(",")
                .mapNotNull { VolumeStep.fromCode(it.trim()) }
            out += VolumeShortcut(
                id = o.optString("id", UUID.randomUUID().toString()),
                type = type,
                enabled = o.optBoolean("enabled", false),
                pattern = pat,
                amountSec = o.optInt("amountSec", 15).coerceIn(1, 300),
                speedValue = o.optDouble("speedValue", 0.0).toFloat(),
                playlistId = if (o.isNull("playlistId")) null else o.optString("playlistId").ifBlank { null },
                playlistTitle = if (o.isNull("playlistTitle")) null else o.optString("playlistTitle").ifBlank { null },
            )
        }
        out
    }.getOrDefault(emptyList())
}
