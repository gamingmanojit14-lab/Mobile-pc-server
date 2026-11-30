package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

/**
 * Persistent Android Foreground Service supporting Mobile Only background streaming/recording,
 * microphone capture, and active LAN media transfers. Adheres to Android 14+ explicit
 * foregroundServiceType rules and gracefully releases its WakeLock on shutdown.
 */
class StudioForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var isForegroundStarted: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (!isForegroundStarted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Satisfy startForegroundService() contract briefly if ACTION_STOP arrived before ACTION_START completed.
                runCatching {
                    val tempNotification = buildNotification("LoopCast Studio", "Stopping background task...")
                    val tempType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    } else 0
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, tempNotification, tempType)
                    isForegroundStarted = true
                }
            }
            releaseWakeLock()
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isForegroundStarted = false
            stopSelf()
            return START_NOT_STICKY
        }

        val statusTitle = intent?.getStringExtra(EXTRA_TITLE) ?: "LoopCast Studio Active"
        val statusBody = intent?.getStringExtra(EXTRA_BODY) ?: "Processing media pipeline in foreground"
        val includeMic = intent?.getBooleanExtra(EXTRA_INCLUDE_MIC, false) ?: false
        val includeCamera = intent?.getBooleanExtra(EXTRA_INCLUDE_CAMERA, false) ?: false
        val includeMediaProjection = intent?.getBooleanExtra(EXTRA_INCLUDE_MEDIA_PROJECTION, false) ?: false
        val dataSyncOnly = intent?.getBooleanExtra(EXTRA_DATA_SYNC_ONLY, false) ?: false

        val notification = buildNotification(statusTitle, statusBody)
        var serviceType = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            serviceType = if (dataSyncOnly) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            val hasMicPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!dataSyncOnly && includeMic && hasMicPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            val hasCamPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (!dataSyncOnly && includeCamera && hasCamPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if (!dataSyncOnly && includeMediaProjection) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
        }

        val started = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            isForegroundStarted = true
            acquireWakeLock()
            true
        }.getOrElse {
            isForegroundStarted = false
            releaseWakeLock()
            stopSelf()
            false
        }
        return if (started) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        isForegroundStarted = false
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LoopCastStudio::EngineWakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L) // 4-hour safety timeout
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.fgs_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.fgs_channel_desc)
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(title: String, body: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, StudioForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_studio_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Service", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "loopcast_studio_engine_channel"
        private const val NOTIFICATION_ID = 4701
        const val ACTION_START = "com.example.loopcast.ACTION_START_FGS"
        const val ACTION_STOP = "com.example.loopcast.ACTION_STOP_FGS"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_BODY = "extra_body"
        const val EXTRA_INCLUDE_MIC = "extra_include_mic"
        const val EXTRA_INCLUDE_CAMERA = "extra_include_camera"
        const val EXTRA_INCLUDE_MEDIA_PROJECTION = "extra_include_media_projection"
        const val EXTRA_DATA_SYNC_ONLY = "extra_data_sync_only"

        fun start(
            context: Context,
            title: String,
            body: String,
            includeMic: Boolean = false,
            includeCamera: Boolean = false,
            includeMediaProjection: Boolean = false,
            dataSyncOnly: Boolean = false
        ) {
            val intent = Intent(context, StudioForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_BODY, body)
                putExtra(EXTRA_INCLUDE_MIC, includeMic)
                putExtra(EXTRA_INCLUDE_CAMERA, includeCamera)
                putExtra(EXTRA_INCLUDE_MEDIA_PROJECTION, includeMediaProjection)
                putExtra(EXTRA_DATA_SYNC_ONLY, dataSyncOnly)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, StudioForegroundService::class.java)
            runCatching { context.stopService(intent) }
        }
    }
}
