package com.akasend.app.transfer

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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.akasend.app.AkasendApp
import com.akasend.app.MainActivity
import com.akasend.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service (type dataSync) that keeps an active receive session or transfer running
 * while the user switches apps or locks the screen. It is started only from a user action in
 * the UI, shows progress with a Cancel action, holds wake/Wi-Fi locks only while active, and
 * stops itself as soon as the transfer ends.
 */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val controller get() = (application as AkasendApp).controller

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            controller.cancel()
            return START_NOT_STICKY
        }
        val state = controller.state.value
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(state),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException: transfer continues while the app is visible.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!state.isActive) { stopNow(); return START_NOT_STICKY }
        acquireLocks()
        if (watcher == null) {
            watcher = scope.launch {
                controller.state.collectLatest { st ->
                    val nm = getSystemService(NotificationManager::class.java)
                    if (st.phase is Phase.Incoming) postRequest(st.phase) else nm.cancel(REQUEST_ID)
                    if (st.isActive) {
                        nm.notify(NOTIFICATION_ID, buildNotification(st))
                    } else {
                        (st.phase as? Phase.Finished)?.let { postResult(it.outcome) }
                        stopNow()
                    }
                }
            }
        }
        // Not sticky: after process death the transfer cannot resume and is shown as interrupted.
        return START_NOT_STICKY
    }

    /** Android 15+: dataSync services have a daily time budget. Treat expiry as an interruption. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        controller.interruptBySystem()
        stopNow()
    }

    override fun onTimeout(startId: Int) {
        controller.interruptBySystem()
        stopNow()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep running: the user may swipe the app away during a long transfer.
        super.onTaskRemoved(rootIntent)
    }

    private fun stopNow() {
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    @Suppress("DEPRECATION") // WIFI_MODE_FULL_HIGH_PERF is the only mode that keeps throughput with the screen off on API 29-33.
    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AKAsend:transfer").apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        }
        if (wifiLock == null && controller.state.value.transport == Transport.WIFI) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = applicationContext.getSystemService(WifiManager::class.java)
                ?.createWifiLock(mode, "AKAsend:transfer")?.apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null; wifiLock = null
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun cancelIntent(): PendingIntent = PendingIntent.getService(
        this, 1, Intent(this, TransferService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun buildNotification(st: TransferUiState): Notification {
        val b = NotificationCompat.Builder(this, CHANNEL_ACTIVE)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent())
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.cancel), cancelIntent())
        val role = if (st.role == Role.SEND) "Sending" else "Receiving"
        val via = st.transport?.label ?: ""
        when (val p = st.phase) {
            is Phase.Ready, Phase.Starting -> b.setContentTitle("Ready to receive via $via").setContentText("Waiting for the sender to scan the code")
            Phase.Connecting -> b.setContentTitle("Connecting via $via").setProgress(0, 0, true)
            Phase.Verifying -> b.setContentTitle("Verifying the other phone").setProgress(0, 0, true)
            Phase.AwaitingAcceptance -> b.setContentTitle("Waiting for the receiver to accept").setProgress(0, 0, true)
            is Phase.Incoming -> b.setContentTitle("Incoming files from ${p.offer.senderName}")
                .setContentText("Tap to review and accept or decline")
            is Phase.Transferring, is Phase.Saving -> {
                val pr = (p as? Phase.Transferring)?.progress ?: (p as Phase.Saving).progress
                val text = "File ${pr.fileIndex + 1} of ${pr.fileCount} · " + if (pr.batchSize != null) {
                    "${Messages.bytes(pr.batchBytes)} of ${Messages.bytes(pr.batchSize)}"
                } else "${Messages.bytes(pr.batchBytes)} transferred"
                b.setContentTitle(if (p is Phase.Saving) "Verifying and saving…" else "$role via $via").setContentText(text)
                if (pr.batchSize != null && pr.batchSize > 0) {
                    b.setProgress(1000, ((pr.batchBytes * 1000) / pr.batchSize).toInt().coerceIn(0, 1000), false)
                } else b.setProgress(0, 0, true)
            }
            else -> b.setContentTitle("AKAsend")
        }
        return b.build()
    }

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Alerts the receiver (e.g. screen locked) that a sender is waiting for a decision. */
    private fun postRequest(p: Phase.Incoming) {
        if (!canNotify()) return
        val n = NotificationCompat.Builder(this, CHANNEL_REQUEST)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentTitle("${p.offer.senderName} wants to send ${Messages.plural(p.offer.files.size, "file")}")
            .setContentText("Open AKAsend to accept or decline")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(contentIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(REQUEST_ID, n)
    }

    private fun postResult(o: Outcome) {
        if (!canNotify()) return
        val n = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentTitle(o.title)
            .setContentText(o.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(o.message))
            .setAutoCancel(true)
            .setContentIntent(contentIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(RESULT_ID, n)
    }

    companion object {
        private const val CHANNEL_ACTIVE = "active_transfer"
        private const val CHANNEL_RESULT = "transfer_result"
        private const val NOTIFICATION_ID = 1
        private const val RESULT_ID = 2
        private const val REQUEST_ID = 3
        private const val CHANNEL_REQUEST = "incoming_request"
        private const val ACTION_CANCEL = "com.akasend.app.CANCEL"

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ACTIVE, "Active transfers", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of the current transfer"
            })
            nm.createNotificationChannel(NotificationChannel(CHANNEL_RESULT, "Transfer results", NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_REQUEST, "Incoming requests", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Someone wants to send you files"
            })
        }

        /** Must be called from a user-visible flow (the app is in the foreground). */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
            } catch (_: Exception) {
                // Background start restrictions: the transfer still runs while the app is visible.
            }
        }
    }
}
