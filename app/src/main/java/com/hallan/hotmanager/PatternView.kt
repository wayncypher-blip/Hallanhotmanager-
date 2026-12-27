package com.hallan.hotmanager

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/**
 * 3x3 unlock pattern with midpoint dot auto-connection, halos, and safe error shake.
 * [onDone] receives the dot sequence like "0-1-2-5".
 */
class PatternView(ctx: Context) : View(ctx) {
    var onDone: ((String) -> Unit)? = null
    private val sel = mutableListOf<Int>()
    private var fx = 0f
    private var fy = 0f
    private var drawing = false
    private var error = false
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val resetRunnable = Runnable { reset() }

    private fun cx(i: Int) = width / 6f + (i % 3) * width / 3f
    private fun cy(i: Int) = height / 6f + (i / 3) * height / 3f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defPx = (240f * resources.displayMetrics.density).toInt()
        val w = resolveSize(defPx, widthMeasureSpec)
        val h = resolveSize(defPx, heightMeasureSpec)
        val side = minOf(w, h).coerceAtLeast(1)
        setMeasuredDimension(side, side)
    }

    fun reset() {
        removeCallbacks(resetRunnable)
        animate().cancel()
        translationX = 0f
        sel.clear()
        error = false
        drawing = false
        invalidate()
    }

    fun flashError() {
        removeCallbacks(resetRunnable)
        animate().cancel()
        translationX = 0f
        error = true
        drawing = false
        invalidate()
        runCatching { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
        if (isAttachedToWindow) {
            animate().translationX(18f).setDuration(60).withEndAction {
                if (!isAttachedToWindow) return@withEndAction
                animate().translationX(-18f).setDuration(80).withEndAction {
                    if (!isAttachedToWindow) return@withEndAction
                    animate().translationX(0f).setDuration(60).start()
                }.start()
            }.start()
        }
        postDelayed(resetRunnable, 700L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(resetRunnable)
        animate().cancel()
        translationX = 0f
        super.onDetachedFromWindow()
    }

    private fun addDotWithMidpoint(idx: Int) {
        if (idx in sel) return
        val last = sel.lastOrNull()
        if (last != null) {
            val r1 = last / 3
            val c1 = last % 3
            val r2 = idx / 3
            val c2 = idx % 3
            if ((r1 + r2) % 2 == 0 && (c1 + c2) % 2 == 0) {
                val mid = ((r1 + r2) / 2) * 3 + ((c1 + c2) / 2)
                if (mid !in sel) sel.add(mid)
            }
        }
        sel.add(idx)
        runCatching { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
    }

    private fun hit(x: Float, y: Float) {
        if (width <= 0 || height <= 0) return
        val radius = minOf(width, height) / 7f
        val r2 = radius * radius
        for (i in 0..8) {
            if (i in sel) continue
            val dx = cx(i) - x
            val dy = cy(i) - y
            if (dx * dx + dy * dy <= r2) {
                addDotWithMidpoint(i)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                removeCallbacks(resetRunnable)
                animate().cancel()
                translationX = 0f
                sel.clear()
                error = false
                drawing = true
                hit(e.x, e.y)
            }
            MotionEvent.ACTION_MOVE -> {
                if (drawing) hit(e.x, e.y)
            }
            MotionEvent.ACTION_UP -> {
                if (drawing) {
                    hit(e.x, e.y)
                    drawing = false
                    if (sel.isNotEmpty()) {
                        onDone?.invoke(sel.joinToString("-"))
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                drawing = false
                sel.clear()
                error = false
            }
        }
        fx = e.x
        fy = e.y
        invalidate()
        return true
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0 || height <= 0) return
        val side = minOf(width, height).toFloat()
        val t = Th.cur
        val col = if (error) 0xFFE53935.toInt() else t.accent
        line.color = (col and 0x00FFFFFF) or 0xB0000000.toInt()
        line.strokeWidth = (side / 40f).coerceAtLeast(2f)
        for (i in 1 until sel.size) {
            c.drawLine(cx(sel[i - 1]), cy(sel[i - 1]), cx(sel[i]), cy(sel[i]), line)
        }
        if (drawing && sel.isNotEmpty()) {
            c.drawLine(cx(sel.last()), cy(sel.last()), fx, fy, line)
        }
        for (i in 0..8) {
            val on = i in sel
            if (on) {
                halo.color = (col and 0x00FFFFFF) or 0x33000000
                c.drawCircle(cx(i), cy(i), side / 11f, halo)
            }
            dot.color = if (on) col else (t.sub and 0x00FFFFFF) or 0xAA000000.toInt()
            c.drawCircle(cx(i), cy(i), if (on) side / 22f else side / 30f, dot)
        }
    }
}
