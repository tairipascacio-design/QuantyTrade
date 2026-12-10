package com.example.worker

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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Independent 24/7 Foreground Worker Service (dataSync) with PARTIAL_WAKE_LOCK while ARMED.
 * Keeps the Hyperliquid L1 RAM loop, Regime Orchestrator, 3 Strategy Engines, Atomic Bracket,
 * Trailing Stop, and 30s Orphan Cleaner running persistently even when the screen locks.
 */
class TradingEngineService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = pm?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ApexFlow::HyperliquidL1WorkerLock"
        )?.apply {
            setReferenceCounted(false)
        }
        observeArmedWakeLock()
    }

    private fun observeArmedWakeLock() {
        val runtime = TradingEngineRuntime.getInstance(applicationContext)
        serviceScope.launch {
            runtime.uiState
                .map { it.config.autoExecute && !it.config.killSwitchActive }
                .distinctUntilChanged()
                .collect { armed ->
                    syncWakeLock(armed)
                }
        }
    }

    @Synchronized
    private fun syncWakeLock(armed: Boolean) {
        val lock = wakeLock ?: return
        try {
            if (armed) {
                if (!lock.isHeld) {
                    lock.acquire()
                }
            } else if (lock.isHeld) {
                lock.release()
            }
        } catch (_: Exception) {
            // Safeguard against OEM wake lock quirks
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            syncWakeLock(false)
            TradingEngineRuntime.getInstance(applicationContext).setForegroundWorkerFlag(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val runtime = TradingEngineRuntime.getInstance(applicationContext)
        runtime.ensureStarted(fromForegroundWorker = true)
        val cfg = runtime.uiState.value.config
        syncWakeLock(cfg.autoExecute && !cfg.killSwitchActive)
        return START_STICKY
    }

    override fun onDestroy() {
        syncWakeLock(false)
        serviceScope.cancel()
        TradingEngineRuntime.getInstance(applicationContext).setForegroundWorkerFlag(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ApexFlow Worker 24/7",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mantiene el motor Hyperliquid L1 y el bracket atómico operando 24/7"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ApexFlow • Radar Global L1 24/7")
            .setContentText("Escáner Multi-Token Top 10 + WakeLock + Árbitro 4 cupos activos en RAM")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "apexflow_worker_24x7"
        private const val NOTIFICATION_ID = 1983
        const val ACTION_START = "com.example.worker.START"
        const val ACTION_STOP = "com.example.worker.STOP"

        fun start(context: Context) {
            val intent = Intent(context, TradingEngineService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                // Fallback: start runtime directly in-process if OS restricts background FGS launch
                TradingEngineRuntime.getInstance(context).ensureStarted(fromForegroundWorker = false)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TradingEngineService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
