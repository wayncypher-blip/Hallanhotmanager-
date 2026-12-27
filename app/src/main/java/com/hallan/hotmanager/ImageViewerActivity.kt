package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Full-screen photo viewer: swipe between photos, pinch / double-tap zoom, rotate, info, share, delete, slideshow. */
class ImageViewerActivity : BaseActivity() {
    private lateinit var pager: SlidePager
    private val iv: ZoomImageView get() = pager.slots[1]
    private var rotSlot: ZoomImageView? = null
    // Decoded full-size photos, kept so swiping back and forth is instant; neighbours are decoded ahead of time.
    private val full = object : android.util.LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
    private val maxSide: Int by lazy { maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels).times(3).div(2).coerceIn(1600, 2600) }
    private lateinit var top: LinearLayout
    private lateinit var bottom: LinearLayout
    private lateinit var tvTitle: TextView
    private val list = mutableListOf<String>()
    private var idx = 0
    private var rot = 0
    private var slide = false
    private var vault = false
    private var bars = true
    private val h = Handler(Looper.getMainLooper())
    private val slideTask = object : Runnable {
        override fun run() { if (slide) { go(1, wrap = true); h.postDelayed(this, 3000) } }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        list.addAll(intent.getStringArrayListExtra("list") ?: arrayListOf())
        idx = intent.getIntExtra("index", 0).coerceIn(0, maxOf(list.size - 1, 0))
        if (list.isEmpty()) return finish()
        vault = intent.getBooleanExtra("vault", false)
        if (vault) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        window.statusBarColor = Color.BLACK; window.navigationBarColor = Color.BLACK
        // The photo sits between the status bar and the navigation bar, which stay visible.
        WindowCompat.setDecorFitsSystemWindows(window, true)
        WindowCompat.getInsetsController(window, window.decorView).let { it.isAppearanceLightStatusBars = false; it.isAppearanceLightNavigationBars = false }

        pager = SlidePager(this).apply {
            setBackgroundColor(Color.BLACK)
            onSingleTap = { toggleBars() }
            canMove = { d -> idx + d in list.indices }
            onChanged = { d ->
                rotSlot?.tag = null; rotSlot = null     // a rotated view must not be reused for that photo later
                idx += d; rot = 0; bindAll()
            }
        }
        // Header: back button + title on a soft dark gradient so it stays readable over any photo.
        tvTitle = TextView(this).apply {
            textSize = 18f; setTextColor(Color.WHITE); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = Fonts.face(android.graphics.Typeface.BOLD)
        }
        top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
            setPadding(U.dp(context, 8), U.dp(context, 8), U.dp(context, 16), U.dp(context, 24))
            addView(U.iconButton(context, "back", "Back") { finish() }, LinearLayout.LayoutParams(U.dp(context, 42), U.dp(context, 42)).apply { rightMargin = U.dp(context, 10) })
            addView(tvTitle, LinearLayout.LayoutParams(0, -2, 1f))
        }

        // Footer: clearly labelled actions, always reachable above the system navigation bar.
        fun action(icon: String, label: String, fn: () -> Unit): Pair<View, Pair<Icons.IconView, TextView>> {
            val iv = Icons.IconView(this, icon, Color.WHITE)
            val tv = TextView(this).apply { text = label; textSize = 11f; setTextColor(0xFFE6E6E6.toInt()); gravity = Gravity.CENTER; typeface = Fonts.face(android.graphics.Typeface.NORMAL) }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(0, U.dp(context, 8), 0, U.dp(context, 8))
                background = U.ripple(context, null, 0x44FFFFFF)
                addView(iv, LinearLayout.LayoutParams(U.dp(context, 26), U.dp(context, 26)))
                addView(tv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = U.dp(context, 3) })
                setOnClickListener { fn() }; Anim.press(this, 0.88f)
            }
            return col to (iv to tv)
        }
        val cells = mutableListOf<View>()
        if (!vault) cells.add(action("share", "Share") { share() }.first)
        cells.add(action("rotate", "Rotate") { rotate() }.first)
        cells.add(action("trash", "Delete") { delete() }.first)
        cells.add(action("info", "Info") { info() }.first)
        cells.add(action("more", "More") { more() }.first)
        bottom = LinearLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0xDD000000.toInt()))
            setPadding(U.dp(context, 8), U.dp(context, 22), U.dp(context, 8), U.dp(context, 6))
            cells.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(pager, FrameLayout.LayoutParams(-1, -1))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        // The photo goes edge to edge, so push the header and footer clear of the status and navigation bars.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            top.setPadding(U.dp(this, 8), U.dp(this, 8), U.dp(this, 16), U.dp(this, 24))
            bottom.setPadding(U.dp(this, 8), U.dp(this, 22), U.dp(this, 8), U.dp(this, 6))
            insets
        }
        setContentView(root)
        bindAll()
    }

    private fun updateTitle() {
        val path = list[idx]
        val head = "${idx + 1} of ${list.size}"
        val name = if (vault) Vault.nameOf(this, path) else File(path).name
        tvTitle.text = android.text.SpannableString("$head\n$name").apply {
            setSpan(android.text.style.RelativeSizeSpan(0.78f), head.length + 1, length, 0)
            setSpan(android.text.style.ForegroundColorSpan(0xB3FFFFFF.toInt()), head.length + 1, length, 0)
        }
    }

    /** Fills the previous / current / next pages. Pages that already show the right photo are left alone. */
    private fun bindAll() {
        if (list.isEmpty()) return
        updateTitle()
        bindSlot(1, idx); bindSlot(0, idx - 1); bindSlot(2, idx + 1)
        prefetch(idx + 2); prefetch(idx - 2)
    }

    private fun bindSlot(slot: Int, i: Int) {
        val v = pager.slots[slot]
        if (i !in list.indices) { v.tag = null; v.setBitmap(null); return }
        val path = list[i]
        if (v.tag == path) return
        v.tag = path
        full.get(path)?.let { v.setBitmap(it); return }
        v.setBitmap(null)
        // The grid's cached thumbnail appears straight away, then the sharp photo replaces it.
        if (!vault) Thumbs.load(path, 640, { v.tag == path && full.get(path) == null }) { b -> if (v.tag == path && full.get(path) == null) v.setBitmap(b) }
        pool.execute {
            if (v.tag != path) return@execute
            val bm = Thumbs.full(path, maxSide)
            if (bm == null) { runOnUiThread { if (v.tag == path && slot == 1) toast("Can't open this image") }; return@execute }
            full.put(path, bm)
            runOnUiThread { if (v.tag == path) v.setBitmap(bm) }
        }
    }

    private fun prefetch(i: Int) {
        if (i !in list.indices) return
        val path = list[i]
        if (full.get(path) != null) return
        pool.execute { if (full.get(path) == null) Thumbs.full(path, maxSide)?.let { full.put(path, it) } }
    }

    private fun go(d: Int, wrap: Boolean = false) {
        val n = idx + d
        if (n !in list.indices) {
            if (wrap) { idx = (n + list.size) % list.size; rot = 0; bindAll(); return }
            return toast(if (d > 0) "Last photo" else "First photo")
        }
        pager.animateTo(d)
    }

    private fun toggleBars() {
        bars = !bars
        for (x in listOf(top, bottom)) {
            x.animate().cancel()
            if (bars) { x.visibility = View.VISIBLE; x.animate().alpha(1f).setDuration(180).start() }
            else x.animate().alpha(0f).setDuration(180).withEndAction { x.visibility = View.GONE }.start()
        }
    }

    private fun toggleSlide() {
        slide = !slide
        h.removeCallbacks(slideTask)
        toast(if (slide) "Slideshow started. Tap the photo to see the buttons." else "Slideshow stopped")
        if (slide) { h.postDelayed(slideTask, 3000); if (bars) toggleBars() }
    }

    private fun rotate() { val b = full.get(list[idx]) ?: return; rot = (rot + 90) % 360; rotSlot = iv; iv.setBitmap(Thumbs.rotate(b, rot)) }

    private fun info() {
        val f = File(list[idx])
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        AlertDialog.Builder(this).setTitle(if (vault) Vault.nameOf(this, f.path) else f.name).setMessage(
            "Size: ${U.size(f.length())}\nResolution: ${o.outWidth} \u00d7 ${o.outHeight}\n" +
            "Modified: ${DateFormat.getDateTimeInstance().format(Date(f.lastModified()))}\nPath: ${if (vault) "(hidden in vault)" else f.parent}"
        ).setPositiveButton("OK", null).show()
    }

    // ---------- More menu: slideshow, set as, open with, hide ----------
    private fun uriFor(path: String) = FileProvider.getUriForFile(this, "$packageName.provider", File(path))

    private fun more() {
        val rows = mutableListOf<Sheet.Row>()
        rows.add(Sheet.Row("play", if (slide) "Stop slideshow" else "Slideshow") { toggleSlide() })
        rows.add(Sheet.Row("wifi", "Send with MWC SHARE") {
            if (vault) Vault.share(this, Vault.entries(this).filter { it.file.path == list[idx] })
            else startActivity(Intent(this, ShareActivity::class.java).putExtra("paths", arrayOf(list[idx])))
        })
        if (!vault) {
            rows.add(Sheet.Row("wand", "Edit in MWeditor (Photo Editor)", 0xFF7C4DFF.toInt()) {
                startActivity(Intent(this, PhotoEditorActivity::class.java).putExtra("path", list[idx]))
            })
            rows.add(Sheet.Row("crop", "Crop photo") { startActivityForResult(Intent(this, CropActivity::class.java).putExtra("path", list[idx]), 77) })
            rows.add(Sheet.Row("image", "Set as\u2026") {
                runCatching {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_ATTACH_DATA).setDataAndType(uriFor(list[idx]), "image/*")
                        .putExtra("mimeType", "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Set as"))
                }.onFailure { toast("Nothing can set this photo") }
            })
            rows.add(Sheet.Row("send", "Open with\u2026") {
                runCatching {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(list[idx]), "image/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open with"))
                }.onFailure { toast("No app can open this photo") }
            })
            rows.add(Sheet.Row("baby", "Hide in BABY BOX", 0xFFFF8FC0.toInt()) { hideInBox() })
        }
        Sheet.show(this, null, rows)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 77 || res != RESULT_OK || data == null) return
        val np = data.getStringExtra("path") ?: return
        // Reopen the viewer on the new photo so the cropped version shows straight away.
        val l = ArrayList(list)
        var at = idx
        if (!data.getBooleanExtra("replaced", false)) { l.add(idx + 1, np); at = idx + 1 }
        startActivity(Intent(this, ImageViewerActivity::class.java).putStringArrayListExtra("list", l).putExtra("index", at))
        overridePendingTransition(0, 0)
        finish()
        overridePendingTransition(0, 0)
    }

    private fun hideInBox() {
        if (!Vault.isSetUp(this)) { toast("Set up BABY BOX first"); startActivity(Intent(this, VaultActivity::class.java)); return }
        val i = idx; val f = File(list[i])
        val t = Transfer(this, "Moving to BABY BOX\u2026", f.length()); t.show()
        Thread {
            val n = Vault.addAll(this, listOf(f), t)
            t.finish()
            runOnUiThread {
                if (n > 0) {
                    toast("Hidden in BABY BOX \ud83d\udc76")
                    list.removeAt(i)
                    if (list.isEmpty()) finish() else { idx = i.coerceAtMost(list.size - 1); rot = 0; bindAll() }
                } else toast("Couldn't move it")
            }
        }.start()
    }

    private fun share() {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", File(list[idx]))
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        }.onFailure { toast("Can't share this image") }
    }

    private fun deleteVault() {
        val path = list[idx]
        AlertDialog.Builder(this).setMessage("Permanently delete this item from the vault?").setPositiveButton("Delete") { _, _ ->
            Thread {
                Vault.delete(this, path)
                runOnUiThread { list.removeAt(idx); if (list.isEmpty()) finish() else { idx = idx.coerceAtMost(list.size - 1); rot = 0; bindAll() } }
            }.start()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun delete() {
        if (vault) return deleteVault()
        val path = list[idx]; val internal = Environment.getExternalStorageDirectory().path
        fun remove(toBin: Boolean) {
            // Update the screen immediately and do the file work in the background so delete feels instant.
            val i = idx
            list.removeAt(i)
            Thread { val f = File(path); if (toBin && path.startsWith(internal)) RecycleBin.trash(f) else f.delete() }.start()
            if (list.isEmpty()) finish() else { idx = i.coerceAtMost(list.size - 1); rot = 0; bindAll() }
        }
        val b = AlertDialog.Builder(this).setTitle("Delete this photo?")
        if (path.startsWith(internal)) b.setMessage("Move it to the Recycle Bin, or delete it permanently?")
            .setPositiveButton("Recycle Bin") { _, _ -> remove(true); toast("Moved to Recycle Bin") }
        else b.setMessage("This drive has no Recycle Bin, so it will be deleted permanently.")
        b.setNegativeButton("Delete permanently") { _, _ -> remove(false); toast("Deleted permanently") }.setNeutralButton("Cancel", null).show()
    }

    override fun onPause() { if (vault) Vault.lastLeave = System.currentTimeMillis(); super.onPause() }

    override fun onDestroy() { pool.shutdownNow(); full.evictAll(); super.onDestroy() }

    override fun onStop() { slide = false; h.removeCallbacks(slideTask); super.onStop() }
}
