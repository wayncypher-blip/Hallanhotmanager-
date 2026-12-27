package com.hallan.hotmanager

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.CancellationSignal
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

object AppLockPromptHelper {

    fun bioAvailable(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        if (!c.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) &&
            !c.packageManager.hasSystemFeature(PackageManager.FEATURE_FACE)
        ) return false
        val bm = c.getSystemService(Context.BIOMETRIC_SERVICE) as? android.hardware.biometrics.BiometricManager ?: return false
        return bm.canAuthenticate() == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
    }

    fun promptBio(act: Activity, title: String, subtitle: String, onOk: () -> Unit, onFail: () -> Unit = {}) {
        if (Build.VERSION.SDK_INT < 28 || act.isFinishing || act.isDestroyed) { onFail(); return }
        runCatching {
            val ex = ContextCompat.getMainExecutor(act)
            val prompt = android.hardware.biometrics.BiometricPrompt.Builder(act)
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButton("Use ${AppLockStore.lockTypeLabel(act)}", ex) { _, _ -> onFail() }
                .build()
            prompt.authenticate(CancellationSignal(), ex, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                    if (!act.isFinishing && !act.isDestroyed) onOk()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onFail()
                }
            })
        }.onFailure { onFail() }
    }

    fun showSetupDialog(act: Activity, type: String, onSaved: () -> Unit) {
        val t = Th.cur
        val dlg = AlertDialog.Builder(act).create()
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(t.surface)
            setPadding(U.dp(act, 20), U.dp(act, 20), U.dp(act, 20), U.dp(act, 18))
        }
        val titleTv = U.text(act, "", 18f, t.text).apply {
            typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val subTv = U.text(act, "", 13f, t.sub).apply {
            gravity = Gravity.CENTER
            setPadding(0, U.dp(act, 4), 0, U.dp(act, 14))
        }
        val holder = FrameLayout(act)
        root.addView(titleTv)
        root.addView(subTv)
        root.addView(holder, LinearLayout.LayoutParams(-1, -2))
        val cancelBtn = U.text(act, "Cancel", 13.5f, t.sub).apply {
            gravity = Gravity.CENTER
            setPadding(U.dp(act, 18), U.dp(act, 12), U.dp(act, 18), U.dp(act, 6))
            setOnClickListener { dlg.dismiss() }
        }
        root.addView(cancelBtn)
        dlg.setView(root)

        var firstSecret: String? = null
        var stepRunnable: Runnable? = null
        fun cancelPendingStep() {
            stepRunnable?.let { holder.removeCallbacks(it) }
            stepRunnable = null
        }
        dlg.setOnDismissListener { cancelPendingStep() }

        fun renderStep() {
            if (!dlg.isShowing && firstSecret != null) return
            if (act.isFinishing || act.isDestroyed) return
            cancelPendingStep()
            val confirming = firstSecret != null
            holder.removeAllViews()
            when (type) {
                AppLockStore.TYPE_PIN -> {
                    titleTv.text = if (confirming) "Confirm your PIN" else "Create a PIN"
                    subTv.text = if (confirming) "Re-enter the same PIN (4–12 digits)" else "Enter 4 to 12 digits then tap ✓"
                    holder.addView(buildPinPad(act, maxLen = 12, showMinHint = true) { entered ->
                        if (entered.length < 4) {
                            subTv.text = "PIN must be at least 4 digits"
                            return@buildPinPad false
                        }
                        if (!confirming) {
                            firstSecret = entered
                            renderStep()
                            true
                        } else if (entered == firstSecret) {
                            AppLockStore.setSecret(act, AppLockStore.TYPE_PIN, entered)
                            dlg.dismiss()
                            onSaved()
                            true
                        } else {
                            firstSecret = null
                            subTv.text = "PINs did not match — try again"
                            renderStep()
                            false
                        }
                    })
                }
                AppLockStore.TYPE_PASSWORD -> {
                    titleTv.text = if (confirming) "Confirm Password" else "Create a Password"
                    subTv.text = if (confirming) "Re-enter the exact same password" else "Use at least 4 characters (letters, numbers, symbols)"
                    holder.addView(buildPasswordBox(act, buttonLabel = if (confirming) "Save Password" else "Next") { entered ->
                        if (entered.length < 4) {
                            subTv.text = "Password must be at least 4 characters"
                            return@buildPasswordBox
                        }
                        if (!confirming) {
                            firstSecret = entered
                            renderStep()
                        } else if (entered == firstSecret) {
                            AppLockStore.setSecret(act, AppLockStore.TYPE_PASSWORD, entered)
                            dlg.dismiss()
                            onSaved()
                        } else {
                            firstSecret = null
                            subTv.text = "Passwords did not match — try again"
                            renderStep()
                        }
                    })
                }
                AppLockStore.TYPE_PATTERN -> {
                    titleTv.text = if (confirming) "Confirm Pattern" else "Draw New Pattern"
                    subTv.text = if (confirming) "Draw the same pattern again" else "Connect at least 4 dots"
                    val pv = PatternView(act)
                    pv.onDone = { pat ->
                        val dots = pat.split("-").filter { it.isNotBlank() }
                        if (dots.size < 4) {
                            pv.flashError()
                            subTv.text = "Connect at least 4 dots"
                        } else if (!confirming) {
                            firstSecret = pat
                            cancelPendingStep()
                            val r = Runnable { if (dlg.isShowing && !act.isFinishing && !act.isDestroyed) renderStep() }
                            stepRunnable = r
                            holder.post(r)
                        } else if (pat == firstSecret) {
                            cancelPendingStep()
                            AppLockStore.setSecret(act, AppLockStore.TYPE_PATTERN, pat)
                            holder.post {
                                if (dlg.isShowing) runCatching { dlg.dismiss() }
                                if (!act.isFinishing && !act.isDestroyed) onSaved()
                            }
                        } else {
                            pv.flashError()
                            firstSecret = null
                            subTv.text = "Patterns did not match — draw again"
                            cancelPendingStep()
                            val r = Runnable { if (dlg.isShowing && !act.isFinishing && !act.isDestroyed) renderStep() }
                            stepRunnable = r
                            holder.postDelayed(r, 720L)
                        }
                    }
                    val maxSide = (act.resources.displayMetrics.widthPixels * 0.68f).toInt().coerceAtLeast(U.dp(act, 190))
                    val size = minOf(U.dp(act, 252), maxSide)
                    holder.addView(pv, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
                }
            }
        }
        if (act.isFinishing || act.isDestroyed) return
        renderStep()
        runCatching { dlg.show() }
    }

    fun buildPinPad(
        c: Context,
        maxLen: Int = 12,
        showMinHint: Boolean = false,
        onSubmit: (String) -> Boolean
    ): LinearLayout {
        val t = Th.cur
        val buf = StringBuilder()
        val wrap = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val dotsRow = LinearLayout(c).apply {
            gravity = Gravity.CENTER
            setPadding(0, U.dp(c, 4), 0, U.dp(c, 16))
        }
        fun refreshDots() {
            dotsRow.removeAllViews()
            val showCount = maxOf(4, buf.length)
            for (i in 0 until showCount) {
                val filled = i < buf.length
                val v = View(c).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (filled) t.accent else ((t.sub and 0xFFFFFF) or 0x33000000))
                    }
                }
                val sz = U.dp(c, if (filled) 13 else 11)
                dotsRow.addView(v, LinearLayout.LayoutParams(sz, sz).apply {
                    setMargins(U.dp(c, 6), 0, U.dp(c, 6), 0)
                })
            }
        }
        refreshDots()
        wrap.addView(dotsRow)

        val grid = GridLayout(c).apply { columnCount = 3 }
        val keys = listOf("1","2","3","4","5","6","7","8","9","⌫","0","✓")
        keys.forEachIndexed { idx, label ->
            val isOk = label == "✓"
            val isBack = label == "⌫"
            val keyBg = if (isOk) U.round(c, t.accent, 28) else U.cardBg(c, t.bg, 28)
            val btn = TextView(c).apply {
                text = label
                textSize = if (isOk || isBack) 18f else 21f
                typeface = Fonts.face(Typeface.BOLD)
                setTextColor(if (isOk) Color.WHITE else t.text)
                gravity = Gravity.CENTER
                background = U.ripple(c, keyBg, (t.accent and 0xFFFFFF) or 0x44000000)
                isClickable = true; isFocusable = true
                setOnClickListener {
                    when (label) {
                        "⌫" -> if (buf.isNotEmpty()) { buf.deleteCharAt(buf.length - 1); refreshDots() }
                        "✓" -> {
                            val ok = onSubmit(buf.toString())
                            if (!ok) {
                                buf.setLength(0)
                                refreshDots()
                            }
                        }
                        else -> if (buf.length < maxLen) {
                            buf.append(label)
                            refreshDots()
                        }
                    }
                }
                Anim.press(this, 0.90f)
            }
            val size = U.dp(c, 62)
            val lp = GridLayout.LayoutParams(GridLayout.spec(idx / 3), GridLayout.spec(idx % 3)).apply {
                width = size; height = size
                setMargins(U.dp(c, 7), U.dp(c, 6), U.dp(c, 7), U.dp(c, 6))
            }
            grid.addView(btn, lp)
        }
        wrap.addView(grid, LinearLayout.LayoutParams(-2, -2))
        if (showMinHint) {
            wrap.addView(U.text(c, "Tap ✓ to confirm", 11.5f, t.sub).apply {
                gravity = Gravity.CENTER
                setPadding(0, U.dp(c, 8), 0, 0)
            })
        }
        return wrap
    }

    fun buildPasswordBox(c: Context, buttonLabel: String = "Unlock", onSubmit: (String) -> Unit): LinearLayout {
        val t = Th.cur
        val wrap = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val row = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = U.cardBg(c, t.bg, 14)
            setPadding(U.dp(c, 12), U.dp(c, 4), U.dp(c, 8), U.dp(c, 4))
        }
        var shown = false
        val et = EditText(c).apply {
            hint = "Enter password"
            textSize = 15.5f
            setTextColor(t.text); setHintTextColor(t.sub)
            background = null
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
        }
        val toggle = TextView(c).apply {
            text = "Show"
            textSize = 12f
            typeface = Fonts.face(Typeface.BOLD)
            setTextColor(t.accent)
            setPadding(U.dp(c, 10), U.dp(c, 8), U.dp(c, 6), U.dp(c, 8))
            setOnClickListener {
                shown = !shown
                text = if (shown) "Hide" else "Show"
                et.transformationMethod = if (shown) HideReturnsTransformationMethod.getInstance() else PasswordTransformationMethod.getInstance()
                et.setSelection(et.text.length)
            }
        }
        row.addView(et, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(toggle)
        wrap.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(c, 14) })
        wrap.addView(U.button(c, buttonLabel) {
            onSubmit(et.text?.toString() ?: "")
        }, LinearLayout.LayoutParams(-1, -2))
        return wrap
    }
}
