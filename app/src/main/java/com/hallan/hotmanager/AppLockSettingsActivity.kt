package com.hallan.hotmanager

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.widget.ImageView
import androidx.core.app.ActivityCompat
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch

class AppLockSettingsActivity : BaseActivity() {
    private companion object { const val REQ_CAMERA = 7402 }

    private lateinit var col: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = newRoot("APPLock Settings")
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 28))
        }
        root.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == AppLockStore.REQ_DEVICE_ADMIN) {
            render()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            AppLockStore.setIntruderSelfie(this, ok)
            if (!ok) toast("Camera permission required for Intruder Selfie") else toast("Intruder Selfie enabled")
            render()
        }
    }

    private fun render() {
        val t = Th.cur
        col.removeAllViews()

        col.addView(U.eyebrow(this, "Security Lock (PIN · Password · Pattern)", t.accent).apply {
            setPadding(U.dp(this@AppLockSettingsActivity, 4), 0, 0, U.dp(this@AppLockSettingsActivity, 8))
        })

        val typeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(this@AppLockSettingsActivity, t.surface, 16)
            setPadding(U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 12))
        }
        typeCard.addView(U.text(this, "Active Lock: ${AppLockStore.lockTypeLabel(this)}", 15f, t.text).apply {
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(0, 0, 0, U.dp(this@AppLockSettingsActivity, 10))
        })

        val btnRow = LinearLayout(this)
        fun lockMethodBtn(icon: String, label: String, tp: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val selected = AppLockStore.lockType(this@AppLockSettingsActivity) == tp
            background = U.ripple(
                this@AppLockSettingsActivity,
                if (selected) U.round(this@AppLockSettingsActivity, t.accent, 14) else U.cardBg(this@AppLockSettingsActivity, t.bg, 14),
                0x33FFFFFF
            )
            setPadding(U.dp(this@AppLockSettingsActivity, 8), U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 8), U.dp(this@AppLockSettingsActivity, 12))
            val fg = if (selected) Color.WHITE else t.text
            addView(Icons.view(this@AppLockSettingsActivity, icon, 22, fg), LinearLayout.LayoutParams(U.dp(this@AppLockSettingsActivity, 22), U.dp(this@AppLockSettingsActivity, 22)).apply { bottomMargin = U.dp(this@AppLockSettingsActivity, 6) })
            addView(U.text(this@AppLockSettingsActivity, label, 12.5f, fg).apply { typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER })
            setOnClickListener {
                AppLockPromptHelper.showSetupDialog(this@AppLockSettingsActivity, tp) {
                    toast("${AppLockStore.lockTypeLabel(this@AppLockSettingsActivity)} set & active")
                    render()
                }
            }
            Anim.press(this, 0.94f)
        }
        val lpM = { LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@AppLockSettingsActivity, 8) } }
        btnRow.addView(lockMethodBtn("keypad", "Set PIN", AppLockStore.TYPE_PIN), lpM())
        btnRow.addView(lockMethodBtn("edit", "Set Password", AppLockStore.TYPE_PASSWORD), lpM())
        btnRow.addView(lockMethodBtn("pattern", "Set Pattern", AppLockStore.TYPE_PATTERN), LinearLayout.LayoutParams(0, -2, 1f))
        typeCard.addView(btnRow)
        col.addView(typeCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AppLockSettingsActivity, 10) })

        val optCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(this@AppLockSettingsActivity, t.surface, 16)
            setPadding(U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 6), U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 6))
        }
        if (AppLockPromptHelper.bioAvailable(this)) {
            optCard.addView(switchRow("Fingerprint / Face Unlock", "Unlock protected apps quickly with biometrics", AppLockStore.bioEnabled(this)) { on ->
                AppLockStore.setBioEnabled(this, on)
            })
        }
        val relockLabel = when (AppLockStore.relockMode(this)) {
            AppLockStore.RELOCK_SCREEN_OFF -> "Keep unlocked until screen turns off"
            AppLockStore.RELOCK_DELAY_30S -> "Re-lock 30 seconds after leaving"
            else -> "Re-lock immediately on app exit"
        }
        optCard.addView(actionRow("Re-lock Timing", relockLabel, "Change") {
            val labels = arrayOf("Immediately on exit", "Until screen turns off", "30 second grace delay")
            val modes = arrayOf(AppLockStore.RELOCK_IMMEDIATE, AppLockStore.RELOCK_SCREEN_OFF, AppLockStore.RELOCK_DELAY_30S)
            AlertDialog.Builder(this).setTitle("When should apps re-lock?")
                .setItems(labels) { _, w -> AppLockStore.setRelockMode(this, modes[w]); render() }
                .show()
        })
        optCard.addView(switchRow(
            "Auto-Lock Newly Installed Apps",
            "Automatically protect new apps right after installation",
            AppLockStore.lockNewAppsEnabled(this)
        ) { on -> AppLockStore.setLockNewApps(this, on) })
        val camOk = AppLockIntruderHelper.hasCameraPermission(this)
        optCard.addView(switchRow(
            "Intruder Selfie",
            if (camOk) "Capture silent front photo after 3 wrong attempts" else "Captures photo after 3 wrong attempts (tap to grant Camera)",
            AppLockStore.intruderSelfieEnabled(this) && camOk
        ) { on ->
            if (on && !AppLockIntruderHelper.hasCameraPermission(this)) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            } else {
                AppLockStore.setIntruderSelfie(this, on)
            }
        })
        val intruderCount = AppLockIntruderHelper.listPhotos(this).size
        optCard.addView(actionRow(
            "Intruder Photos",
            if (intruderCount == 0) "No failed-unlock snapshots captured" else "$intruderCount intruder snapshot(s) captured",
            if (intruderCount == 0) "Empty" else "View"
        ) { showIntrudersDialog() })
        col.addView(optCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AppLockSettingsActivity, 14) })

        col.addView(U.eyebrow(this, "Privacy Vault · Hide Apps", t.accent).apply {
            setPadding(U.dp(this@AppLockSettingsActivity, 4), 0, 0, U.dp(this@AppLockSettingsActivity, 8))
        })
        val hiddenCount = AppLockStore.hiddenPackages(this).size
        val hideCard = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = U.ripple(this@AppLockSettingsActivity, U.cardBg(this@AppLockSettingsActivity, t.surface, 16), (t.accent and 0xFFFFFF) or 0x22000000)
            setPadding(U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 14))
            addView(U.iconTile(this@AppLockSettingsActivity, "box", 0xFF00ACC1.toInt(), 44, 12), LinearLayout.LayoutParams(U.dp(this@AppLockSettingsActivity, 44), U.dp(this@AppLockSettingsActivity, 44)).apply { rightMargin = U.dp(this@AppLockSettingsActivity, 12) })
            val txtCol = LinearLayout(this@AppLockSettingsActivity).apply { orientation = LinearLayout.VERTICAL }
            txtCol.addView(U.text(this@AppLockSettingsActivity, "Hide Apps", 15.5f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
            txtCol.addView(U.text(this@AppLockSettingsActivity, if (hiddenCount == 0) "Hide & lock private apps inside APPLock" else "$hiddenCount app(s) currently hidden", 12f, t.sub))
            addView(txtCol, LinearLayout.LayoutParams(0, -2, 1f))
            addView(U.text(this@AppLockSettingsActivity, "Open", 12.5f, Color.WHITE).apply {
                typeface = Fonts.face(Typeface.BOLD)
                background = U.round(this@AppLockSettingsActivity, t.accent, 10)
                setPadding(U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 7), U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 7))
            })
            setOnClickListener { startActivity(Intent(this@AppLockSettingsActivity, HideAppsActivity::class.java)) }
            Anim.press(this, 0.97f)
        }
        col.addView(hideCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AppLockSettingsActivity, 14) })

        col.addView(U.eyebrow(this, "Whole-Device Permissions & Device Admin", t.accent).apply {
            setPadding(U.dp(this@AppLockSettingsActivity, 4), 0, 0, U.dp(this@AppLockSettingsActivity, 8))
        })

        val permCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(this@AppLockSettingsActivity, t.surface, 16)
            setPadding(U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 8), U.dp(this@AppLockSettingsActivity, 14), U.dp(this@AppLockSettingsActivity, 10))
        }

        val adminOn = AppLockStore.isDeviceAdminActive(this)
        val ownerOn = AppLockStore.isDeviceOwner(this)
        permCard.addView(permRow(
            title = "Device Administrator",
            sub = when {
                ownerOn -> "Device Owner + Admin active (system-wide app hiding & anti-uninstall)"
                adminOn -> "Active — prevents uninstalling Hallan APPLock without disabling Admin"
                else -> "Grant Admin permission to prevent unauthorized uninstall"
            },
            granted = adminOn || ownerOn,
            actionText = if (adminOn) "Manage" else "Grant Admin"
        ) {
            if (adminOn) {
                val ownerState = if (ownerOn) "Active" else "Not set (optional via ADB: adb shell dpm set-device-owner com.hallan.hotmanager/.MwcDeviceAdminReceiver)"
                AlertDialog.Builder(this)
                    .setTitle("Device Administrator Active")
                    .setMessage("Device Admin prevents intruders from uninstalling Hallan Hot Manager while active.\n\nDevice Owner status: $ownerState")
                    .setPositiveButton("OK", null)
                    .setNegativeButton("Disable Admin") { _, _ ->
                        AppLockStore.removeDeviceAdmin(this)
                        render()
                    }
                    .show()
            } else {
                AppLockStore.requestDeviceAdmin(this)
            }
        })

        permCard.addView(switchRow(
            "Anti-Uninstall Settings Lock",
            "Automatically lock Android Settings & Package Installer",
            AppLockStore.protectUninstall(this)
        ) { on ->
            AppLockStore.setProtectUninstall(this, on)
        })

        val usageOn = AppLockStore.hasUsageAccess(this)
        permCard.addView(permRow(
            title = "Usage Access Permission",
            sub = if (usageOn) "Granted — detects foreground apps across your phone" else "Required to detect when locked apps open",
            granted = usageOn,
            actionText = if (usageOn) "Granted" else "Grant"
        ) { AppLockStore.openUsageAccessSettings(this) })

        val overlayOn = AppLockStore.canDrawOverlays(this)
        permCard.addView(permRow(
            title = "Display Over Other Apps",
            sub = if (overlayOn) "Granted — launches lock screen above any app" else "Required on Android 10–15 to pop up over locked apps",
            granted = overlayOn,
            actionText = if (overlayOn) "Granted" else "Grant"
        ) { AppLockStore.openOverlaySettings(this) })

        val accOn = AppLockStore.isAccessibilityEnabled(this)
        permCard.addView(permRow(
            title = "Accessibility Service (Instant Lock)",
            sub = if (accOn) "Active — locks apps in <50ms with zero polling lag" else "Recommended for instant whole-device locking",
            granted = accOn,
            actionText = if (accOn) "Active" else "Enable"
        ) { AppLockStore.openAccessibilitySettings(this) })

        val batOn = AppLockStore.isIgnoringBatteryOptimizations(this)
        permCard.addView(permRow(
            title = "Unrestricted Background Battery",
            sub = if (batOn) "Allowed — keeps APPLock running reliably" else "Prevents system from stopping APPLock in background",
            granted = batOn,
            actionText = if (batOn) "Allowed" else "Allow"
        ) { AppLockStore.requestBatteryExemption(this) })

        col.addView(permCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AppLockSettingsActivity, 12) })

        col.addView(U.button(this, "Grant Next Missing Permission") {
            when {
                !AppLockStore.isDeviceAdminActive(this) -> AppLockStore.requestDeviceAdmin(this)
                !AppLockStore.hasUsageAccess(this) -> AppLockStore.openUsageAccessSettings(this)
                !AppLockStore.canDrawOverlays(this) -> AppLockStore.openOverlaySettings(this)
                !AppLockStore.isAccessibilityEnabled(this) -> AppLockStore.openAccessibilitySettings(this)
                !AppLockStore.isIgnoringBatteryOptimizations(this) -> AppLockStore.requestBatteryExemption(this)
                else -> toast("All APPLock & Device Admin permissions are granted!")
            }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun switchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val t = Th.cur
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@AppLockSettingsActivity, 8), 0, U.dp(this@AppLockSettingsActivity, 8))
            val left = LinearLayout(this@AppLockSettingsActivity).apply { orientation = LinearLayout.VERTICAL }
            left.addView(U.text(this@AppLockSettingsActivity, title, 14f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
            left.addView(U.text(this@AppLockSettingsActivity, sub, 11.5f, t.sub))
            addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@AppLockSettingsActivity, 10) })
            addView(Switch(this@AppLockSettingsActivity).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, isOn -> onChange(isOn) }
            })
        }
    }

    private fun actionRow(title: String, sub: String, btnText: String, fn: () -> Unit): LinearLayout {
        val t = Th.cur
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@AppLockSettingsActivity, 10), 0, U.dp(this@AppLockSettingsActivity, 10))
            val left = LinearLayout(this@AppLockSettingsActivity).apply { orientation = LinearLayout.VERTICAL }
            left.addView(U.text(this@AppLockSettingsActivity, title, 14f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
            left.addView(U.text(this@AppLockSettingsActivity, sub, 11.5f, t.sub))
            addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@AppLockSettingsActivity, 10) })
            addView(U.text(this@AppLockSettingsActivity, btnText, 12f, t.accent).apply {
                typeface = Fonts.face(Typeface.BOLD)
                background = U.round(this@AppLockSettingsActivity, (t.accent and 0xFFFFFF) or 0x22000000, 10)
                setPadding(U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 6), U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 6))
                setOnClickListener { fn() }
            })
            setOnClickListener { fn() }
        }
    }

    private fun permRow(title: String, sub: String, granted: Boolean, actionText: String, fn: () -> Unit): LinearLayout {
        val t = Th.cur
        val pillBg = if (granted) 0x2434C759 else 0x24FF9500
        val pillTxt = if (granted) 0xFF34C759.toInt() else 0xFFFF9500.toInt()
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@AppLockSettingsActivity, 9), 0, U.dp(this@AppLockSettingsActivity, 9))
            val left = LinearLayout(this@AppLockSettingsActivity).apply { orientation = LinearLayout.VERTICAL }
            left.addView(U.text(this@AppLockSettingsActivity, title, 14f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
            left.addView(U.text(this@AppLockSettingsActivity, sub, 11.5f, t.sub))
            addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@AppLockSettingsActivity, 10) })
            addView(U.text(this@AppLockSettingsActivity, actionText, 11.5f, pillTxt).apply {
                typeface = Fonts.face(Typeface.BOLD)
                background = U.round(this@AppLockSettingsActivity, pillBg, 10)
                setPadding(U.dp(this@AppLockSettingsActivity, 10), U.dp(this@AppLockSettingsActivity, 6), U.dp(this@AppLockSettingsActivity, 10), U.dp(this@AppLockSettingsActivity, 6))
                setOnClickListener { fn() }
            })
            setOnClickListener { fn() }
        }
    }

    private fun showIntrudersDialog() {
        val photos = AppLockIntruderHelper.listPhotos(this)
        if (photos.isEmpty()) {
            toast("No intruder photos captured yet")
            return
        }
        val names = photos.map {
            val d = java.text.SimpleDateFormat("MMM d, HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(it.lastModified()))
            "${it.name} · $d"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Intruder Snapshots (${photos.size})")
            .setItems(names) { _, idx ->
                val f = photos[idx]
                val bmp = runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()
                if (bmp == null) {
                    toast("Unable to decode photo")
                    return@setItems
                }
                val iv = ImageView(this).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                    setPadding(U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 12), U.dp(this@AppLockSettingsActivity, 12))
                }
                AlertDialog.Builder(this)
                    .setTitle(f.name)
                    .setView(iv)
                    .setPositiveButton("Close", null)
                    .setNegativeButton("Delete") { _, _ ->
                        f.delete()
                        render()
                    }
                    .show()
            }
            .setNegativeButton("Clear All") { _, _ ->
                val n = AppLockIntruderHelper.clearPhotos(this)
                toast("Deleted $n intruder photo(s)")
                render()
            }
            .setPositiveButton("Close", null)
            .show()
    }
}
