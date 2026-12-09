package com.example.studio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.ai.PoolTelemetry
import com.example.data.local.StudioJob
import com.example.data.model.StudioJobStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class StudioForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var coordinator: StudioCoordinator
    private lateinit var notificationManager: NotificationManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var currentJobRunner: Job? = null
    private var activeJobId: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        coordinator = StudioCoordinator.getInstance(applicationContext)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_JOB -> {
                val targetId = intent.getStringExtra(EXTRA_JOB_ID) ?: activeJobId
                if (targetId != null) {
                    coordinator.pauseJob(targetId)
                }
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_JOB -> {
                val targetId = intent.getStringExtra(EXTRA_JOB_ID) ?: activeJobId
                if (targetId != null) {
                    coordinator.cancelJob(targetId)
                }
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_STOP_FOREGROUND_ONLY -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_START_JOB -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID) ?: run {
                    stopSelfCleanly()
                    return START_NOT_STICKY
                }
                activeJobId = jobId
                promoteToForeground(
                    buildProgressNotification(
                        title = "ParsaPlayer Subtitle Studio",
                        contentText = "Preparing 1-min batches...",
                        progressPct = 0,
                        jobId = jobId
                    )
                )
                acquireLocks()
                currentJobRunner?.cancel()
                currentJobRunner = serviceScope.launch(Dispatchers.IO) {
                    coordinator.executeJobLifecycle(
                        jobId = jobId,
                        onProgressNotification = { job, telemetry ->
                            val pct = (job.overallProgressFraction * 100f).roundToInt().coerceIn(0, 100)
                            val detail = buildString {
                                append("STT ${job.completedTranscribeChunks.size}/${job.effectiveTotalChunks}")
                                if (job.translateEnabled) {
                                    append(" • TL ${job.completedTranslateChunks.size}/${job.effectiveTotalChunks}")
                                }
                                if (telemetry.totalSlots > 0) {
                                    append(" • ${telemetry.activeSlots}/${telemetry.totalSlots} engines")
                                }
                            }
                            notificationManager.notify(
                                PROGRESS_NOTIF_ID,
                                buildProgressNotification(
                                    title = job.videoTitle,
                                    contentText = detail,
                                    progressPct = pct,
                                    jobId = job.id
                                )
                            )
                        },
                        onFinishedNotification = { job, success ->
                            postFinishedNotification(job, success)
                            stopSelfCleanly()
                        }
                    )
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(PROGRESS_NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(PROGRESS_NOTIF_ID, notification)
        }
    }

    private fun buildProgressNotification(
        title: String,
        contentText: String,
        progressPct: Int,
        jobId: String
    ): Notification {
        val openStudioIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_STUDIO, true)
        }
        val contentPending = PendingIntent.getActivity(
            this,
            501,
            openStudioIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, StudioForegroundService::class.java).apply {
            action = ACTION_PAUSE_JOB
            putExtra(EXTRA_JOB_ID, jobId)
        }
        val pausePending = PendingIntent.getService(
            this,
            502,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, StudioForegroundService::class.java).apply {
            action = ACTION_CANCEL_JOB
            putExtra(EXTRA_JOB_ID, jobId)
        }
        val stopPending = PendingIntent.getService(
            this,
            503,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pip_play)
            .setContentTitle(title.ifBlank { "Subtitle Studio" })
            .setContentText(contentText)
            .setProgress(100, progressPct, progressPct == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(contentPending)
            .addAction(R.drawable.ic_pip_pause, "Pause", pausePending)
            .addAction(R.drawable.ic_pip_close, "Stop", stopPending)
            .build()
    }

    private fun postFinishedNotification(job: StudioJob, success: Boolean) {
        val openStudioIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_STUDIO, true)
        }
        val contentPending = PendingIntent.getActivity(
            this,
            504,
            openStudioIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val statusText = if (success && job.status == StudioJobStatus.COMPLETED) {
            "Subtitles ready (${job.transcribedCues.size} cues)"
        } else {
            job.lastError ?: "Processing paused"
        }

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pip_play)
            .setContentTitle(job.videoTitle)
            .setContentText(statusText)
            .setAutoCancel(true)
            .setContentIntent(contentPending)
            .build()
        notificationManager.notify(DONE_NOTIF_ID, notif)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Subtitle Studio",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ParsaPlayer::StudioWakeLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(6 * 60 * 60 * 1000L)
            }
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "ParsaPlayer::StudioWifiLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun stopSelfCleanly() {
        currentJobRunner?.cancel()
        releaseLocks()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        currentJobRunner?.cancel()
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_JOB = "com.example.studio.ACTION_START_JOB"
        const val ACTION_PAUSE_JOB = "com.example.studio.ACTION_PAUSE_JOB"
        const val ACTION_CANCEL_JOB = "com.example.studio.ACTION_CANCEL_JOB"
        const val ACTION_STOP_FOREGROUND_ONLY = "com.example.studio.ACTION_STOP_FOREGROUND_ONLY"
        const val EXTRA_JOB_ID = "extra_job_id"
        private const val CHANNEL_ID = "parsa_studio_channel"
        private const val PROGRESS_NOTIF_ID = 5091
        private const val DONE_NOTIF_ID = 5092
    }
}
