package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.widget.*
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * Browser for USB drives that Android only exposes through the folder picker (Storage Access Framework).
 * Browse, open, copy to / from the phone, rename, delete, new folder.
 */
class SafBrowserActivity : BaseActivity() {
    private companion object { const val REQ = 51 }

    private var volName = "USB drive"
    private var uuid: String? = null
    private var key = ""
    private var tree: Uri? = null
    private val stack = ArrayList<Pair<String, String>>()     // docId, display name
    private val items = mutableListOf<SafItem>()
    private val rows = mutableListOf<Pair<String, String>>()
    private lateinit var adapter: Rows
    private lateinit var holder: FrameLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        volName = intent.getStringExtra("name") ?: "USB drive"
        uuid = intent.getStringExtra("uuid")
        key = intent.getStringExtra("key") ?: uuid ?: volName
        val root = newRoot(volName, listOf("\ud83d\udccb" to { pasteFromPhone() }, "\uff0b" to { addSafMenu() }))
        holder = FrameLayout(this)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        addMini(root)
        setContentView(root)
        adapter = Rows(this, rows)
        start()
    }

    private fun start() {
        val t = Saf.grantedTree(this, key)
        if (t == null) { showGrant(); return }
        tree = t
        stack.clear(); stack.add(Saf.rootDocId(t) to volName)
        showList(); load()
    }

    private fun showGrant() {
        val t = Th.cur
        holder.removeAllViews()
        holder.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(U.dp(context, 28), U.dp(context, 20), U.dp(context, 28), U.dp(context, 20))
            addView(U.text(context, "\ud83d\udd0c", 56f).apply { gravity = Gravity.CENTER })
            addView(U.text(context, "Allow access to $volName", 20f).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 8), 0, U.dp(context, 8)) })
            addView(U.text(context, "Android doesn't let apps read this drive directly. Tap the button, pick the drive on the next screen and tap \u201cUse this folder\u201d, then \u201cAllow\u201d. You only need to do this once.", 14f, t.sub).apply { gravity = Gravity.CENTER })
            addView(U.button(context, "Grant access") { startActivityForResult(Saf.requestIntent(this@SafBrowserActivity, uuid), REQ) },
                LinearLayout.LayoutParams(U.dp(context, 240), -2).apply { topMargin = U.dp(context, 20) })
        }, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != REQ) return
        val uri = data?.data
        if (res == RESULT_OK && uri != null) { Saf.saveTree(this, key, uri); start() } else toast("Access not granted")
    }

    private fun showList() {
        holder.removeAllViews()
        holder.addView(ListView(this).apply {
            divider = null; adapter = this@SafBrowserActivity.adapter
            setOnItemClickListener { _, _, i, _ -> click(items[i]) }
            setOnItemLongClickListener { _, _, i, _ -> menu(items[i]); true }
        }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun load() {
        val t = tree ?: return
        val cur = stack.last().first
        barTitle?.text = stack.joinToString(" / ") { it.second }
        Thread {
            val r = runCatching { Saf.children(this, t, cur) }
            runOnUiThread {
                if (r.isFailure) { toast("Can't read the drive. Is it still connected?"); return@runOnUiThread }
                val list = r.getOrThrow().sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
                val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
                items.clear(); items.addAll(list); rows.clear()
                list.forEach { rows.add((if (it.dir) "\ud83d\udcc1  " else U.icon(it.name, false) + "  ") + it.name to
                    ((if (it.dir) "" else U.size(it.size) + "  \u00b7  ") + (if (it.mtime > 0) fmt.format(Date(it.mtime)) else ""))) }
                adapter.notifyDataSetChanged()
                if (list.isEmpty()) toast("Empty folder")
            }
        }.start()
    }

    override fun onBackPressed() { if (stack.size > 1) { stack.removeAt(stack.size - 1); load() } else super.onBackPressed() }

    private fun click(it: SafItem) {
        if (it.dir) { stack.add(it.docId to it.name); load(); return }
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(it.uri, it.mime.ifEmpty { "*/*" })
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        }.onFailure { toast("No app can open this file. Try \u201cCopy to phone\u201d.") }
    }

    private fun menu(it: SafItem) {
        val opts = arrayOf("Copy to phone", "Move to phone", "Rename", "Delete")
        AlertDialog.Builder(this).setTitle(it.name).setItems(opts) { _, w ->
            when (w) { 0 -> copyToPhone(it, false); 1 -> copyToPhone(it, true); 2 -> rename(it); 3 -> delete(it) }
        }.show()
    }

    /** Runs [work] with the speed-meter dialog and the background notification. */
    private fun withProgress(title: String, total: Long, work: (Transfer) -> Boolean, done: (Boolean, String) -> Unit) {
        val t = Transfer(this, title, total); t.show()
        Thread {
            val ok = runCatching { work(t) }.getOrDefault(false)
            val msg = t.finish()
            runOnUiThread { done(ok && !t.cancelled, msg) }
        }.start()
    }

    private fun copyToPhone(it: SafItem, move: Boolean = false) {
        val t = tree ?: return
        val dest = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), volName.replace('/', '_')).apply { mkdirs() }
        Thread {
            val total = runCatching { Saf.sizeOf(this, t, it) }.getOrDefault(it.size)
            runOnUiThread {
                val target = FileOps.unique(dest, it.name)
                withProgress(if (move) "Moving to phone\u2026" else "Copying to phone\u2026", total, { tr ->
                    val ok = Saf.copyOut(this, t, it, target, tr)
                    if (ok && move) Saf.delete(this, it)
                    ok
                }) { ok, msg ->
                    toast(if (ok) "${if (move) "Moved" else "Copied"} to Download/${dest.name} \u00b7 $msg" else "Transfer failed or cancelled")
                    if (move) load()
                }
            }
        }.start()
    }

    private fun pasteFromPhone() {
        val t = tree ?: return
        if (Clip.items.isEmpty()) return toast("First select files in the file list and tap Copy, then come back and tap \ud83d\udccb")
        val files = Clip.items.map { File(it) }.filter { it.exists() }
        if (files.isEmpty()) return toast("Those files no longer exist")
        val move = Clip.move
        val parent = stack.last().first
        Thread {
            val total = files.sumOf { FileOps.sizeOf(it) }
            runOnUiThread {
                withProgress(if (move) "Moving to drive\u2026" else "Copying to drive\u2026", total, { tr ->
                    var all = true
                    for (f in files) { if (tr.cancelled) { all = false; break }; if (!Saf.copyIn(this, t, parent, f, tr)) { all = false; break } }
                    if (all && move) files.forEach { it.deleteRecursively() }
                    all
                }) { ok, msg ->
                    if (ok && move) Clip.items = emptyList()
                    toast(if (ok) "Done \u00b7 $msg" else "Copy failed or cancelled"); load()
                }
            }
        }.start()
    }

    private fun addSafMenu() {
        AlertDialog.Builder(this).setTitle("Add").setItems(arrayOf("New folder", "New file", "Paste from phone")) { _, w ->
            when (w) { 0 -> newFolder(); 1 -> newFile(); else -> pasteFromPhone() }
        }.show()
    }

    private fun newFile() {
        val t = tree ?: return
        val et = EditText(this).apply { hint = "File name (e.g. notes.txt)" }
        AlertDialog.Builder(this).setTitle("New file").setView(et).setPositiveButton("Create") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton
            Thread { val ok = Saf.newFile(this, t, stack.last().first, n); runOnUiThread { if (!ok) toast("Couldn't create file"); load() } }.start()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun newFolder() {
        val t = tree ?: return
        val et = EditText(this).apply { hint = "Folder name" }
        AlertDialog.Builder(this).setTitle("New folder").setView(et).setPositiveButton("Create") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton
            Thread { val ok = Saf.newFolder(this, t, stack.last().first, n); runOnUiThread { if (!ok) toast("Couldn't create folder"); load() } }.start()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun rename(it: SafItem) {
        val et = EditText(this).apply { setText(it.name) }
        AlertDialog.Builder(this).setTitle("Rename").setView(et).setPositiveButton("OK") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton
            Thread { val ok = Saf.rename(this, it, n); runOnUiThread { if (!ok) toast("Rename failed"); load() } }.start()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun delete(it: SafItem) {
        AlertDialog.Builder(this).setMessage("Delete ${it.name} permanently? Items on a USB drive skip the Recycle Bin.")
            .setPositiveButton("Delete") { _, _ ->
                Thread { val ok = Saf.delete(this, it); runOnUiThread { if (!ok) toast("Delete failed"); load() } }.start()
            }.setNegativeButton("Cancel", null).show()
    }
}
