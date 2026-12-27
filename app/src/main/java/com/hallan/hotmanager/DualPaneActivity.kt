package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File

/**
 * Dual-pane split file manager: side-by-side on tablets/landscape, stacked in portrait.
 * Tap a file to open, long-press to select, and copy or move directly to the opposite pane.
 */
class DualPaneActivity : BaseActivity() {
    private inner class Pane(val index: Int) {
        var dir: File = Environment.getExternalStorageDirectory()
        val items = mutableListOf<FileItem>()
        val selected = linkedSetOf<String>()
        lateinit var container: LinearLayout
        lateinit var header: LinearLayout
        lateinit var pathTv: TextView
        lateinit var listView: ListView
        lateinit var adapter: FileAdapter
    }

    private val panes = listOf(Pane(0), Pane(1))
    private var active = 0
    private lateinit var actionBar: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val initialA = intent.getStringExtra("left")?.let { File(it) }?.takeIf { it.isDirectory }
            ?: Environment.getExternalStorageDirectory()
        val initialB = intent.getStringExtra("right")?.let { File(it) }?.takeIf { it.isDirectory }
            ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory }
            ?: Environment.getExternalStorageDirectory()
        panes[0].dir = initialA
        panes[1].dir = initialB

        val root = newRoot(
            "Dual-Pane",
            listOf(
                "refresh" to { panes.forEach { loadPane(it) } },
                "plus" to { newFolder() }
            )
        )

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val split = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val t = Th.cur
        panes.forEachIndexed { idx, p ->
            split.addView(
                buildPane(p),
                if (landscape) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)
            )
            if (idx == 0) {
                split.addView(
                    View(this).apply { setBackgroundColor(t.accent) },
                    if (landscape) LinearLayout.LayoutParams(U.dp(this@DualPaneActivity, 2), -1)
                    else LinearLayout.LayoutParams(-1, U.dp(this@DualPaneActivity, 2))
                )
            }
        }
        root.addView(split, LinearLayout.LayoutParams(-1, 0, 1f))

        actionBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(t.surface)
            elevation = U.dp(context, 8).toFloat()
            setPadding(U.dp(context, 8), U.dp(context, 6), U.dp(context, 8), U.dp(context, 6))
        }
        root.addView(actionBar)
        setContentView(root)
        updateFocusStyles()
        updateActionBar()
        panes.forEach { loadPane(it) }
    }

    private fun buildPane(p: Pane): View {
        val t = Th.cur
        p.container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(t.bg)
        }
        p.header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 8), U.dp(context, 6))
            setOnClickListener { active = p.index; updateFocusStyles(); updateActionBar() }
        }
        val upBtn = TextView(this).apply {
            text = "↑ Up"; textSize = 12f; setTextColor(t.accent)
            typeface = Fonts.face(Typeface.BOLD)
            contentDescription = "Parent folder for pane ${p.index + 1}"
            setPadding(U.dp(context, 8), U.dp(context, 4), U.dp(context, 10), U.dp(context, 4))
            setOnClickListener {
                active = p.index
                p.dir.parentFile?.takeIf { it.canRead() }?.let { p.dir = it; p.selected.clear(); loadPane(p) }
                updateFocusStyles(); updateActionBar()
            }
        }
        p.pathTv = U.text(this, p.dir.path, 12f).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            typeface = Fonts.face(Typeface.BOLD)
        }
        p.header.addView(upBtn)
        p.header.addView(p.pathTv, LinearLayout.LayoutParams(0, -2, 1f))
        p.container.addView(p.header)

        p.adapter = FileAdapter(this, p.items, p.selected)
        p.listView = ListView(this).apply {
            divider = null
            adapter = p.adapter
            setOnItemClickListener { _, _, i, _ ->
                active = p.index
                val f = p.items.getOrNull(i) ?: return@setOnItemClickListener
                if (p.selected.isNotEmpty()) {
                    if (!p.selected.add(f.path)) p.selected.remove(f.path)
                    p.adapter.notifyDataSetChanged()
                } else if (f.dir) {
                    p.dir = File(f.path); loadPane(p)
                } else {
                    Opener.open(this@DualPaneActivity, f.path, p.items.filter { !it.dir }.map { it.path }) { loadPane(p) }
                }
                updateFocusStyles(); updateActionBar()
            }
            setOnItemLongClickListener { _, _, i, _ ->
                active = p.index
                val f = p.items.getOrNull(i) ?: return@setOnItemLongClickListener true
                if (!p.selected.add(f.path)) p.selected.remove(f.path)
                p.adapter.notifyDataSetChanged()
                updateFocusStyles(); updateActionBar()
                true
            }
        }
        p.container.addView(p.listView, LinearLayout.LayoutParams(-1, 0, 1f))
        return p.container
    }

    private fun updateFocusStyles() {
        val t = Th.cur
        panes.forEach { p ->
            val isAct = p.index == active
            p.header.setBackgroundColor(if (isAct) (t.accent and 0xFFFFFF) or 0x26000000 else t.surface)
            p.pathTv.setTextColor(if (isAct) t.text else t.sub)
        }
    }

    private fun updateActionBar() {
        actionBar.removeAllViews()
        val src = panes[active]
        val dst = panes[1 - active]
        val n = src.selected.size
        fun btn(label: String, weight: Float = 1f, fn: () -> Unit) = actionBar.addView(
            TextView(this).apply {
                text = label; textSize = 12.5f; gravity = Gravity.CENTER
                setTextColor(if (n > 0) Color.WHITE else Th.cur.sub)
                typeface = Fonts.face(Typeface.BOLD)
                setPadding(U.dp(context, 8), U.dp(context, 9), U.dp(context, 8), U.dp(context, 9))
                background = U.round(context, if (n > 0) Th.cur.accent else Th.cur.bg, 10)
                setOnClickListener { fn() }
            },
            LinearLayout.LayoutParams(0, -2, weight).apply {
                leftMargin = U.dp(this@DualPaneActivity, 4); rightMargin = U.dp(this@DualPaneActivity, 4)
            }
        )
        if (n == 0) {
            actionBar.addView(
                U.text(this, "Long-press items in Pane ${active + 1} to Copy/Move → ${dst.dir.name.ifEmpty { "/" }}", 12f, Th.cur.sub).apply {
                    gravity = Gravity.CENTER
                    setPadding(U.dp(context, 6), U.dp(context, 6), U.dp(context, 6), U.dp(context, 6))
                },
                LinearLayout.LayoutParams(-1, -2)
            )
            return
        }
        btn("Copy ($n) →") { transfer(src, dst, move = false) }
        btn("Move ($n) →") { transfer(src, dst, move = true) }
        btn("Clear", 0.6f) { src.selected.clear(); src.adapter.notifyDataSetChanged(); updateActionBar() }
    }

    private fun transfer(src: Pane, dst: Pane, move: Boolean) {
        val files = src.selected.map { File(it) }
        if (files.isEmpty()) return
        src.selected.clear()
        src.adapter.notifyDataSetChanged()
        updateActionBar()
        FileOps.transfer(this, files, dst.dir, move) {
            loadPane(src); loadPane(dst)
        }
    }

    private fun newFolder() {
        val p = panes[active]
        val et = android.widget.EditText(this).apply { hint = "Folder name" }
        AlertDialog.Builder(this).setTitle("New folder in ${p.dir.name.ifEmpty { "/" }}").setView(et)
            .setPositiveButton("Create") { _, _ ->
                val n = et.text.toString().trim()
                if (n.isEmpty() || n.contains('/')) return@setPositiveButton
                if (File(p.dir, n).mkdirs()) loadPane(p) else toast("Could not create folder")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun loadPane(p: Pane) {
        val target = p.dir
        val showHidden = U.prefs(this).getBoolean("hidden", false)
        Thread {
            val raw = NativeBridge.listDir(target.path).mapNotNull { row ->
                val parts = row.split('\t')
                if (parts.size < 4) null
                else FileItem(parts[0], "${target.path}/${parts[0]}", parts[1] == "1", parts[2].toLongOrNull() ?: 0L, parts[3].toLongOrNull() ?: 0L)
            }
                .filter { showHidden || !it.name.startsWith(".") }
                .sortedWith(compareBy<FileItem> { !it.dir }.thenBy { it.name.lowercase() })
            runOnUiThread {
                if (p.dir.path != target.path) return@runOnUiThread
                p.pathTv.text = target.path
                p.items.clear(); p.items.addAll(raw)
                p.selected.retainAll(raw.map { it.path }.toSet())
                p.adapter.notifyDataSetChanged()
                updateActionBar()
            }
        }.start()
    }
}
