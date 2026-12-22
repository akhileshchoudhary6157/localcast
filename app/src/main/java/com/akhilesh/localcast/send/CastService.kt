package com.akhilesh.localcast.send

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.akhilesh.localcast.Notifications
import com.akhilesh.localcast.R
import com.akhilesh.localcast.core.Command

/** Keeps the phone sharing the video while its screen is off or another app is open. */
class CastService : Service() {
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_CAST -> Sender.send(this, Command.Stop)
            ACTION_FINISH -> stopSelf()
            else -> {
                val stop = PendingIntent.getService(
                    this, 1,
                    Intent(this, CastService::class.java).setAction(ACTION_STOP_CAST),
                    PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = Notifications.builder(
                    this, R.drawable.ic_send,
                    "Casting to ${intent?.getStringExtra(EXTRA_RECEIVER)}",
                    intent?.getStringExtra(EXTRA_TITLE).orEmpty(),
                ).setOngoing(true).addAction(R.drawable.ic_stop, "Stop", stop).build()
                ServiceCompat.startForeground(
                    this, Notifications.CASTING_ID, notification,
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
                )
                stayAwake()
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION", "WakelockTimeout")
    private fun stayAwake() {
        if (cpu != null) return
        cpu = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "localcast:cast").apply { acquire() }
        wifi = applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "localcast:cast")?.apply { acquire() }
    }

    override fun onDestroy() {
        cpu?.release()
        wifi?.release()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP_CAST = "stop_cast"
        private const val ACTION_FINISH = "finish"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_RECEIVER = "receiver"

        fun start(context: Context, title: String, receiver: String) {
            val intent = Intent(context, CastService::class.java)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_RECEIVER, receiver)
            // Android refuses this if the person has already left the app; the cast itself still runs.
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            // Sent as a command, not stopService, so it can't overtake a start that is still on its way.
            runCatching { context.startService(Intent(context, CastService::class.java).setAction(ACTION_FINISH)) }
                .onFailure { context.stopService(Intent(context, CastService::class.java)) }
        }
    }
}
