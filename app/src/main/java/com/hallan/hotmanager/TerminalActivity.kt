package com.hallan.hotmanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TerminalActivity : BaseActivity() {
    private var cwd: File = Environment.getExternalStorageDirectory()
    private var rootMode = false
    private var activeProc: Process? = null
    private val history = mutableListOf<String>()

    private lateinit var cwdTv: TextView
    private lateinit var modeChip: TextView
    private lateinit var outputTv: TextView
    private lateinit var outScroll: ScrollView
    private lateinit var cmdEt: EditText

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot(
            "Terminal",
            listOf("copy" to { copyLog() }, "save" to { saveLog() }, "trash" to { clearLog() })
        )

        val topBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(this@TerminalActivity, 12), U.dp(this@TerminalActivity, 6), U.dp(this@TerminalActivity, 12), U.dp(this@TerminalActivity, 6))
        }
        cwdTv = U.text(this, cwd.path, 12f, t.sub).apply { typeface = Typeface.MONOSPACE }
        modeChip = U.text(this, "sh (User)", 12f, Color.WHITE).apply {
            typeface = Fonts.face(Typeface.BOLD)
            background = U.round(this@TerminalActivity, 0xFF37474F.toInt(), 10)
            setPadding(U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 5), U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 5))
            setOnClickListener { toggleRoot() }
        }
        val stopChip = U.text(this, "Stop", 12f, Color.WHITE).apply {
            typeface = Fonts.face(Typeface.BOLD)
            background = U.round(this@TerminalActivity, 0xFFD32F2F.toInt(), 10)
            setPadding(U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 5), U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 5))
            setOnClickListener { stopRunning() }
        }
        topBar.addView(cwdTv, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@TerminalActivity, 8) })
        topBar.addView(modeChip, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@TerminalActivity, 6) })
        topBar.addView(stopChip)
        root.addView(topBar)

        val chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chipsRow = LinearLayout(this).apply {
            setPadding(U.dp(this@TerminalActivity, 12), 0, U.dp(this@TerminalActivity, 12), U.dp(this@TerminalActivity, 6))
        }
        listOf("ls -la", "ip addr", "df -h", "getprop ro.build.version.release", "ps", "ping -c 3 8.8.8.8", "History").forEach { item ->
            chipsRow.addView(U.text(this, item, 11.5f, t.accent).apply {
                typeface = Fonts.face(Typeface.BOLD)
                background = U.round(this@TerminalActivity, (t.accent and 0xFFFFFF) or 0x22000000, 10)
                setPadding(U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 5), U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 5))
                setOnClickListener {
                    if (item == "History") showHistory()
                    else runCommand(item)
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@TerminalActivity, 6) })
        }
        chipsScroll.addView(chipsRow)
        root.addView(chipsScroll)

        outputTv = TextView(this).apply {
            text = "Hallan Shell · Android ${android.os.Build.VERSION.RELEASE} (${android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "arm"})\nType any shell command below.\n"
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFFCCE8D6.toInt())
            setTextIsSelectable(true)
            setPadding(U.dp(this@TerminalActivity, 12), U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 12), U.dp(this@TerminalActivity, 10))
        }
        outScroll = ScrollView(this).apply {
            setBackgroundColor(0xFF0D1117.toInt())
            addView(outputTv)
        }
        root.addView(outScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val inputRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(t.surface)
            setPadding(U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 8), U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 8))
        }
        cmdEt = EditText(this).apply {
            hint = "Enter shell command..."
            textSize = 14f
            typeface = Typeface.MONOSPACE
            setTextColor(t.text)
            setHintTextColor(t.sub)
            background = U.cardBg(this@TerminalActivity, t.bg, 10)
            setPadding(U.dp(this@TerminalActivity, 12), U.dp(this@TerminalActivity, 9), U.dp(this@TerminalActivity, 12), U.dp(this@TerminalActivity, 9))
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, ev ->
                if (actionId == EditorInfo.IME_ACTION_SEND || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    submitInput()
                    true
                } else false
            }
        }
        val runBtn = U.text(this, "Run", 13.5f, Color.WHITE).apply {
            typeface = Fonts.face(Typeface.BOLD)
            background = U.round(this@TerminalActivity, t.accent, 10)
            setPadding(U.dp(this@TerminalActivity, 16), U.dp(this@TerminalActivity, 10), U.dp(this@TerminalActivity, 16), U.dp(this@TerminalActivity, 10))
            setOnClickListener { submitInput() }
        }
        inputRow.addView(cmdEt, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@TerminalActivity, 8) })
        inputRow.addView(runBtn)
        root.addView(inputRow)
        setContentView(root)
    }

    override fun onDestroy() {
        stopRunning()
        super.onDestroy()
    }

    private fun toggleRoot() {
        if (!rootMode) {
            Thread {
                val ok = MwcApnManager.hasRootBinary() && MwcApnManager.testRootAccess()
                runOnUiThread {
                    if (ok) {
                        rootMode = true
                        modeChip.text = "su (Root)"
                        modeChip.background = U.round(this, 0xFF2E7D32.toInt(), 10)
                        appendOut("\n[Switched to su root mode]\n")
                    } else {
                        toast("Root (`su`) not available on this device")
                    }
                }
            }.start()
        } else {
            rootMode = false
            modeChip.text = "sh (User)"
            modeChip.background = U.round(this, 0xFF37474F.toInt(), 10)
            appendOut("\n[Switched back to user sh mode]\n")
        }
    }

    private fun submitInput() {
        val raw = cmdEt.text.toString().trim()
        if (raw.isEmpty()) return
        cmdEt.setText("")
        runCommand(raw)
    }

    private fun runCommand(raw: String) {
        if (history.lastOrNull() != raw) history.add(raw)
        if (raw == "clear") {
            clearLog()
            return
        }
        appendOut("\n${if (rootMode) "#" else "$"} $raw\n")

        if (raw == "cd" || raw.startsWith("cd ")) {
            val target = raw.removePrefix("cd").trim().ifEmpty { Environment.getExternalStorageDirectory().path }
            val resolved = if (target.startsWith("/")) File(target) else File(cwd, target)
            val canon = runCatching { resolved.canonicalFile }.getOrNull()
            if (canon != null && (canon.exists() || rootMode)) {
                cwd = canon
                cwdTv.text = cwd.path
            } else {
                appendOut("cd: no such directory: $target\n")
            }
            return
        }

        stopRunning()
        Thread {
            try {
                val quotedCwd = "'" + cwd.path.replace("'", "'\"'\"'") + "'"
                val script = "cd $quotedCwd 2>/dev/null; $raw"
                val pb = if (rootMode) ProcessBuilder("su", "-c", script) else ProcessBuilder("sh", "-c", script)
                pb.redirectErrorStream(true)
                val proc = pb.start()
                activeProc = proc
                val reader = proc.inputStream.bufferedReader()
                val buf = CharArray(1024)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    val chunk = String(buf, 0, n)
                    runOnUiThread { appendOut(chunk) }
                }
                val code = proc.waitFor()
                if (activeProc === proc) activeProc = null
                if (code != 0) runOnUiThread { appendOut("[exit $code]\n") }
            } catch (e: Exception) {
                runOnUiThread { appendOut("[error: ${e.message}]\n") }
            }
        }.start()
    }

    private fun stopRunning() {
        runCatching { activeProc?.destroyForcibly() }
        activeProc = null
    }

    private fun appendOut(txt: String) {
        outputTv.append(txt)
        if (outputTv.text.length > 48_000) {
            outputTv.text = outputTv.text.takeLast(32_000)
        }
        outScroll.post { outScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun showHistory() {
        if (history.isEmpty()) {
            toast("No command history yet")
            return
        }
        val items = history.reversed().toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Command History")
            .setItems(items) { _, i -> cmdEt.setText(items[i]); cmdEt.setSelection(cmdEt.text.length) }
            .show()
    }

    private fun clearLog() {
        outputTv.text = ""
    }

    private fun copyLog() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Terminal Log", outputTv.text.toString()))
        toast("Copied output to clipboard")
    }

    private fun saveLog() {
        val dir = File(Environment.getExternalStorageDirectory(), "Download/TerminalLogs").apply { mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val out = File(dir, "shell_$ts.txt")
        out.writeText(outputTv.text.toString())
        toast("Saved to ${out.path}")
    }
}
