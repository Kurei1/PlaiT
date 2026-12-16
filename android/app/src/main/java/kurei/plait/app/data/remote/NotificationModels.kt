package kurei.plait.app.data.remote

import kurei.plait.app.data.AppLanguage

/**
 * Remote & local notification model with optional localized variants (en / fr / ar).
 */
data class RemoteNotificationItem(
    val id: String,
    val timestamp: Long = System.currentTimeMillis(),
    val title: String,
    val message: String,
    val actionType: String = "NONE",
    val actionLabel: String = "",
    val actionUrl: String = "",
    val version: String = "",
    val durationSeconds: Int = 6,
    val isRead: Boolean = false,
    val coverUrl: String? = null,
    val badgeText: String = "",
    val titleFr: String = "",
    val titleAr: String = "",
    val messageFr: String = "",
    val messageAr: String = "",
    val actionLabelFr: String = "",
    val actionLabelAr: String = "",
) {
    fun localizedTitle(lang: AppLanguage): String = when (lang) {
        AppLanguage.AR -> titleAr.ifBlank { title }
        AppLanguage.FR -> titleFr.ifBlank { title }
        else -> title
    }

    fun localizedMessage(lang: AppLanguage): String = when (lang) {
        AppLanguage.AR -> messageAr.ifBlank { message }
        AppLanguage.FR -> messageFr.ifBlank { message }
        else -> message
    }

    fun localizedActionLabel(lang: AppLanguage): String = when (lang) {
        AppLanguage.AR -> actionLabelAr.ifBlank { actionLabel }
        AppLanguage.FR -> actionLabelFr.ifBlank { actionLabel }
        else -> actionLabel
    }
}
