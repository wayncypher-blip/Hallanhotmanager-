package com.hallan.hotmanager

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class AppLockService : Service() {

    companion object {
        private const val CH_ID = "hhm_applock_guard"
        private const val NOTIF_ID = 93
        private const val POLL_MS = 450L

        fun sync(c: Context) {
            val app = c.applicationContext
            if (AppLockStore.isEnabled(app) && AppLockStore.hasSecret(app) &&
                (AppLockStore.lockedPackages(app).isNotEmpty() || AppLockStore.hiddenPackages(app).isNotEmpty() || AppLockStore.protectUninstall(app))
            ) {
                runCatching { ContextCompat.startForegroundService(app, Intent(app, AppLockService::class.java)) }
            } else {
                stop(app)
            }
        }

        fun stop(c: Context) {
            runCatching { c.applicationContext.stopService(Intent(c.applicationContext, AppLockService::class.java)) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var screenOn = true
    private var screenReceiver: BroadcastReceiver? = null
    private var lastGuardLaunchAt = 0L
    private var lastGuardPkg = ""
    private var lastEventScanMs = 0L
    private var cachedTopPkg: String? = null
    private var cachedTopTs = 0L

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (screenOn && AppLockStore.isEnabled(this@AppLockService) && AppLockStore.hasSecret(this@AppLockService)) {
                val interval = if (AppLockStore.isAccessibilityEnabled(this@AppLockService)) 1800L else POLL_MS
                checkForegroundApp()
                handler.postDelayed(this, interval)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        screenOn = pm?.isInteractive ?: true
        screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOn = false
                        AppLockStore.clearUnlockedSession()
                        AppLockStore.lastForegroundPkg = ""
                        cachedTopPkg = null
                        cachedTopTs = 0L
                        lastEventScanMs = 0L
                        handler.removeCallbacks(pollRunnable)
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        screenOn = true
                        handler.removeCallbacks(pollRunnable)
                        handler.post(pollRunnable)
                    }
                }
            }
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, screenReceiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun checkForegroundApp() {
        if (!AppLockStore.hasUsageAccess(this)) return
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isKeyguardLocked == true) return

        val top = queryTopPackage() ?: return
        AppLockStore.onForegroundChanged(this, top)
        if (top == packageName) return
        if (AppLockStore.isGuardVisible && AppLockStore.guardTargetPkg == top) return

        if (AppLockStore.isAppLocked(this, top) && !AppLockStore.isCurrentlyUnlocked(this, top)) {
            val now = System.currentTimeMillis()
            if (top == lastGuardPkg && now - lastGuardLaunchAt < 1_200L) return
            lastGuardPkg = top
            lastGuardLaunchAt = now
            val i = Intent(this, AppLockGuardActivity::class.java).apply {
                putExtra(AppLockGuardActivity.EXTRA_PKG, top)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            runCatching { startActivity(i) }
        }
    }

    private fun queryTopPackage(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val begin = if (lastEventScanMs > 0L) maxOf(lastEventScanMs - 400L, end - 8_000L) else end - 5_000L
        lastEventScanMs = end

        var newestPkg: String? = null
        var newestTs = cachedTopTs
        val events = runCatching { usm.queryEvents(begin, end) }.getOrNull()
        if (events != null) {
            val ev = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                val isResume = ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
                    (Build.VERSION.SDK_INT >= 29 && ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED)
                val pkg = ev.packageName
                if (isResume && !pkg.isNullOrBlank() && ev.timeStamp >= newestTs) {
                    if (!AppLockStore.isTransientSystemOrImePackage(this, pkg) || pkg == packageName) {
                        newestTs = ev.timeStamp
                        newestPkg = pkg
                    }
                }
            }
        }
        if (newestPkg != null) {
            cachedTopPkg = newestPkg
            cachedTopTs = newestTs
            return newestPkg
        }
        if (cachedTopPkg != null) return cachedTopPkg
        val list = runCatching { usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST, end - 30_000L, end) }.getOrNull()
        return list?.maxByOrNull { it.lastTimeUsed }?.packageName?.also {
            cachedTopPkg = it
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CH_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_ID, "APPLock Protection", NotificationManager.IMPORTANCE_MIN).apply {
                        description = "Keeps Hallan APPLock active across your device"
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, AppLockActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val count = AppLockStore.lockedPackages(this).size
        return NotificationCompat.Builder(this, CH_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Hallan APPLock Active")
            .setContentText("$count locked app(s) protected")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(open)
            .build()
    }
}
