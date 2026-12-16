package kurei.plait.app.data.remote

import android.content.Context
import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * Persistent local disk cache for track & playlist thumbnails (`files/thumbs/`)
 * so all cover arts render reliably in Offline Mode.
 */
object ThumbCache {
    private fun dir(context: Context): File =
        File(context.filesDir, "thumbs").apply { if (!exists()) mkdirs() }

    private fun normalizeUrl(url: String): String =
        url.trim().substringBefore("#")

    private fun keyFor(url: String): String {
        val clean = normalizeUrl(url)
        val md = MessageDigest.getInstance("MD5").digest(clean.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) } + ".jpg"
    }

    fun localFileForUrl(context: Context, url: String?): File? {
        if (url.isNullOrBlank()) return null
        val clean = normalizeUrl(url)
        if (clean.startsWith("file://") || clean.startsWith("content://")) return null
        val f = File(dir(context), keyFor(clean))
        return if (f.exists() && f.length() > 128L) f else null
    }

    /** Returns a local [File] if cached on disk, otherwise the original [model]. */
    fun resolve(context: Context, model: Any?): Any? {
        return when (model) {
            is String -> localFileForUrl(context, model) ?: normalizeUrl(model)
            is Uri -> {
                val clean = normalizeUrl(model.toString())
                localFileForUrl(context, clean)?.let { Uri.fromFile(it) } ?: Uri.parse(clean)
            }
            else -> model
        }
    }

    /** Downloads and stores [url] into `files/thumbs/` if not already cached. */
    fun downloadAndCache(context: Context, client: OkHttpClient, url: String?): File? {
        if (url.isNullOrBlank()) return null
        val clean = normalizeUrl(url)
        if (!clean.startsWith("http://", ignoreCase = true) && !clean.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val target = File(dir(context), keyFor(clean))
        if (target.exists() && target.length() > 128L) return target
        return runCatching {
            val req = Request.Builder()
                .url(clean)
                .addHeader("User-Agent", OkHttpDownloader.USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val bytes = resp.body?.bytes() ?: return@runCatching null
                if (bytes.size <= 128) return@runCatching null
                val tmp = File(dir(context), "${target.name}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                target
            }
        }.getOrNull()
    }
}
