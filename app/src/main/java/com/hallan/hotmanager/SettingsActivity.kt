package com.hallan.hotmanager

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

class SettingsActivity : BaseActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot("Settings")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 28)) }
        root.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))

        fun section(s: String) = col.addView(U.eyebrow(this, s, t.accent).apply {
            setPadding(U.dp(context, 10), U.dp(context, 20), 0, U.dp(context, 8))
        })
        fun row(label: String, sub: String = "", lead: View? = null, trail: String = "", face: Typeface? = null, fn: () -> Unit) {
            val r = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = if (sub.isNotEmpty()) "$label. $sub" else label
                isClickable = true; isFocusable = true
                background = U.ripple(context, U.round(context, t.surface, 14), (t.accent and 0xFFFFFF) or 0x22000000)
                setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
                setOnClickListener { fn() }
            }
            lead?.let { r.addView(it, LinearLayout.LayoutParams(U.dp(this, 26), U.dp(this, 26)).apply { rightMargin = U.dp(this@SettingsActivity, 14) }) }
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            c.addView(U.text(this, label, 15f).apply {
                if (face != null) { tag = "nofont"; typeface = face }
                else typeface = Fonts.face(Typeface.BOLD)
            })
            if (sub.isNotEmpty()) c.addView(U.text(this, sub, 12f, t.sub).apply { setPadding(0, U.dp(context, 2), 0, 0) })
            r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            if (trail.isNotEmpty()) r.addView(U.text(this, trail, 16f, t.accent).apply { typeface = Fonts.face(Typeface.BOLD) })
            col.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@SettingsActivity, 6) })
        }

        section("Appearance Theme")
        val sysDot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(t.accent); setStroke(U.dp(context, 3), t.text) } }
        row("Follow System", "Automatically match Android Light / Dark mode", sysDot, if (Th.idx == Th.MODE_SYSTEM) "Active" else "") { Th.set(this, Th.MODE_SYSTEM); recreate() }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val dynDot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(getColor(android.R.color.system_accent1_500)); setStroke(U.dp(context, 3), t.bg) } }
            row("Material You (Dynamic)", "Uses your wallpaper accent color", dynDot, if (Th.idx == Th.MODE_DYNAMIC) "Active" else "") { Th.set(this, Th.MODE_DYNAMIC); recreate() }
        }
        Th.all.forEachIndexed { i, th ->
            val dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(th.accent); setStroke(U.dp(context, 3), th.bg) } }
            row(th.name, if (th.dark) "Dark Surface" else "Light Surface", dot, if (i == Th.idx) "Active" else "") { Th.set(this, i); recreate() }
        }

        section("Typography")
        Fonts.all.forEachIndexed { i, f ->
            row(f.name, f.sample, null, if (i == Fonts.idx) "Active" else "", Fonts.preview(this, i, i == Fonts.idx)) { Fonts.set(this, i); recreate() }
        }

        section("Text & Folder Size")
        val isReduced = UiScale.isReduced()
        row(
            "Reduce Text & Folders Size",
            if (isReduced) "Compact mode active \u00b7 Text ${UiScale.textPct()}%, Folders ${UiScale.folderPct()}%" else "Shrink text, folder icons, and grid cards",
            trail = if (isReduced) "Active" else ""
        ) {
            UiScale.toggleReduced(this)
            recreate()
        }
        row(
            "Text Size",
            UiScale.textDesc(),
            trail = "${UiScale.textPct()}%"
        ) {
            val labels = UiScale.TEXT_OPTIONS.map { it.first }.toTypedArray()
            val cur = UiScale.TEXT_OPTIONS.indexOfFirst { kotlin.math.abs(it.second - UiScale.textScale) < 0.02f }
            android.app.AlertDialog.Builder(this)
                .setTitle("Text Size")
                .setSingleChoiceItems(labels, cur) { d, w ->
                    UiScale.setText(this, UiScale.TEXT_OPTIONS[w].second)
                    d.dismiss()
                    recreate()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        row(
            "Folders & Icons Size",
            UiScale.folderDesc(),
            trail = "${UiScale.folderPct()}%"
        ) {
            val labels = UiScale.FOLDER_OPTIONS.map { it.first }.toTypedArray()
            val cur = UiScale.FOLDER_OPTIONS.indexOfFirst { kotlin.math.abs(it.second - UiScale.folderScale) < 0.02f }
            android.app.AlertDialog.Builder(this)
                .setTitle("Folders & Icons Size")
                .setSingleChoiceItems(labels, cur) { d, w ->
                    UiScale.setFolder(this, UiScale.FOLDER_OPTIONS[w].second)
                    d.dismiss()
                    recreate()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        section("File Browser & Privacy")
        val grid = U.prefs(this).getBoolean("grid", false)
        row("Default Layout Mode", if (grid) "Multi-Column Grid View" else "Compact Detail List") {
            U.prefs(this).edit().putBoolean("grid", !grid).apply(); recreate()
        }
        val hid = U.prefs(this).getBoolean("hidden", false)
        row("Show Hidden System Files", "Include dotfiles and hidden directories", trail = if (hid) "Enabled" else "") {
            U.prefs(this).edit().putBoolean("hidden", !hid).apply(); recreate()
        }
        row("Dual-Pane File Manager", "Side-by-side folders for fast Copy & Move") { startActivity(Intent(this, DualPaneActivity::class.java)) }
        row("Baby Box Privacy Vault", if (Vault.isSetUp(this)) "AES-256-GCM Encrypted \u00b7 " + listOf("PIN", "Pattern").filter { Vault.has(this, it.lowercase()) }.joinToString(" + ") + " Lock" else "AES-256-GCM encrypted vault protected by PIN or pattern") { startActivity(Intent(this, VaultActivity::class.java)) }
        row("Duplicate File Finder", "Scan and clean identical redundant files") { startActivity(Intent(this, DuplicatesActivity::class.java)) }
        row("Recycle Bin", "Recover or permanently purge deleted items") { startActivity(Intent(this, BinActivity::class.java)) }

        section("Creative Studio & Audio")
        row("MWeditor Studio", "Video Editor, Photo Editor, Collage Maker & PDF Suite") { startActivity(Intent(this, MwEditorActivity::class.java)) }
        row("Audio Equalizer", "5-Band parametric EQ, bass boost & virtualizer") { startActivity(Intent(this, EqualizerActivity::class.java)) }

        if (Ads.privacyOptionsRequired(this)) {
            section("Advertising & Privacy")
            row("Ad Privacy Preferences", "Manage personalised advertising consent") { Ads.showPrivacyOptions(this) }
        }

        section("Diagnostics (On-Device Only)")
        val crashCount = CrashHandler.logs(this).size
        row("Local Crash Logs", if (crashCount == 0) "No recorded crashes" else "$crashCount local log(s) saved on device") { showCrashLogs() }

        section("Application")
        row("About & Developer Contact", "Wayncypher info & support channels") { startActivity(Intent(this, AboutActivity::class.java)) }
        row("Open-Source Licenses", "Media3, Commons Compress, Zip4j, Junrar, JSch & fonts") { startActivity(Intent(this, AboutActivity::class.java).putExtra("open_section", "licenses")) }
        row("Privacy Policy", "On-device storage, BABY BOX & AdMob disclosures") { startActivity(Intent(this, AboutActivity::class.java).putExtra("open_section", "privacy")) }
        row("Hallan Hot Manager", "Version 7.0 \u00b7 Studio Edition") {}
        setContentView(root)
    }

    private fun showCrashLogs() {
        val logs = CrashHandler.logs(this)
        if (logs.isEmpty()) { toast("No crash logs recorded"); return }
        android.app.AlertDialog.Builder(this).setTitle("Local Crash Logs (${logs.size})")
            .setItems(logs.map { it.name }.toTypedArray()) { _, w ->
                val f = logs[w]
                val body = runCatching { f.readText() }.getOrDefault("Unable to read log")
                android.app.AlertDialog.Builder(this).setTitle(f.name)
                    .setMessage(body.take(4000))
                    .setPositiveButton("Copy") { _, _ ->
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("Crash Log", body))
                        toast("Copied crash log")
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setNeutralButton("Clear All") { _, _ -> CrashHandler.clear(this); toast("Crash logs cleared"); recreate() }
            .setNegativeButton("Close", null)
            .show()
    }
}
