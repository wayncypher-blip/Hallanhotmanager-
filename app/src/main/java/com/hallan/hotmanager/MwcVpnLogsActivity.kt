package com.hallan.hotmanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import androidx.core.view.WindowCompat
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Logs Page for MWCvpn showing live V2Ray, DNS Shield, Firewall, and Error logs.
 */
class MwcVpnLogsActivity : BaseActivity() {

    private lateinit var listBox: LinearLayout
    private lateinit var countLabel: TextView
    private val filterRow by lazy { LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL } }
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var activeFilter = "ALL"
    private var query = ""
    private val filters = listOf("ALL", "V2RAY", "DNS", "FIREWALL", "ERROR")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot(
            "MWCvpn Logs",
            listOf(
                "copy" to { copyAllLogs() },
                "save" to { exportLogsToFile() },
                "trash" to {
                    MwcVpnEngine.clearLogs()
                    renderLogs()
                    toast("Logs cleared")
                }
            )
        )

        val topBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnLogsActivity, 14), U.dp(this@MwcVpnLogsActivity, 8), U.dp(this@MwcVpnLogsActivity, 14), U.dp(this@MwcVpnLogsActivity, 6))
        }

        val searchEt = EditText(this).apply {
            hint = "Filter logs by domain, server, or message..."
            setSingleLine(true)
            setTextColor(Color.parseColor("#F0F7FF"))
            setHintTextColor(t.sub)
            textSize = 13f
            setPadding(U.dp(this@MwcVpnLogsActivity, 12), U.dp(this@MwcVpnLogsActivity, 9), U.dp(this@MwcVpnLogsActivity, 12), U.dp(this@MwcVpnLogsActivity, 9))
            background = GradientDrawable().apply {
                cornerRadius = U.dp(this@MwcVpnLogsActivity, 10).toFloat()
                setColor(Color.parseColor("#CC0A1020"))
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    renderLogs()
                }
            })
        }
        topBox.addView(searchEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnLogsActivity, 8) })

        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        hs.addView(filterRow)
        topBox.addView(hs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnLogsActivity, 6) })

        countLabel = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#9FB8D6"))
        }
        topBox.addView(countLabel)
        root.addView(topBox)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnLogsActivity, 14), U.dp(this@MwcVpnLogsActivity, 4), U.dp(this@MwcVpnLogsActivity, 14), U.dp(this@MwcVpnLogsActivity, 24))
        }
        scroll.addView(listBox)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.setBackgroundColor(Color.TRANSPARENT)
        root.getChildAt(0)?.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor("#E6040A18"), Color.parseColor("#E6220B44"))
        )
        val frame = FrameLayout(this)
        frame.addView(ImageView(this).apply {
            setImageResource(R.drawable.mwcvpn_bg)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, FrameLayout.LayoutParams(-1, -1))
        frame.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#CC050814"), Color.parseColor("#B8080B19"), Color.parseColor("#E6040711"))
            )
        }, FrameLayout.LayoutParams(-1, -1))
        frame.addView(root, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
        frame.setBackgroundColor(Color.parseColor("#050814"))
        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false }

        renderFilters()
        renderLogs()
    }

    override fun onResume() {
        super.onResume()
        MwcVpnEngine.onLogChange = {
            if (!isFinishing && !isDestroyed) renderLogs()
        }
        renderLogs()
    }

    override fun onPause() {
        MwcVpnEngine.onLogChange = null
        super.onPause()
    }

    private fun renderFilters() {
        val t = Th.cur
        filterRow.removeAllViews()
        filters.forEach { f ->
            val selected = activeFilter == f
            val chip = TextView(this).apply {
                text = f
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (selected) Color.WHITE else t.sub)
                setPadding(U.dp(this@MwcVpnLogsActivity, 14), U.dp(this@MwcVpnLogsActivity, 6), U.dp(this@MwcVpnLogsActivity, 14), U.dp(this@MwcVpnLogsActivity, 6))
                background = GradientDrawable().apply {
                    cornerRadius = U.dp(this@MwcVpnLogsActivity, 16).toFloat()
                    setColor(if (selected) t.accent else t.surface)
                }
                setOnClickListener {
                    activeFilter = f
                    renderFilters()
                    renderLogs()
                }
            }
            filterRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@MwcVpnLogsActivity, 6) })
        }
    }

    private fun filteredLogs(): List<MwcVpnEngine.LogEntry> {
        val q = query.trim().lowercase(Locale.US)
        return MwcVpnEngine.logs.filter { e ->
            val catOk = activeFilter == "ALL" || e.category == activeFilter || (activeFilter == "ERROR" && e.status == "ERROR")
            val qOk = q.isEmpty() ||
                e.target.lowercase(Locale.US).contains(q) ||
                e.detail.lowercase(Locale.US).contains(q) ||
                e.status.lowercase(Locale.US).contains(q)
            catOk && qOk
        }
    }

    private fun renderLogs() {
        val t = Th.cur
        val items = filteredLogs()
        countLabel.text = "${items.size} log event(s) · Live updates active"
        listBox.removeAllViews()

        if (items.isEmpty()) {
            listBox.addView(TextView(this).apply {
                text = "No matching logs yet. Connect MWCvpn to record live V2Ray, DNS, and Firewall events."
                textSize = 13f
                setTextColor(Color.parseColor("#9FB8D6"))
                gravity = Gravity.CENTER
                setPadding(U.dp(this@MwcVpnLogsActivity, 20), U.dp(this@MwcVpnLogsActivity, 40), U.dp(this@MwcVpnLogsActivity, 20), 0)
            })
            return
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnLogsActivity, 12), U.dp(this@MwcVpnLogsActivity, 6), U.dp(this@MwcVpnLogsActivity, 12), U.dp(this@MwcVpnLogsActivity, 6))
            background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnLogsActivity, 14).toFloat(); setColor(Color.parseColor("#CC0A1020")); setStroke(U.dp(this@MwcVpnLogsActivity, 1), 0x4400D4FF) }
        }

        items.forEachIndexed { idx, entry ->
            val badgeColor = when (entry.status) {
                "BLOCKED", "ERROR" -> Color.parseColor("#EF4444")
                "DROPPED" -> Color.parseColor("#F59E0B")
                "V2RAY" -> Color.parseColor("#8B5CF6")
                "ALLOWED" -> Color.parseColor("#10B981")
                else -> Color.parseColor("#3B82F6")
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, U.dp(this@MwcVpnLogsActivity, 7), 0, U.dp(this@MwcVpnLogsActivity, 7))
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("MWCvpn Log", "${entry.target} [${entry.status}] ${entry.detail}"))
                    toast("Copied log line")
                }
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MwcVpnLogsActivity).apply {
                    text = entry.target
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#F0F7FF"))
                })
                addView(TextView(this@MwcVpnLogsActivity).apply {
                    text = "${timeFmt.format(Date(entry.timeMs))}${if (entry.detail.isNotBlank()) " · ${entry.detail}" else ""}"
                    textSize = 11f
                    setTextColor(Color.parseColor("#9FB8D6"))
                })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnLogsActivity, 8) })

            row.addView(TextView(this).apply {
                text = entry.status
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(badgeColor)
                setPadding(U.dp(this@MwcVpnLogsActivity, 8), U.dp(this@MwcVpnLogsActivity, 2), U.dp(this@MwcVpnLogsActivity, 8), U.dp(this@MwcVpnLogsActivity, 2))
                background = GradientDrawable().apply {
                    cornerRadius = U.dp(this@MwcVpnLogsActivity, 8).toFloat()
                    setColor((badgeColor and 0xFFFFFF) or 0x22000000)
                }
            })
            card.addView(row)
            if (idx < items.lastIndex) {
                card.addView(View(this).apply {
                    setBackgroundColor((t.sub and 0xFFFFFF) or 0x22000000)
                    layoutParams = LinearLayout.LayoutParams(-1, U.dp(this@MwcVpnLogsActivity, 1))
                })
            }
        }
        listBox.addView(card)
    }

    private fun buildLogText(): String {
        val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return filteredLogs().joinToString("\n") { e ->
            "[${fullFmt.format(Date(e.timeMs))}] [${e.status}] ${e.target} — ${e.detail}"
        }
    }

    private fun copyAllLogs() {
        val txt = buildLogText()
        if (txt.isBlank()) return toast("No logs to copy")
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("MWCvpn Logs", txt))
        toast("Copied logs")
    }

    private fun exportLogsToFile() {
        val txt = buildLogText()
        if (txt.isBlank()) return toast("No logs to save")
        runCatching {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MWCvpn").apply { mkdirs() }
            val out = File(dir, "mwcvpn_logs_${System.currentTimeMillis()}.txt")
            out.writeText(txt)
            toast("Saved: Download/MWCvpn/${out.name}")
        }.onFailure {
            toast("Could not save logs: ${it.message}")
        }
    }
}
