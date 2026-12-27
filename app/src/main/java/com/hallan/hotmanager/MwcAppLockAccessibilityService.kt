package com.hallan.hotmanager

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

class MwcAppLockAccessibilityService : AccessibilityService() {

    private var lastLaunchPkg: String = ""
    private var lastLaunchAt: Long = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (!AppLockStore.isEnabled(this) || !AppLockStore.hasSecret(this)) return

        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isKeyguardLocked == true) return

        if (pkg == packageName) return
        if (AppLockStore.isTransientSystemOrImePackage(this, pkg)) return

        AppLockStore.onForegroundChanged(this, pkg)

        if (AppLockStore.isGuardVisible && AppLockStore.guardTargetPkg == pkg) return
        if (AppLockStore.isAppLocked(this, pkg) && !AppLockStore.isCurrentlyUnlocked(this, pkg)) {
            val now = System.currentTimeMillis()
            if (pkg == lastLaunchPkg && now - lastLaunchAt < 900L) return
            lastLaunchPkg = pkg
            lastLaunchAt = now
            val i = Intent(this, AppLockGuardActivity::class.java).apply {
                putExtra(AppLockGuardActivity.EXTRA_PKG, pkg)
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

    override fun onInterrupt() {}
}
