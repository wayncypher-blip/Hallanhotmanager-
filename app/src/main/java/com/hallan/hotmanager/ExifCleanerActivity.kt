package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File

class ExifCleanerActivity : BaseActivity() {
    private data class PhotoMeta(
        val file: File,
        val tagsFound: List<String>,
        var selected: Boolean = true
    )

    private val items = mutableListOf<PhotoMeta>()
    private lateinit var summaryTv: TextView
    private lateinit var listView: ListView
    private lateinit var adapter: PhotoAdapter
    private var scanning = false

    private val sensitiveTags = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT
    )

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot(
            "EXIF Metadata Cleaner",
            listOf("plus" to { pickPhoto() }, "refresh" to { scanPhotos() })
        )

        summaryTv = U.text(this, "Scanning photos for GPS & device EXIF tags\u2026", 13f, t.sub).apply {
            setPadding(U.dp(this@ExifCleanerActivity, 14), U.dp(this@ExifCleanerActivity, 8), U.dp(this@ExifCleanerActivity, 14), U.dp(this@ExifCleanerActivity, 8))
        }
        root.addView(summaryTv)

        adapter = PhotoAdapter()
        listView = ListView(this).apply {
            divider = null
            adapter = this@ExifCleanerActivity.adapter
            setOnItemClickListener { _, _, pos, _ ->
                items[pos].selected = !items[pos].selected
                adapter.notifyDataSetChanged()
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                showInspectDialog(items[pos])
                true
            }
        }
        root.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(t.surface)
            setPadding(U.dp(this@ExifCleanerActivity, 12), U.dp(this@ExifCleanerActivity, 10), U.dp(this@ExifCleanerActivity, 12), U.dp(this@ExifCleanerActivity, 10))
        }
        val selBtn = U.text(this, "Toggle All", 13f, t.accent).apply {
            typeface = Fonts.face(Typeface.BOLD)
            background = U.round(this@ExifCleanerActivity, (t.accent and 0xFFFFFF) or 0x22000000, 12)
            setPadding(U.dp(this@ExifCleanerActivity, 14), U.dp(this@ExifCleanerActivity, 10), U.dp(this@ExifCleanerActivity, 14), U.dp(this@ExifCleanerActivity, 10))
            setOnClickListener {
                val allSel = items.all { it.selected }
                items.forEach { it.selected = !allSel }
                adapter.notifyDataSetChanged()
            }
        }
        val cleanBtn = U.text(this, "Strip EXIF Metadata", 13.5f, Color.WHITE).apply {
            typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER
            background = U.round(this@ExifCleanerActivity, t.accent, 12)
            setPadding(U.dp(this@ExifCleanerActivity, 16), U.dp(this@ExifCleanerActivity, 10), U.dp(this@ExifCleanerActivity, 16), U.dp(this@ExifCleanerActivity, 10))
            setOnClickListener { confirmClean() }
        }
        bar.addView(selBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@ExifCleanerActivity, 10) })
        bar.addView(cleanBtn, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        setContentView(root)
        scanPhotos()
    }

    private fun pickPhoto() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(i, "Pick image"), 7601)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7601 || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Clean_EXIF").apply { mkdirs() }
        val name = "cleaned_" + System.currentTimeMillis() + ".jpg"
        val dest = File(outDir, name)
        Thread {
            try {
                contentResolver.openInputStream(uri)?.use { inp ->
                    dest.outputStream().use { out -> inp.copyTo(out, 64 * 1024) }
                }
                val ok = stripFile(dest)
                MediaScannerConnection.scanFile(this, arrayOf(dest.path), null, null)
                runOnUiThread {
                    toast(if (ok) "Saved clean copy to ${dest.path}" else "Could not strip image EXIF")
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Failed: ${e.message}") }
            }
        }.start()
    }

    private fun scanPhotos() {
        if (scanning) return
        scanning = true
        summaryTv.text = "Scanning photos for GPS & device EXIF tags\u2026"
        Thread {
            val found = mutableListOf<PhotoMeta>()
            val all = Scan.media(this, 1)
            for (item in all.take(300)) {
                val f = File(item.path)
                val ext = f.extension.lowercase()
                if (!f.exists() || ext !in setOf("jpg", "jpeg", "webp")) continue
                val badges = inspectTags(f)
                if (badges.isNotEmpty()) {
                    found.add(PhotoMeta(f, badges, selected = true))
                }
            }
            runOnUiThread {
                scanning = false
                items.clear()
                items.addAll(found)
                adapter.notifyDataSetChanged()
                summaryTv.text = if (found.isEmpty()) {
                    "All scanned photos have no identifying GPS/camera EXIF metadata."
                } else {
                    "${found.size} photo(s) contain GPS, camera, software, or date metadata."
                }
            }
        }.start()
    }

    private fun inspectTags(f: File): List<String> = runCatching {
        val ex = ExifInterface(f.path)
        val badges = mutableListOf<String>()
        if (!ex.getAttribute(ExifInterface.TAG_GPS_LATITUDE).isNullOrBlank()) badges.add("GPS")
        if (!ex.getAttribute(ExifInterface.TAG_MAKE).isNullOrBlank() || !ex.getAttribute(ExifInterface.TAG_MODEL).isNullOrBlank()) badges.add("Camera")
        if (!ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).isNullOrBlank() || !ex.getAttribute(ExifInterface.TAG_DATETIME).isNullOrBlank()) badges.add("Date")
        if (!ex.getAttribute(ExifInterface.TAG_SOFTWARE).isNullOrBlank()) badges.add("Software")
        badges
    }.getOrDefault(emptyList())

    private fun showInspectDialog(pm: PhotoMeta) {
        val lines = runCatching {
            val ex = ExifInterface(pm.file.path)
            sensitiveTags.mapNotNull { tag ->
                val v = ex.getAttribute(tag)
                if (v.isNullOrBlank()) null else "$tag: $v"
            }
        }.getOrDefault(emptyList())
        AlertDialog.Builder(this)
            .setTitle(pm.file.name)
            .setMessage(if (lines.isEmpty()) "No EXIF tags detected" else lines.joinToString("\n"))
            .setPositiveButton("Close", null)
            .show()
    }

    private fun confirmClean() {
        val targets = items.filter { it.selected }
        if (targets.isEmpty()) {
            toast("Select at least one photo")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Strip EXIF Metadata")
            .setMessage("Remove GPS, camera model, serial, software & timestamps from ${targets.size} selected photo(s)?")
            .setPositiveButton("Clean In-Place") { _, _ -> runBatch(targets, copyOnly = false) }
            .setNeutralButton("Save Clean Copies") { _, _ -> runBatch(targets, copyOnly = true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runBatch(targets: List<PhotoMeta>, copyOnly: Boolean) {
        val dlg = Transfer(this, "Cleaning EXIF\u2026", targets.size.toLong()).apply { show() }
        Thread {
            var okCount = 0
            val scannedPaths = mutableListOf<String>()
            val outDir = if (copyOnly) {
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Clean_EXIF").apply { mkdirs() }
            } else null

            for (pm in targets) {
                val dest = if (copyOnly) {
                    val d = FileOps.unique(outDir!!, pm.file.name)
                    pm.file.copyTo(d, overwrite = true)
                    d
                } else {
                    pm.file
                }
                if (stripFile(dest)) {
                    okCount++
                    scannedPaths.add(dest.path)
                }
                dlg.step(1L, pm.file.name)
            }
            if (scannedPaths.isNotEmpty()) {
                MediaScannerConnection.scanFile(this, scannedPaths.toTypedArray(), null, null)
                Scan.invalidate()
            }
            runOnUiThread {
                dlg.finish()
                toast("Cleaned EXIF on $okCount/${targets.size} photo(s)")
                scanPhotos()
            }
        }.start()
    }

    private fun stripFile(f: File): Boolean = runCatching {
        val ex = ExifInterface(f.path)
        val orient = ex.getAttribute(ExifInterface.TAG_ORIENTATION)
        for (tag in sensitiveTags) {
            ex.setAttribute(tag, null)
        }
        if (!orient.isNullOrBlank()) {
            ex.setAttribute(ExifInterface.TAG_ORIENTATION, orient)
        }
        ex.saveAttributes()
        true
    }.getOrDefault(false)

    private inner class PhotoAdapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
            val t = Th.cur
            val item = items[p]
            val row = (cv as? LinearLayout) ?: LinearLayout(this@ExifCleanerActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(context, 14), U.dp(context, 10), U.dp(context, 14), U.dp(context, 10))
                addView(CheckBox(context).apply { isClickable = false; isFocusable = false })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(U.dp(context, 10), 0, 0, 0)
                    addView(U.text(context, "", 14.5f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
                    addView(U.text(context, "", 11.5f, t.sub))
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            val cb = row.getChildAt(0) as CheckBox
            val col = row.getChildAt(1) as LinearLayout
            val title = col.getChildAt(0) as TextView
            val sub = col.getChildAt(1) as TextView
            cb.isChecked = item.selected
            title.text = item.file.name
            sub.text = "Found: ${item.tagsFound.joinToString(" · ")} · ${U.size(item.file.length())}"
            return row
        }
    }
}
