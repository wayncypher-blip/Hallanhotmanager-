package com.hallan.hotmanager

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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class HideAppsActivity : BaseActivity() {

    private data class AppRow(val label: String, val pkg: String, val hidden: Boolean, val ai: ApplicationInfo)

    private var allApps = listOf<AppRow>()
    private val shown = mutableListOf<AppRow>()
    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private val iconExec = Executors.newFixedThreadPool(4)
    private var query = ""
    private lateinit var modeBannerTv: TextView
    private lateinit var adapter: HideAdapter

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot("Hide Apps", listOf("refresh" to { loadApps() }))

        val topCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@HideAppsActivity, 12), U.dp(this@HideAppsActivity, 10), U.dp(this@HideAppsActivity, 12), U.dp(this@HideAppsActivity, 6))
        }
        val modeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(this@HideAppsActivity, t.surface, 14)
            setPadding(U.dp(this@HideAppsActivity, 14), U.dp(this@HideAppsActivity, 10), U.dp(this@HideAppsActivity, 14), U.dp(this@HideAppsActivity, 10))
        }
        modeBannerTv = U.text(this, "", 12f, t.sub)
        modeCard.addView(U.eyebrow(this, "Hide Mode Status", t.accent).apply { setPadding(0, 0, 0, U.dp(this@HideAppsActivity, 4)) })
        modeCard.addView(modeBannerTv)
        topCol.addView(modeCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@HideAppsActivity, 8) })

        val searchEt = EditText(this).apply {
            hint = "Search apps to hide or unhide…"
            textSize = 13.5f; setSingleLine(true)
            setTextColor(t.text); setHintTextColor(t.sub)
            background = U.cardBg(this@HideAppsActivity, t.surface, 12)
            setPadding(U.dp(this@HideAppsActivity, 12), U.dp(this@HideAppsActivity, 9), U.dp(this@HideAppsActivity, 12), U.dp(this@HideAppsActivity, 9))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; applyFilter() }
            })
        }
        topCol.addView(searchEt)
        root.addView(topCol)

        adapter = HideAdapter()
        root.addView(ListView(this).apply {
            divider = null
            isFastScrollEnabled = true
            adapter = this@HideAppsActivity.adapter
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        updateModeBanner()
        loadApps()
    }

    override fun onDestroy() {
        iconExec.shutdownNow()
        super.onDestroy()
    }

    private fun updateModeBanner() {
        Thread {
            val owner = AppLockStore.isDeviceOwner(this)
            val root = !owner && MwcApnManager.hasRootBinary() && MwcApnManager.testRootAccess()
            val msg = when {
                owner -> "Device Owner active: Hiding removes app icons system-wide."
                root -> "Root (su) active: Hiding disables app icons from your phone launcher and allows instant launch from here."
                else -> "Standard Android mode: Without Root or Device Owner, Android prevents removing other apps from the home launcher. Hiding places apps in this protected drawer & auto-locks them device-wide."
            }
            runOnUiThread { modeBannerTv.text = msg }
        }.start()
    }

    private fun loadApps() {
        Thread {
            val pm = packageManager
            val hiddenSet = AppLockStore.hiddenPackages(this)
            val apps = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
                .filter { ai ->
                    ai.packageName != packageName &&
                        (ai.packageName in hiddenSet || pm.getLaunchIntentForPackage(ai.packageName) != null)
                }
                .map { ai ->
                    val lbl = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName)
                    AppRow(lbl, ai.packageName, ai.packageName in hiddenSet, ai)
                }
                .sortedWith(compareByDescending<AppRow> { it.hidden }.thenBy { it.label.lowercase() })
            runOnUiThread {
                allApps = apps
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        val hiddenSet = AppLockStore.hiddenPackages(this)
        shown.clear()
        for (a in allApps) {
            if (query.isEmpty() || a.label.lowercase().contains(query) || a.pkg.lowercase().contains(query)) {
                shown.add(a.copy(hidden = a.pkg in hiddenSet))
            }
        }
        shown.sortWith(compareByDescending<AppRow> { it.hidden }.thenBy { it.label.lowercase() })
        adapter.notifyDataSetChanged()
    }

    private inner class HideAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()

        override fun getView(pos: Int, cv: View?, parent: ViewGroup?): View {
            val t = Th.cur
            val row = (cv as? LinearLayout) ?: LinearLayout(this@HideAppsActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(this@HideAppsActivity, 14), U.dp(this@HideAppsActivity, 8), U.dp(this@HideAppsActivity, 14), U.dp(this@HideAppsActivity, 8))
                val iv = ImageView(this@HideAppsActivity).apply { tag = "icon" }
                val col = LinearLayout(this@HideAppsActivity).apply { orientation = LinearLayout.VERTICAL }
                val title = U.text(this@HideAppsActivity, "", 14.5f, t.text).apply {
                    tag = "title"; typeface = Fonts.face(Typeface.BOLD)
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }
                val sub = U.text(this@HideAppsActivity, "", 11.5f, t.sub).apply {
                    tag = "sub"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }
                val openBtn = U.text(this@HideAppsActivity, "Open", 11.5f, t.accent).apply {
                    tag = "open"
                    typeface = Fonts.face(Typeface.BOLD)
                    background = U.round(this@HideAppsActivity, (t.accent and 0xFFFFFF) or 0x22000000, 10)
                    setPadding(U.dp(this@HideAppsActivity, 10), U.dp(this@HideAppsActivity, 6), U.dp(this@HideAppsActivity, 10), U.dp(this@HideAppsActivity, 6))
                }
                val actBtn = U.text(this@HideAppsActivity, "Hide", 11.5f, Color.WHITE).apply {
                    tag = "act"
                    typeface = Fonts.face(Typeface.BOLD)
                    setPadding(U.dp(this@HideAppsActivity, 12), U.dp(this@HideAppsActivity, 6), U.dp(this@HideAppsActivity, 12), U.dp(this@HideAppsActivity, 6))
                }
                col.addView(title); col.addView(sub)
                addView(iv, LinearLayout.LayoutParams(U.dp(this@HideAppsActivity, 42), U.dp(this@HideAppsActivity, 42)).apply { rightMargin = U.dp(this@HideAppsActivity, 12) })
                addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                addView(openBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@HideAppsActivity, 6) })
                addView(actBtn)
            }
            val item = shown[pos]
            val iv = row.findViewWithTag<ImageView>("icon")
            val title = row.findViewWithTag<TextView>("title")
            val sub = row.findViewWithTag<TextView>("sub")
            val openBtn = row.findViewWithTag<TextView>("open")
            val actBtn = row.findViewWithTag<TextView>("act")

            title.text = item.label
            sub.text = (if (item.hidden) "Hidden & Protected · " else "") + item.pkg
            sub.setTextColor(if (item.hidden) t.accent else t.sub)

            val cached = iconCache[item.pkg]
            if (cached != null) iv.setImageDrawable(cached)
            else {
                iv.setImageDrawable(null)
                iconExec.execute {
                    val d = runCatching { packageManager.getApplicationIcon(item.ai) }.getOrNull()
                    if (d != null) {
                        iconCache[item.pkg] = d
                        runOnUiThread { if (pos < shown.size && shown[pos].pkg == item.pkg) iv.setImageDrawable(d) }
                    }
                }
            }

            openBtn.visibility = if (item.hidden) View.VISIBLE else View.GONE
            openBtn.setOnClickListener {
                Thread {
                    val ok = AppLockStore.launchHiddenApp(this@HideAppsActivity, item.pkg)
                    if (!ok) runOnUiThread { toast("No launchable activity for ${item.label}") }
                }.start()
            }

            actBtn.text = if (item.hidden) "Unhide" else "Hide"
            actBtn.background = U.round(this@HideAppsActivity, if (item.hidden) 0xFF26A69A.toInt() else t.accent, 10)
            actBtn.setOnClickListener {
                Thread {
                    val (_, msg) = if (item.hidden) AppLockStore.unhideApp(this@HideAppsActivity, item.pkg)
                    else AppLockStore.hideApp(this@HideAppsActivity, item.pkg)
                    runOnUiThread {
                        toast(msg)
                        applyFilter()
                    }
                }.start()
            }
            return row
        }
    }
}
