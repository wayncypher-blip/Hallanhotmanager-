package com.hallan.hotmanager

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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service keeping file transfers, archives, and vault moves alive in the
 * background even when the user switches apps or locks the screen.
 */
class TransferService : Service() {
    companion object {
        private const val CH = "hhm_transfer"
        private const val CH_DONE = "hhm_transfer_done"
        private const val ID = 41
        private const val DONE_ID = 42
        private const val ACTION_CANCEL = "com.hallan.hotmanager.ACTION_CANCEL_TRANSFER"

        private val activeCount = AtomicInteger(0)
        private val cancelListeners = CopyOnWriteArrayList<() -> Unit>()
        @Volatile private var lastTitle = "File Transfer"

        fun registerCancel(fn: () -> Unit) {
            cancelListeners.add(fn)
        }

        fun unregisterCancel(fn: () -> Unit) {
            cancelListeners.remove(fn)
        }

        fun start(c: Context, title: String) {
            activeCount.incrementAndGet()
            lastTitle = title
            val app = c.applicationContext
            runCatching {
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, TransferService::class.java).putExtra("title", title)
                )
            }
        }

        fun stop(c: Context, completionTitle: String? = null, completionText: String? = null) {
            val app = c.applicationContext
            val left = activeCount.decrementAndGet().coerceAtLeast(0)
            if (left == 0) {
                activeCount.set(0)
                runCatching { app.stopService(Intent(app, TransferService::class.java)) }
                if (!completionTitle.isNullOrBlank() && !completionText.isNullOrBlank()) {
                    postDoneNotification(app, completionTitle, completionText)
                }
            }
        }

        fun update(c: Context, title: String, text: String, pct: Int) {
            lastTitle = title
            val app = c.applicationContext
            ensureChannels(app)
            runCatching {
                (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .notify(ID, build(app, title, text, pct))
            }
        }

        private fun ensureChannels(c: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = c.getSystemService(NotificationManager::class.java) ?: return
                if (nm.getNotificationChannel(CH) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CH, "Active File Transfers", NotificationManager.IMPORTANCE_LOW).apply {
                            setShowBadge(false)
                        }
                    )
                }
                if (nm.getNotificationChannel(CH_DONE) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CH_DONE, "Completed File Transfers", NotificationManager.IMPORTANCE_DEFAULT)
                    )
                }
            }
        }

        private fun build(c: Context, title: String, text: String, pct: Int): Notification {
            val open = PendingIntent.getActivity(
                c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val cancelIntent = Intent(c, TransferService::class.java).apply { action = ACTION_CANCEL }
            val cancelPi = PendingIntent.getService(
                c, 1, cancelIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val indet = pct <= 0
            return NotificationCompat.Builder(c, CH)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(100, pct.coerceIn(0, 100), indet)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi)
                .build()
        }

        private fun postDoneNotification(c: Context, title: String, text: String) {
            ensureChannels(c)
            val open = PendingIntent.getActivity(
                c, 2, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(c, CH_DONE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            runCatching {
                (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(DONE_ID, n)
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HallanHotManager:TransferWakeLock")?.apply {
                setReferenceCounted(false)
                acquire(6L * 60L * 60L * 1000L)
            }
        }.getOrNull()
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACTION_CANCEL) {
            cancelListeners.forEach { runCatching { it.invoke() } }
            return START_NOT_STICKY
        }
        ensureChannels(this)
        val title = i?.getStringExtra("title") ?: lastTitle
        val n = build(this, title, "Working in background\u2026", 0)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID, n)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        super.onDestroy()
    }
}
