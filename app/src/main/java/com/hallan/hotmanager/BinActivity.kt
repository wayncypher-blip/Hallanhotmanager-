package com.hallan.hotmanager

import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ListView
import java.io.File
import java.text.DateFormat
import java.util.Date

class BinActivity : BaseActivity() {
    private val entries = mutableListOf<RecycleBin.Entry>()
    private val rows = mutableListOf<Pair<String, String>>()
    private lateinit var adapter: Rows

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = newRoot("Recycle Bin", listOf("\ud83d\uddd1" to { emptyBin() }))
        adapter = Rows(this, rows)
        root.addView(ListView(this).apply {
            divider = null; adapter = this@BinActivity.adapter
            setOnItemClickListener { _, _, i, _ -> actions(entries[i]) }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() = Thread {
        val list = RecycleBin.entries()
        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val r = list.map { File(it.orig).name to "${U.size(FileOps.sizeOf(File(RecycleBin.dir(), it.id)))} \u00b7 ${fmt.format(Date(it.time))} \u00b7 ${File(it.orig).parent}" }
        runOnUiThread {
            entries.clear(); entries.addAll(list); rows.clear(); rows.addAll(r); adapter.notifyDataSetChanged()
            barTitle?.text = if (list.isEmpty()) "Recycle Bin (empty)" else "Recycle Bin (${list.size})"
        }
    }.start()

    private fun actions(e: RecycleBin.Entry) = AlertDialog.Builder(this).setTitle(File(e.orig).name)
        .setItems(arrayOf("Restore", "Delete permanently")) { _, w ->
            Thread {
                if (w == 0) { if (!RecycleBin.restore(e)) runOnUiThread { toast("Restore failed") } } else RecycleBin.purge(e)
                runOnUiThread { load() }
            }.start()
        }.show()

    private fun emptyBin() = AlertDialog.Builder(this).setMessage("Permanently delete everything in the Recycle Bin?")
        .setPositiveButton("Empty") { _, _ -> Thread { RecycleBin.emptyAll(); runOnUiThread { load() } }.start() }
        .setNegativeButton("Cancel", null).show()
}
