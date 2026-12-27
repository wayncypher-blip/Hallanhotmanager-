package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class AppsActivity : BaseActivity() {
    private class App(
        val label: String,
        val pkg: String,
        val system: Boolean,
        val sourceApk: String,
        val version: String,
        val size: Long,
        val targetSdk: Int,
        val ai: ApplicationInfo
    )

    private var apps = listOf<App>()
    private val shown = mutableListOf<App>()
    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private val iconExec = Executors.newFixedThreadPool(4)
    private lateinit var adapter: AppAdapter
    private var filterMode = 0 // 0 = All installed apps, 1 = User apps, 2 = System apps
    private var query = ""

    private lateinit var tabAll: TextView
    private lateinit var tabUser: TextView
    private lateinit var tabSys: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = newRoot("Applications", listOf("refresh" to { load() }))
        val t = Th.cur

        // Filter bar: All / User / System (defaults to All installed apps)
        val tabs = LinearLayout(this).apply {
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 4))
        }
        fun makeTab(mode: Int, label: String) = TextView(this).apply {
            text = label; textSize = 12f; gravity = Gravity.CENTER
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
            setOnClickListener { filterMode = mode; styleTabs(); refresh() }
        }
        tabAll = makeTab(0, "All")
        tabUser = makeTab(1, "User")
        tabSys = makeTab(2, "System")
        val lpTab = { LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@AppsActivity, 6) } }
        tabs.addView(tabAll, lpTab())
        tabs.addView(tabUser, lpTab())
        tabs.addView(tabSys, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tabs)

        // Live search input
        val search = EditText(this).apply {
            hint = "Search all installed apps or packages\u2026"
            textSize = 13.5f; setSingleLine(true)
            setTextColor(t.text); setHintTextColor(t.sub)
            background = U.cardBg(context, t.surface, 12)
            setPadding(U.dp(context, 12), U.dp(context, 9), U.dp(context, 12), U.dp(context, 9))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; refresh() }
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(U.dp(this@AppsActivity, 12), U.dp(this@AppsActivity, 4), U.dp(this@AppsActivity, 12), U.dp(this@AppsActivity, 6))
        })

        adapter = AppAdapter()
        root.addView(ListView(this).apply {
            divider = null; isFastScrollEnabled = true
            adapter = this@AppsActivity.adapter
            setOnItemClickListener { _, _, i, _ -> actions(shown[i]) }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        addMini(root)
        setContentView(root)
        styleTabs()
    }

    override fun onResume() { super.onResume(); load() }
    override fun onDestroy() { iconExec.shutdownNow(); super.onDestroy() }

    private fun styleTabs() {
        val t = Th.cur
        listOf(0 to tabAll, 1 to tabUser, 2 to tabSys).forEach { (m, tv) ->
            val on = m == filterMode
            tv.background = U.round(this, if (on) t.accent else t.surface, 10)
            tv.setTextColor(if (on) Color.WHITE else t.text)
        }
    }

    private fun load() = Thread {
        val pm = packageManager
        val list = pm.getInstalledApplications(PackageManager.GET_META_DATA).map { ai ->
            val pkg = ai.packageName
            val ver = runCatching { pm.getPackageInfo(pkg, 0).versionName ?: "" }.getOrDefault("")
            val src = ai.sourceDir ?: ""
            val sz = if (src.isNotEmpty()) File(src).length() else 0L
            val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pkg).ifBlank { pkg }
            val sys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            App(label, pkg, sys, src, ver, sz, ai.targetSdkVersion, ai)
        }.sortedWith(compareBy({ it.label.lowercase() }, { it.pkg.lowercase() }))
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            apps = list
            val userCnt = list.count { !it.system }
            val sysCnt = list.size - userCnt
            tabAll.text = "All (${list.size})"
            tabUser.text = "User ($userCnt)"
            tabSys.text = "System ($sysCnt)"
            refresh()
        }
    }.start()

    private fun refresh() {
        shown.clear()
        apps.forEach { a ->
            val matchFilter = when (filterMode) { 1 -> !a.system; 2 -> a.system; else -> true }
            val matchQuery = query.isEmpty() || a.label.lowercase().contains(query) || a.pkg.lowercase().contains(query)
            if (matchFilter && matchQuery) shown.add(a)
        }
        adapter.notifyDataSetChanged()
    }

    private inner class AppAdapter : BaseAdapter() {
        private inner class H(val iv: ImageView, val title: TextView, val badge: TextView, val sub: TextView)

        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()

        override fun getView(pos: Int, cv: View?, parent: ViewGroup): View {
            val t = Th.cur
            val row: LinearLayout
            val h: H
            if (cv == null) {
                val iv = ImageView(this@AppsActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = U.round(this@AppsActivity, t.surface, 12)
                    setPadding(U.dp(context, 4), U.dp(context, 4), U.dp(context, 4), U.dp(context, 4))
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, U.dp(context, 12).toFloat()) }
                    }
                    clipToOutline = true
                }
                val title = U.text(this@AppsActivity, "", 15f).apply {
                    typeface = Fonts.face(Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }
                val badge = U.text(this@AppsActivity, "", 9.5f, t.sub).apply {
                    typeface = Fonts.face(Typeface.BOLD)
                    setPadding(U.dp(context, 6), U.dp(context, 2), U.dp(context, 6), U.dp(context, 2))
                }
                val sub = U.text(this@AppsActivity, "", 11.5f, t.sub).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }
                val topLine = LinearLayout(this@AppsActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(badge, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = U.dp(this@AppsActivity, 6) })
                }
                val col = LinearLayout(this@AppsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(topLine)
                    addView(sub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@AppsActivity, 2) })
                }
                row = LinearLayout(this@AppsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = U.ripple(context, null, 0x22000000)
                    setPadding(U.dp(context, 14), U.fDp(context, 8, 4), U.dp(context, 14), U.fDp(context, 8, 4))
                    val apSz = U.fDp(context, 44, 28)
                    addView(iv, LinearLayout.LayoutParams(apSz, apSz).apply { rightMargin = U.fDp(this@AppsActivity, 12, 8) })
                    addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                }
                h = H(iv, title, badge, sub)
                row.tag = h
            } else {
                row = cv as LinearLayout
                h = row.tag as H
            }

            val a = shown[pos]
            h.title.text = a.label
            h.badge.text = if (a.system) "SYS" else "APP"
            h.badge.setTextColor(if (a.system) t.sub else t.accent)
            h.badge.background = U.round(this@AppsActivity, if (a.system) t.surface else ((t.accent and 0xFFFFFF) or 0x1E000000), 6)
            h.sub.text = buildString {
                append(a.pkg)
                if (a.version.isNotEmpty()) append(" \u00b7 v").append(a.version)
                if (a.size > 0) append(" \u00b7 ").append(U.size(a.size))
                if (a.targetSdk > 0) append(" \u00b7 API ").append(a.targetSdk)
            }

            h.iv.tag = a.pkg
            val cached = iconCache[a.pkg]
            if (cached != null) {
                h.iv.setImageDrawable(cached)
            } else {
                h.iv.setImageDrawable(null)
                iconExec.execute {
                    val d = runCatching { packageManager.getApplicationIcon(a.ai) }.getOrNull() ?: return@execute
                    iconCache[a.pkg] = d
                    runOnUiThread {
                        if (h.iv.tag == a.pkg) h.iv.setImageDrawable(d)
                    }
                }
            }
            return row
        }
    }

    private fun actions(a: App) {
        val opts = arrayOf(
            "Open app",
            "Inspect & Unpack APK (APK Studio)",
            "Backup APK to Downloads",
            "Share APK",
            "App info",
            "Uninstall"
        )
        AlertDialog.Builder(this).setTitle(a.label).setItems(opts) { _, w ->
            when (w) {
                0 -> packageManager.getLaunchIntentForPackage(a.pkg)?.let { startActivity(it) } ?: toast("Can't launch this app")
                1 -> {
                    if (a.sourceApk.isEmpty() || !File(a.sourceApk).exists()) toast("APK path unavailable")
                    else startActivity(Intent(this, ApkStudioActivity::class.java).putExtra("apk_path", a.sourceApk).putExtra("app_label", a.label))
                }
                2 -> backupApk(a)
                3 -> shareApk(a)
                4 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}")))
                5 -> startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${a.pkg}")))
            }
        }.show()
    }

    private fun cleanApkName(a: App): String {
        val safe = a.label.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { a.pkg }
        val ver = a.version.replace(Regex("[^A-Za-z0-9._-]+"), "_")
        return if (ver.isNotEmpty()) "${safe}_v${ver}.apk" else "${safe}.apk"
    }

    private fun backupApk(a: App) {
        if (a.sourceApk.isEmpty() || !File(a.sourceApk).exists()) return toast("APK source unavailable")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Apps").apply { mkdirs() }
        val out = FileOps.unique(dir, cleanApkName(a))
        toast("Backing up APK\u2026")
        Thread {
            val ok = runCatching { NativeBridge.copyFile(a.sourceApk, out.path, object : Cb { override fun onBytes(n: Long) = true }) }.getOrDefault(false)
            runOnUiThread {
                if (ok) toast("Saved to Download/Apps/${out.name}")
                else { out.delete(); toast("APK backup failed (grant All files access)") }
            }
        }.start()
    }

    private fun shareApk(a: App) {
        if (a.sourceApk.isEmpty() || !File(a.sourceApk).exists()) return toast("APK source unavailable")
        val tmpDir = File(cacheDir, "apk_share").apply { mkdirs() }
        val out = File(tmpDir, cleanApkName(a))
        Thread {
            val ok = runCatching { NativeBridge.copyFile(a.sourceApk, out.path, object : Cb { override fun onBytes(n: Long) = true }) }.getOrDefault(false)
            runOnUiThread {
                if (!ok) return@runOnUiThread toast("Failed to prepare APK")
                runCatching {
                    val uri = FileProvider.getUriForFile(this, "$packageName.provider", out)
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                        .setType("application/vnd.android.package-archive")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share ${a.label}"))
                }.onFailure { toast("Can't share this APK") }
            }
        }.start()
    }
}
