package kurei.plait.app.data.feedback

import android.os.Build
import kurei.plait.app.BuildConfig

enum class TicketCategory(val code: String) {
    BUG("bug"),
    FEATURE("feature"),
    QUESTION("question"),
    REVIEW("review");

    fun label(lang: String): String = when (this) {
        BUG -> when (lang) { "ar" -> "مشكلة / خطأ"; "fr" -> "Bug"; else -> "Bug Report" }
        FEATURE -> when (lang) { "ar" -> "اقتراح ميزة"; "fr" -> "Fonctionnalité"; else -> "Feature Request" }
        QUESTION -> when (lang) { "ar" -> "سؤال"; "fr" -> "Question"; else -> "Question" }
        REVIEW -> when (lang) { "ar" -> "تقييم"; "fr" -> "Avis"; else -> "Review" }
    }

    companion object {
        fun fromCode(code: String): TicketCategory =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: QUESTION
    }
}

enum class TicketStatus(val code: String) {
    OPEN("open"),
    REPLIED("replied"),
    CLOSED("closed");

    fun label(lang: String): String = when (this) {
        OPEN -> when (lang) { "ar" -> "مفتوحة"; "fr" -> "Ouvert"; else -> "Open" }
        REPLIED -> when (lang) { "ar" -> "تم الرد"; "fr" -> "Répondu"; else -> "Replied" }
        CLOSED -> when (lang) { "ar" -> "مغلقة"; "fr" -> "Fermé"; else -> "Closed" }
    }

    companion object {
        fun fromCode(code: String): TicketStatus =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: OPEN
    }
}

enum class FeedbackBackend {
    FIREBASE_FIRESTORE,
    SUPABASE_POSTGRES
}

data class FeedbackTicket(
    val id: String,
    val ownerId: String,
    val subject: String = "",
    val category: TicketCategory,
    val deviceInfo: String,
    val status: TicketStatus,
    val createdAt: Long,
    val updatedAt: Long,
    val lastMessage: String = "",
    val backend: FeedbackBackend = FeedbackBackend.FIREBASE_FIRESTORE,
    val collection: String = "",
    val rating: Float? = null
) {
    fun effectiveCollection(): String = collection.ifBlank { "apps/plait/${category.code}" }

    fun effectiveRating(): Float? = rating ?: parseRatingFromDeviceInfo(deviceInfo)

    companion object {
        fun parseRatingFromDeviceInfo(info: String?): Float? {
            val s = info?.trim().orEmpty()
            if (!s.startsWith("rating:", ignoreCase = true)) return null
            val v = s.substringAfter(":").trim().toFloatOrNull() ?: return null
            return if (v in 0.5f..5.0f) v else null
        }
    }
}

data class FeedbackMessage(
    val id: String,
    val ticketId: String,
    val sender: String, // "user" or "admin"
    val body: String,
    val attachmentUrl: String? = null,
    val attachmentName: String? = null,
    val attachmentSize: Long? = null,
    val createdAt: Long
)

object DeviceInfoHelper {
    fun currentDeviceSummary(): String {
        val brand = Build.MANUFACTURER.orEmpty().trim().replaceFirstChar { it.uppercase() }
        val model = Build.MODEL.orEmpty().trim()
        val fullModel = if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model".trim()
        return "$fullModel • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) • PlaiT v${BuildConfig.VERSION_NAME}"
    }
}
