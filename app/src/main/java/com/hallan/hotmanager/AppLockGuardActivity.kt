package com.hallan.hotmanager

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class AppLockGuardActivity : BaseActivity() {

    companion object {
        const val EXTRA_PKG = "target_pkg"
    }

    private var targetPkg: String = ""
    private lateinit var statusTv: TextView
    private var bioTried = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        targetPkg = intent.getStringExtra(EXTRA_PKG).orEmpty()
        if (targetPkg.isBlank() || !AppLockStore.isEnabled(this) || !AppLockStore.hasSecret(this) ||
            AppLockStore.lockType(this) == AppLockStore.TYPE_NONE ||
            AppLockStore.isCurrentlyUnlocked(this, targetPkg)
        ) {
            finish()
            return
        }
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        if (targetPkg.isNotBlank()) AppLockStore.onGuardShown(targetPkg)
    }

    override fun onPause() {
        AppLockStore.onGuardHidden(targetPkg)
        super.onPause()
    }

    override fun onDestroy() {
        AppLockStore.onGuardHidden(targetPkg)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val p = intent.getStringExtra(EXTRA_PKG).orEmpty()
        if (p.isNotBlank()) {
            if (AppLockStore.isCurrentlyUnlocked(this, p)) {
                finish()
                return
            }
            if (p != targetPkg) {
                targetPkg = p
                bioTried = false
                AppLockStore.onGuardShown(targetPkg)
                buildUi()
            }
        }
    }

    private fun buildUi() {
        val t = Th.cur
        val pm = packageManager
        val ai = runCatching { pm.getApplicationInfo(targetPkg, 0) }.getOrNull()
        val appLabel = ai?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: targetPkg
        val appIcon = ai?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }

        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(t.bg, t.surface, t.bg)
            )
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(U.dp(this@AppLockGuardActivity, 24), U.dp(this@AppLockGuardActivity, 32), U.dp(this@AppLockGuardActivity, 24), U.dp(this@AppLockGuardActivity, 24))
        }

        val iconFrame = FrameLayout(this).apply {
            background = U.cardBg(this@AppLockGuardActivity, t.surface, 20)
            setPadding(U.dp(this@AppLockGuardActivity, 10), U.dp(this@AppLockGuardActivity, 10), U.dp(this@AppLockGuardActivity, 10), U.dp(this@AppLockGuardActivity, 10))
        }
        if (appIcon != null) {
            iconFrame.addView(ImageView(this).apply { setImageDrawable(appIcon) }, FrameLayout.LayoutParams(U.dp(this, 56), U.dp(this, 56)))
        } else {
            iconFrame.addView(Icons.view(this, "lock", 36, t.accent), FrameLayout.LayoutParams(U.dp(this, 56), U.dp(this, 56), Gravity.CENTER))
        }
        col.addView(iconFrame, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = U.dp(this@AppLockGuardActivity, 12) })

        col.addView(U.text(this, appLabel, 20f, t.text).apply {
            typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        statusTv = U.text(this, "Protected by Hallan APPLock · Enter ${AppLockStore.lockTypeLabel(this)}", 13f, t.sub).apply {
            gravity = Gravity.CENTER
            setPadding(0, U.dp(this@AppLockGuardActivity, 4), 0, U.dp(this@AppLockGuardActivity, 22))
        }
        col.addView(statusTv)

        val promptHolder = FrameLayout(this)
        when (AppLockStore.lockType(this)) {
            AppLockStore.TYPE_PIN -> {
                promptHolder.addView(AppLockPromptHelper.buildPinPad(this) { entered ->
                    tryUnlock(entered)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }
            AppLockStore.TYPE_PASSWORD -> {
                promptHolder.addView(AppLockPromptHelper.buildPasswordBox(this, "Unlock App") { entered ->
                    tryUnlock(entered)
                }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            }
            AppLockStore.TYPE_PATTERN -> {
                val pv = PatternView(this)
                pv.onDone = { pat -> if (!tryUnlock(pat)) pv.flashError() }
                val dm = resources.displayMetrics
                val sz = minOf(U.dp(this, 270), (dm.widthPixels * 0.78f).toInt(), (dm.heightPixels * 0.42f).toInt())
                    .coerceAtLeast(U.dp(this, 180))
                promptHolder.addView(pv, FrameLayout.LayoutParams(sz, sz, Gravity.CENTER))
            }
        }
        col.addView(promptHolder, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottomBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, U.dp(this@AppLockGuardActivity, 12), 0, 0)
        }
        if (AppLockStore.bioEnabled(this) && AppLockPromptHelper.bioAvailable(this)) {
            val bioBtn = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = U.ripple(this@AppLockGuardActivity, U.cardBg(this@AppLockGuardActivity, t.surface, 20), (t.accent and 0xFFFFFF) or 0x33000000)
                setPadding(U.dp(this@AppLockGuardActivity, 16), U.dp(this@AppLockGuardActivity, 10), U.dp(this@AppLockGuardActivity, 16), U.dp(this@AppLockGuardActivity, 10))
                addView(Icons.view(this@AppLockGuardActivity, "fingerprint", 18, t.accent), LinearLayout.LayoutParams(U.dp(this@AppLockGuardActivity, 18), U.dp(this@AppLockGuardActivity, 18)).apply { rightMargin = U.dp(this@AppLockGuardActivity, 8) })
                addView(U.text(this@AppLockGuardActivity, "Use Fingerprint", 13f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
                setOnClickListener { triggerBio() }
            }
            bottomBar.addView(bioBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@AppLockGuardActivity, 10) })
        }
        val homeBtn = U.text(this, "Exit to Home", 13f, t.sub).apply {
            background = U.ripple(this@AppLockGuardActivity, U.cardBg(this@AppLockGuardActivity, t.surface, 20), 0x22000000)
            setPadding(U.dp(this@AppLockGuardActivity, 16), U.dp(this@AppLockGuardActivity, 10), U.dp(this@AppLockGuardActivity, 16), U.dp(this@AppLockGuardActivity, 10))
            setOnClickListener { goHome() }
        }
        bottomBar.addView(homeBtn)
        col.addView(bottomBar)

        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        if (AppLockStore.bioEnabled(this) && AppLockPromptHelper.bioAvailable(this) && !bioTried) {
            bioTried = true
            root.postDelayed({ triggerBio() }, 120L)
        }
    }

    private fun triggerBio() {
        AppLockPromptHelper.promptBio(this, "Unlock App", "Verify fingerprint or face to open app", onOk = { succeedUnlock() })
    }

    private fun tryUnlock(secret: String): Boolean {
        val rem = AppLockStore.lockoutRemainingMs(this)
        if (rem > 0L) {
            statusTv.text = "Locked out for ${(rem / 1000L) + 1}s after repeated failed attempts"
            statusTv.setTextColor(0xFFEF5350.toInt())
            return false
        }
        if (AppLockStore.verifySecret(this, secret)) {
            succeedUnlock()
            return true
        }
        val fails = AppLockStore.currentFailCount(this)
        statusTv.text = if (fails > 0) "Incorrect ${AppLockStore.lockTypeLabel(this)} (attempt $fails/5)" else "Incorrect ${AppLockStore.lockTypeLabel(this)} — try again"
        statusTv.setTextColor(0xFFEF5350.toInt())
        return false
    }

    private fun succeedUnlock() {
        AppLockStore.markUnlocked(targetPkg)
        window.decorView.post {
            if (!isFinishing && !isDestroyed) {
                finish()
                overridePendingTransition(0, 0)
            }
        }
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        })
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        goHome()
    }
}
