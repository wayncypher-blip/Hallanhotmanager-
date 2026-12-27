package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class PhotoEditorCanvas(c: Context) : View(c) {

    data class Stroke(
        val pts: MutableList<Pair<Float, Float>>,
        val color: Int,
        val widthNorm: Float,
        val engine: Int // 0=Marker, 1=Neon, 2=Highlight, 3=Dashed, 4=Arrow, 5=Mosaic, 6=Eraser
    )

    data class TextOverlay(
        var text: String,
        var x: Float,
        var y: Float,
        var scale: Float,
        var angle: Float,
        var color: Int,
        var fontIdx: Int, // 0=App Bold, 1=Geometric, 2=Serif, 3=Mono, 4=Condensed, 5=Script Italic, 6=Display Black
        var bgMode: Int   // 0=Shadow, 1=Pill Box, 2=Neon Glow, 3=Outline, 4=Frosted Card, 5=Gradient Tag
    )

    data class ImageOverlay(
        val bmp: Bitmap,
        var x: Float,
        var y: Float,
        var scale: Float,
        var angle: Float,
        var alpha: Int = 255
    )

    var baseBmp: Bitmap? = null
        set(v) {
            field = v
            bgSceneCache = null
            invalidate()
        }

    // Cutout & Virtual Location state
    var rawMask: Bitmap? = null      // Immutable base mask for non-destructive Trim / Feather
    var fgMask: Bitmap? = null       // Active ALPHA_8 matte (with edge trim/feather/paint edits)
    val maskUndoStack = ArrayList<Bitmap>()

    var locationIdx: Int = 0         // 0=Original, 1=PNG Cutout, 2..35=Photographic Scenes, 36=Photo BG
        set(v) { field = v; bgSceneCache = null; invalidate() }
    var sceneSeed: Int = 101
        set(v) { field = v; bgSceneCache = null; invalidate() }
    var customBgBmp: Bitmap? = null
        set(v) { field = v; bgSceneCache = null; invalidate() }
    var bgBlur: Float = 0f           // 0..1f DSLR backdrop bokeh blur
        set(v) { field = v; bgSceneCache = null; invalidate() }
    var fgX: Float = 0.5f
    var fgY: Float = 0.5f
    var fgScale: Float = 1.0f
    var fgAngle: Float = 0f
    var fgAmbientMatch: Float = 0.34f // 0..1
    var fgDropShadow: Boolean = true
    var cutoutRefineMode: Int = 0    // 0=Move/Scale FG, 1=Keep Brush, 2=Erase Brush
    var cutoutBrushRadius: Float = 0.045f

    // Retouch & Transform state
    var brightness = 0f
    var contrast = 1f
    var saturation = 1f
    var exposure = 0f
    var warmth = 0f
    var tint = 0f
    var highlights = 0f
    var shadows = 0f
    var fade = 0f
    var clarity = 0f
    var sharpenAmt = 0f
    var vignette = 0f
    var blurAmt = 0f
    var grainAmt = 0f
    var splitTone = 0f               // -1..+1 Cool/Warm highlight split
    var colorPop = 0f                // 0..1 Vibrance / Color-pop subject contrast
    var filterPreset = 0
    var filterStrength = 1.0f
    var straightenDeg = 0f
    var showGrid = false

    // Frames & Borders
    var aspectRatio = 0f
    var borderPct = 0f
    var cornerPct = 0f
    var borderColor = Color.WHITE

    // Drawing & Overlays
    val strokes = ArrayList<Stroke>()
    val texts = ArrayList<TextOverlay>()
    val images = ArrayList<ImageOverlay>()
    var drawMode = false
    var brushColor = Color.WHITE
    var brushWidthNorm = 0.015f
    var brushEngine = 0
    var activeTextIdx = -1
    var activeImgIdx = -1
    var compareOriginal = false
    var onSelectionChange: (() -> Unit)? = null
    var onMaskEdited: (() -> Unit)? = null

    private val imgRect = RectF()
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAAFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = U.dp(c, 1).toFloat(); pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f) }

    private var activeStroke: Stroke? = null
    private var dragTarget = 0
    private var lastX = 0f; private var lastY = 0f
    private var lastDist = 0f; private var lastAng = 0f

    private var bgSceneCache: Bitmap? = null
    private var bgSceneKey: String = ""

    fun pushMaskUndo() {
        val m = fgMask ?: return
        if (m.isRecycled) return
        maskUndoStack.add(m.copy(Bitmap.Config.ALPHA_8, true))
        if (maskUndoStack.size > 16) {
            val old = maskUndoStack.removeAt(0)
            if (!old.isRecycled) old.recycle()
        }
    }

    fun undoMaskEdit(): Boolean {
        if (maskUndoStack.isEmpty()) return false
        val prev = maskUndoStack.removeAt(maskUndoStack.size - 1)
        fgMask = prev
        rawMask = prev.copy(Bitmap.Config.ALPHA_8, true)
        invalidate()
        return true
    }

    private fun computeImgRect(w: Float, h: Float, bw: Float, bh: Float): RectF {
        val pad = min(w, h) * 0.025f
        val avW = max(1f, w - pad * 2f)
        val avH = max(1f, h - pad * 2f)
        val targetAspect = if (aspectRatio > 0f) aspectRatio else (bw / max(1f, bh))
        val sc = min(avW / max(1f, targetAspect * 100f), avH / 100f)
        val dw = targetAspect * 100f * sc
        val dh = 100f * sc
        return RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
    }

    private fun computeInnerRect(rect: RectF): RectF {
        val inset = min(rect.width(), rect.height()) * borderPct * 0.14f
        return RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
    }

    private fun foregroundMatrix(inner: RectF, bm: Bitmap): Matrix {
        val cx = inner.left + fgX * inner.width()
        val cy = inner.top + fgY * inner.height()
        val scBase = max(inner.width() / max(1f, bm.width.toFloat()), inner.height() / max(1f, bm.height.toFloat())) * fgScale
        return Matrix().apply {
            postTranslate(-bm.width / 2f, -bm.height / 2f)
            postScale(scBase, scBase)
            postRotate(fgAngle + straightenDeg)
            postTranslate(cx, cy)
        }
    }

    override fun onDraw(cv: Canvas) {
        val bm = baseBmp ?: return
        val rect = computeImgRect(width.toFloat(), height.toFloat(), bm.width.toFloat(), bm.height.toFloat())
        imgRect.set(rect)
        renderToCanvas(cv, rect, bm, isExport = false)
    }

    fun renderToCanvas(cv: Canvas, rect: RectF, bm: Bitmap, isExport: Boolean) {
        val saveAll = cv.save()

        if (borderColor != Color.TRANSPARENT && (borderPct > 0f || !isExport)) {
            if (!isExport && locationIdx != 1) {
                cv.drawRoundRect(rect, rect.width() * cornerPct * 0.16f, rect.width() * cornerPct * 0.16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderColor })
            } else if (isExport && borderPct > 0f) {
                cv.drawRect(0f, 0f, cv.width.toFloat(), cv.height.toFloat(), Paint().apply { color = borderColor })
            }
        }

        val inner = computeInnerRect(rect)
        val radius = min(inner.width(), inner.height()) * cornerPct * 0.25f

        val clipPath = Path().apply { addRoundRect(inner, radius, radius, Path.Direction.CW) }
        cv.save()
        cv.clipPath(clipPath)

        val transparentExport = isExport && locationIdx == 1
        if (!transparentExport && locationIdx != 1) {
            cv.drawRect(inner, Paint().apply { color = 0xFF101218.toInt() })
        }

        // 1. Background / Original / Color Pop Layer
        if (compareOriginal || locationIdx == 0 || fgMask == null) {
            if (!compareOriginal && colorPop > 0.05f && fgMask != null) {
                // Render desaturated backdrop behind crisp color subject (Color Pop)
                val bwPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1f - colorPop.coerceIn(0f, 1f)) })
                }
                val m = foregroundMatrix(inner, bm)
                cv.drawBitmap(bm, m, bwPaint)
                val fgCut = BgCutoutEngine.cutForeground(bm, fgMask!!, Color.TRANSPARENT, 0f)
                val fgP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(buildColorMatrix())
                }
                cv.drawBitmap(fgCut, m, fgP)
                fgCut.recycle()
            } else {
                drawBitmapTransformed(cv, inner, bm, compareOriginal)
            }
        } else {
            // Draw Location Backdrop unless exporting pure transparent PNG
            if (!transparentExport) {
                val scene = getOrRenderScene(inner.width().toInt(), inner.height().toInt(), isExport, bm)
                val sp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                if (colorPop > 0.05f) {
                    sp.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1f - colorPop.coerceIn(0f, 1f)) })
                }
                cv.drawBitmap(scene, null, inner, sp)
                if (isExport) scene.recycle()
            }

            // 2. Extracted Foreground Subject with Grounded Contact Shadow & Ambient Light Match
            val mask = fgMask!!
            val ambColor = if (fgAmbientMatch > 0.01f) LocationSceneRenderer.sampleAmbientColor(locationIdx, sceneSeed) else Color.TRANSPARENT
            val fgCut = BgCutoutEngine.cutForeground(bm, mask, ambColor, if (locationIdx <= 1) 0f else fgAmbientMatch)
            val m = foregroundMatrix(inner, bm)

            if (fgDropShadow && locationIdx != 1) {
                val cx = inner.left + fgX * inner.width()
                val cy = inner.top + fgY * inner.height()
                val contactY = min(inner.bottom - inner.height() * 0.04f, cy + inner.height() * 0.34f * fgScale)
                val shW = inner.width() * 0.28f * fgScale
                val shH = inner.height() * 0.045f * fgScale
                cv.drawOval(RectF(cx - shW, contactY - shH, cx + shW, contactY + shH), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(cx, contactY, max(12f, shW), 0x66000000, 0x00000000, Shader.TileMode.CLAMP)
                })
                val shMask = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                        0f, 0f, 0f, 0f, 0f,
                        0f, 0f, 0f, 0f, 0f,
                        0f, 0f, 0f, 0f, 0f,
                        0f, 0f, 0f, 0.28f, 0f
                    )))
                }
                val sm = Matrix(m)
                sm.postTranslate(inner.width() * 0.012f, inner.height() * 0.022f)
                cv.drawBitmap(fgCut, sm, shMask)
            }

            val fgP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(buildColorMatrix())
            }
            cv.drawBitmap(fgCut, m, fgP)
            fgCut.recycle()
        }

        if (!compareOriginal) {
            // Split Tone Warm/Cool overlay
            if (abs(splitTone) > 0.02f) {
                val tintCol = if (splitTone > 0f) Color.argb((splitTone * 46).toInt(), 255, 168, 76)
                else Color.argb((-splitTone * 46).toInt(), 64, 156, 255)
                cv.drawRect(inner, Paint().apply { color = tintCol })
            }

            // 3. Vignette
            if (vignette > 0.01f) {
                val vp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        inner.centerX(), inner.centerY(),
                        max(inner.width(), inner.height()) * 0.72f,
                        intArrayOf(Color.TRANSPARENT, Color.argb((vignette * 190).toInt().coerceIn(0, 220), 0, 0, 0)),
                        floatArrayOf(0.45f, 1f), Shader.TileMode.CLAMP
                    )
                }
                cv.drawRect(inner, vp)
            }

            // 4. Film Grain
            if (grainAmt > 0.02f) {
                val rnd = Random(42L)
                val gp = Paint().apply { color = Color.argb((grainAmt * 70).toInt().coerceIn(0, 85), 255, 255, 255) }
                val step = max(3f, min(inner.width(), inner.height()) / 150f)
                var gy = inner.top
                while (gy < inner.bottom) {
                    var gx = inner.left
                    while (gx < inner.right) {
                        if (rnd.nextFloat() < 0.28f) cv.drawRect(gx, gy, gx + step * 0.55f, gy + step * 0.55f, gp)
                        gx += step
                    }
                    gy += step
                }
            }

            // 5. Offscreen Strokes Layer
            if (strokes.isNotEmpty()) {
                val layerId = cv.saveLayer(inner, null)
                val baseUnit = min(inner.width(), inner.height())
                strokes.forEach { st ->
                    if (st.pts.size < 2) return@forEach
                    val path = Path().apply {
                        moveTo(inner.left + st.pts[0].first * inner.width(), inner.top + st.pts[0].second * inner.height())
                        for (i in 1 until st.pts.size) {
                            lineTo(inner.left + st.pts[i].first * inner.width(), inner.top + st.pts[i].second * inner.height())
                        }
                    }
                    val wPx = max(2f, st.widthNorm * baseUnit)
                    strokePaint.pathEffect = null; strokePaint.maskFilter = null; strokePaint.xfermode = null
                    when (st.engine) {
                        1 -> {
                            strokePaint.color = (st.color and 0xFFFFFF) or 0x66000000
                            strokePaint.strokeWidth = wPx * 2.2f; cv.drawPath(path, strokePaint)
                            strokePaint.color = Color.WHITE; strokePaint.strokeWidth = wPx * 0.72f; cv.drawPath(path, strokePaint)
                        }
                        2 -> { strokePaint.color = (st.color and 0xFFFFFF) or 0x77000000; strokePaint.strokeWidth = wPx * 2.1f; cv.drawPath(path, strokePaint) }
                        3 -> { strokePaint.color = st.color; strokePaint.strokeWidth = wPx; strokePaint.pathEffect = DashPathEffect(floatArrayOf(wPx * 2.4f, wPx * 1.4f), 0f); cv.drawPath(path, strokePaint) }
                        4 -> {
                            // Callout Arrow from first point to last point
                            val x0 = inner.left + st.pts.first().first * inner.width()
                            val y0 = inner.top + st.pts.first().second * inner.height()
                            val x1 = inner.left + st.pts.last().first * inner.width()
                            val y1 = inner.top + st.pts.last().second * inner.height()
                            strokePaint.color = st.color; strokePaint.strokeWidth = max(3f, wPx * 0.9f)
                            cv.drawLine(x0, y0, x1, y1, strokePaint)
                            val ang = atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())
                            val head = max(16f, wPx * 3.2f)
                            val pArrow = Path().apply {
                                moveTo(x1, y1)
                                lineTo(x1 - head * cos(ang - 0.5).toFloat(), y1 - head * sin(ang - 0.5).toFloat())
                                moveTo(x1, y1)
                                lineTo(x1 - head * cos(ang + 0.5).toFloat(), y1 - head * sin(ang + 0.5).toFloat())
                            }
                            cv.drawPath(pArrow, strokePaint)
                        }
                        5 -> {
                            // Privacy Blur / Mosaic Brush
                            strokePaint.color = 0xCC1E293B.toInt(); strokePaint.strokeWidth = wPx * 2.8f
                            cv.drawPath(path, strokePaint)
                            strokePaint.color = 0x55CBD5E1; strokePaint.strokeWidth = wPx * 2.0f
                            strokePaint.pathEffect = DashPathEffect(floatArrayOf(wPx * 0.9f, wPx * 0.9f), 0f)
                            cv.drawPath(path, strokePaint)
                        }
                        6 -> { strokePaint.color = Color.TRANSPARENT; strokePaint.strokeWidth = wPx * 1.8f; strokePaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR); cv.drawPath(path, strokePaint); strokePaint.xfermode = null }
                        else -> { strokePaint.color = st.color; strokePaint.strokeWidth = wPx; cv.drawPath(path, strokePaint) }
                    }
                }
                cv.restoreToCount(layerId)
            }

            // 6. Image Overlays
            images.forEachIndexed { idx, im ->
                cv.save()
                val cx = inner.left + im.x * inner.width(); val cy = inner.top + im.y * inner.height()
                cv.translate(cx, cy); cv.rotate(im.angle); cv.scale(im.scale, im.scale)
                val maxDim = min(inner.width(), inner.height()) * 0.42f
                val s = min(maxDim / max(1, im.bmp.width), maxDim / max(1, im.bmp.height))
                val hw = im.bmp.width * s / 2f; val hh = im.bmp.height * s / 2f
                val ip = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = im.alpha }
                cv.drawBitmap(im.bmp, null, RectF(-hw, -hh, hw, hh), ip)
                if (!isExport && idx == activeImgIdx) cv.drawRect(-hw - 6f, -hh - 6f, hw + 6f, hh + 6f, boxPaint)
                cv.restore()
            }

            // 7. Text Overlays (7 Fonts & 6 Visual Styles)
            texts.forEachIndexed { idx, tx ->
                cv.save()
                val cx = inner.left + tx.x * inner.width(); val cy = inner.top + tx.y * inner.height()
                cv.translate(cx, cy); cv.rotate(tx.angle); cv.scale(tx.scale, tx.scale)
                val ts = max(24f, min(inner.width(), inner.height()) * 0.085f)
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = ts; textAlign = Paint.Align.CENTER; color = tx.color
                    typeface = resolveFont(tx.fontIdx)
                }
                val lines = tx.text.split("\n")
                val fm = tp.fontMetrics
                val lh = (fm.descent - fm.ascent) * 1.12f
                val maxW = lines.maxOfOrNull { tp.measureText(it) } ?: 40f
                val totalH = lh * lines.size
                val padX = ts * 0.48f; val padY = ts * 0.25f
                val bgRect = RectF(-maxW / 2f - padX, -totalH / 2f - padY, maxW / 2f + padX, totalH / 2f + padY)

                when (tx.bgMode) {
                    1 -> cv.drawRoundRect(bgRect, ts * 0.3f, ts * 0.3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9000000.toInt() })
                    2 -> tp.setShadowLayer(ts * 0.35f, 0f, 0f, tx.color)
                    3 -> {
                        cv.drawRoundRect(bgRect, ts * 0.24f, ts * 0.24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 })
                        cv.drawRoundRect(bgRect, ts * 0.24f, ts * 0.24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = max(2f, ts * 0.07f); color = tx.color })
                    }
                    4 -> {
                        cv.drawRoundRect(bgRect, ts * 0.32f, ts * 0.32f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF })
                        cv.drawRoundRect(bgRect, ts * 0.32f, ts * 0.32f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x88FFFFFF.toInt() })
                    }
                    5 -> {
                        val grad = LinearGradient(bgRect.left, bgRect.top, bgRect.right, bgRect.bottom, 0xFFFF5A1F.toInt(), 0xFF7C4DFF.toInt(), Shader.TileMode.CLAMP)
                        cv.drawRoundRect(bgRect, ts * 0.35f, ts * 0.35f, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = grad })
                    }
                    else -> tp.setShadowLayer(ts * 0.16f, 0f, ts * 0.06f, 0xCC000000.toInt())
                }
                lines.forEachIndexed { li, line ->
                    val baseline = -totalH / 2f + (li + 0.5f) * lh - (fm.ascent + fm.descent) / 2f
                    cv.drawText(line, 0f, baseline, tp)
                }
                if (!isExport && idx == activeTextIdx) cv.drawRoundRect(RectF(bgRect.left - 8f, bgRect.top - 8f, bgRect.right + 8f, bgRect.bottom + 8f), 10f, 10f, boxPaint)
                cv.restore()
            }

            // 8. Rule-of-Thirds Composition Grid (Preview only)
            if (!isExport && showGrid) {
                val gp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF; strokeWidth = 1.5f }
                cv.drawLine(inner.left + inner.width() / 3f, inner.top, inner.left + inner.width() / 3f, inner.bottom, gp)
                cv.drawLine(inner.left + inner.width() * 2f / 3f, inner.top, inner.left + inner.width() * 2f / 3f, inner.bottom, gp)
                cv.drawLine(inner.left, inner.top + inner.height() / 3f, inner.right, inner.top + inner.height() / 3f, gp)
                cv.drawLine(inner.left, inner.top + inner.height() * 2f / 3f, inner.right, inner.top + inner.height() * 2f / 3f, gp)
            }
        }

        cv.restore() // clipPath
        cv.restoreToCount(saveAll)
    }

    private fun drawBitmapTransformed(cv: Canvas, inner: RectF, bm: Bitmap, rawOriginal: Boolean) {
        val srcBmp = if (!rawOriginal && blurAmt > 0.02f) {
            val scaleDown = (1f - blurAmt * 0.88f).coerceIn(0.06f, 1f)
            val bw = max(12, (bm.width * scaleDown).toInt()); val bh = max(12, (bm.height * scaleDown).toInt())
            val tiny = Bitmap.createScaledBitmap(bm, bw, bh, true)
            Bitmap.createScaledBitmap(tiny, max(12, bm.width / 2), max(12, bm.height / 2), true).also { tiny.recycle() }
        } else bm

        val scale = max(inner.width() / max(1f, srcBmp.width.toFloat()), inner.height() / max(1f, srcBmp.height.toFloat()))
        val extraScale = if (!rawOriginal && abs(straightenDeg) > 0.5f) 1f + abs(straightenDeg) / 90f else 1f
        val m = Matrix().apply {
            postTranslate(-srcBmp.width / 2f, -srcBmp.height / 2f)
            postScale(scale * extraScale, scale * extraScale)
            if (!rawOriginal && abs(straightenDeg) > 0.2f) postRotate(straightenDeg)
            postTranslate(inner.centerX(), inner.centerY())
        }
        bmpPaint.colorFilter = if (rawOriginal) null else ColorMatrixColorFilter(buildColorMatrix())
        cv.drawBitmap(srcBmp, m, bmpPaint)
        if (srcBmp !== bm) srcBmp.recycle()
    }

    private fun getOrRenderScene(w: Int, h: Int, isExport: Boolean, original: Bitmap): Bitmap {
        if (isExport) return LocationSceneRenderer.renderScene(w, h, locationIdx, sceneSeed, customBgBmp, original, bgBlur)
        val pw = max(24, w); val ph = max(24, h)
        val blurKey = (bgBlur * 20).toInt()
        val key = "$locationIdx:$sceneSeed:${pw}x${ph}:${customBgBmp?.hashCode() ?: 0}:$blurKey"
        val existing = bgSceneCache
        if (existing != null && !existing.isRecycled && bgSceneKey == key) return existing
        bgSceneCache?.let { if (!it.isRecycled) it.recycle() }
        val fresh = LocationSceneRenderer.renderScene(pw, ph, locationIdx, sceneSeed, customBgBmp, original, bgBlur)
        bgSceneCache = fresh; bgSceneKey = key
        return fresh
    }

    fun buildColorMatrix(): ColorMatrix {
        val m = ColorMatrix()
        val br = brightness + exposure * 0.45f
        val con = contrast * (1f + clarity * 0.22f + sharpenAmt * 0.16f)
        val sat = max(0f, saturation * (1f + clarity * 0.12f + colorPop * 0.35f))
        m.postConcat(ColorMatrix().apply { setSaturation(sat) })

        val shift = 128f * (1f - con) + br * 255f + (shadows - highlights) * 32f + fade * 24f
        val rScale = con * (1f + warmth * 0.22f)
        val gScale = con * (1f - tint * 0.12f)
        val bScale = con * (1f - warmth * 0.22f + tint * 0.12f)
        m.postConcat(ColorMatrix(floatArrayOf(
            rScale, 0f, 0f, 0f, shift,
            0f, gScale, 0f, 0f, shift,
            0f, 0f, bScale, 0f, shift,
            0f, 0f, 0f, 1f, 0f
        )))
        if (fade > 0.01f) {
            val f = 1f - fade * 0.18f
            val lift = fade * 32f
            m.postConcat(ColorMatrix(floatArrayOf(f, 0f, 0f, 0f, lift, 0f, f, 0f, 0f, lift, 0f, 0f, f, 0f, lift, 0f, 0f, 0f, 1f, 0f)))
        }
        val pm = presetMatrix(filterPreset)
        if (pm != null) {
            val blended = FloatArray(20)
            val id = ColorMatrix().array
            for (i in 0 until 20) blended[i] = id[i] + (pm.array[i] - id[i]) * filterStrength
            m.postConcat(ColorMatrix(blended))
        }
        return m
    }

    fun renderThumbnail(src: Bitmap, presetIdx: Int): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val pm = presetMatrix(presetIdx)
        if (pm != null) p.colorFilter = ColorMatrixColorFilter(pm)
        cv.drawBitmap(src, 0f, 0f, p)
        return out
    }

    private fun presetMatrix(idx: Int): ColorMatrix? = when (idx) {
        1 -> ColorMatrix(floatArrayOf(1.12f, 0f, 0f, 0f, 6f, 0f, 1.08f, 0f, 0f, 4f, 0f, 0f, 1.12f, 0f, 2f, 0f, 0f, 0f, 1f, 0f))
        2 -> ColorMatrix().apply { setSaturation(1.42f); postConcat(ColorMatrix(floatArrayOf(1.08f, 0f, 0f, 0f, -4f, 0f, 1.08f, 0f, 0f, -4f, 0f, 0f, 1.08f, 0f, -4f, 0f, 0f, 0f, 1f, 0f))) }
        3 -> ColorMatrix(floatArrayOf(1.16f, 0f, 0f, 0f, 10f, 0f, 1.04f, 0f, 0f, 4f, 0f, 0f, 0.86f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))
        4 -> ColorMatrix(floatArrayOf(0.88f, 0f, 0f, 0f, -8f, 0f, 1.02f, 0f, 0f, 2f, 0f, 0f, 1.24f, 0f, 14f, 0f, 0f, 0f, 1f, 0f))
        5 -> ColorMatrix().apply { setSaturation(0f); postConcat(ColorMatrix(floatArrayOf(1.36f, 0f, 0f, 0f, -32f, 0f, 1.36f, 0f, 0f, -32f, 0f, 0f, 1.36f, 0f, -32f, 0f, 0f, 0f, 1f, 0f))) }
        6 -> ColorMatrix(floatArrayOf(0.45f, 0.72f, 0.16f, 0f, 14f, 0.34f, 0.68f, 0.16f, 0f, 8f, 0.25f, 0.50f, 0.12f, 0f, -6f, 0f, 0f, 0f, 1f, 0f))
        7 -> ColorMatrix(floatArrayOf(0.95f, 0f, 0f, 0f, 16f, 0f, 0.90f, 0f, 0f, 14f, 0f, 0f, 0.85f, 0f, 18f, 0f, 0f, 0f, 1f, 0f))
        8 -> ColorMatrix(floatArrayOf(0.92f, 0f, 0f, 0f, -10f, 0f, 1.08f, 0f, 0f, 6f, 0f, 0f, 1.16f, 0f, 12f, 0f, 0f, 0f, 1f, 0f))
        9 -> ColorMatrix(floatArrayOf(1.20f, 0f, 0f, 0f, 10f, 0f, 0.92f, 0f, 0f, 0f, 0f, 0f, 1.18f, 0f, 10f, 0f, 0f, 0f, 1f, 0f))
        10 -> ColorMatrix(floatArrayOf(1.18f, 0f, 0f, 0f, 6f, 0f, 1.18f, 0f, 0f, 6f, 0f, 0f, 1.04f, 0f, -4f, 0f, 0f, 0f, 1f, 0f))
        11 -> ColorMatrix(floatArrayOf(1.12f, 0f, 0f, 0f, -6f, 0f, 0.96f, 0f, 0f, -6f, 0f, 0f, 1.24f, 0f, 14f, 0f, 0f, 0f, 1f, 0f))
        12 -> ColorMatrix(floatArrayOf(1.06f, 0.04f, 0f, 0f, 10f, 0f, 1.03f, 0f, 0f, 6f, 0f, 0f, 0.92f, 0f, 4f, 0f, 0f, 0f, 1f, 0f))
        13 -> ColorMatrix(floatArrayOf(1.22f, 0f, 0f, 0f, 14f, 0f, 1.02f, 0f, 0f, 4f, 0f, 0f, 0.80f, 0f, -12f, 0f, 0f, 0f, 1f, 0f))
        14 -> ColorMatrix(floatArrayOf(0.84f, 0f, 0f, 0f, 8f, 0f, 0.98f, 0f, 0f, 10f, 0f, 0f, 1.14f, 0f, 16f, 0f, 0f, 0f, 1f, 0f))
        15 -> ColorMatrix().apply { setSaturation(0.55f); postConcat(ColorMatrix(floatArrayOf(1.14f, 0f, 0f, 0f, -6f, 0f, 1.10f, 0f, 0f, -6f, 0f, 0f, 1.10f, 0f, -6f, 0f, 0f, 0f, 1f, 0f))) }
        16 -> ColorMatrix(floatArrayOf(1.26f, 0f, 0f, 0f, -20f, 0f, 1.18f, 0f, 0f, -18f, 0f, 0f, 1.22f, 0f, -14f, 0f, 0f, 0f, 1f, 0f))
        17 -> ColorMatrix().apply { setSaturation(1.65f); postConcat(ColorMatrix(floatArrayOf(1.14f, 0f, 0f, 0f, 4f, 0f, 1.06f, 0f, 0f, 2f, 0f, 0f, 1.14f, 0f, 4f, 0f, 0f, 0f, 1f, 0f))) }
        18 -> ColorMatrix().apply { setSaturation(0f); postConcat(ColorMatrix(floatArrayOf(1.02f, 0f, 0f, 0f, 12f, 0f, 1.02f, 0f, 0f, 12f, 0f, 0f, 1.02f, 0f, 12f, 0f, 0f, 0f, 1f, 0f))) }
        19 -> ColorMatrix(floatArrayOf(1.10f, 0f, 0f, 0f, 14f, 0f, 1.04f, 0f, 0f, 8f, 0f, 0f, 0.90f, 0f, 4f, 0f, 0f, 0f, 1f, 0f))
        20 -> ColorMatrix(floatArrayOf(1.20f, 0f, 0f, 0f, 12f, 0f, 1.08f, 0f, 0f, 6f, 0f, 0f, 0.78f, 0f, -10f, 0f, 0f, 0f, 1f, 0f))
        21 -> ColorMatrix(floatArrayOf(0.86f, 0f, 0f, 0f, -6f, 0f, 1.18f, 0f, 0f, 10f, 0f, 0f, 0.94f, 0f, 2f, 0f, 0f, 0f, 1f, 0f))
        22 -> ColorMatrix(floatArrayOf(1.14f, 0f, 0f, 0f, 16f, 0f, 0.92f, 0f, 0f, 8f, 0f, 0f, 1.04f, 0f, 14f, 0f, 0f, 0f, 1f, 0f))
        23 -> ColorMatrix().apply { setSaturation(1.48f); postConcat(ColorMatrix(floatArrayOf(1.18f, 0f, 0f, 0f, 4f, 0f, 0.94f, 0f, 0f, -4f, 0f, 0f, 1.28f, 0f, 14f, 0f, 0f, 0f, 1f, 0f))) }
        24 -> ColorMatrix().apply { setSaturation(0.85f); postConcat(ColorMatrix(floatArrayOf(1.18f, 0f, 0f, 0f, -8f, 0f, 1.14f, 0f, 0f, -6f, 0f, 0f, 1.02f, 0f, 4f, 0f, 0f, 0f, 1f, 0f))) }
        25 -> ColorMatrix().apply { setSaturation(1.30f); postConcat(ColorMatrix(floatArrayOf(1.24f, 0f, 0f, 0f, -18f, 0f, 1.24f, 0f, 0f, -18f, 0f, 0f, 1.24f, 0f, -18f, 0f, 0f, 0f, 1f, 0f))) }
        26 -> ColorMatrix().apply { setSaturation(0.45f); postConcat(ColorMatrix(floatArrayOf(1.32f, 0f, 0f, 0f, -16f, 0f, 1.32f, 0f, 0f, -16f, 0f, 0f, 1.32f, 0f, -16f, 0f, 0f, 0f, 1f, 0f))) }
        27 -> ColorMatrix(floatArrayOf(0.84f, 0f, 0f, 0f, -12f, 0f, 0.90f, 0f, 0f, -8f, 0f, 0f, 1.28f, 0f, 16f, 0f, 0f, 0f, 1f, 0f))
        28 -> ColorMatrix(floatArrayOf(1.26f, 0f, 0f, 0f, 14f, 0f, 1.04f, 0f, 0f, 4f, 0f, 0f, 0.72f, 0f, -12f, 0f, 0f, 0f, 1f, 0f))
        29 -> ColorMatrix(floatArrayOf(1.06f, 0f, 0f, 0f, 18f, 0f, 1.06f, 0f, 0f, 18f, 0f, 0f, 1.08f, 0f, 20f, 0f, 0f, 0f, 1f, 0f))
        else -> null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (imgRect.isEmpty) return false
        val inner = computeInnerRect(imgRect)
        val nx = ((e.x - inner.left) / max(1f, inner.width())).coerceIn(-0.5f, 1.5f)
        val ny = ((e.y - inner.top) / max(1f, inner.height())).coerceIn(-0.5f, 1.5f)

        // Exact inverse-matrix Keep+ / Erase- mask refinement brush
        if (cutoutRefineMode > 0 && fgMask != null && baseBmp != null && e.pointerCount == 1) {
            val mask = fgMask!!
            val bm = baseBmp!!
            val keep = cutoutRefineMode == 1
            val m = foregroundMatrix(inner, bm)
            val inv = Matrix()
            val mapped = if (m.invert(inv)) {
                val pts = floatArrayOf(e.x, e.y)
                inv.mapPoints(pts)
                (pts[0] / max(1f, bm.width.toFloat())).coerceIn(0f, 1f) to
                    (pts[1] / max(1f, bm.height.toFloat())).coerceIn(0f, 1f)
            } else {
                nx.coerceIn(0f, 1f) to ny.coerceIn(0f, 1f)
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pushMaskUndo()
                    BgCutoutEngine.paintMask(mask, mapped.first, mapped.second, cutoutBrushRadius / max(0.35f, fgScale), keep)
                    rawMask = mask.copy(Bitmap.Config.ALPHA_8, true)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    BgCutoutEngine.paintMask(mask, mapped.first, mapped.second, cutoutBrushRadius / max(0.35f, fgScale), keep)
                    rawMask = mask.copy(Bitmap.Config.ALPHA_8, true)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> { onMaskEdited?.invoke(); return true }
            }
        }

        if (drawMode) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeStroke = Stroke(mutableListOf(nx to ny), brushColor, brushWidthNorm, brushEngine).also { strokes.add(it) }
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    activeStroke?.pts?.add(nx to ny); invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { activeStroke = null; onSelectionChange?.invoke() }
            }
            return true
        }

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragTarget = 0
                activeTextIdx = texts.indexOfLast { hypot((nx - it.x).toDouble(), (ny - it.y).toDouble()) < 0.16 * it.scale }
                if (activeTextIdx >= 0) { activeImgIdx = -1; dragTarget = 1 }
                else {
                    activeImgIdx = images.indexOfLast { hypot((nx - it.x).toDouble(), (ny - it.y).toDouble()) < 0.22 * it.scale }
                    if (activeImgIdx >= 0) dragTarget = 2
                    else if (locationIdx > 0 && fgMask != null) dragTarget = 3
                }
                onSelectionChange?.invoke()
                lastX = e.x; lastY = e.y; invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount >= 2) {
                lastDist = hypot((e.getX(0) - e.getX(1)).toDouble(), (e.getY(0) - e.getY(1)).toDouble()).toFloat()
                lastAng = atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble()).toFloat()
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount >= 2 && lastDist > 10f) {
                    val nd = hypot((e.getX(0) - e.getX(1)).toDouble(), (e.getY(0) - e.getY(1)).toDouble()).toFloat()
                    val na = atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble()).toFloat()
                    val sc = (nd / lastDist).coerceIn(0.85f, 1.18f)
                    val da = Math.toDegrees((na - lastAng).toDouble()).toFloat()
                    if (dragTarget == 1 && activeTextIdx in texts.indices) {
                        texts[activeTextIdx].scale = (texts[activeTextIdx].scale * sc).coerceIn(0.35f, 4.5f)
                        texts[activeTextIdx].angle += da
                    } else if (dragTarget == 2 && activeImgIdx in images.indices) {
                        images[activeImgIdx].scale = (images[activeImgIdx].scale * sc).coerceIn(0.25f, 5f)
                        images[activeImgIdx].angle += da
                    } else if (dragTarget == 3 || (locationIdx > 0 && fgMask != null)) {
                        fgScale = (fgScale * sc).coerceIn(0.25f, 3.2f)
                        fgAngle += da
                    }
                    lastDist = nd; lastAng = na; invalidate()
                } else if (e.pointerCount == 1) {
                    val dx = (e.x - lastX) / max(1f, imgRect.width())
                    val dy = (e.y - lastY) / max(1f, imgRect.height())
                    when (dragTarget) {
                        1 -> if (activeTextIdx in texts.indices) { texts[activeTextIdx].x += dx; texts[activeTextIdx].y += dy }
                        2 -> if (activeImgIdx in images.indices) { images[activeImgIdx].x += dx; images[activeImgIdx].y += dy }
                        3 -> { fgX += dx; fgY += dy }
                    }
                    lastX = e.x; lastY = e.y; invalidate()
                }
            }
            MotionEvent.ACTION_UP -> { onSelectionChange?.invoke() }
        }
        return true
    }

    fun exportBitmap(maxSide: Int): Bitmap? {
        val bm = baseBmp ?: return null
        val targetRatio = if (aspectRatio > 0f) aspectRatio else (bm.width.toFloat() / max(1, bm.height))
        val outW: Int; val outH: Int
        if (targetRatio >= 1f) {
            outW = min(maxSide, max(1080, bm.width))
            outH = max(1, (outW / targetRatio).toInt())
        } else {
            outH = min(maxSide, max(1080, bm.height))
            outW = max(1, (outH * targetRatio).toInt())
        }
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        if (locationIdx == 1) cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        renderToCanvas(cv, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), bm, isExport = true)
        return out
    }

    companion object {
        val FONT_NAMES = listOf("App Bold", "Geometric", "Serif", "Mono", "Condensed", "Script", "Display")
        val STYLE_NAMES = listOf("Shadow", "Pill Box", "Neon Glow", "Outline", "Frosted", "Gradient")
        fun resolveFont(idx: Int): Typeface = when (idx) {
            1 -> Typeface.create("sans-serif-medium", Typeface.BOLD)
            2 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            3 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            4 -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
            5 -> Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
            6 -> Typeface.create("sans-serif-black", Typeface.BOLD)
            else -> Fonts.face(Typeface.BOLD)
        }
    }
}

class PhotoEditorActivity : BaseActivity() {
    private lateinit var path: String
    private lateinit var canvas: PhotoEditorCanvas
    private lateinit var tabBar: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var infoChip: TextView

    // 0=Remove BG, 1=Locations, 2=Filters, 3=Adjust, 4=Crop, 5=Draw, 6=Text, 7=Layers, 8=Frame
    private var activeTab = 2
    private var cutoutMode = BgCutoutEngine.MODE_SMART
    private var cutoutSens = 52
    private var cutoutEdgeTrim = 0    // -6..+6 non-destructive edge shrink/grow
    private var cutoutFeather = 6     // 0..18 soft border feather
    private var activeCutoutSlider = 0 // 0=Sens, 1=EdgeTrim, 2=Feather, 3=BrushSize
    private var activeLocCategory = "All"
    private var activeAdjustKey = "bright"

    // Persist horizontal scroll offsets so tapping chips never resets scrolls to item #1!
    private val hScrollOffsets = HashMap<String, Int>()

    private data class Snapshot(
        val br: Float, val co: Float, val sa: Float, val ex: Float, val wa: Float, val ti: Float,
        val hi: Float, val sh: Float, val fa: Float, val cl: Float, val shp: Float, val vi: Float, val bl: Float,
        val gr: Float, val sp: Float, val cp: Float, val pr: Int, val ps: Float, val deg: Float, val ar: Float,
        val bp: Float, val crp: Float, val bc: Int, val sc: Int, val loc: Int, val seed: Int, val blurBg: Float,
        val fgX: Float, val fgY: Float, val fgSc: Float, val fgAng: Float, val fgAmb: Float, val fgSh: Boolean
    )
    private val undoStack = ArrayList<Snapshot>()
    private val redoStack = ArrayList<Snapshot>()

    private val PRESETS = listOf(
        "Original", "Clarity", "Vivid", "Warm Gold", "Cool Ice", "Noir B&W", "Sepia",
        "Matte Film", "Teal-Orange", "Velvet", "Kodak", "Cyber", "Peach", "Sunset",
        "Arctic", "Moody", "Drama", "Pop Art", "Silvers", "Vintage",
        "Golden Hr", "Emerald", "Rose Fade", "Neon Club", "Cinema 35", "HDR Crisp",
        "Bleach", "Indigo", "Desert", "Pure Bright"
    )
    private val FILTER_COLORS = intArrayOf(
        0xFF78909C.toInt(), 0xFF42A5F5.toInt(), 0xFFFF5252.toInt(), 0xFFFFB74D.toInt(), 0xFF29B6F6.toInt(),
        0xFF455A64.toInt(), 0xFF8D6E63.toInt(), 0xFF7E57C2.toInt(), 0xFF26A69A.toInt(), 0xFFEC407A.toInt(),
        0xFFFFCA28.toInt(), 0xFF5C6BC0.toInt(), 0xFFFF8A65.toInt(), 0xFFFF7043.toInt(), 0xFF80DEEA.toInt(),
        0xFF546E7A.toInt(), 0xFF37474F.toInt(), 0xFFE91E63.toInt(), 0xFFB0BEC5.toInt(), 0xFFD4A373.toInt(),
        0xFFFFA000.toInt(), 0xFF2E7D32.toInt(), 0xFFF06292.toInt(), 0xFFAA00FF.toInt(), 0xFF00838F.toInt(),
        0xFFFF6D00.toInt(), 0xFF607D8B.toInt(), 0xFF283593.toInt(), 0xFFE65100.toInt(), 0xFFCFD8DC.toInt()
    )

    private var cachedFilterThumbs: Array<Bitmap?>? = null
    private var cachedLocThumbs: Array<Bitmap?>? = null
    private var thumbSourceKey: Int = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        path = intent.getStringExtra("path") ?: run { finish(); return }
        activeTab = intent.getIntExtra("tab", 2).coerceIn(0, 8)

        val root = newRoot(File(path).name, listOf(
            "undo" to { doUndo() },
            "redo" to { doRedo() },
            "layers" to { toggleCompare() },
            "save" to { showExportDialog() }
        ))
        val t = Th.cur

        infoChip = U.text(this, "MWeditor Photo Studio · Tap any tool below", 11.5f, t.sub).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(t.surface)
            setPadding(U.dp(context, 10), U.dp(context, 5), U.dp(context, 10), U.dp(context, 5))
        }
        root.addView(infoChip)

        canvas = PhotoEditorCanvas(this).apply {
            setBackgroundColor(0xFF0E1015.toInt())
            onSelectionChange = { updateCanvasStatus(); pushHistory() }
            onMaskEdited = { updateCanvasStatus() }
        }
        root.addView(canvas, LinearLayout.LayoutParams(-1, 0, 1f))

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(t.surface)
            setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 8))
            elevation = U.dp(context, 6).toFloat()
        }
        root.addView(panel)

        val tabIcons = listOf(
            "cutout" to "Remove BG",
            "backdrop" to "Locations",
            "fx" to "Filters",
            "sliders" to "Adjust",
            "crop" to "Crop",
            "brush" to "Draw",
            "text" to "Text",
            "sticker" to "Layers",
            "frame" to "Frame"
        )
        tabBar = LinearLayout(this).apply {
            setBackgroundColor(t.bar)
            setPadding(U.dp(context, 4), U.dp(context, 5), U.dp(context, 4), U.dp(context, 6))
        }
        tabIcons.forEachIndexed { idx, (ic, lbl) ->
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(U.dp(context, 6), U.dp(context, 6), U.dp(context, 6), U.dp(context, 6))
                addView(Icons.IconView(context, ic, Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 19), U.dp(context, 19)))
                addView(U.text(context, lbl, 9.5f, Color.WHITE).apply {
                    gravity = Gravity.CENTER; maxLines = 1
                    setPadding(0, U.dp(context, 3), 0, 0)
                })
                setOnClickListener { selectTab(idx) }
            }
            tabBar.addView(col, LinearLayout.LayoutParams(U.dp(context, 68), -2).apply { rightMargin = U.dp(context, 3) })
        }
        root.addView(hScroll("main_tabs", tabBar).apply { setBackgroundColor(t.bar) })
        setContentView(root)

        loadPhoto()
        selectTab(activeTab)
    }

    private fun hScroll(key: String, content: View): HorizontalScrollView {
        val sv = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(content)
        }
        val saved = hScrollOffsets[key] ?: 0
        if (saved > 0) sv.post { sv.scrollTo(saved, 0) }
        sv.viewTreeObserver.addOnScrollChangedListener {
            hScrollOffsets[key] = sv.scrollX
        }
        return sv
    }

    private fun loadPhoto() {
        Thread {
            val bm = Thumbs.full(path, 2048)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (bm == null) { toast("Cannot decode image"); finish(); return@runOnUiThread }
                canvas.baseBmp = bm
                cachedFilterThumbs = null
                pushHistory()
                renderToolPanel()
                if ((activeTab == 0 || activeTab == 1) && canvas.fgMask == null) {
                    runAutoCutout(silent = true, targetLocIdx = if (activeTab == 1) 2 else 1)
                }
            }
        }.start()
    }

    private fun updateCanvasStatus() {
        val locName = LocationSceneRenderer.LOCATIONS.getOrNull(canvas.locationIdx)?.name ?: "Original"
        infoChip.text = when {
            canvas.compareOriginal -> "Comparing Original Photo (Tap Compare icon to resume)"
            canvas.fgMask != null && canvas.cutoutRefineMode == 1 -> "Keep + Brush: Paint finger over subject areas to restore"
            canvas.fgMask != null && canvas.cutoutRefineMode == 2 -> "Erase - Brush: Paint finger over unwanted spots to remove"
            canvas.locationIdx > 0 -> "$locName · Drag subject to move · Pinch to resize & rotate"
            canvas.drawMode -> "Draw Mode: Drag finger on photo to paint"
            canvas.activeTextIdx >= 0 -> "Text Selected: Drag or pinch-rotate on photo"
            canvas.activeImgIdx >= 0 -> "Layer Selected: Drag or pinch-rotate"
            else -> "MWeditor Photo Studio · ${PRESETS.getOrElse(canvas.filterPreset) { "Original" }}"
        }
    }

    private fun toggleCompare() {
        canvas.compareOriginal = !canvas.compareOriginal
        canvas.invalidate()
        updateCanvasStatus()
    }

    private fun pushHistory() {
        val s = Snapshot(
            canvas.brightness, canvas.contrast, canvas.saturation, canvas.exposure, canvas.warmth, canvas.tint,
            canvas.highlights, canvas.shadows, canvas.fade, canvas.clarity, canvas.sharpenAmt, canvas.vignette, canvas.blurAmt,
            canvas.grainAmt, canvas.splitTone, canvas.colorPop, canvas.filterPreset, canvas.filterStrength, canvas.straightenDeg, canvas.aspectRatio,
            canvas.borderPct, canvas.cornerPct, canvas.borderColor, canvas.strokes.size,
            canvas.locationIdx, canvas.sceneSeed, canvas.bgBlur, canvas.fgX, canvas.fgY, canvas.fgScale, canvas.fgAngle,
            canvas.fgAmbientMatch, canvas.fgDropShadow
        )
        if (undoStack.lastOrNull() == s) return
        undoStack.add(s)
        if (undoStack.size > 25) undoStack.removeAt(0)
        redoStack.clear()
    }

    private fun applySnapshot(s: Snapshot) {
        canvas.brightness = s.br; canvas.contrast = s.co; canvas.saturation = s.sa; canvas.exposure = s.ex
        canvas.warmth = s.wa; canvas.tint = s.ti; canvas.highlights = s.hi; canvas.shadows = s.sh
        canvas.fade = s.fa; canvas.clarity = s.cl; canvas.sharpenAmt = s.shp; canvas.vignette = s.vi; canvas.blurAmt = s.bl
        canvas.grainAmt = s.gr; canvas.splitTone = s.sp; canvas.colorPop = s.cp; canvas.filterPreset = s.pr; canvas.filterStrength = s.ps
        canvas.straightenDeg = s.deg; canvas.aspectRatio = s.ar; canvas.borderPct = s.bp
        canvas.cornerPct = s.crp; canvas.borderColor = s.bc
        canvas.locationIdx = s.loc; canvas.sceneSeed = s.seed; canvas.bgBlur = s.blurBg
        canvas.fgX = s.fgX; canvas.fgY = s.fgY; canvas.fgScale = s.fgSc; canvas.fgAngle = s.fgAng
        canvas.fgAmbientMatch = s.fgAmb; canvas.fgDropShadow = s.fgSh
        while (canvas.strokes.size > s.sc && canvas.strokes.isNotEmpty()) canvas.strokes.removeAt(canvas.strokes.size - 1)
        canvas.invalidate(); renderToolPanel(); updateCanvasStatus()
    }

    private fun doUndo() {
        if (undoStack.size <= 1) { toast("Nothing left to undo"); return }
        redoStack.add(undoStack.removeAt(undoStack.size - 1))
        applySnapshot(undoStack.last())
    }

    private fun doRedo() {
        if (redoStack.isEmpty()) { toast("Nothing to redo"); return }
        val s = redoStack.removeAt(redoStack.size - 1)
        undoStack.add(s); applySnapshot(s)
    }

    private fun selectTab(idx: Int) {
        activeTab = idx
        canvas.drawMode = idx == 5
        if (idx != 0) canvas.cutoutRefineMode = 0
        val t = Th.cur
        for (i in 0 until tabBar.childCount) {
            val col = tabBar.getChildAt(i) as LinearLayout
            val on = i == idx
            col.background = U.round(this, if (on) t.accent else 0x00000000, 12)
            (col.getChildAt(0) as Icons.IconView).tint = if (on) Color.WHITE else 0xAAFFFFFF.toInt()
            (col.getChildAt(1) as TextView).apply {
                setTextColor(if (on) Color.WHITE else 0xAAFFFFFF.toInt())
                typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
            }
        }
        if ((idx == 0 || idx == 1) && canvas.fgMask == null && canvas.baseBmp != null) {
            runAutoCutout(silent = true, targetLocIdx = if (idx == 1) 2 else 1)
        }
        renderToolPanel()
        updateCanvasStatus()
    }

    private fun applyEdgeRefineNonDestructive() {
        val raw = canvas.rawMask ?: return
        Thread {
            val adj = BgCutoutEngine.adjustMaskEdge(raw, cutoutEdgeTrim, cutoutFeather)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                canvas.fgMask = adj
                canvas.invalidate()
                updateCanvasStatus()
            }
        }.start()
    }

    private fun runAutoCutout(silent: Boolean = false, targetLocIdx: Int = -1) {
        val bm = canvas.baseBmp ?: return
        if (!silent) toast("Removing background offline…")
        val mode = cutoutMode; val sens = cutoutSens; val trim = cutoutEdgeTrim; val feath = cutoutFeather

        fun applyExtractedMask(maskAlpha: Bitmap, usedLabel: String) {
            val cleanBase = if (maskAlpha.config == Bitmap.Config.ALPHA_8) maskAlpha else BgCutoutEngine.toAlphaMask(maskAlpha)
            if (cleanBase !== maskAlpha && !maskAlpha.isRecycled) maskAlpha.recycle()
            val refined = if (trim != 0) BgCutoutEngine.adjustMaskEdge(cleanBase, trim, feath) else cleanBase
            canvas.rawMask = cleanBase
            canvas.fgMask = refined
            val chosen = if (targetLocIdx >= 0) targetLocIdx else if (canvas.locationIdx > 0) canvas.locationIdx else 1
            canvas.locationIdx = chosen
            canvas.invalidate()
            pushHistory()
            renderToolPanel()
            updateCanvasStatus()
            if (!silent) toast("$usedLabel ready!")
        }

        if (mode == BgCutoutEngine.MODE_SMART) {
            OfflineAi.segmentPersonMask(bm) { aiMask ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        aiMask?.recycle()
                        return@runOnUiThread
                    }
                    if (aiMask != null && BgCutoutEngine.maskCoverage(aiMask) in 0.03f..0.96f) {
                        applyExtractedMask(aiMask, "AI Subject Cutout")
                        return@runOnUiThread
                    }
                    aiMask?.recycle()
                    Thread {
                        val objMask = BgCutoutEngine.extractMask(bm, BgCutoutEngine.MODE_VIVID, sens, feath)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) {
                                objMask.recycle()
                                return@runOnUiThread
                            }
                            val coverage = BgCutoutEngine.maskCoverage(objMask)
                            if (coverage !in 0.01f..0.99f) {
                                objMask.recycle()
                                toast("Could not find a clear subject. Try Portrait mode or refine with Keep+ / Erase-.")
                                return@runOnUiThread
                            }
                            applyExtractedMask(objMask, "Smart Object Cutout")
                        }
                    }.start()
                }
            }
            return
        }

        Thread {
            val mask = runCatching { BgCutoutEngine.extractMask(bm, mode, sens, feath) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    mask?.recycle()
                    return@runOnUiThread
                }
                if (mask == null) {
                    toast("Background removal failed. Try a smaller photo or another cutout mode.")
                    return@runOnUiThread
                }
                applyExtractedMask(mask, "${BgCutoutEngine.MODE_NAMES.getOrElse(mode) { "Cutout" }} Matte")
            }
        }.start()
    }

    private fun openToneCurvesDialog() {
        if (canvas.baseBmp == null) return toast("Load a photo first")
        val presets = arrayOf("Custom Sliders", "S-Curve Contrast", "Matte Film Fade", "Bright Lift", "Deep Cinema Shadow", "Crisp Punch")
        AlertDialog.Builder(this).setTitle("Tone Curves (LUT)")
            .setItems(presets) { _, which ->
                if (which == 0) {
                    val wrap = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(U.dp(context, 18), U.dp(context, 12), U.dp(context, 18), U.dp(context, 8))
                    }
                    var sh = 0f; var mid = 0f; var hi = 0f
                    fun mkSeek(label: String, onCh: (Float) -> Unit) {
                        val tv = U.text(this, "$label: 0", 12f, Th.cur.text)
                        val sb = SeekBar(this).apply {
                            max = 200; progress = 100
                            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { val v = p - 100; tv.text = "$label: $v"; onCh(v.toFloat()) }
                                override fun onStartTrackingTouch(s: SeekBar?) {}
                                override fun onStopTrackingTouch(s: SeekBar?) {}
                            })
                        }
                        wrap.addView(tv); wrap.addView(sb)
                    }
                    mkSeek("Shadows") { sh = it }
                    mkSeek("Midtones") { mid = it }
                    mkSeek("Highlights") { hi = it }
                    AlertDialog.Builder(this).setTitle("Custom Tone Curve")
                        .setView(wrap)
                        .setPositiveButton("Apply") { _, _ -> applyBitmapTransform("Applying Tone Curve…") { OfflineAi.applyToneCurve(it, sh, mid, hi) } }
                        .setNegativeButton("Cancel", null).show()
                } else {
                    val (sh, mid, hi) = when (which) {
                        1 -> Triple(-28f, 8f, 32f)
                        2 -> Triple(45f, 12f, -18f)
                        3 -> Triple(30f, 35f, 18f)
                        4 -> Triple(-42f, -12f, 20f)
                        else -> Triple(-18f, 18f, 38f)
                    }
                    applyBitmapTransform("Applying ${presets[which]}…") { OfflineAi.applyToneCurve(it, sh, mid, hi) }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun openHslMixerDialog() {
        if (canvas.baseBmp == null) return toast("Load a photo first")
        val bands = arrayOf("Red", "Orange", "Yellow", "Green", "Cyan", "Blue", "Purple", "Magenta")
        AlertDialog.Builder(this).setTitle("HSL Color Mixer (8 Bands)")
            .setItems(bands) { _, bIdx ->
                val wrap = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(U.dp(context, 18), U.dp(context, 12), U.dp(context, 18), U.dp(context, 8))
                }
                var hue = 0f; var sat = 0f; var lum = 0f
                fun mkSeek(label: String, maxV: Int, onCh: (Float) -> Unit) {
                    val tv = U.text(this, "$label: 0", 12f, Th.cur.text)
                    val sb = SeekBar(this).apply {
                        max = maxV * 2; progress = maxV
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { val v = p - maxV; tv.text = "$label: $v"; onCh(v.toFloat()) }
                            override fun onStartTrackingTouch(s: SeekBar?) {}
                            override fun onStopTrackingTouch(s: SeekBar?) {}
                        })
                    }
                    wrap.addView(tv); wrap.addView(sb)
                }
                mkSeek("Hue (°)", 60) { hue = it }
                mkSeek("Saturation", 100) { sat = it }
                mkSeek("Luminance", 100) { lum = it }
                AlertDialog.Builder(this).setTitle("HSL — ${bands[bIdx]}")
                    .setView(wrap)
                    .setPositiveButton("Apply") { _, _ -> applyBitmapTransform("Adjusting ${bands[bIdx]} HSL…") { OfflineAi.applyHslBand(it, bIdx, hue, sat, lum) } }
                    .setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun openSpotHealDialog() {
        val base = canvas.baseBmp ?: return toast("Load a photo first")
        val preview = base.copy(Bitmap.Config.ARGB_8888, true)
        var cx = preview.width / 2f
        var cy = preview.height / 2f
        var rad = min(preview.width, preview.height) * 0.06f

        val iv = ImageView(this).apply {
            setImageBitmap(preview)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN || ev.action == MotionEvent.ACTION_MOVE) {
                    if (v.width > 0 && v.height > 0) {
                        cx = (ev.x / v.width).coerceIn(0f, 1f) * preview.width
                        cy = (ev.y / v.height).coerceIn(0f, 1f) * preview.height
                        if (ev.action == MotionEvent.ACTION_DOWN) {
                            OfflineAi.healSpot(preview, cx, cy, rad)
                            setImageBitmap(preview)
                        }
                    }
                }
                true
            }
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
            addView(U.text(context, "Tap directly on blemishes, dust, or spots to heal seamlessly:", 12f, Th.cur.sub))
            addView(iv, LinearLayout.LayoutParams(-1, U.dp(context, 280)).apply { topMargin = U.dp(context, 8) })
            val rTv = U.text(context, "Brush size: ${rad.toInt()} px", 11.5f, Th.cur.text)
            addView(rTv)
            addView(SeekBar(context).apply {
                max = 100; progress = 35
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                        rad = max(8f, min(preview.width, preview.height) * (0.015f + p * 0.0012f))
                        rTv.text = "Brush size: ${rad.toInt()} px"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
        }
        AlertDialog.Builder(this).setTitle("Spot Healing Brush")
            .setView(wrap)
            .setPositiveButton("Apply") { _, _ ->
                canvas.baseBmp = preview
                cachedFilterThumbs = null
                canvas.invalidate()
                pushHistory()
                toast("Healing applied!")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runAiUpscale() {
        val base = canvas.baseBmp ?: return toast("Load a photo first")
        val oldW = base.width; val oldH = base.height
        applyBitmapTransform("Upscaling 2× from ${oldW}×${oldH}…") { OfflineAi.upscale2x(it) }
    }

    private fun runAiOcr() {
        val base = canvas.baseBmp ?: return toast("Load a photo first")
        toast("Scanning text offline with ML Kit OCR…")
        OfflineAi.recognizeText(base) { text ->
            if (isFinishing || isDestroyed) return@recognizeText
            if (text.isBlank()) {
                toast("No readable text detected in this photo")
                return@recognizeText
            }
            AlertDialog.Builder(this).setTitle("Extracted Text (Offline OCR)")
                .setMessage(text.take(3000))
                .setPositiveButton("Copy All") { _, _ ->
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("ocr_text", text))
                    toast("Copied extracted text")
                }
                .setNeutralButton("Open in Editor") { _, _ ->
                    val out = File(File(cacheDir, "ocr").apply { mkdirs() }, "photo_ocr_${System.currentTimeMillis()}.txt")
                    out.writeText(text, Charsets.UTF_8)
                    startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path))
                }
                .setNegativeButton("Close", null).show()
        }
    }

    private fun runAiAnalyze() {
        val base = canvas.baseBmp ?: return toast("Load a photo first")
        toast("Analyzing image offline…")
        Thread {
            val score = OfflineAi.sharpnessScore(base)
            val label = OfflineAi.sharpnessLabel(score)
            OfflineAi.labelImage(base) { tags ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val msg = buildString {
                        append("Resolution: ").append(base.width).append(" × ").append(base.height).append('\n')
                        append("Sharpness: ").append(String.format(Locale.US, "%.1f", score)).append("  (").append(label).append(")\n\n")
                        append("Detected Labels (Offline AI):\n")
                        if (tags.isEmpty()) append("• None above confidence threshold")
                        else tags.take(10).forEach { (name, conf) ->
                            append("• ").append(name).append("  (").append((conf * 100).toInt()).append("%)\n")
                        }
                    }
                    AlertDialog.Builder(this).setTitle("AI Photo Analysis").setMessage(msg).setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun applyBitmapTransform(msg: String, fn: (Bitmap) -> Bitmap) {
        val base = canvas.baseBmp ?: return
        toast(msg)
        Thread {
            val out = runCatching { fn(base) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (out == null) return@runOnUiThread toast("Transform failed")
                canvas.baseBmp = out
                cachedFilterThumbs = null
                canvas.invalidate()
                pushHistory()
                updateCanvasStatus()
            }
        }.start()
    }

    private fun ensureFilterThumbnails(base: Bitmap) {
        if (cachedFilterThumbs != null && thumbSourceKey == base.hashCode()) return
        thumbSourceKey = base.hashCode()
        val arr = arrayOfNulls<Bitmap>(PRESETS.size)
        cachedFilterThumbs = arr
        Thread {
            val sq = min(base.width, base.height)
            val crop = Bitmap.createBitmap(base, (base.width - sq) / 2, (base.height - sq) / 2, sq, sq)
            val mini = Bitmap.createScaledBitmap(crop, 108, 108, true)
            if (crop !== base) crop.recycle()
            for (i in PRESETS.indices) arr[i] = canvas.renderThumbnail(mini, i)
            mini.recycle()
            runOnUiThread { if (activeTab == 2 && !isFinishing) renderToolPanel() }
        }.start()
    }

    private fun ensureLocationThumbnails() {
        if (cachedLocThumbs != null) return
        val arr = arrayOfNulls<Bitmap>(LocationSceneRenderer.LOCATIONS.size)
        cachedLocThumbs = arr
        val seed = canvas.sceneSeed
        val custom = canvas.customBgBmp
        val orig = canvas.baseBmp
        Thread {
            for (i in LocationSceneRenderer.LOCATIONS.indices) {
                arr[i] = LocationSceneRenderer.renderScene(136, 92, i, seed, custom, orig, 0f)
            }
            runOnUiThread { if (activeTab == 1 && !isFinishing) renderToolPanel() }
        }.start()
    }

    private fun renderToolPanel() {
        panel.removeAllViews()
        val t = Th.cur
        when (activeTab) {
            // ---------- 0: Dedicated Background Remover & Matte Refiner ----------
            0 -> {
                val topRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun pill(lbl: String, on: Boolean, col: Int = t.accent, fn: () -> Unit) = topRow.addView(U.text(this, lbl, 11f, if (on) Color.WHITE else t.text).apply {
                    typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
                    background = U.round(context, if (on) col else t.bg, 10)
                    setPadding(U.dp(context, 10), U.dp(context, 5), U.dp(context, 10), U.dp(context, 5))
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })

                BgCutoutEngine.MODE_NAMES.forEachIndexed { mIdx, name ->
                    pill(name, cutoutMode == mIdx && canvas.fgMask != null) {
                        cutoutMode = mIdx
                        runAutoCutout(false, if (canvas.locationIdx == 0) 1 else canvas.locationIdx)
                    }
                }
                pill("Add Location →", false, 0xFF00897B.toInt()) {
                    selectTab(1)
                }
                panel.addView(hScroll("cutout_modes", topRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 6) })

                val brushRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun bbtn(icon: String, lbl: String, active: Boolean, col: Int = t.accent, fn: () -> Unit) {
                    val b = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        background = U.round(context, if (active) col else t.bg, 10)
                        setPadding(U.dp(context, 8), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                        addView(Icons.IconView(context, icon, if (active) Color.WHITE else t.text), LinearLayout.LayoutParams(U.dp(context, 14), U.dp(context, 14)).apply { rightMargin = U.dp(context, 4) })
                        addView(U.text(context, lbl, 10.5f, if (active) Color.WHITE else t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
                        setOnClickListener { fn() }
                    }
                    brushRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                }
                bbtn("move", "Move FG", canvas.cutoutRefineMode == 0) { canvas.cutoutRefineMode = 0; renderToolPanel(); updateCanvasStatus() }
                bbtn("plus", "Keep +", canvas.cutoutRefineMode == 1, 0xFF2E7D32.toInt()) { canvas.cutoutRefineMode = 1; renderToolPanel(); updateCanvasStatus() }
                bbtn("cutout", "Erase -", canvas.cutoutRefineMode == 2, 0xFFD84315.toInt()) { canvas.cutoutRefineMode = 2; renderToolPanel(); updateCanvasStatus() }
                bbtn("refresh", "Invert FG↔BG", false, 0xFF5C6BC0.toInt()) {
                    val m = canvas.fgMask ?: return@bbtn toast("Run cutout first")
                    canvas.pushMaskUndo()
                    val inv = BgCutoutEngine.invertMask(m)
                    canvas.fgMask = inv
                    canvas.rawMask = inv.copy(Bitmap.Config.ALPHA_8, true)
                    if (canvas.locationIdx == 0) canvas.locationIdx = 1
                    canvas.invalidate(); updateCanvasStatus(); toast("Inverted foreground & background")
                }
                if (canvas.maskUndoStack.isNotEmpty()) {
                    bbtn("undo", "Undo Mask", false, 0xFFEF5350.toInt()) {
                        if (canvas.undoMaskEdit()) { renderToolPanel(); updateCanvasStatus() }
                    }
                }
                bbtn("sliders", "Sens", activeCutoutSlider == 0) { activeCutoutSlider = 0; renderToolPanel() }
                bbtn("crop", "Trim Edge", activeCutoutSlider == 1) { activeCutoutSlider = 1; renderToolPanel() }
                bbtn("sparkle", "Feather", activeCutoutSlider == 2) { activeCutoutSlider = 2; renderToolPanel() }
                bbtn("brush", "Brush", activeCutoutSlider == 3) { activeCutoutSlider = 3; renderToolPanel() }
                bbtn("close", "Original BG", canvas.locationIdx == 0, 0xFF455A64.toInt()) {
                    canvas.locationIdx = 0; canvas.cutoutRefineMode = 0; renderToolPanel(); updateCanvasStatus()
                }
                panel.addView(hScroll("cutout_tools", brushRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })

                when (activeCutoutSlider) {
                    0 -> panel.addView(slider("Sensitivity", 10, 90, cutoutSens) { v, done ->
                        cutoutSens = v; if (done) runAutoCutout(true, if (canvas.locationIdx == 0) 1 else canvas.locationIdx)
                    })
                    1 -> panel.addView(slider("Edge Trim", -6, 6, cutoutEdgeTrim) { v, done ->
                        cutoutEdgeTrim = v; if (done) applyEdgeRefineNonDestructive()
                    })
                    2 -> panel.addView(slider("Edge Feather", 0, 18, cutoutFeather) { v, done ->
                        cutoutFeather = v; if (done) applyEdgeRefineNonDestructive()
                    })
                    else -> panel.addView(slider("Brush Radius", 10, 120, (canvas.cutoutBrushRadius * 1000).toInt()) { v, _ ->
                        canvas.cutoutBrushRadius = v / 1000f
                    })
                }
            }

            // ---------- 1: 37 Real Photographic Locations & Optical Bokeh Studio ----------
            1 -> {
                ensureLocationThumbnails()

                val catRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                LocationSceneRenderer.CATEGORIES.forEach { cat ->
                    val on = activeLocCategory == cat
                    catRow.addView(U.text(this, cat, 11f, if (on) Color.WHITE else t.text).apply {
                        typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
                        background = U.round(context, if (on) t.accent else t.bg, 10)
                        setPadding(U.dp(context, 10), U.dp(context, 5), U.dp(context, 10), U.dp(context, 5))
                        setOnClickListener { activeLocCategory = cat; renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                }
                panel.addView(hScroll("loc_cats", catRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 6) })

                val optRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun lbtn(icon: String, lbl: String, active: Boolean, col: Int = t.accent, fn: () -> Unit) {
                    val b = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        background = U.round(context, if (active) col else t.bg, 10)
                        setPadding(U.dp(context, 8), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                        addView(Icons.IconView(context, icon, if (active) Color.WHITE else t.text), LinearLayout.LayoutParams(U.dp(context, 14), U.dp(context, 14)).apply { rightMargin = U.dp(context, 4) })
                        addView(U.text(context, lbl, 10.5f, if (active) Color.WHITE else t.text).apply { typeface = Fonts.face(Typeface.BOLD) })
                        setOnClickListener { fn() }
                    }
                    optRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                }
                lbtn("refresh", "Remix Light", false, 0xFF00897B.toInt()) {
                    canvas.sceneSeed = (canvas.sceneSeed * 37 + 19) and 0x7FFF
                    cachedLocThumbs = null; canvas.invalidate(); renderToolPanel()
                }
                lbtn("sparkle", "Match Light", canvas.fgAmbientMatch > 0.05f) {
                    canvas.fgAmbientMatch = if (canvas.fgAmbientMatch > 0.05f) 0f else 0.36f
                    canvas.invalidate(); renderToolPanel()
                }
                lbtn("layers", "Shadow", canvas.fgDropShadow) {
                    canvas.fgDropShadow = !canvas.fgDropShadow; canvas.invalidate(); renderToolPanel()
                }
                lbtn("crop", "Center", false) {
                    canvas.fgX = 0.5f; canvas.fgY = 0.5f; canvas.fgScale = 1.0f; canvas.fgAngle = 0f; canvas.invalidate()
                }
                lbtn("image", "Photo BG", canvas.locationIdx == LocationSceneRenderer.LOCATIONS.lastIndex, 0xFFEF5350.toInt()) {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 402)
                }
                lbtn("cutout", "Refine Cutout →", false, 0xFF455A64.toInt()) { selectTab(0) }
                panel.addView(hScroll("loc_opts", optRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })

                panel.addView(slider("BG Blur (DSLR)", 0, 100, (canvas.bgBlur * 100).toInt()) { v, done ->
                    canvas.bgBlur = v / 100f; if (done) pushHistory()
                })

                val locRow = LinearLayout(this)
                val thumbs = cachedLocThumbs
                LocationSceneRenderer.LOCATIONS.forEachIndexed { idx, spec ->
                    if (activeLocCategory != "All" && spec.cat != activeLocCategory && idx > 1) return@forEachIndexed
                    val on = canvas.locationIdx == idx
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        background = U.round(context, if (on) t.accent else t.bg, 11)
                        setPadding(U.dp(context, 4), U.dp(context, 4), U.dp(context, 4), U.dp(context, 5))
                        val preview = FrameLayout(context).apply {
                            background = U.round(context, spec.accent, 8); clipToOutline = true
                            val bm = thumbs?.getOrNull(idx)
                            if (bm != null && !bm.isRecycled) {
                                addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bm) }, FrameLayout.LayoutParams(-1, -1))
                            } else {
                                addView(Icons.IconView(context, "backdrop", Color.WHITE), FrameLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20), Gravity.CENTER))
                            }
                            addView(U.text(context, spec.tag, 8.5f, Color.WHITE).apply {
                                typeface = Fonts.face(Typeface.BOLD)
                                background = U.round(context, 0x99000000.toInt(), 5)
                                setPadding(U.dp(context, 4), U.dp(context, 1), U.dp(context, 4), U.dp(context, 1))
                            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                                leftMargin = U.dp(context, 3); bottomMargin = U.dp(context, 3)
                            })
                        }
                        addView(preview, LinearLayout.LayoutParams(U.dp(context, 74), U.dp(context, 50)))
                        addView(U.text(context, spec.name, 9.5f, if (on) Color.WHITE else t.text).apply {
                            typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL); maxLines = 1
                            setPadding(0, U.dp(context, 3), 0, 0)
                        })
                        setOnClickListener {
                            if (idx == LocationSceneRenderer.LOCATIONS.lastIndex && canvas.customBgBmp == null) {
                                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 402)
                            } else {
                                canvas.locationIdx = idx
                                if (idx > 0 && canvas.fgMask == null) {
                                    runAutoCutout(false, targetLocIdx = idx)
                                } else {
                                    canvas.invalidate()
                                    pushHistory()
                                }
                                renderToolPanel()
                                updateCanvasStatus()
                            }
                        }
                    }
                    locRow.addView(card, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                }
                panel.addView(hScroll("loc_strip", locRow))
            }

            // ---------- 2: Filters (30 Looks + Live Strength + Auto Enhance) ----------
            2 -> {
                canvas.baseBmp?.let { ensureFilterThumbnails(it) }
                val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                top.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, t.accent, 10)
                    setPadding(U.dp(context, 10), U.dp(context, 5), U.dp(context, 10), U.dp(context, 5))
                    addView(Icons.IconView(context, "wand", Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 14), U.dp(context, 14)).apply { rightMargin = U.dp(context, 4) })
                    addView(U.text(context, "Auto Enhance", 11f, Color.WHITE).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener {
                        canvas.contrast = 1.16f; canvas.saturation = 1.22f; canvas.clarity = 0.28f; canvas.sharpenAmt = 0.24f; canvas.shadows = 0.14f
                        canvas.invalidate(); pushHistory(); renderToolPanel(); updateCanvasStatus()
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 8) })
                top.addView(U.text(this, "Look: ${PRESETS.getOrElse(canvas.filterPreset) { "Original" }}", 11f, t.sub), LinearLayout.LayoutParams(0, -2, 1f))
                if (canvas.filterPreset > 0) {
                    top.addView(U.text(this, "${(canvas.filterStrength * 100).toInt()}%", 11f, t.accent).apply { typeface = Fonts.face(Typeface.BOLD) })
                }
                panel.addView(top, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })

                if (canvas.filterPreset > 0) {
                    panel.addView(slider("Strength %", 0, 100, (canvas.filterStrength * 100).toInt()) { v, done ->
                        canvas.filterStrength = v / 100f; canvas.invalidate(); if (done) pushHistory()
                    })
                }

                val row = LinearLayout(this)
                val thumbs = cachedFilterThumbs
                PRESETS.forEachIndexed { idx, name ->
                    val on = canvas.filterPreset == idx
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        background = U.round(context, if (on) t.accent else t.bg, 11)
                        setPadding(U.dp(context, 4), U.dp(context, 4), U.dp(context, 4), U.dp(context, 5))
                        val thumbBox = FrameLayout(context).apply {
                            background = U.round(context, FILTER_COLORS[idx], 9); clipToOutline = true
                            val bm = thumbs?.getOrNull(idx)
                            if (bm != null && !bm.isRecycled) {
                                addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bm) }, FrameLayout.LayoutParams(-1, -1))
                            } else {
                                addView(Icons.IconView(context, "fx", Color.WHITE), FrameLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20), Gravity.CENTER))
                            }
                        }
                        addView(thumbBox, LinearLayout.LayoutParams(U.dp(context, 60), U.dp(context, 54)))
                        addView(U.text(context, name, 10f, if (on) Color.WHITE else t.text).apply {
                            typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
                            maxLines = 1; setPadding(0, U.dp(context, 3), 0, 0)
                        })
                        setOnClickListener {
                            canvas.filterPreset = idx; canvas.invalidate(); pushHistory(); renderToolPanel(); updateCanvasStatus()
                        }
                    }
                    row.addView(card, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                }
                panel.addView(hScroll("filter_strip", row))
            }

            // ---------- 3: Iconic 15-Channel Retouch + Pro Offline AI Lab ----------
            3 -> {
                data class AdjParam(val key: String, val icon: String, val lbl: String, val min: Int, val max: Int, val cur: Int, val apply: (Int) -> Unit)
                val params = listOf(
                    AdjParam("bright", "brightness", "Bright", -50, 50, (canvas.brightness * 100).toInt()) { canvas.brightness = it / 100f },
                    AdjParam("contrast", "sliders", "Contrast", 50, 200, (canvas.contrast * 100).toInt()) { canvas.contrast = it / 100f },
                    AdjParam("saturate", "sparkle", "Saturate", 0, 220, (canvas.saturation * 100).toInt()) { canvas.saturation = it / 100f },
                    AdjParam("expose", "brightness", "Expose", -60, 60, (canvas.exposure * 100).toInt()) { canvas.exposure = it / 100f },
                    AdjParam("warmth", "fx", "Warmth", -100, 100, (canvas.warmth * 100).toInt()) { canvas.warmth = it / 100f },
                    AdjParam("tint", "fx", "Tint", -100, 100, (canvas.tint * 100).toInt()) { canvas.tint = it / 100f },
                    AdjParam("highs", "sparkle", "Highs", -100, 100, (canvas.highlights * 100).toInt()) { canvas.highlights = it / 100f },
                    AdjParam("shadows", "layers", "Shadows", -100, 100, (canvas.shadows * 100).toInt()) { canvas.shadows = it / 100f },
                    AdjParam("fade", "backdrop", "Fade", 0, 100, (canvas.fade * 100).toInt()) { canvas.fade = it / 100f },
                    AdjParam("clarity", "wand", "Clarity", 0, 100, (canvas.clarity * 100).toInt()) { canvas.clarity = it / 100f },
                    AdjParam("sharpen", "cutout", "Sharpen", 0, 100, (canvas.sharpenAmt * 100).toInt()) { canvas.sharpenAmt = it / 100f },
                    AdjParam("split", "transition", "Split Tint", -100, 100, (canvas.splitTone * 100).toInt()) { canvas.splitTone = it / 100f },
                    AdjParam("colpop", "eye_off", "Color Pop", 0, 100, (canvas.colorPop * 100).toInt()) {
                        canvas.colorPop = it / 100f
                        if (it > 5 && canvas.fgMask == null) runAutoCutout(true, 0)
                    },
                    AdjParam("vignette", "frame", "Vignette", 0, 100, (canvas.vignette * 100).toInt()) { canvas.vignette = it / 100f },
                    AdjParam("blur", "backdrop", "Blur", 0, 100, (canvas.blurAmt * 100).toInt()) { canvas.blurAmt = it / 100f },
                    AdjParam("grain", "grid", "Grain", 0, 100, (canvas.grainAmt * 100).toInt()) { canvas.grainAmt = it / 100f }
                )
                val active = params.firstOrNull { it.key == activeAdjustKey } ?: params.first()

                val topActions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun qbtn(ic: String, lbl: String, col: Int = t.bg, tc: Int = t.text, fn: () -> Unit) = topActions.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, col, 10)
                    setPadding(U.dp(context, 9), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                    addView(Icons.IconView(context, ic, tc), LinearLayout.LayoutParams(U.dp(context, 13), U.dp(context, 13)).apply { rightMargin = U.dp(context, 4) })
                    addView(U.text(context, lbl, 10.5f, tc).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })

                qbtn("wand", "Auto Tone", t.accent, Color.WHITE) {
                    canvas.contrast = 1.15f; canvas.saturation = 1.18f; canvas.clarity = 0.25f; canvas.sharpenAmt = 0.20f; canvas.shadows = 0.14f
                    canvas.invalidate(); pushHistory(); renderToolPanel()
                }
                qbtn("sliders", "Curves") { openToneCurvesDialog() }
                qbtn("fx", "HSL 8-Band") { openHslMixerDialog() }
                qbtn("brush", "Spot Heal") { openSpotHealDialog() }
                qbtn("sparkle", "2x Upscale") { runAiUpscale() }
                qbtn("doc", "AI OCR") { runAiOcr() }
                qbtn("info", "AI Tag") { runAiAnalyze() }
                qbtn("refresh", "Reset All") {
                    canvas.brightness = 0f; canvas.contrast = 1f; canvas.saturation = 1f; canvas.exposure = 0f
                    canvas.warmth = 0f; canvas.tint = 0f; canvas.highlights = 0f; canvas.shadows = 0f
                    canvas.fade = 0f; canvas.clarity = 0f; canvas.sharpenAmt = 0f; canvas.vignette = 0f
                    canvas.blurAmt = 0f; canvas.grainAmt = 0f; canvas.splitTone = 0f; canvas.colorPop = 0f
                    canvas.invalidate(); pushHistory(); renderToolPanel()
                }
                panel.addView(hScroll("adj_actions", topActions), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })

                panel.addView(slider(active.lbl, active.min, active.max, active.cur) { v, done ->
                    active.apply(v); canvas.invalidate(); if (done) pushHistory()
                })

                val rail = LinearLayout(this)
                params.forEach { p ->
                    val on = p.key == activeAdjustKey
                    val safeIc = if (Icons.paths.containsKey(p.icon)) p.icon else "sliders"
                    val tile = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                        background = U.round(context, if (on) t.accent else t.bg, 11)
                        setPadding(U.dp(context, 8), U.dp(context, 6), U.dp(context, 8), U.dp(context, 6))
                        addView(Icons.IconView(context, safeIc, if (on) Color.WHITE else t.text), LinearLayout.LayoutParams(U.dp(context, 18), U.dp(context, 18)))
                        addView(U.text(context, p.lbl, 9.5f, if (on) Color.WHITE else t.text).apply {
                            typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL); maxLines = 1
                            setPadding(0, U.dp(context, 3), 0, 0)
                        })
                        setOnClickListener { activeAdjustKey = p.key; renderToolPanel() }
                    }
                    rail.addView(tile, LinearLayout.LayoutParams(U.dp(context, 62), -2).apply { rightMargin = U.dp(context, 5) })
                }
                panel.addView(hScroll("adj_rail", rail))
            }

            // ---------- 4: Crop, Rotate, Flip, Straighten & Rule-of-Thirds ----------
            4 -> {
                val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun b(ic: String, lbl: String, col: Int = t.bg, tc: Int = t.text, fn: () -> Unit) = r.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, col, 11)
                    setPadding(U.dp(context, 11), U.dp(context, 7), U.dp(context, 11), U.dp(context, 7))
                    addView(Icons.IconView(context, ic, tc), LinearLayout.LayoutParams(U.dp(context, 15), U.dp(context, 15)).apply { rightMargin = U.dp(context, 5) })
                    addView(U.text(context, lbl, 11f, tc).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                b("crop", "Free Crop", t.accent, Color.WHITE) { startActivityForResult(Intent(this, CropActivity::class.java).putExtra("path", path), 88) }
                b("rotate", "90\u00b0") { rotateBase(90) }
                b("flip_h", "Flip H") { flipBase(true) }
                b("flip_v", "Flip V") { flipBase(false) }
                b("grid", if (canvas.showGrid) "Grid ON" else "3x3 Grid", if (canvas.showGrid) t.accent else t.bg, if (canvas.showGrid) Color.WHITE else t.text) {
                    canvas.showGrid = !canvas.showGrid; canvas.invalidate(); renderToolPanel()
                }
                panel.addView(hScroll("crop_bar", r))
                panel.addView(slider("Straighten", -45, 45, canvas.straightenDeg.toInt()) { v, done ->
                    canvas.straightenDeg = v.toFloat(); canvas.invalidate(); if (done) pushHistory()
                })
            }

            // ---------- 5: Draw Studio (7 Brush Engines incl. Callout Arrow & Privacy Blur) ----------
            5 -> {
                val r1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                listOf("Marker", "Neon Glow", "Highlight", "Dashed", "Arrow", "Privacy Blur", "Eraser").forEachIndexed { idx, lbl ->
                    val on = canvas.brushEngine == idx
                    r1.addView(U.text(this, lbl, 11f, if (on) Color.WHITE else t.text).apply {
                        background = U.round(context, if (on) t.accent else t.bg, 10)
                        setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                        setOnClickListener { canvas.brushEngine = idx; renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                }
                r1.addView(U.text(this, "Undo", 11f, 0xFFEF5350.toInt()).apply {
                    background = U.round(context, t.bg, 10); setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                    setOnClickListener { if (canvas.strokes.isNotEmpty()) { canvas.strokes.removeAt(canvas.strokes.size - 1); canvas.invalidate() } }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                r1.addView(U.text(this, "Clear All", 11f, t.sub).apply {
                    background = U.round(context, t.bg, 10); setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                    setOnClickListener { canvas.strokes.clear(); canvas.invalidate() }
                })
                panel.addView(hScroll("draw_engines", r1), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 6) })

                val colors = intArrayOf(Color.WHITE, Color.BLACK, 0xFFFF5A1F.toInt(), 0xFFFFD54F.toInt(), 0xFF66BB6A.toInt(), 0xFF29B6F6.toInt(), 0xFFAB47BC.toInt(), 0xFFEC407A.toInt())
                val cr = LinearLayout(this)
                colors.forEach { c ->
                    cr.addView(View(this).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(U.dp(context, 2), if (canvas.brushColor == c) t.accent else 0x55FFFFFF) }
                        setOnClickListener { canvas.brushColor = c; renderToolPanel() }
                    }, LinearLayout.LayoutParams(U.dp(context, 28), U.dp(context, 28)).apply { rightMargin = U.dp(context, 8) })
                }
                panel.addView(hScroll("draw_colors", cr))
                panel.addView(slider("Brush Size", 3, 60, (canvas.brushWidthNorm * 1000).toInt()) { v, _ -> canvas.brushWidthNorm = v / 1000f })
            }

            // ---------- 6: Text & Fonts Studio ----------
            6 -> {
                val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun b(ic: String, lbl: String, col: Int = t.bg, tc: Int = t.text, fn: () -> Unit) = r.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, col, 11)
                    setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
                    addView(Icons.IconView(context, ic, tc), LinearLayout.LayoutParams(U.dp(context, 15), U.dp(context, 15)).apply { rightMargin = U.dp(context, 5) })
                    addView(U.text(context, lbl, 11.5f, tc).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                b("plus", "Add Text", t.accent, Color.WHITE) { addTextDialog() }
                if (canvas.activeTextIdx in canvas.texts.indices) {
                    b("edit", "Edit Font & Style") { addTextDialog(canvas.activeTextIdx) }
                    b("trash", "Delete", 0xFFEF5350.toInt(), Color.WHITE) {
                        canvas.texts.removeAt(canvas.activeTextIdx); canvas.activeTextIdx = -1; canvas.invalidate(); renderToolPanel()
                    }
                }
                listOf("STUDIO", "RAW", "MWEDITOR", "VIP", "2026", "PRO").forEach { stamp ->
                    b("font", stamp) {
                        canvas.texts.add(PhotoEditorCanvas.TextOverlay(stamp, 0.5f, 0.84f, 0.85f, 0f, Color.WHITE, 6, 5))
                        canvas.activeTextIdx = canvas.texts.size - 1; canvas.invalidate(); renderToolPanel()
                    }
                }
                panel.addView(hScroll("text_tools", r))
                if (canvas.activeTextIdx in canvas.texts.indices) {
                    panel.addView(slider("Text Scale %", 40, 250, (canvas.texts[canvas.activeTextIdx].scale * 100).toInt()) { v, _ ->
                        canvas.texts[canvas.activeTextIdx].scale = v / 100f; canvas.invalidate()
                    })
                }
            }

            // ---------- 7: Stickers & Image Overlays ----------
            7 -> {
                val stickers = listOf("✨", "🔥", "❤️", "😎", "🎉", "🌟", "📸", "🎬", "👑", "🌈", "⚡", "💯", "💎", "🎵")
                val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                r.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, t.accent, 11)
                    setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
                    addView(Icons.IconView(context, "image", Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 15), U.dp(context, 15)).apply { rightMargin = U.dp(context, 5) })
                    addView(U.text(context, "Overlay Photo", 11.5f, Color.WHITE).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 401) }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 8) })

                if (canvas.activeImgIdx in canvas.images.indices) {
                    r.addView(U.text(this, "Duplicate", 11f, Color.WHITE).apply {
                        background = U.round(context, 0xFF00897B.toInt(), 11); setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
                        setOnClickListener {
                            val cur = canvas.images[canvas.activeImgIdx]
                            canvas.images.add(cur.copy(x = (cur.x + 0.06f).coerceAtMost(0.9f), y = (cur.y + 0.06f).coerceAtMost(0.9f)))
                            canvas.activeImgIdx = canvas.images.size - 1; canvas.invalidate(); renderToolPanel()
                        }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                    r.addView(U.text(this, "Delete", 11f, Color.WHITE).apply {
                        background = U.round(context, 0xFFEF5350.toInt(), 11); setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
                        setOnClickListener { canvas.images.removeAt(canvas.activeImgIdx); canvas.activeImgIdx = -1; canvas.invalidate(); renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 8) })
                }
                stickers.forEach { st ->
                    r.addView(U.text(this, st, 22f).apply {
                        setPadding(U.dp(context, 7), U.dp(context, 2), U.dp(context, 7), U.dp(context, 2))
                        setOnClickListener {
                            canvas.texts.add(PhotoEditorCanvas.TextOverlay(st, 0.5f, 0.5f, 1.3f, 0f, Color.WHITE, 0, 0))
                            canvas.activeTextIdx = canvas.texts.size - 1; canvas.invalidate()
                        }
                    })
                }
                panel.addView(hScroll("layers_strip", r))
                if (canvas.activeImgIdx in canvas.images.indices) {
                    panel.addView(slider("Layer Opacity", 20, 255, canvas.images[canvas.activeImgIdx].alpha) { v, _ ->
                        canvas.images[canvas.activeImgIdx].alpha = v; canvas.invalidate()
                    })
                }
            }

            // ---------- 8: Frame, Aspect & Border ----------
            else -> {
                val ratios = listOf("Free" to 0f, "1:1" to 1f, "4:5" to 0.8f, "3:4" to 0.75f, "9:16" to 9f / 16f, "16:9" to 16f / 9f, "21:9" to 21f / 9f)
                val r = LinearLayout(this)
                ratios.forEach { (lbl, ar) ->
                    val on = abs(canvas.aspectRatio - ar) < 0.01f
                    r.addView(U.text(this, lbl, 11.5f, if (on) Color.WHITE else t.text).apply {
                        typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
                        background = U.round(context, if (on) t.accent else t.bg, 10)
                        setPadding(U.dp(context, 11), U.dp(context, 6), U.dp(context, 11), U.dp(context, 6))
                        setOnClickListener { canvas.aspectRatio = ar; canvas.invalidate(); pushHistory(); renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                }
                panel.addView(hScroll("frame_ratios", r))
                panel.addView(slider("Border Width", 0, 100, (canvas.borderPct * 100).toInt()) { v, done ->
                    canvas.borderPct = v / 100f; canvas.invalidate(); if (done) pushHistory()
                })
                panel.addView(slider("Corner Radius", 0, 100, (canvas.cornerPct * 100).toInt()) { v, done ->
                    canvas.cornerPct = v / 100f; canvas.invalidate(); if (done) pushHistory()
                })
                val bcRow = LinearLayout(this).apply { setPadding(0, U.dp(context, 4), 0, 0) }
                listOf(Color.WHITE, Color.BLACK, 0xFFFF5A1F.toInt(), 0xFFFFF8E1.toInt(), 0xFF26A69A.toInt(), 0xFF5C6BC0.toInt()).forEach { c ->
                    bcRow.addView(View(this).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(U.dp(context, 2), if (canvas.borderColor == c) t.accent else 0x55888888) }
                        setOnClickListener { canvas.borderColor = c; canvas.invalidate(); pushHistory(); renderToolPanel() }
                    }, LinearLayout.LayoutParams(U.dp(context, 26), U.dp(context, 26)).apply { rightMargin = U.dp(context, 8) })
                }
                panel.addView(bcRow)
            }
        }
    }

    private fun slider(label: String, minVal: Int, maxVal: Int, cur: Int, onChange: (Int, Boolean) -> Unit): View {
        val t = Th.cur
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, U.dp(context, 2), 0, U.dp(context, 2)) }
        row.addView(U.text(this, label, 11f, t.sub), LinearLayout.LayoutParams(U.dp(this, 104), -2))
        val valTv = U.text(this, cur.toString(), 11f, t.text).apply { gravity = Gravity.END; typeface = Fonts.face(Typeface.BOLD) }
        val sb = SeekBar(this).apply {
            max = max(1, maxVal - minVal)
            progress = (cur - minVal).coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    val v = minVal + p; valTv.text = v.toString(); if (u) onChange(v, false)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { onChange(minVal + (s?.progress ?: 0), true) }
            })
        }
        row.addView(sb, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(valTv, LinearLayout.LayoutParams(U.dp(this, 36), -2))
        return row
    }

    private fun rotateBase(deg: Int) {
        val bm = canvas.baseBmp ?: return
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        canvas.baseBmp = Bitmap.createBitmap(bm, 0, 0, bm.width, bm.height, m, true)
        canvas.fgMask = canvas.fgMask?.let { Bitmap.createBitmap(it, 0, 0, it.width, it.height, m, true) }
        canvas.rawMask = canvas.rawMask?.let { Bitmap.createBitmap(it, 0, 0, it.width, it.height, m, true) }
        toast("Rotated $deg\u00b0")
    }

    private fun flipBase(horizontal: Boolean) {
        val bm = canvas.baseBmp ?: return
        val m = Matrix().apply { postScale(if (horizontal) -1f else 1f, if (horizontal) 1f else -1f, bm.width / 2f, bm.height / 2f) }
        canvas.baseBmp = Bitmap.createBitmap(bm, 0, 0, bm.width, bm.height, m, true)
        canvas.fgMask = canvas.fgMask?.let { Bitmap.createBitmap(it, 0, 0, it.width, it.height, m, true) }
        canvas.rawMask = canvas.rawMask?.let { Bitmap.createBitmap(it, 0, 0, it.width, it.height, m, true) }
    }

    private fun addTextDialog(editIdx: Int = -1) {
        val existing = canvas.texts.getOrNull(editIdx)
        var pickedCol = existing?.color ?: Color.WHITE
        var pickedFont = existing?.fontIdx ?: 0
        var pickedBg = existing?.bgMode ?: 0

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 18), U.dp(context, 10), U.dp(context, 18), 0) }
        val et = EditText(this).apply {
            setText(existing?.text ?: ""); hint = "Enter title or caption"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        box.addView(et)

        box.addView(U.text(this, "Typography Font", 11.5f, Th.cur.sub).apply { setPadding(0, U.dp(context, 8), 0, U.dp(context, 4)) })
        val fRow = LinearLayout(this)
        val styleRow = LinearLayout(this)
        val cRow = LinearLayout(this)

        fun renderPickers() {
            fRow.removeAllViews(); styleRow.removeAllViews(); cRow.removeAllViews()
            PhotoEditorCanvas.FONT_NAMES.forEachIndexed { idx, nm ->
                fRow.addView(U.text(this, nm, 11.5f, if (pickedFont == idx) Color.WHITE else Th.cur.text).apply {
                    typeface = PhotoEditorCanvas.resolveFont(idx)
                    background = U.round(context, if (pickedFont == idx) Th.cur.accent else Th.cur.bg, 8)
                    setPadding(U.dp(context, 9), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                    setOnClickListener { pickedFont = idx; renderPickers() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
            }
            PhotoEditorCanvas.STYLE_NAMES.forEachIndexed { idx, nm ->
                styleRow.addView(U.text(this, nm, 11f, if (pickedBg == idx) Color.WHITE else Th.cur.text).apply {
                    background = U.round(context, if (pickedBg == idx) Th.cur.accent else Th.cur.bg, 8)
                    setPadding(U.dp(context, 9), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                    setOnClickListener { pickedBg = idx; renderPickers() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
            }
            intArrayOf(Color.WHITE, Color.BLACK, 0xFFFF5A1F.toInt(), 0xFFFFCA28.toInt(), 0xFF66BB6A.toInt(), 0xFF29B6F6.toInt(), 0xFFEC407A.toInt()).forEach { col ->
                cRow.addView(View(this).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col); setStroke(U.dp(context, 2), if (pickedCol == col) Th.cur.accent else 0x55888888) }
                    setOnClickListener { pickedCol = col; renderPickers() }
                }, LinearLayout.LayoutParams(U.dp(context, 28), U.dp(context, 28)).apply { rightMargin = U.dp(context, 8) })
            }
        }
        renderPickers()
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(fRow) })
        box.addView(U.text(this, "Badge & Glow Style", 11.5f, Th.cur.sub).apply { setPadding(0, U.dp(context, 8), 0, U.dp(context, 4)) })
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(styleRow) })
        box.addView(cRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(context, 10) })

        AlertDialog.Builder(this)
            .setTitle(if (editIdx >= 0) "Edit Text Style" else "Add Studio Text")
            .setView(box)
            .setPositiveButton("Apply") { _, _ ->
                val txt = et.text.toString().trim()
                if (txt.isEmpty()) return@setPositiveButton
                if (editIdx >= 0) {
                    canvas.texts[editIdx].apply { text = txt; color = pickedCol; fontIdx = pickedFont; bgMode = pickedBg }
                } else {
                    canvas.texts.add(PhotoEditorCanvas.TextOverlay(txt, 0.5f, 0.5f, 1.0f, 0f, pickedCol, pickedFont, pickedBg))
                    canvas.activeTextIdx = canvas.texts.size - 1
                }
                canvas.invalidate(); renderToolPanel()
            }.setNegativeButton("Cancel", null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res != RESULT_OK) return
        if (req == 88) {
            val np = data?.getStringExtra("path") ?: return
            path = np; barTitle?.text = File(np).name; loadPhoto()
        } else if (req == 401 || req == 402) {
            val uri = data?.data ?: return
            Thread {
                val bm = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                runOnUiThread {
                    if (bm == null) { toast("Could not load image"); return@runOnUiThread }
                    if (req == 401) {
                        canvas.images.add(PhotoEditorCanvas.ImageOverlay(bm, 0.5f, 0.5f, 1f, 0f))
                        canvas.activeImgIdx = canvas.images.size - 1
                        canvas.invalidate(); renderToolPanel()
                    } else {
                        canvas.customBgBmp = bm
                        val customIdx = LocationSceneRenderer.LOCATIONS.lastIndex
                        canvas.locationIdx = customIdx
                        cachedLocThumbs = null
                        if (canvas.fgMask == null) runAutoCutout(false, targetLocIdx = customIdx) else canvas.invalidate()
                        renderToolPanel(); updateCanvasStatus()
                    }
                }
            }.start()
        }
    }

    private fun showExportDialog() {
        val defaultPng = canvas.locationIdx == 1
        val opts = if (defaultPng) arrayOf(
            "Export Transparent PNG (2048px)",
            "Export Ultra HD 2048px JPEG",
            "Export HD 1080px JPEG",
            "Overwrite Original File"
        ) else arrayOf(
            "Export Ultra HD 2048px JPEG",
            "Export HD 1080px JPEG",
            "Export Lossless PNG (Supports Alpha)",
            "Overwrite Original File"
        )
        AlertDialog.Builder(this)
            .setTitle("Export MWeditor Photo")
            .setItems(opts) { _, w ->
                val mapped = if (defaultPng) when (w) { 0 -> 2; 1 -> 0; 2 -> 1; else -> 3 } else w
                exportPhoto(mapped)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun exportPhoto(mode: Int) {
        val maxSide = if (mode == 1) 1080 else 2048
        val isPng = mode == 2
        val overwrite = mode == 3
        toast("Rendering high-resolution export\u2026")
        Thread {
            val out = canvas.exportBitmap(maxSide)
            if (out == null) { runOnUiThread { toast("Export failed") }; return@Thread }
            val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val ext = if (isPng) "png" else "jpg"
            val dest = if (overwrite) File(path) else FileOps.unique(outDir, "${File(path).nameWithoutExtension}_edit_$stamp.$ext")
            val ok = runCatching {
                FileOutputStream(dest).use { os ->
                    out.compress(if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, os)
                }
                true
            }.getOrDefault(false)
            out.recycle()
            runOnUiThread {
                if (ok) {
                    MediaScannerConnection.scanFile(this, arrayOf(dest.path), null, null); Scan.invalidate()
                    AlertDialog.Builder(this)
                        .setTitle("Photo Saved")
                        .setMessage("Saved to ${dest.parentFile?.name}/${dest.name}")
                        .setPositiveButton("Done", null)
                        .setNeutralButton("Share") { _, _ ->
                            runCatching {
                                val u = FileProvider.getUriForFile(this, "$packageName.provider", dest)
                                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share Photo"))
                            }
                        }.show()
                } else toast("Could not write file")
            }
        }.start()
    }
}
