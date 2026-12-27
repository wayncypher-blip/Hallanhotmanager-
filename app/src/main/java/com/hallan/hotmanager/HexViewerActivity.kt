package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.RandomAccessFile

/** Memory-safe paginated Hex + ASCII inspector for any binary or text file. */
class HexViewerActivity : BaseActivity() {
    companion object {
        const val PAGE_SIZE = 4096
        const val BYTES_PER_ROW = 8

        /** Pure formatter exposed for unit testing. */
        fun formatHexDump(data: ByteArray, baseOffset: Long, bytesPerRow: Int = BYTES_PER_ROW): String {
            val sb = StringBuilder()
            var i = 0
            while (i < data.size) {
                val end = minOf(i + bytesPerRow, data.size)
                sb.append(String.format("%08X  ", baseOffset + i))
                for (j in i until i + bytesPerRow) {
                    if (j < end) sb.append(String.format("%02X ", data[j].toInt() and 0xFF))
                    else sb.append("   ")
                }
                sb.append(' ')
                for (j in i until end) {
                    val b = data[j].toInt() and 0xFF
                    sb.append(if (b in 0x20..0x7E) b.toChar() else '.')
                }
                if (end < data.size) sb.append('\n')
                i += bytesPerRow
            }
            return sb.toString()
        }
    }

    private lateinit var file: File
    private lateinit var dumpTv: TextView
    private lateinit var offsetTv: TextView
    private var offset = 0L
    private var fileLen = 0L

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        file = File(path)
        if (!file.isFile) { toast("File not found"); finish(); return }
        fileLen = file.length()

        val root = newRoot(
            "Hex · ${file.name}",
            listOf(
                "info" to { copyPage() },
                "more" to { showMenu() }
            )
        )
        val t = Th.cur
        val mono = runCatching { Typeface.createFromAsset(assets, "fonts/JetBrainsMono-Regular.ttf") }
            .getOrDefault(Typeface.MONOSPACE)

        offsetTv = U.text(this, "", 12f, t.sub).apply {
            typeface = mono
            tag = "nofont"
            setPadding(U.dp(context, 14), U.dp(context, 8), U.dp(context, 14), U.dp(context, 6))
        }
        root.addView(offsetTv)

        dumpTv = TextView(this).apply {
            textSize = 11.5f
            typeface = mono
            tag = "nofont"
            setTextColor(t.text)
            setTextIsSelectable(true)
            setLineSpacing(U.dp(context, 3).toFloat(), 1.05f)
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 16))
        }
        val vScroll = ScrollView(this).apply {
            setBackgroundColor(t.surface)
            addView(HorizontalScrollView(context).apply { addView(dumpTv) })
        }
        root.addView(vScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(t.bg)
            setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 8))
        }
        fun btn(label: String, desc: String, fn: () -> Unit) = TextView(this).apply {
            text = label; textSize = 13f; setTextColor(t.text); gravity = Gravity.CENTER
            contentDescription = desc
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
            background = U.ripple(context, U.round(context, t.surface, 10), (t.accent and 0xFFFFFF) or 0x33000000)
            setOnClickListener { fn() }
        }
        bar.addView(btn("Prev 4 KB", "Previous 4 KB block") {
            offset = (offset - PAGE_SIZE).coerceAtLeast(0L)
            loadPage()
        })
        bar.addView(btn("Jump", "Jump to hex offset") { jumpDialog() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = U.dp(this@HexViewerActivity, 8); rightMargin = U.dp(this@HexViewerActivity, 8) })
        bar.addView(btn("Next 4 KB", "Next 4 KB block") {
            if (offset + PAGE_SIZE < fileLen) { offset += PAGE_SIZE; loadPage() }
        })
        root.addView(bar)
        setContentView(root)
        loadPage()
    }

    private fun loadPage() {
        Thread {
            val result = runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val len = minOf(PAGE_SIZE.toLong(), (fileLen - offset).coerceAtLeast(0L)).toInt()
                    val buf = ByteArray(len)
                    if (len > 0) { raf.seek(offset); raf.readFully(buf) }
                    formatHexDump(buf, offset) to len
                }
            }
            runOnUiThread {
                result.onSuccess { (txt, len) ->
                    val end = (offset + len - 1).coerceAtLeast(offset)
                    offsetTv.text = "Size: ${U.size(fileLen)}  ·  Offset: 0x${String.format("%X", offset)}–0x${String.format("%X", end)}"
                    dumpTv.text = if (len == 0) "(empty file)" else txt
                }.onFailure {
                    toast("Cannot read file: ${it.message}")
                }
            }
        }.start()
    }

    private fun jumpDialog() {
        val et = EditText(this).apply {
            hint = "Hex offset (e.g. 0x1000 or 4096)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this).setTitle("Jump to offset").setView(et)
            .setPositiveButton("Go") { _, _ ->
                val raw = et.text.toString().trim()
                val v = if (raw.startsWith("0x", true)) raw.substring(2).toLongOrNull(16) else raw.toLongOrNull(16) ?: raw.toLongOrNull()
                if (v == null) { toast("Invalid offset"); return@setPositiveButton }
                offset = v.coerceIn(0L, (fileLen - 1).coerceAtLeast(0L))
                loadPage()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun searchDialog() {
        val et = EditText(this).apply { hint = "ASCII text or hex bytes (e.g. PK or 50 4B)" }
        AlertDialog.Builder(this).setTitle("Find in file (first 8 MB)").setView(et)
            .setPositiveButton("Find") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                val hexMatch = q.split(Regex("\\s+")).takeIf { parts -> parts.all { it.length == 2 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } } }
                val needle = if (hexMatch != null && q.contains(' ')) hexMatch.map { it.toInt(16).toByte() }.toByteArray() else q.toByteArray(Charsets.UTF_8)
                Thread {
                    val found = findBytes(needle, offset + 1)
                    runOnUiThread {
                        if (found >= 0) { offset = found; loadPage(); toast("Found at 0x${String.format("%X", found)}") }
                        else toast("Not found")
                    }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun findBytes(needle: ByteArray, startPos: Long): Long {
        if (needle.isEmpty()) return -1L
        val maxRead = minOf(fileLen, 8L * 1024 * 1024)
        var pos = startPos.coerceAtLeast(0L)
        if (pos >= maxRead) return -1L
        val chunk = ByteArray(64 * 1024)
        return RandomAccessFile(file, "r").use { raf ->
            while (pos < maxRead) {
                raf.seek(pos)
                val n = raf.read(chunk)
                if (n < needle.size) break
                for (i in 0..(n - needle.size)) {
                    var ok = true
                    for (j in needle.indices) if (chunk[i + j] != needle[j]) { ok = false; break }
                    if (ok) return@use pos + i
                }
                pos += (n - needle.size + 1).coerceAtLeast(1)
            }
            -1L
        }
    }

    private fun copyPage() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Hex Dump", dumpTv.text))
        toast("Copied hex block to clipboard")
    }

    private fun showMenu() {
        AlertDialog.Builder(this).setTitle("Hex Inspector")
            .setItems(arrayOf("Find ASCII / Hex bytes", "Jump to Offset", "Go to Start (0x0)", "Copy Current Block")) { _, w ->
                when (w) {
                    0 -> searchDialog()
                    1 -> jumpDialog()
                    2 -> { offset = 0L; loadPage() }
                    3 -> copyPage()
                }
            }.show()
    }
}
