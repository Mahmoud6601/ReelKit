package com.reelkit.app.service

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.reelkit.app.MainActivity
import com.reelkit.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@SuppressLint("InlinedApi")
internal fun resolveForegroundServiceType(sdkInt: Int): Int = when {
    sdkInt >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
    sdkInt >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    else -> 0
}

internal fun tryPromoteServiceToForeground(
    sdkInt: Int,
    typeResolver: (Int) -> Int = ::resolveForegroundServiceType,
    startWithType: (Int) -> Unit,
    startLegacy: () -> Unit,
): Boolean = try {
    if (sdkInt >= 29) startWithType(typeResolver(sdkInt)) else startLegacy()
    true
} catch (_: Throwable) {
    false
}

class MediaProcessingService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var title = "ReelKit"
    private var foregroundStarted = false
    private var stoppingSafely = false
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.processing_channel), NotificationManager.IMPORTANCE_LOW),
        )
        serviceScope.launch {
            (application as com.reelkit.app.ReelKitApplication).container.processingJobs.state.collectLatest { state ->
                when (state) {
                    is ProcessingJobState.Running -> {
                        title = state.title
                        show(state.progressFloat, state.stepLabel)
                    }
                    ProcessingJobState.Idle -> Unit
                    else -> stopSafely()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.processing)
                show(0f, getString(R.string.processing))
            }
            ACTION_CANCEL -> {
                serviceScope.launch {
                    (application as com.reelkit.app.ReelKitApplication).container.processingJobs.cancel()
                }
            }
            ACTION_STOP -> stopSafely(startId)
            else -> {
                val current = (application as com.reelkit.app.ReelKitApplication).container.processingJobs.state.value
                if (current is ProcessingJobState.Running) {
                    title = current.title
                    show(current.progressFloat, current.stepLabel)
                } else {
                    stopSafely(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stopSafely(startId: Int? = null) {
        if (stoppingSafely) return
        stoppingSafely = true
        try {
            if (!foregroundStarted) {
                // Ensure startForegroundService callers never trigger ForegroundServiceDidNotStartInTimeException.
                runCatching { show(1f, getString(R.string.processing_done)) }
            }
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            runCatching { manager.cancel(NOTIFICATION_ID) }
            foregroundStarted = false
            if (startId != null) stopSelf(startId) else stopSelf()
        } finally {
            stoppingSafely = false
        }
    }

    private fun show(progress: Float, step: String) {
        val cancel = PendingIntent.getService(
            this,
            41,
            Intent(this, MediaProcessingService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this,
            42,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(step.ifBlank { getString(R.string.processing) })
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, (progress * 100).toInt(), progress <= 0f)
            .addAction(0, getString(R.string.cancel), cancel)
            .build()
        val promoted = tryPromoteServiceToForeground(
            sdkInt = Build.VERSION.SDK_INT,
            startWithType = { type ->
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notification, type)
                }
            },
            startLegacy = {
                startForeground(NOTIFICATION_ID, notification)
            },
        )
        if (promoted) {
            foregroundStarted = true
        } else {
            Log.w("MediaProcessingService", "Foreground promotion rejected; continuing job in-process")
            foregroundStarted = false
            runCatching { manager.notify(NOTIFICATION_ID, notification) }
            if (!stoppingSafely) {
                runCatching { stopSelf() }
            }
        }
    }

    override fun onTimeout(startId: Int) { handleTimeout(startId) }

    override fun onTimeout(startId: Int, fgsType: Int) { handleTimeout(startId) }

    private fun handleTimeout(startId: Int) {
        serviceScope.launch {
            runCatching {
                (application as com.reelkit.app.ReelKitApplication).container.processingJobs.cancel()
            }
            stopSafely(startId)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { manager.cancel(NOTIFICATION_ID) }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.reelkit.app.processing.START"
        const val ACTION_STOP = "com.reelkit.app.processing.STOP"
        const val ACTION_CANCEL = "com.reelkit.app.processing.CANCEL"
        const val EXTRA_TITLE = "title"
        private const val CHANNEL_ID = "reelkit_processing"
        private const val NOTIFICATION_ID = 8701
    }
}
