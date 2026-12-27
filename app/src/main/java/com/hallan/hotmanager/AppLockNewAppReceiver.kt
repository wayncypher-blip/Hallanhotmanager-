package com.hallan.hotmanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.core.app.NotificationCompat

class AppLockNewAppReceiver : BroadcastReceiver() {
    companion object {
        private const val CH_ID = "hhm_applock_new"
        const val ACTION_UNLOCK_NEW = "com.hallan.hotmanager.ACTION_UNLOCK_NEW_APP"
        const val EXTRA_PKG = "pkg"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == ACTION_UNLOCK_NEW) {
            val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
            AppLockStore.setAppLocked(context, pkg, false)
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(pkg.hashCode())
            return
        }
        if (action != Intent.ACTION_PACKAGE_ADDED) return
        if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
        val pkg = intent.data?.schemeSpecificPart ?: return
        if (pkg == context.packageName) return
        if (!AppLockStore.isEnabled(context) || !AppLockStore.hasSecret(context)) return
        if (!AppLockStore.lockNewAppsEnabled(context)) return

        val pm = context.packageManager
        val ai = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return
        if ((ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0) return

        AppLockStore.setAppLocked(context, pkg, true)
        val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pkg)

        if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm != null && nm.getNotificationChannel(CH_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_ID, "New App Auto-Lock", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Notifies when APPLock protects a newly installed app"
                    }
                )
            }
        }

        val unlockIntent = Intent(context, AppLockNewAppReceiver::class.java).apply {
            this.action = ACTION_UNLOCK_NEW
            putExtra(EXTRA_PKG, pkg)
        }
        val unlockPi = PendingIntent.getBroadcast(
            context, pkg.hashCode(), unlockIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openPi = PendingIntent.getActivity(
            context, pkg.hashCode() + 1, Intent(context, AppLockActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val n = NotificationCompat.Builder(context, CH_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Locked new app: $label")
            .setContentText("Hallan APPLock automatically protected $label")
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_lock_idle_lock, "Unlock", unlockPi)
            .build()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.notify(pkg.hashCode(), n)
    }
}
