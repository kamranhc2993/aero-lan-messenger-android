package com.aero.lanmessenger

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class AeroLanService : Service() {

    companion object {
        const val CHANNEL_BG = "aero_lan_bg"
        const val CHANNEL_MSG = "aero_lan_msg"
        const val CHANNEL_CALL = "aero_lan_call"
        const val ACTION_END_CALL = "com.aero.lanmessenger.ACTION_END_CALL"
        const val ACTION_STOP_SCREEN = "com.aero.lanmessenger.ACTION_STOP_SCREEN"
        const val ACTION_STOP_BG = "com.aero.lanmessenger.ACTION_STOP_BG"
        const val NOTIF_CALL_ID = 1002
        const val NOTIF_SCREEN_ID = 1003
        const val EXTRA_CHANNEL_ID = "extra_channel_id"
        const val EXTRA_CHANNEL_TITLE = "extra_channel_title"

        @Volatile
        private var engineInstance: LanEngine? = null

        fun getEngine(context: Context): LanEngine {
            return engineInstance ?: synchronized(this) {
                engineInstance ?: LanEngine(context.applicationContext).also {
                    engineInstance = it
                }
            }
        }

        fun ensureStarted(context: Context) {
            val intent = Intent(context, AeroLanService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopBackgroundService(context: Context) {
            val intent = Intent(context, AeroLanService::class.java).apply { action = ACTION_STOP_BG }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                context.stopService(Intent(context, AeroLanService::class.java))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        val engine = getEngine(this)
        engine.onNotifyMessage = { channelId, title, body ->
            showMessageNotification(channelId, title, body)
        }
        engine.onCallStateChanged = { active, peerName, isVideo ->
            updateCallNotification(active, peerName, isVideo)
        }
        engine.onMediaProjectionForeground = { active, peerName ->
            updateMediaProjectionForeground(active, peerName)
        }
        engine.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_BG) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_END_CALL) {
            getEngine(this).endVoiceCall()
            updateCallNotification(false, "", false)
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP_SCREEN) {
            getEngine(this).endScreenShare()
            updateMediaProjectionForeground(false, "")
            return START_STICKY
        }
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_BG)
            .setContentTitle("Aero LAN Messenger")
            .setContentText("Connected on LAN • Listening for messages & calls")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1001, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1001, notif)
        }
        return START_STICKY
    }

    private fun showMessageNotification(channelId: String, title: String, body: String) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(EXTRA_CHANNEL_ID, channelId)
            putExtra(EXTRA_CHANNEL_TITLE, title)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, channelId.hashCode(), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_MSG)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(channelId.hashCode(), notif)
    }

    private fun updateCallNotification(active: Boolean, peerName: String, isVideo: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!active) {
            nm.cancel(NOTIF_CALL_ID)
            return
        }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        val openPi = PendingIntent.getActivity(
            this, NOTIF_CALL_ID, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val endIntent = Intent(this, AeroLanService::class.java).apply {
            action = ACTION_END_CALL
        }
        val endPi = PendingIntent.getService(
            this, NOTIF_CALL_ID + 1, endIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (isVideo) "Ongoing Video Call" else "Ongoing Voice Call"
        val notif = NotificationCompat.Builder(this, CHANNEL_CALL)
            .setContentTitle("$title • $peerName")
            .setContentText("Tap to return to call or press End Call to disconnect")
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "End Call", endPi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(NOTIF_CALL_ID, notif)
    }

    private fun updateMediaProjectionForeground(active: Boolean, peerName: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        val openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (!active) {
            nm.cancel(NOTIF_SCREEN_ID)
            val bgNotif = NotificationCompat.Builder(this, CHANNEL_BG)
                .setContentTitle("Aero LAN Messenger")
                .setContentText("Connected on LAN • Listening for messages & calls")
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(openPi)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1001, bgNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(1001, bgNotif)
            }
            return
        }

        val bgNotif = NotificationCompat.Builder(this, CHANNEL_BG)
            .setContentTitle("Aero LAN Messenger • Sharing Screen")
            .setContentText("Streaming mobile screen to $peerName")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentIntent(openPi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                1001,
                bgNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(1001, bgNotif)
        }

        val stopIntent = Intent(this, AeroLanService::class.java).apply {
            action = ACTION_STOP_SCREEN
        }
        val stopPi = PendingIntent.getService(
            this, NOTIF_SCREEN_ID + 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val screenNotif = NotificationCompat.Builder(this, CHANNEL_CALL)
            .setContentTitle("Sharing Screen with $peerName")
            .setContentText("Tap Stop Sharing to end mobile screen broadcast")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Sharing", stopPi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(NOTIF_SCREEN_ID, screenNotif)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_BG, "LAN Background Service", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_MSG, "Messages & Calls", NotificationManager.IMPORTANCE_HIGH)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_CALL, "Active Calls", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
