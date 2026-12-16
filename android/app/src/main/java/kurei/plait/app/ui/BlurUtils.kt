package kurei.plait.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.staticCompositionLocalOf
import coil3.size.Size
import coil3.transform.Transformation
import kurei.plait.app.data.AppLanguage
import kotlin.math.roundToInt

/**
 * Smooth Reddit-style Gaussian blur (3-pass separable box blur on a capped-size copy)
 * that works on every Android API level (24+) for both Compose and Media3 notifications.
 */
object FastBlur {
    fun blur(src: Bitmap, percent: Int): Bitmap {
        val pct = percent.coerceIn(0, 100)
        if (pct == 0 || src.width <= 1 || src.height <= 1) return src

        // Ensure software bitmap (Coil/Media3 may pass HARDWARE bitmaps which throw on getPixels)
        val soft = if (android.os.Build.VERSION.SDK_INT >= 26 && src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false)
        } else src

        // Cap working width to ~240px so 3-pass box blur takes <2ms and stays silky smooth.
        val maxDim = 240
        val scale = minOf(1f, maxDim.toFloat() / maxOf(soft.width, soft.height))
        val w = (soft.width * scale).roundToInt().coerceAtLeast(4)
        val h = (soft.height * scale).roundToInt().coerceAtLeast(4)
        val scaled = Bitmap.createScaledBitmap(soft, w, h, true)
        val work = if (scaled.config == Bitmap.Config.ARGB_8888 && scaled.isMutable) scaled
        else scaled.copy(Bitmap.Config.ARGB_8888, true)

        val radius = (pct / 100f * 26f).roundToInt().coerceIn(1, 30)
        val pix = IntArray(w * h)
        work.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(3) {
            boxBlurH(pix, tmp, w, h, radius)
            boxBlurV(tmp, pix, w, h, radius)
        }
        work.setPixels(pix, 0, w, 0, 0, w, h)

        val canvas = Canvas(work)
        canvas.drawColor(android.graphics.Color.argb((pct * 0.65f).roundToInt().coerceIn(0, 80), 10, 10, 16))
        return work
    }

    private fun boxBlurH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
            for (i in -r..r) {
                val p = src[row + i.coerceIn(0, w - 1)]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val add = src[row + (x + r + 1).coerceAtMost(w - 1)]
                val sub = src[row + (x - r).coerceAtLeast(0)]
                aSum += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
                rSum += ((add ushr 16) and 0xFF) - ((sub ushr 16) and 0xFF)
                gSum += ((add ushr 8) and 0xFF) - ((sub ushr 8) and 0xFF)
                bSum += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }

    private fun boxBlurV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
            for (i in -r..r) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val add = src[(y + r + 1).coerceAtMost(h - 1) * w + x]
                val sub = src[(y - r).coerceAtLeast(0) * w + x]
                aSum += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
                rSum += ((add ushr 16) and 0xFF) - ((sub ushr 16) and 0xFF)
                gSum += ((add ushr 8) and 0xFF) - ((sub ushr 8) and 0xFF)
                bSum += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }
}

class BlurTransformation(private val percent: Int) : Transformation() {
    override val cacheKey: String = "plait_blur_$percent"
    override suspend fun transform(input: Bitmap, size: Size): Bitmap = FastBlur.blur(input, percent)
}

data class UiStrings(
    val home: String,
    val offline: String,
    val settings: String,
    val offlineTitle: String,
    val offlineSubtitle: String,
    val appTheme: String,
    val dark: String,
    val light: String,
    val system: String,
    val language: String,
    val thumbsBlur: String,
    val thumbsBlurDesc: String,
    val about: String,
    val aboutDesc: String,
    val clickToShowThumb: String,
    val importPlaylist: String,
    val makeEmptyPlaylist: String,
    val searchPlaceholder: String,
)

fun resolvedLanguage(lang: AppLanguage): AppLanguage = when (lang) {
    AppLanguage.SYSTEM -> when (java.util.Locale.getDefault().language) {
        "ar" -> AppLanguage.AR
        "fr" -> AppLanguage.FR
        else -> AppLanguage.EN
    }
    else -> lang
}

fun stringsFor(lang: AppLanguage): UiStrings = when (resolvedLanguage(lang)) {
    AppLanguage.AR -> UiStrings(
        home = "الرئيسية", offline = "بدون إنترنت", settings = "الإعدادات",
        offlineTitle = "المحتوى بدون إنترنت",
        offlineSubtitle = "ستظهر المقاطع وقوائم التشغيل المحفوظة هنا.",
        appTheme = "مظهر التطبيق", dark = "داكن", light = "فاتح", system = "النظام",
        language = "اللغة",
        thumbsBlur = "تمويه الصور المصغرة", thumbsBlurDesc = "تعديل قوة التمويه والمعاينة",
        about = "حول التطبيق", aboutDesc = "منظم ومشغل قوائم يوتيوب وساوند كلاود محلياً",
        clickToShowThumb = "اضغط لإظهار الصورة",
        importPlaylist = "استيراد قائمة", makeEmptyPlaylist = "إنشاء قائمة فارغة",
        searchPlaceholder = "الصق رابط يوتيوب أو ابحث في قوائمك",
    )
    AppLanguage.FR -> UiStrings(
        home = "Accueil", offline = "Hors ligne", settings = "Paramètres",
        offlineTitle = "Contenu hors ligne",
        offlineSubtitle = "Les pistes et playlists téléchargées apparaîtront ici.",
        appTheme = "Thème", dark = "Sombre", light = "Clair", system = "Système",
        language = "Langue",
        thumbsBlur = "Flou des miniatures", thumbsBlurDesc = "Régler l'intensité du flou et prévisualiser",
        about = "À propos", aboutDesc = "Organisateur et lecteur YouTube / SoundCloud local",
        clickToShowThumb = "Appuyer pour afficher",
        importPlaylist = "Importer une playlist", makeEmptyPlaylist = "Créer une playlist vide",
        searchPlaceholder = "Coller un lien YouTube ou chercher",
    )
    else -> UiStrings(
        home = "Home", offline = "Offline content", settings = "Settings",
        offlineTitle = "Offline content",
        offlineSubtitle = "Downloaded tracks and offline playlists will appear here.",
        appTheme = "App theme", dark = "Dark", light = "Light", system = "Follow system",
        language = "Language",
        thumbsBlur = "Thumbnails blur", thumbsBlurDesc = "Adjust blur strength & preview",
        about = "About", aboutDesc = "Local YouTube / SoundCloud playlist organizer & player",
        clickToShowThumb = "Click to show thumbnail",
        importPlaylist = "Import a playlist", makeEmptyPlaylist = "Make an empty playlist",
        searchPlaceholder = "Paste any YouTube URL or search playlists",
    )
}

val LocalStrings = staticCompositionLocalOf { stringsFor(AppLanguage.EN) }
val LocalAppLanguage = staticCompositionLocalOf { AppLanguage.EN }

@androidx.compose.runtime.Composable
@androidx.compose.runtime.ReadOnlyComposable
fun tr(en: String, fr: String, ar: String): String = when (LocalAppLanguage.current) {
    AppLanguage.AR -> ar
    AppLanguage.FR -> fr
    else -> en
}

fun trLang(lang: AppLanguage, en: String, fr: String, ar: String): String = when (resolvedLanguage(lang)) {
    AppLanguage.AR -> ar
    AppLanguage.FR -> fr
    else -> en
}
