package com.github.aar0u.quickhub.android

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
import androidx.core.content.ContextCompat

/**
 * Keeps the process alive while the HTTP server runs: a foreground service plus CPU and Wi-Fi locks.
 * The service ends when the server stops, whoever stopped it (button, notification action or a crash).
 */
class ServerService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.init(this)
        HttpRunner.onServerStopped = { stopSelf() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // stopServer() ends this service through onServerStopped.
            HttpRunner.stopServer()
            return START_NOT_STICKY
        }

        // ACTION_START from the app, or a null intent when the system restarts the service after killing the process.
        startInForeground()
        acquireLocks()
        if (!HttpRunner.isServerRunning) {
            // A restart by the system keeps the log, which may show why the process died.
            if (intent != null) Log.clear()
            startServer()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        HttpRunner.onServerStopped = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun startServer() {
        val config = serverConfig(applicationContext)
        if (config == null) {
            Log.e(TAG, "Cannot start server: folder or storage permission is missing")
            // Resets the shared state, updates the UI and ends this service.
            HttpRunner.stopServer()
            return
        }
        Log.i(TAG, "Starting HTTP server")
        HttpRunner.isBusy = true
        HttpRunner.startServer(config, createServerListener(applicationContext))
    }

    private fun startInForeground() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Server", NotificationManager.IMPORTANCE_LOW)
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, ServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Quick Hub")
            .setContentText("Sharing files on port $SERVER_PORT")
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock == null) {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QuickHub:server").apply {
                setReferenceCounted(false)
            }
        }
        if (wifiLock == null) {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            // HIGH_PERF is the mode that still applies in the background; LOW_LATENCY only works with the screen on.
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "QuickHub:server").apply {
                setReferenceCounted(false)
            }
        }
        // tradeoff: no timeout, because a server must stay reachable; the lock is released when the service ends.
        wakeLock?.takeIf { !it.isHeld }?.acquire()
        wifiLock?.takeIf { !it.isHeld }?.acquire()
    }

    companion object {
        private const val TAG = "ServerService"
        private const val CHANNEL_ID = "server"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_START = "com.github.aar0u.quickhub.android.START"
        private const val ACTION_STOP = "com.github.aar0u.quickhub.android.STOP"

        // The only way to start or stop the server: the service owns it, callers just send commands.
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ServerService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ServerService::class.java).setAction(ACTION_STOP))
        }
    }
}
