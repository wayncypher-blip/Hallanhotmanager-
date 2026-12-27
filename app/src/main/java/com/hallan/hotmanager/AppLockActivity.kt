package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class AppLockActivity : BaseActivity() {

    private data class AppEntry(
        val label: String,
        val pkg: String,
        val system: Boolean,
        val locked: Boolean,
        val ai: ApplicationInfo
    )

    private var unlockedConsole = false
    private var allApps = listOf<AppEntry>()
    private val shown = mutableListOf<AppEntry>()
    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private val iconExec = Executors.newFixedThreadPool(4)
    private var filterMode = 0
    private var query = ""

    private lateinit var rootHolder: FrameLayout
    private lateinit var listView: ListView
    private lateinit var adapter: LockAdapter
    private lateinit var heroStatusTv: TextView
    private lateinit var heroSubTv: TextView
    private lateinit var lockedCountTv: TextView
    private lateinit var lockedPreviewCol: LinearLayout
    private lateinit var masterSwitch: Switch
    private lateinit var tabAll: TextView
    private lateinit var tabLocked: TextView
    private lateinit var tabUser: TextView
    private lateinit var tabSystem: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = newRoot("APPLock", listOf("settings" to { openSettings() }))
        rootHolder = FrameLayout(this)
        root.addView(rootHolder, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        if (!AppLockStore.hasSecret(this)) {
            unlockedConsole = true
            showMainConsole()
        } else {
            showUnlockGate()
        }
    }

    override fun onResume() {
        super.onResume()
        if (unlockedConsole && ::adapter.isInitialized) {
            reloadApps()
            refreshHeaderCards()
        }
    }

    override fun onDestroy() {
        iconExec.shutdownNow()
        super.onDestroy()
    }

    private fun openSettings() {
        if (!unlockedConsole) {
            toast("Unlock APPLock first")
            return
        }
        startActivity(Intent(this, AppLockSettingsActivity::class.java))
    }

    private fun openHideApps() {
        if (!unlockedConsole) {
            toast("Unlock APPLock first")
            return
        }
        startActivity(Intent(this, HideAppsActivity::class.java))
    }

    private fun showUnlockGate() {
        rootHolder.removeAllViews()
        val t = Th.cur
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(U.dp(this@AppLockActivity, 24), U.dp(this@AppLockActivity, 28), U.dp(this@AppLockActivity, 24), U.dp(this@AppLockActivity, 20))
        }
        col.addView(U.iconTile(this, "lock", 0xFF7E57C2.toInt(), 64, 18), LinearLayout.LayoutParams(U.dp(this, 64), U.dp(this, 64)).apply { bottomMargin = U.dp(this@AppLockActivity, 14) })
        col.addView(U.text(this, "Unlock APPLock", 20f, t.text).apply {
            typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
        })
        val msgTv = U.text(this, "Enter your ${AppLockStore.lockTypeLabel(this)} to manage locked apps & settings", 13f, t.sub).apply {
            gravity = Gravity.CENTER
            setPadding(0, U.dp(this@AppLockActivity, 4), 0, U.dp(this@AppLockActivity, 20))
        }
        col.addView(msgTv)

        val holder = FrameLayout(this)
        fun verifyAndEnter(raw: String): Boolean {
            val rem = AppLockStore.lockoutRemainingMs(this)
            if (rem > 0L) {
                msgTv.text = "Try again in ${(rem / 1000L) + 1}s"
                msgTv.setTextColor(0xFFEF5350.toInt())
                return false
            }
            if (AppLockStore.verifySecret(this, raw)) {
                unlockedConsole = true
                rootHolder.post { if (!isFinishing && !isDestroyed) showMainConsole() }
                return true
            }
            msgTv.text = "Wrong ${AppLockStore.lockTypeLabel(this)} — try again"
            msgTv.setTextColor(0xFFEF5350.toInt())
            return false
        }

        when (AppLockStore.lockType(this)) {
            AppLockStore.TYPE_PIN -> holder.addView(AppLockPromptHelper.buildPinPad(this) { verifyAndEnter(it) }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            AppLockStore.TYPE_PASSWORD -> holder.addView(AppLockPromptHelper.buildPasswordBox(this, "Unlock APPLock") { verifyAndEnter(it) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            AppLockStore.TYPE_PATTERN -> {
                val pv = PatternView(this)
                pv.onDone = { pat -> if (!verifyAndEnter(pat)) pv.flashError() }
                holder.addView(pv, FrameLayout.LayoutParams(U.dp(this, 264), U.dp(this, 264), Gravity.CENTER))
            }
        }
        col.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        if (AppLockStore.bioEnabled(this) && AppLockPromptHelper.bioAvailable(this)) {
            col.addView(U.button(this, "Use Fingerprint") {
                AppLockPromptHelper.promptBio(this, "Unlock APPLock", "Verify fingerprint or face", onOk = {
                    unlockedConsole = true
                    showMainConsole()
                })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@AppLockActivity, 10) })
            rootHolder.postDelayed({
                if (!unlockedConsole) {
                    AppLockPromptHelper.promptBio(this, "Unlock APPLock", "Verify fingerprint or face", onOk = {
                        unlockedConsole = true
                        showMainConsole()
                    })
                }
            }, 150L)
        }
        rootHolder.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showMainConsole() {
        rootHolder.removeAllViews()
        val t = Th.cur

        val topPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@AppLockActivity, 12), U.dp(this@AppLockActivity, 8), U.dp(this@AppLockActivity, 12), U.dp(this@AppLockActivity, 6))
        }

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(this@AppLockActivity, t.surface, 16)
            setPadding(U.dp(this@AppLockActivity, 14), U.dp(this@AppLockActivity, 12), U.dp(this@AppLockActivity, 14), U.dp(this@AppLockActivity, 12))
        }
        val heroRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heroRow.addView(U.iconTile(this, "shield", 0xFF7E57C2.toInt(), 42, 12), LinearLayout.LayoutParams(U.dp(this, 42), U.dp(this, 42)).apply { rightMargin = U.dp(this@AppLockActivity, 12) })
        val heroText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heroStatusTv = U.text(this, "APPLock Setup", 15.5f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) }
        heroSubTv = U.text(this, "", 12f, t.sub)
        heroText.addView(heroStatusTv)
        heroText.addView(heroSubTv)
        heroRow.addView(heroText, LinearLayout.LayoutParams(0, -2, 1f))
        masterSwitch = Switch(this)
        heroRow.addView(masterSwitch)
        hero.addView(heroRow)
        topPanel.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AppLockActivity, 8) })

        val lockedCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(this@AppLockActivity, t.surface, 16)
            setPadding(U.dp(this@AppLockActivity, 14), U.dp(this@AppLockActivity, 10), U.dp(this@AppLockActivity, 14), U.dp(this@AppLockActivity, 10))
        }
        val lockedTop = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        lockedTop.addView(U.eyebrow(this, "Locked Apps", t.accent), LinearLayout.LayoutParams(0, -2, 1f))
        lockedCountTv = U.text(this, "0 locked", 12f, t.sub)
        lockedTop.addView(lockedCountTv)
        lockedCard.addView(lockedTop)

        lockedPreviewCol = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, U.dp(this@AppLockActivity, 6), 0, U.dp(this@AppLockActivity, 6))
        }
        lockedCard.addView(lockedPreviewCol)

        val cornerBar = LinearLayout(this).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@AppLockActivity, 4), 0, 0)
        }
        fun miniPill(icon: String, label: String, accentBg: Boolean, fn: () -> Unit) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            val bgCol = if (accentBg) t.accent else ((t.accent and 0xFFFFFF) or 0x1E000000)
            val txtCol = if (accentBg) Color.WHITE else t.accent
            background = U.ripple(this@AppLockActivity, U.round(this@AppLockActivity, bgCol, 12), 0x44FFFFFF)
            setPadding(U.dp(this@AppLockActivity, 12), U.dp(this@AppLockActivity, 7), U.dp(this@AppLockActivity, 12), U.dp(this@AppLockActivity, 7))
            addView(Icons.view(this@AppLockActivity, icon, 15, txtCol), LinearLayout.LayoutParams(U.dp(this@AppLockActivity, 15), U.dp(this@AppLockActivity, 15)).apply { rightMargin = U.dp(this@AppLockActivity, 6) })
            addView(U.text(this@AppLockActivity, label, 12f, txtCol).apply { typeface = Fonts.face(Typeface.BOLD) })
            setOnClickListener { fn() }
            Anim.press(this, 0.94f)
        }
        cornerBar.addView(miniPill("box", "Hide Apps", false) { openHideApps() }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@AppLockActivity, 8) })
        cornerBar.addView(miniPill("settings", "Settings", true) { openSettings() }, LinearLayout.LayoutParams(-2, -2))
        lockedCard.addView(cornerBar)
        topPanel.addView(lockedCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AppLockActivity, 8) })

        val searchEt = EditText(this).apply {
            hint = "Search apps to lock or unlock…"
            textSize = 13.5f; setSingleLine(true)
            setTextColor(t.text); setHintTextColor(t.sub)
            background = U.cardBg(this@AppLockActivity, t.surface, 12)
            setPadding(U.dp(this@AppLockActivity, 12), U.dp(this@AppLockActivity, 9), U.dp(this@AppLockActivity, 12), U.dp(this@AppLockActivity, 9))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; applyFilter() }
            })
        }
        topPanel.addView(searchEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AppLockActivity, 6) })

        val tabs = LinearLayout(this)
        fun mkTab(mode: Int, lbl: String) = TextView(this).apply {
            text = lbl; textSize = 11.5f; gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(this@AppLockActivity, 6), U.dp(this@AppLockActivity, 7), U.dp(this@AppLockActivity, 6), U.dp(this@AppLockActivity, 7))
            setOnClickListener { filterMode = mode; styleTabs(); applyFilter() }
        }
        tabAll = mkTab(0, "All")
        tabLocked = mkTab(1, "Locked")
        tabUser = mkTab(2, "User")
        tabSystem = mkTab(3, "System")
        val lpT = { LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@AppLockActivity, 5) } }
        tabs.addView(tabAll, lpT()); tabs.addView(tabLocked, lpT()); tabs.addView(tabUser, lpT())
        tabs.addView(tabSystem, LinearLayout.LayoutParams(0, -2, 1f))
        topPanel.addView(tabs)

        val screenCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        screenCol.addView(topPanel)
        adapter = LockAdapter()
        listView = ListView(this).apply {
            divider = null
            isFastScrollEnabled = true
            adapter = this@AppLockActivity.adapter
        }
        screenCol.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))
        rootHolder.addView(screenCol, FrameLayout.LayoutParams(-1, -1))

        styleTabs()
        refreshHeaderCards()
        reloadApps()

        if (!AppLockStore.hasSecret(this)) {
            promptChooseLockType()
        }
    }

    private fun promptChooseLockType() {
        val opts = arrayOf("PIN (4–12 digits)", "Password (letters & numbers)", "Pattern (3×3 grid)")
        AlertDialog.Builder(this)
            .setTitle("Choose APPLock Method")
            .setItems(opts) { _, w ->
                val tp = when (w) {
                    0 -> AppLockStore.TYPE_PIN
                    1 -> AppLockStore.TYPE_PASSWORD
                    else -> AppLockStore.TYPE_PATTERN
                }
                AppLockPromptHelper.showSetupDialog(this, tp) {
                    toast("${AppLockStore.lockTypeLabel(this)} saved & APPLock active")
                    refreshHeaderCards()
                }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun styleTabs() {
        val t = Th.cur
        listOf(0 to tabAll, 1 to tabLocked, 2 to tabUser, 3 to tabSystem).forEach { (m, tv) ->
            val on = m == filterMode
            tv.setTextColor(if (on) Color.WHITE else t.text)
            tv.background = U.ripple(this, if (on) U.round(this, t.accent, 10) else U.cardBg(this, t.surface, 10), 0x33FFFFFF)
        }
    }

    private fun refreshHeaderCards() {
        if (!::heroStatusTv.isInitialized) return
        val hasSec = AppLockStore.hasSecret(this)
        val enabled = AppLockStore.isEnabled(this) && hasSec
        val lockedCount = AppLockStore.lockedPackages(this).size
        val missing = AppLockStore.missingCorePermissionCount(this)

        masterSwitch.setOnCheckedChangeListener(null)
        masterSwitch.isChecked = enabled
        masterSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked && !AppLockStore.hasSecret(this)) {
                masterSwitch.isChecked = false
                promptChooseLockType()
            } else {
                AppLockStore.setEnabled(this, checked)
                refreshHeaderCards()
            }
        }

        heroStatusTv.text = when {
            !hasSec -> "Set PIN, Password or Pattern"
            enabled -> "APPLock Active · ${AppLockStore.lockTypeLabel(this)}"
            else -> "APPLock Paused"
        }
        heroSubTv.text = when {
            !hasSec -> "Tap toggle or Settings to create your lock"
            missing > 0 -> "$missing permission(s) needed in Settings · $lockedCount locked"
            AppLockStore.isDeviceAdminActive(this) -> "All permissions ready · Device Admin ON"
            else -> "Usage & Overlay active · Enable Device Admin in Settings"
        }
        lockedCountTv.text = "$lockedCount locked"
        renderLockedPreview()
    }

    private fun renderLockedPreview() {
        val t = Th.cur
        lockedPreviewCol.removeAllViews()
        val lockedSet = AppLockStore.lockedPackages(this)
        if (lockedSet.isEmpty()) {
            lockedPreviewCol.addView(U.text(this, "No locked apps yet — toggle any app below to protect it.", 12f, t.sub))
            return
        }
        val matching = allApps.filter { it.pkg in lockedSet }.take(6)
        if (matching.isEmpty()) {
            lockedPreviewCol.addView(U.text(this, "${lockedSet.size} app(s) locked across device", 12f, t.sub))
            return
        }
        matching.forEach { entry ->
            val iconView = ImageView(this).apply {
                background = U.cardBg(this@AppLockActivity, t.bg, 10)
                setPadding(U.dp(this@AppLockActivity, 3), U.dp(this@AppLockActivity, 3), U.dp(this@AppLockActivity, 3), U.dp(this@AppLockActivity, 3))
            }
            iconCache[entry.pkg]?.let { iconView.setImageDrawable(it) } ?: run {
                iconExec.execute {
                    val d = runCatching { packageManager.getApplicationIcon(entry.ai) }.getOrNull()
                    if (d != null) {
                        iconCache[entry.pkg] = d
                        runOnUiThread { iconView.setImageDrawable(d) }
                    }
                }
            }
            lockedPreviewCol.addView(iconView, LinearLayout.LayoutParams(U.dp(this, 34), U.dp(this, 34)).apply { rightMargin = U.dp(this@AppLockActivity, 6) })
        }
        if (lockedSet.size > 6) {
            lockedPreviewCol.addView(U.text(this, "+${lockedSet.size - 6}", 12f, t.accent).apply {
                typeface = Fonts.face(Typeface.BOLD)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(this@AppLockActivity, 4), 0, 0, 0)
            })
        }
    }

    private fun reloadApps() {
        Thread {
            val pm = packageManager
            val locked = AppLockStore.lockedPackages(this)
            val list = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
                .filter { it.packageName != packageName }
                .map { ai ->
                    val sys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val lbl = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName)
                    AppEntry(lbl, ai.packageName, sys, ai.packageName in locked, ai)
                }
                .sortedWith(compareByDescending<AppEntry> { it.locked }.thenBy { it.label.lowercase() })
            runOnUiThread {
                allApps = list
                applyFilter()
                renderLockedPreview()
            }
        }.start()
    }

    private fun applyFilter() {
        val lockedNow = AppLockStore.lockedPackages(this)
        shown.clear()
        for (a in allApps) {
            val isL = a.pkg in lockedNow
            val matchTab = when (filterMode) {
                1 -> isL
                2 -> !a.system
                3 -> a.system
                else -> true
            }
            val matchQuery = query.isEmpty() || a.label.lowercase().contains(query) || a.pkg.lowercase().contains(query)
            if (matchTab && matchQuery) shown.add(a.copy(locked = isL))
        }
        shown.sortWith(compareByDescending<AppEntry> { it.locked }.thenBy { it.label.lowercase() })
        adapter.notifyDataSetChanged()
    }

    private inner class LockAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()

        override fun getView(pos: Int, cv: View?, parent: ViewGroup?): View {
            val t = Th.cur
            val row = (cv as? LinearLayout) ?: LinearLayout(this@AppLockActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(this@AppLockActivity, 14), U.dp(this@AppLockActivity, 8), U.dp(this@AppLockActivity, 14), U.dp(this@AppLockActivity, 8))
                val iv = ImageView(this@AppLockActivity).apply { tag = "icon" }
                val col = LinearLayout(this@AppLockActivity).apply { orientation = LinearLayout.VERTICAL }
                val title = U.text(this@AppLockActivity, "", 14.5f, t.text).apply {
                    tag = "title"; typeface = Fonts.face(Typeface.BOLD)
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }
                val sub = U.text(this@AppLockActivity, "", 11.5f, t.sub).apply {
                    tag = "sub"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }
                val sw = Switch(this@AppLockActivity).apply { tag = "sw" }
                col.addView(title); col.addView(sub)
                addView(iv, LinearLayout.LayoutParams(U.dp(this@AppLockActivity, 42), U.dp(this@AppLockActivity, 42)).apply { rightMargin = U.dp(this@AppLockActivity, 12) })
                addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                addView(sw)
            }
            val item = shown[pos]
            val iv = row.findViewWithTag<ImageView>("icon")
            val title = row.findViewWithTag<TextView>("title")
            val sub = row.findViewWithTag<TextView>("sub")
            val sw = row.findViewWithTag<Switch>("sw")

            title.text = item.label
            sub.text = (if (item.locked) "Locked · " else "") + item.pkg
            sub.setTextColor(if (item.locked) t.accent else t.sub)

            val tagPkg = item.pkg
            val cached = iconCache[tagPkg]
            if (cached != null) {
                iv.setImageDrawable(cached)
            } else {
                iv.setImageDrawable(null)
                iconExec.execute {
                    val d = runCatching { packageManager.getApplicationIcon(item.ai) }.getOrNull()
                    if (d != null) {
                        iconCache[tagPkg] = d
                        runOnUiThread {
                            if (pos < shown.size && shown[pos].pkg == tagPkg) iv.setImageDrawable(d)
                        }
                    }
                }
            }

            sw.setOnCheckedChangeListener(null)
            sw.isChecked = item.locked
            val toggleFn = { nextState: Boolean ->
                if (nextState && !AppLockStore.hasSecret(this@AppLockActivity)) {
                    sw.isChecked = false
                    promptChooseLockType()
                } else {
                    AppLockStore.setAppLocked(this@AppLockActivity, item.pkg, nextState)
                    if (nextState && AppLockStore.missingCorePermissionCount(this@AppLockActivity) > 0) {
                        toast("Locked! Grant Usage Access & Overlay in Settings so it blocks everywhere.")
                    }
                    applyFilter()
                    refreshHeaderCards()
                }
            }
            sw.setOnCheckedChangeListener { _, isChecked -> toggleFn(isChecked) }
            row.setOnClickListener { toggleFn(!item.locked) }
            return row
        }
    }
}
