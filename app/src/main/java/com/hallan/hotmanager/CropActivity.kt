package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/** A photo with a draggable crop frame. Drag inside to move it, drag the corners or edges to resize it. */
class CropView(c: Context) : View(c) {
    var bmp: Bitmap? = null
        set(v) { field = v; layoutImage(); invalidate() }
    /** Width / height the frame is locked to, or 0 for free. */
    var ratio = 0f
    var onBoxChange: ((Int, Int) -> Unit)? = null

    private val img = RectF()
    private val box = RectF()
    private var drag = 0
    private var lx = 0f; private var ly = 0f
    private val slop = U.dp(c, 36).toFloat()
    private val minSide = U.dp(c, 52).toFloat()
    private val dim = Paint().apply { color = 0xB3000000.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = U.dp(c, 2).toFloat() }
    private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88FFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = U.dp(c, 5).toFloat(); strokeCap = Paint.Cap.ROUND }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { layoutImage() }

    fun resetBox() {
        if (img.isEmpty) return
        val w = img.width(); val h = img.height()
        box.set(img.left + w * 0.06f, img.top + h * 0.06f, img.right - w * 0.06f, img.bottom - h * 0.06f)
        if (ratio > 0f) applyRatio(ratio) else notifyDims()
        invalidate()
    }

    private fun layoutImage() {
        val b = bmp ?: return
        val pad = U.dp(context, 16).toFloat()
        if (width <= 2 * pad || height <= 2 * pad || b.width <= 0 || b.height <= 0) return
        val s = minOf((width - 2 * pad) / b.width, (height - 2 * pad) / b.height).coerceAtLeast(0.001f)
        val w = b.width * s; val h = b.height * s
        img.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
        box.set(img.left + w * 0.06f, img.top + h * 0.06f, img.right - w * 0.06f, img.bottom - h * 0.06f)
        val effMin = minOf(minSide, w * 0.5f, h * 0.5f)
        if (box.width() < effMin || box.height() < effMin) box.set(img)
        if (ratio > 0f) applyRatio(ratio) else notifyDims()
    }

    fun applyRatio(r: Float) {
        ratio = r
        if (r > 0f && !img.isEmpty && img.width() > 0f && img.height() > 0f) {
            val cx = box.centerX(); val cy = box.centerY()
            var w = maxOf(box.width(), minOf(minSide, img.width()))
            var h = w / r
            if (h > img.height()) { h = img.height(); w = h * r }
            if (w > img.width()) { w = img.width(); h = w / r }
            box.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            shift(img.left - box.left, 0f); shift(img.right - box.right, 0f)
            shift(0f, img.top - box.top); shift(0f, img.bottom - box.bottom)
        }
        notifyDims()
        invalidate()
    }

    private fun shift(dx: Float, dy: Float) {
        if ((dx > 0f && box.left < img.left) || (dx < 0f && box.right > img.right)) box.offset(dx, 0f)
        if ((dy > 0f && box.top < img.top) || (dy < 0f && box.bottom > img.bottom)) box.offset(0f, dy)
        box.left = box.left.coerceIn(img.left, img.right)
        box.right = box.right.coerceIn(box.left, img.right)
        box.top = box.top.coerceIn(img.top, img.bottom)
        box.bottom = box.bottom.coerceIn(box.top, img.bottom)
    }

    private fun notifyDims() {
        val r = cropRect() ?: return
        onBoxChange?.invoke(r.width(), r.height())
    }

    /** The chosen area in the photo's own pixels. */
    fun cropRect(): android.graphics.Rect? {
        val b = bmp ?: return null
        if (b.width <= 0 || b.height <= 0 || img.width() <= 0f || img.height() <= 0f) return null
        val sx = b.width / img.width()
        val sy = b.height / img.height()
        val l = ((box.left - img.left) * sx).toInt().coerceIn(0, b.width - 1)
        val t = ((box.top - img.top) * sy).toInt().coerceIn(0, b.height - 1)
        val r = ((box.right - img.left) * sx).toInt().coerceIn(l + 1, b.width)
        val bt = ((box.bottom - img.top) * sy).toInt().coerceIn(t + 1, b.height)
        return android.graphics.Rect(l, t, r, bt)
    }

    override fun onDraw(cv: Canvas) {
        val b = bmp ?: return
        if (img.isEmpty || b.isRecycled) return
        cv.drawBitmap(b, null, img, null)
        cv.drawRect(0f, 0f, width.toFloat(), box.top, dim)
        cv.drawRect(0f, box.bottom, width.toFloat(), height.toFloat(), dim)
        cv.drawRect(0f, box.top, box.left, box.bottom, dim)
        cv.drawRect(box.right, box.top, width.toFloat(), box.bottom, dim)
        for (i in 1..2) {
            val x = box.left + box.width() * i / 3f; val y = box.top + box.height() * i / 3f
            cv.drawLine(x, box.top, x, box.bottom, thin); cv.drawLine(box.left, y, box.right, y, thin)
        }
        cv.drawRect(box, line)
        val k = minOf(U.dp(context, 22).toFloat(), box.width() * 0.4f, box.height() * 0.4f)
        for ((x, sx) in listOf(box.left to 1f, box.right to -1f)) for ((y, sy) in listOf(box.top to 1f, box.bottom to -1f)) {
            cv.drawLine(x, y, x + k * sx, y, handle); cv.drawLine(x, y, x, y + k * sy, handle)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (img.isEmpty) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = e.x; val y = e.y
                var d = 0
                val inY = y > box.top - slop && y < box.bottom + slop
                val inX = x > box.left - slop && x < box.right + slop
                if (inY && abs(x - box.left) < slop) d = d or 1
                if (inY && abs(x - box.right) < slop) d = d or 4
                if (inX && abs(y - box.top) < slop) d = d or 2
                if (inX && abs(y - box.bottom) < slop) d = d or 8
                if ((d and 5) == 5) d = if (abs(x - box.left) < abs(x - box.right)) (d and 4.inv()) else (d and 1.inv())
                if ((d and 10) == 10) d = if (abs(y - box.top) < abs(y - box.bottom)) (d and 8.inv()) else (d and 2.inv())
                if (d == 0 && box.contains(x, y)) d = 16
                drag = d; lx = x; ly = y
                parent?.requestDisallowInterceptTouchEvent(true)
                return d != 0
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - lx; val dy = e.y - ly; lx = e.x; ly = e.y
                if (drag == 16) {
                    val mx = dx.coerceIn(img.left - box.left, img.right - box.right)
                    val my = dy.coerceIn(img.top - box.top, img.bottom - box.bottom)
                    box.offset(mx, my)
                } else if (drag != 0) resize(dx, dy)
                notifyDims()
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag = 0
        }
        return true
    }

    private fun resize(dx: Float, dy: Float) {
        val mSide = minOf(minSide, img.width() * 0.45f, img.height() * 0.45f)
        if (ratio <= 0f) {
            var l = box.left; var t = box.top; var r = box.right; var b = box.bottom
            if (drag and 1 != 0) l = (l + dx).coerceIn(img.left, r - mSide)
            if (drag and 4 != 0) r = (r + dx).coerceIn(l + mSide, img.right)
            if (drag and 2 != 0) t = (t + dy).coerceIn(img.top, b - mSide)
            if (drag and 8 != 0) b = (b + dy).coerceIn(t + mSide, img.bottom)
            box.set(l, t, r, b)
            return
        }

        // Aspect-ratio locked resize with smooth edge/corner clamping so the frame never freezes.
        val minW = maxOf(mSide, mSide * ratio)
        val minH = maxOf(mSide, mSide / ratio)
        val horizontal = (drag and 5) != 0

        if (horizontal) {
            val anchorX = if (drag and 1 != 0) box.right else box.left
            val maxWByX = if (drag and 1 != 0) anchorX - img.left else img.right - anchorX
            val anchorY = when {
                drag and 2 != 0 -> box.bottom
                drag and 8 != 0 -> box.top
                else -> box.top
            }
            val maxHByY = when {
                drag and 2 != 0 -> anchorY - img.top
                else -> img.bottom - anchorY
            }
            val maxW = minOf(maxWByX, img.height() * ratio, if ((drag and 10) != 0) maxHByY * ratio else img.height() * ratio).coerceAtLeast(minOf(minW, img.width()))
            val reqW = if (drag and 1 != 0) (anchorX - (box.left + dx)) else ((box.right + dx) - anchorX)
            val w = reqW.coerceIn(minOf(minW, maxW), maxW)
            val h = (w / ratio).coerceAtLeast(minOf(minH, img.height()))
            val l = if (drag and 1 != 0) anchorX - w else anchorX
            val r = l + w
            var t = if (drag and 2 != 0) anchorY - h else anchorY
            var b = t + h
            if (t < img.top) { t = img.top; b = t + h }
            if (b > img.bottom) { b = img.bottom; t = b - h }
            box.set(l.coerceIn(img.left, img.right), t.coerceIn(img.top, img.bottom), r.coerceIn(img.left, img.right), b.coerceIn(img.top, img.bottom))
        } else {
            val anchorY = if (drag and 2 != 0) box.bottom else box.top
            val maxHByY = if (drag and 2 != 0) anchorY - img.top else img.bottom - anchorY
            val maxH = minOf(maxHByY, img.width() / ratio).coerceAtLeast(minOf(minH, img.height()))
            val reqH = if (drag and 2 != 0) (anchorY - (box.top + dy)) else ((box.bottom + dy) - anchorY)
            val h = reqH.coerceIn(minOf(minH, maxH), maxH)
            val w = (h * ratio).coerceAtLeast(minOf(minW, img.width()))
            var l = box.centerX() - w / 2f
            var r = l + w
            if (l < img.left) { l = img.left; r = l + w }
            if (r > img.right) { r = img.right; l = r - w }
            val t = if (drag and 2 != 0) anchorY - h else anchorY
            val b = t + h
            box.set(l.coerceIn(img.left, img.right), t.coerceIn(img.top, img.bottom), r.coerceIn(img.left, img.right), b.coerceIn(img.top, img.bottom))
        }
    }
}

class CropActivity : BaseActivity() {
    private lateinit var path: String
    private lateinit var cv: CropView
    private lateinit var dimsTv: TextView
    private val chips = mutableListOf<TextView>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        path = intent.getStringExtra("path") ?: run { finish(); return }
        val t = Th.cur
        val root = newRoot("Crop photo", listOf(
            "rotate" to { rotate90() },
            "flip_h" to { flip(horizontal = true) },
            "refresh" to { cv.resetBox() }
        ))
        cv = CropView(this)
        root.addView(cv, LinearLayout.LayoutParams(-1, 0, 1f))

        dimsTv = U.text(this, "", 12f, t.sub).apply {
            gravity = Gravity.CENTER
            setPadding(0, U.dp(context, 4), 0, U.dp(context, 2))
        }
        root.addView(dimsTv)
        cv.onBoxChange = { w, h -> dimsTv.text = "${w} \u00d7 ${h} px" }

        val ratios = listOf("Free" to 0f, "1:1" to 1f, "4:3" to 4f / 3f, "3:4" to 3f / 4f, "3:2" to 3f / 2f, "2:3" to 2f / 3f, "16:9" to 16f / 9f, "9:16" to 9f / 16f)
        val row = LinearLayout(this).apply { setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 4)) }
        ratios.forEachIndexed { i, (name, r) ->
            val chip = U.text(this, name, 13f).apply {
                typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(U.dp(context, 15), U.dp(context, 8), U.dp(context, 15), U.dp(context, 8))
                setOnClickListener { cv.applyRatio(r); style(i) }
            }
            chips.add(chip)
            row.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@CropActivity, 6) })
        }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        style(0)

        val btns = LinearLayout(this).apply { setPadding(U.dp(context, 12), U.dp(context, 6), U.dp(context, 12), U.dp(context, 12)) }
        btns.addView(U.text(this, "Cancel", 15f).apply {
            gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD); setPadding(0, U.dp(context, 13), 0, U.dp(context, 13))
            background = U.ripple(context, U.round(context, t.surface, 12), 0x33000000); setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@CropActivity, 8) })
        btns.addView(U.button(this, "Save") { chooseSave() }, LinearLayout.LayoutParams(0, -2, 1.4f))
        root.addView(btns)
        setContentView(root)

        Thread {
            val bm = Thumbs.full(path, 3000)
            runOnUiThread {
                if (isFinishing || isDestroyed) { bm?.recycle(); return@runOnUiThread }
                if (bm == null) { toast("Cannot open this photo"); finish() }
                else cv.bmp = bm
            }
        }.start()
    }

    private fun rotate90() {
        val old = cv.bmp ?: return
        val next = Thumbs.rotate(old, 90)
        cv.bmp = next
        if (next !== old) old.recycle()
    }

    private fun flip(horizontal: Boolean) {
        val old = cv.bmp ?: return
        val m = Matrix().apply { postScale(if (horizontal) -1f else 1f, if (horizontal) 1f else -1f) }
        val next = Bitmap.createBitmap(old, 0, 0, old.width, old.height, m, true)
        cv.bmp = next
        if (next !== old) old.recycle()
    }

    private fun style(sel: Int) {
        val t = Th.cur
        chips.forEachIndexed { i, c ->
            c.setTextColor(if (i == sel) Color.WHITE else t.text)
            c.background = U.round(this, if (i == sel) t.accent else t.surface, 20)
        }
    }

    private fun chooseSave() {
        AlertDialog.Builder(this).setTitle("Save cropped photo")
            .setItems(arrayOf("Save as a new copy", "Replace the original")) { _, w -> save(w == 1) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun save(replace: Boolean) {
        val bm = cv.bmp ?: return
        val r = cv.cropRect() ?: return
        Thread {
            var out: Bitmap? = null
            val res: String? = try {
                out = Bitmap.createBitmap(bm, r.left, r.top, r.width(), r.height())
                val src = File(path)
                val parent = src.parentFile ?: filesDir
                parent.mkdirs()
                val ext = src.extension.lowercase()
                val fmt = when (ext) {
                    "png" -> Bitmap.CompressFormat.PNG
                    "webp" -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                    else -> Bitmap.CompressFormat.JPEG
                }
                val dest = if (replace) src else FileOps.unique(parent, src.nameWithoutExtension + "_crop." + (if (ext.isEmpty()) "jpg" else ext))
                val tmp = File(parent, "." + dest.name + ".tmp")
                FileOutputStream(tmp).use { out.compress(fmt, 95, it) }
                if (!tmp.exists() || tmp.length() == 0L) { tmp.delete(); null }
                else if (replace && dest.exists()) {
                    val bak = File(parent, "." + dest.name + ".bak")
                    bak.delete()
                    val backedUp = dest.renameTo(bak)
                    val placed = tmp.renameTo(dest) || runCatching { tmp.copyTo(dest, overwrite = true); tmp.delete(); true }.getOrDefault(false)
                    if (placed) { if (backedUp) bak.delete(); dest.path }
                    else { if (backedUp) bak.renameTo(dest); tmp.delete(); null }
                } else {
                    val placed = tmp.renameTo(dest) || runCatching { tmp.copyTo(dest, overwrite = true); tmp.delete(); true }.getOrDefault(false)
                    if (placed) dest.path else { tmp.delete(); null }
                }
            } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            finally { if (out != null && out !== bm) out.recycle() }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (res == null) toast("Could not save the photo")
                else {
                    MediaScannerConnection.scanFile(this, arrayOf(res), null, null); Scan.invalidate()
                    setResult(RESULT_OK, Intent().putExtra("path", res).putExtra("replaced", replace))
                    toast(if (replace) "Photo cropped" else "Saved a cropped copy")
                    finish()
                }
            }
        }.start()
    }
}
