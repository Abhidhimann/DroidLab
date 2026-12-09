package dev.droidlab.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.droidlab.app.MainActivity
import dev.droidlab.app.R
import dev.droidlab.app.graph
import dev.droidlab.app.server.LabServer
import dev.droidlab.app.server.ServerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Owns the server's lifetime: persistent notification (with a Stop action), partial wake lock, Ktor start/stop. */
class LabForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: LabServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val port = graph.prefs.port.value
        // specialUse only exists from API 34; older releases reject a type the manifest doesn't declare.
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(port), type)
        if (server == null) {
            startServer(port)
            // Keeps the full-control warning in the notification current while the server runs.
            scope.launch {
                graph.allowlist.fullControl.drop(1).collect {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(port))
                }
            }
        }
        return START_NOT_STICKY
    }

    // No wake lock timeout on purpose: held exactly as long as the server runs, released in onDestroy.
    @SuppressLint("WakelockTimeout")
    private fun startServer(port: Int) {
        val state = graph.serverState
        state.value = ServerState.Starting
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidLab:server")
            .apply { acquire() }
        val labServer = LabServer(this, graph)
        server = labServer
        scope.launch {
            try {
                labServer.start(port)
                state.value = ServerState.Running(port)
                val tunnel = graph.tunnel
                if (graph.prefs.builtInTunnel.value && tunnel.isAvailable) tunnel.start(port)
            } catch (e: Exception) {
                Log.e(TAG, "server failed to start on port $port", e)
                state.value = ServerState.Failed(e.message ?: e.javaClass.simpleName)
                withContext(Dispatchers.Main) { stopSelf() }
            }
        }
    }

    override fun onDestroy() {
        val labServer = server
        server = null
        // Stop synchronously so the port is free if the owner restarts right away.
        runBlocking(NonCancellable) {
            withTimeoutOrNull(STOP_TIMEOUT_MS) {
                runCatching { graph.tunnel.stop() }
                runCatching { labServer?.stop() }
            }
        }
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        if (graph.serverState.value !is ServerState.Failed) graph.serverState.value = ServerState.Stopped
        super.onDestroy()
    }

    private fun notification(port: Int): Notification {
        createChannel(this)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, LabForegroundService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(
                if (graph.allowlist.fullControl.value) getString(R.string.notification_text_full_control, port)
                else getString(R.string.notification_text, port)
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            // Android 12+ may otherwise hold a service notification back for up to 10 s.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, getString(R.string.notification_stop), stop)
            .build()
    }

    companion object {
        private const val TAG = "LabForegroundService"
        const val CHANNEL_ID = "server_status"
        // IMPORTANCE_LOW: Android files it under "Silent", with no status-bar icon. Channels can't be raised later.
        private const val OLD_CHANNEL_ID = "server"
        private const val NOTIFICATION_ID = 1
        private const val STOP_TIMEOUT_MS = 3_000L
        private const val ACTION_STOP = "dev.droidlab.app.STOP"

        /** Default importance, so the running server shows in the status bar, but without sound or vibration. */
        fun createChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.deleteNotificationChannel(OLD_CHANNEL_ID)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.notification_channel), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply {
                        setSound(null, null)
                        enableVibration(false)
                    }
            )
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, LabForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LabForegroundService::class.java))
        }
    }
}
