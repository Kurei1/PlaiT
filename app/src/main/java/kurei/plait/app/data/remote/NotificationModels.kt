package kurei.plait.app.data.remote

/**
 * Remote & local notification model.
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
)
