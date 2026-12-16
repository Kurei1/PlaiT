package kurei.plait.app.data.remote

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kurei.plait.app.MainActivity
import kurei.plait.app.PlaiTApplication
import kurei.plait.app.R
import kotlin.math.abs

object CreatorNotifier {
    const val CHANNEL_ID = "plait_creator_updates"
    private const val SYNC_JOB_ID = 4107

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Followed Creators",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "New uploads from creators you follow in PlaiT"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun notifyNewUpload(
        context: Context,
        creatorName: String,
        videoTitle: String,
        videoId: String,
    ) {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        ensureChannel(app)

        val openIntent = Intent(app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            app,
            abs(videoId.hashCode()),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_plait)
            .setContentTitle("New from $creatorName")
            .setContentText(videoTitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(videoTitle))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        runCatching {
            NotificationManagerCompat.from(app).notify(abs("creator_$videoId".hashCode()), notification)
        }
    }

    /** Schedules a lightweight periodic background job (~2h) to check followed creators for new uploads. */
    fun schedulePeriodicSync(context: Context) {
        val app = context.applicationContext
        val js = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val existing = js.allPendingJobs.any { it.id == SYNC_JOB_ID }
        if (existing) return
        val info = JobInfo.Builder(SYNC_JOB_ID, ComponentName(app, CreatorSyncJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(2L * 60L * 60L * 1000L)
            .build()
        runCatching { js.schedule(info) }
    }

    fun cancelPeriodicSync(context: Context) {
        val js = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        runCatching { js.cancel(SYNC_JOB_ID) }
    }
}

/**
 * Lightweight background JobService that checks followed creators for new uploads
 * and posts Android system notifications when enabled.
 */
class CreatorSyncJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runningJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext as? PlaiTApplication
        if (app?.settings?.pauseBackgroundSync() == true) {
            jobFinished(params, false)
            return false
        }
        runningJob = scope.launch {
            try {
                val store = SearchAndFollowStore(applicationContext)
                val followed = store.followed.value.filter { it.notifyEnabled }
                if (followed.isEmpty()) return@launch
                val muted = app?.settings?.areNotificationsMuted?.value == true
                val now = System.currentTimeMillis()
                val collected = mutableListOf<SearchAudioResult>()
                for (c in followed.take(12)) {
                    val uploads = runCatching {
                        OnlineSearchEngine.fetchLatestFromCreator(c, limit = 5)
                    }.getOrDefault(emptyList())
                    if (uploads.isNotEmpty()) {
                        collected.addAll(uploads)
                        val newest = uploads.first()
                        if (c.lastSeenVideoId.isNotBlank() && newest.videoId != c.lastSeenVideoId) {
                            app?.notificationRepo?.pushLocalNotification(
                                id = "follow_${c.id}_${newest.videoId}",
                                title = "New from ${c.name}",
                                message = newest.title,
                                actionType = "info",
                                durationSeconds = 6,
                                coverUrl = newest.thumbnailUrl,
                                badgeText = "NEW",
                            )
                            if (!muted) {
                                CreatorNotifier.notifyNewUpload(
                                    context = applicationContext,
                                    creatorName = c.name,
                                    videoTitle = newest.title,
                                    videoId = newest.videoId,
                                )
                            }
                        }
                        store.updateCreatorChecked(c.id, newest.videoId, now)
                    }
                }
                if (collected.isNotEmpty()) {
                    val merged = (collected + store.latestFeed.value).distinctBy { it.videoId }.take(30)
                    store.updateLatestFeed(merged)
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        return true
    }
}
