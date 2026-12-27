package com.hallan.hotmanager

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File

class RootExplorerActivity : BaseActivity() {
    private data class RootEntry(
        val name: String,
        val fullPath: String,
        val perms: String,
        val isDir: Boolean,
        val isLink: Boolean,
        val sizeStr: String,
        val linkTarget: String = ""
    )

    private var curDir = "/"
    private var entries = listOf<RootEntry>()
    private var hasRoot = false
    private lateinit var pathTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var listView: ListView
    private lateinit var adapter: RootAdapter

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot(
            "Root Explorer",
            listOf("refresh" to { loadDir(curDir) }, "settings" to { remountDialog() })
        )

        val quickScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val quickRow = LinearLayout(this).apply {
            setPadding(U.dp(this@RootExplorerActivity, 12), U.dp(this@RootExplorerActivity, 6), U.dp(this@RootExplorerActivity, 12), U.dp(this@RootExplorerActivity, 6))
        }
        listOf("/", "/data", "/system", "/vendor", "/etc", "/mnt", "/sdcard").forEach { dir ->
            quickRow.addView(U.text(this, dir, 12f, t.accent).apply {
                typeface = Fonts.face(Typeface.BOLD)
                background = U.round(this@RootExplorerActivity, (t.accent and 0xFFFFFF) or 0x22000000, 12)
                setPadding(U.dp(this@RootExplorerActivity, 12), U.dp(this@RootExplorerActivity, 6), U.dp(this@RootExplorerActivity, 12), U.dp(this@RootExplorerActivity, 6))
                setOnClickListener { loadDir(dir) }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@RootExplorerActivity, 8) })
        }
        quickScroll.addView(quickRow)
        root.addView(quickScroll)

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(this@RootExplorerActivity, 14), U.dp(this@RootExplorerActivity, 6), U.dp(this@RootExplorerActivity, 14), U.dp(this@RootExplorerActivity, 6))
        }
        val upBtn = U.text(this, "Up ..", 12.5f, t.text).apply {
            typeface = Fonts.face(Typeface.BOLD)
            background = U.cardBg(this@RootExplorerActivity, t.surface, 10)
            setPadding(U.dp(this@RootExplorerActivity, 10), U.dp(this@RootExplorerActivity, 6), U.dp(this@RootExplorerActivity, 10), U.dp(this@RootExplorerActivity, 6))
            setOnClickListener { goUp() }
        }
        pathTv = U.text(this, curDir, 13.5f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) }
        bar.addView(upBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@RootExplorerActivity, 10) })
        bar.addView(pathTv, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)

        statusTv = U.text(this, "Checking su root access\u2026", 12f, t.sub).apply {
            setPadding(U.dp(this@RootExplorerActivity, 14), 0, U.dp(this@RootExplorerActivity, 14), U.dp(this@RootExplorerActivity, 6))
        }
        root.addView(statusTv)

        adapter = RootAdapter()
        listView = ListView(this).apply {
            divider = null
            adapter = this@RootExplorerActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> onEntryTap(entries[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> entryMenu(entries[pos]); true }
        }
        root.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        checkAndLoad()
    }

    private fun checkAndLoad() {
        Thread {
            val bin = MwcApnManager.hasRootBinary()
            val ok = bin && MwcApnManager.testRootAccess()
            hasRoot = ok
            runOnUiThread {
                statusTv.text = if (ok) {
                    "Root (`su`) active \u00b7 Tap folder to open, long-press for chmod / copy / delete"
                } else {
                    "Root (`su`) not granted on this device \u00b7 Showing standard readable directories only"
                }
                statusTv.setTextColor(if (ok) 0xFF34C759.toInt() else 0xFFFF9500.toInt())
                loadDir(curDir)
            }
        }.start()
    }

    private fun q(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

    private fun execShell(cmd: String): Pair<Int, String> = try {
        val pb = if (hasRoot) ProcessBuilder("su", "-c", cmd) else ProcessBuilder("sh", "-c", cmd)
        pb.redirectErrorStream(true)
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        val code = p.waitFor()
        code to out
    } catch (e: Exception) {
        -1 to (e.message ?: "exec failed")
    }

    private fun loadDir(dir: String) {
        val norm = if (dir.isBlank()) "/" else if (dir.length > 1) dir.trimEnd('/') else "/"
        curDir = norm
        pathTv.text = norm
        Thread {
            val (_, out) = execShell("ls -laL ${q(norm)} 2>/dev/null || ls -la ${q(norm)}")
            val parsed = parseLs(norm, out)
            runOnUiThread {
                entries = parsed
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private fun parseLs(dir: String, out: String): List<RootEntry> {
        val list = mutableListOf<RootEntry>()
        val lsRegex = Regex("^([dlcbps-][rwxstST-]{9}[+@.]?)\\s+\\d*\\s*\\S+\\s+\\S+\\s+(?:(\\d+(?:,\\s*\\d+)?)\\s+)?(?:\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}|[A-Za-z]{3}\\s+\\d+\\s+[\\d:]+)\\s+(.+)$")
        for (raw in out.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("total ")) continue
            val m = lsRegex.find(line)
            if (m != null) {
                val perms = m.groupValues[1]
                val sizeVal = m.groupValues[2].trim()
                val tail = m.groupValues[3].trim()
                val isLink = perms.startsWith("l")
                val name = if (isLink && " -> " in tail) tail.substringBefore(" -> ") else tail
                val target = if (isLink && " -> " in tail) tail.substringAfter(" -> ") else ""
                if (name == "." || name == "..") continue
                val isDir = perms.startsWith("d") || (isLink && target.isNotEmpty() && !target.contains("."))
                val full = if (dir == "/") "/$name" else "$dir/$name"
                val sz = sizeVal.toLongOrNull()?.let { U.size(it) } ?: sizeVal
                list.add(RootEntry(name, full, perms, isDir, isLink, if (isDir) "DIR" else sz, target))
            }
        }
        return list.sortedWith(compareBy<RootEntry> { !it.isDir }.thenBy { it.name.lowercase() })
    }

    private fun goUp() {
        if (curDir == "/") return
        val parent = curDir.substringBeforeLast('/', "").ifBlank { "/" }
        loadDir(parent)
    }

    private fun onEntryTap(e: RootEntry) {
        if (e.isDir) {
            loadDir(e.fullPath)
            return
        }
        entryMenu(e)
    }

    private fun entryMenu(e: RootEntry) {
        val opts = if (e.isDir) {
            arrayOf("Open", "Permissions (chmod)", "Rename", "Delete")
        } else {
            arrayOf("View as Text", "Copy to Downloads", "Permissions (chmod)", "Rename", "Delete")
        }
        AlertDialog.Builder(this)
            .setTitle("${e.name} (${e.perms})")
            .setItems(opts) { _, idx ->
                if (e.isDir) {
                    when (idx) {
                        0 -> loadDir(e.fullPath)
                        1 -> chmodDialog(e)
                        2 -> renameDialog(e)
                        3 -> deleteDialog(e)
                    }
                } else {
                    when (idx) {
                        0 -> viewAsText(e)
                        1 -> copyToDownloads(e)
                        2 -> chmodDialog(e)
                        3 -> renameDialog(e)
                        4 -> deleteDialog(e)
                    }
                }
            }
            .show()
    }

    private fun viewAsText(e: RootEntry) {
        Thread {
            val (code, content) = execShell("head -c 65536 ${q(e.fullPath)}")
            runOnUiThread {
                if (code != 0 && content.isBlank()) {
                    toast("Unable to read ${e.name}")
                } else {
                    val tv = TextView(this).apply {
                        text = content.ifEmpty { "(empty file)" }
                        textSize = 12f
                        typeface = Typeface.MONOSPACE
                        setTextIsSelectable(true)
                        setPadding(U.dp(this@RootExplorerActivity, 14), U.dp(this@RootExplorerActivity, 10), U.dp(this@RootExplorerActivity, 14), U.dp(this@RootExplorerActivity, 10))
                    }
                    val sv = android.widget.ScrollView(this).apply { addView(tv) }
                    AlertDialog.Builder(this).setTitle(e.fullPath).setView(sv).setPositiveButton("Close", null).show()
                }
            }
        }.start()
    }

    private fun copyToDownloads(e: RootEntry) {
        val dl = File(Environment.getExternalStorageDirectory(), "Download/RootExports").apply { mkdirs() }
        val dest = FileOps.unique(dl, e.name)
        Thread {
            val (code, out) = execShell("cp ${q(e.fullPath)} ${q(dest.path)} && chmod 644 ${q(dest.path)}")
            runOnUiThread {
                if (code == 0 && dest.exists()) {
                    toast("Copied to ${dest.path}")
                } else {
                    toast("Copy failed: $out")
                }
            }
        }.start()
    }

    private fun chmodDialog(e: RootEntry) {
        val et = EditText(this).apply { hint = "e.g. 644 or 755"; setText("644") }
        AlertDialog.Builder(this)
            .setTitle("chmod ${e.name}")
            .setView(et)
            .setPositiveButton("Apply") { _, _ ->
                val mode = et.text.toString().trim()
                if (!mode.matches(Regex("[0-7]{3,4}"))) {
                    toast("Enter octal permissions like 644 or 755")
                    return@setPositiveButton
                }
                Thread {
                    val (code, out) = execShell("chmod $mode ${q(e.fullPath)}")
                    runOnUiThread {
                        toast(if (code == 0) "chmod $mode applied" else "Failed: $out")
                        loadDir(curDir)
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renameDialog(e: RootEntry) {
        val et = EditText(this).apply { setText(e.name) }
        AlertDialog.Builder(this)
            .setTitle("Rename")
            .setView(et)
            .setPositiveButton("Rename") { _, _ ->
                val nn = et.text.toString().trim()
                if (nn.isEmpty() || '/' in nn) return@setPositiveButton
                val dest = if (curDir == "/") "/$nn" else "$curDir/$nn"
                Thread {
                    val (code, out) = execShell("mv ${q(e.fullPath)} ${q(dest)}")
                    runOnUiThread {
                        toast(if (code == 0) "Renamed" else "Failed: $out")
                        loadDir(curDir)
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deleteDialog(e: RootEntry) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${e.name}?")
            .setMessage("Root delete cannot be undone: ${e.fullPath}")
            .setPositiveButton("Delete") { _, _ ->
                Thread {
                    val (code, out) = execShell("rm -rf ${q(e.fullPath)}")
                    runOnUiThread {
                        toast(if (code == 0) "Deleted" else "Failed: $out")
                        loadDir(curDir)
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun remountDialog() {
        if (!hasRoot) {
            toast("Root (`su`) is required to remount partitions")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Mount Partition")
            .setItems(arrayOf("Remount /system Read-Write (rw)", "Remount /system Read-Only (ro)", "Remount /vendor Read-Write (rw)")) { _, w ->
                val cmd = when (w) {
                    0 -> "mount -o rw,remount /system || mount -o rw,remount /"
                    1 -> "mount -o ro,remount /system || mount -o ro,remount /"
                    else -> "mount -o rw,remount /vendor"
                }
                Thread {
                    val (code, out) = execShell(cmd)
                    runOnUiThread {
                        toast(if (code == 0) "Remount succeeded" else "Remount failed: $out")
                    }
                }.start()
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (curDir != "/") {
            goUp()
        } else {
            super.onBackPressed()
        }
    }

    private inner class RootAdapter : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(p: Int) = entries[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
            val t = Th.cur
            val e = entries[p]
            val row = (cv as? LinearLayout) ?: LinearLayout(this@RootExplorerActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(context, 14), U.fDp(context, 10, 5), U.dp(context, 14), U.fDp(context, 10, 5))
                val rSz = U.fDp(context, 24, 15)
                addView(Icons.view(context, "folder", U.fRaw(22, 14), t.accent), LinearLayout.LayoutParams(rSz, rSz).apply { rightMargin = U.fDp(context, 12, 8) })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(U.text(context, "", 14.5f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
                    addView(U.text(context, "", 11.5f, t.sub))
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            val ic = row.getChildAt(0) as Icons.IconView
            val col = row.getChildAt(1) as LinearLayout
            val title = col.getChildAt(0) as TextView
            val sub = col.getChildAt(1) as TextView
            ic.set(if (e.isDir) "folder" else "doc")
            ic.tint = if (e.isDir) t.accent else t.sub
            title.text = if (e.isLink && e.linkTarget.isNotEmpty()) "${e.name} -> ${e.linkTarget}" else e.name
            sub.text = "${e.perms} · ${e.sizeStr}"
            return row
        }
    }
}
