package kurei.plait.app.domain.command

import kurei.plait.app.data.local.PlaylistEntity
import kurei.plait.app.data.local.PresetTrackRow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Formats a preset into the compact, deterministic text meant to be pasted into an LLM. */
object TracklistExporter {
    fun formatDuration(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private val HEADER = """
=== PLAIT TRACKLIST (read me first) ===
Below is a music playlist in its CURRENT order. Each track line has this form:
[position] <videoId> | <title> | <duration>[ | HIDDEN]
"HIDDEN" means the track is currently skipped during playback.

YOUR JOB: follow the user's request (reorder, build a mood/arc, hide or show tracks...) and
reply with ONLY one JSON object (a ```json code block is fine), using exactly this schema:

{
  "action": "reorder",
  "preset_name": "Name of the arrangement to create/update (optional, defaults to the active one)",
  "drop_unlisted": false,
  "order": ["videoId_1", "videoId_2", "videoId_3"],
  "hide": ["videoId_x"],
  "show": ["videoId_y"]
}

RULES:
- Use ONLY the 11-character videoIds from the list below. Never invent or alter IDs.
- "order": video IDs in the desired play order. Each ID at most once. Optional: leave it out
  to keep the current order (e.g. when you only hide/show tracks).
- "drop_unlisted": true = every track missing from "order" gets hidden (skipped, not deleted).
  false = unlisted tracks stay, appended after the listed ones in their current order.
- "hide": IDs to disable (skip during playback). "show": IDs to enable again.
  hide/show are applied last and win over drop_unlisted.
- "preset_name", "drop_unlisted", "hide", "show" are all optional.
- Output the JSON only, with no explanations, so it can be pasted straight into the app.
=== TRACKS ===
""".trim()

    fun export(playlist: PlaylistEntity, rows: List<PresetTrackRow>): String {
        val hiddenCount = rows.count { it.isHidden }
        return buildString {
            append(HEADER).append('\n')
            append("PLAYLIST: ").append(playlist.title).append(" (").append(rows.size).append(" tracks")
            if (hiddenCount > 0) append(", ").append(hiddenCount).append(" hidden")
            append(')')
            rows.forEachIndexed { i, row ->
                append('\n')
                append('[').append(i + 1).append("] ")
                append(row.track.videoId).append(" | ")
                append(row.track.title.replace('\n', ' ').replace('|', '/')).append(" | ")
                append(formatDuration(row.track.durationSeconds))
                if (row.isHidden) append(" | HIDDEN")
            }
        }
    }
}

data class ReorderCommand(
    val presetName: String?,
    val dropUnlisted: Boolean,
    val order: List<String>,
    val isPlainText: Boolean,
    val hide: List<String> = emptyList(),
    val show: List<String> = emptyList(),
)

class CommandParseException(message: String) : Exception(message)

object CommandParser {
    private val fence = Regex("```[a-zA-Z0-9_-]*")
    private val videoIdRegex = Regex("^[A-Za-z0-9_-]{11}$")
    private val indexPrefix = Regex("^\\[\\d+]\\s*")

    fun stripFences(raw: String): String = raw.replace(fence, "").trim()

    fun parse(raw: String): ReorderCommand {
        val text = stripFences(raw)
        if (text.isEmpty()) throw CommandParseException("Nothing to apply – the script is empty.")
        return if (text.contains('{')) parseJson(text) else parsePlain(text)
    }

    private fun parseJson(text: String): ReorderCommand {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (end <= start) throw CommandParseException("Malformed JSON: missing closing brace.")
        val obj = try {
            JSONObject(text.substring(start, end + 1))
        } catch (e: JSONException) {
            throw CommandParseException("Invalid JSON: ${e.message}")
        }
        val action = obj.optString("action", "reorder")
        if (!action.equals("reorder", ignoreCase = true)) {
            throw CommandParseException("Unsupported action \"$action\" (only \"reorder\").")
        }
        fun ids(key: String): List<String> = obj.optJSONArray(key)?.let { a ->
            (0 until a.length()).map { a.get(it).toString().trim() }.filter { it.isNotEmpty() }
        } ?: emptyList()
        val order = ids("order")
        val hide = ids("hide")
        val show = ids("show")
        if (order.isEmpty() && hide.isEmpty() && show.isEmpty()) {
            throw CommandParseException("Nothing to do: provide \"order\", \"hide\" or \"show\".")
        }
        val name = if (obj.has("preset_name") && !obj.isNull("preset_name")) {
            obj.getString("preset_name").trim().ifEmpty { null }
        } else null
        return ReorderCommand(name, obj.optBoolean("drop_unlisted", false), order, false, hide, show)
    }

    private fun parsePlain(text: String): ReorderCommand {
        val ids = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("PLAYLIST:", ignoreCase = true) }
            .map { line ->
                line.replace(indexPrefix, "")
                    .substringBefore('|')
                    .trim()
                    .trim('"', '\'', ',', ' ')
            }
            .filter { videoIdRegex.matches(it) }
            .toList()
        if (ids.isEmpty()) throw CommandParseException("No video IDs found in the pasted text.")
        return ReorderCommand(null, false, ids, true)
    }
}
