package com.hallan.hotmanager

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs

/** Animated circular storage gauge with satin gradient arc and smooth sweep reveal. */
class RingView(ctx: Context) : View(ctx) {
    var pct = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }

    fun animateTo(target: Float, dur: Long = 950) {
        ValueAnimator.ofFloat(0f, target.coerceIn(0f, 1f)).apply {
            duration = dur; startDelay = 120; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { pct = it.animatedValue as Float }
            start()
        }
    }

    private val trackP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0x33FFFFFF }
    private val glowP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0x28FFFFFF }
    private val arcP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Color.WHITE; isFakeBoldText = true }

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height).toFloat()
        if (s <= 0f) return
        val st = s * 0.11f
        trackP.strokeWidth = st
        glowP.strokeWidth = st * 1.45f
        arcP.strokeWidth = st
        val r = RectF(st, st, s - st, s - st)
        c.drawArc(r, 0f, 360f, false, trackP)
        c.drawArc(r, -90f, 360f * pct, false, glowP)
        arcP.shader = LinearGradient(0f, 0f, s, s, Color.WHITE, 0xCCEDE9FE.toInt(), Shader.TileMode.CLAMP)
        c.drawArc(r, -90f, 360f * pct, false, arcP)
        tp.textSize = s * 0.23f
        c.drawText("${(pct * 100).toInt()}%", s / 2f, s / 2f + tp.textSize * 0.35f, tp)
    }
}

/** Lightweight translucent light sheen overlay that glides gently across hero studio cards. */
class ShimmerSweepView(ctx: Context) : View(ctx) {
    private var frac = -0.4f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val anim = ValueAnimator.ofFloat(-0.5f, 1.5f).apply {
        duration = 3200
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener { frac = it.animatedValue as Float; invalidate() }
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0 || height <= 0) return
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w * frac
        val bw = w * 0.42f
        paint.shader = LinearGradient(
            cx - bw, 0f, cx + bw, h * 0.6f,
            intArrayOf(0x00FFFFFF, 0x16FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, h, paint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!anim.isRunning) anim.start()
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        super.onDetachedFromWindow()
    }
}

/** Pinch-to-zoom, pan, double-tap zoom; horizontal fling at 1x asks for prev/next image. */
class ZoomImageView(ctx: Context) : ImageView(ctx) {
    var onSingleTap: (() -> Unit)? = null
    var onSwipe: ((Int) -> Unit)? = null
    private val m = Matrix()
    private val vals = FloatArray(9)
    private var bmp: Bitmap? = null
    private var base = 1f

    init { scaleType = ScaleType.MATRIX }

    private fun scale(): Float { m.getValues(vals); return vals[Matrix.MSCALE_X] }

    fun zoomed(): Boolean = bmp != null && scale() > base * 1.01f

    fun setBitmap(b: Bitmap?) { bmp = b; setImageBitmap(b); reset() }

    private fun reset() {
        val b = bmp ?: return
        if (width == 0 || height == 0) return
        base = minOf(width.toFloat() / b.width, height.toFloat() / b.height)
        m.reset(); m.postScale(base, base)
        m.postTranslate((width - b.width * base) / 2f, (height - b.height * base) / 2f)
        imageMatrix = m
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); reset() }

    private fun fix() {
        val b = bmp ?: return
        val r = RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()); m.mapRect(r)
        var dx = 0f; var dy = 0f
        if (r.width() <= width) dx = (width - r.width()) / 2f - r.left
        else if (r.left > 0) dx = -r.left else if (r.right < width) dx = width - r.right
        if (r.height() <= height) dy = (height - r.height()) / 2f - r.top
        else if (r.top > 0) dy = -r.top else if (r.bottom < height) dy = height - r.bottom
        m.postTranslate(dx, dy); imageMatrix = m
    }

    private fun zoomTo(target: Float, fx: Float, fy: Float) {
        val cur = scale(); val n = target.coerceIn(base, base * 6f)
        m.postScale(n / cur, n / cur, fx, fy); fix()
    }

    private val sg = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomTo(scale() * d.scaleFactor, d.focusX, d.focusY); return true }
    })

    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onSingleTap?.invoke(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (scale() > base * 1.05f) { reset() } else zoomTo(base * 2.5f, e.x, e.y)
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scale() > base * 1.01f) { m.postTranslate(-dx, -dy); fix() }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (scale() <= base * 1.02f && abs(vx) > 900 && abs(vx) > abs(vy)) onSwipe?.invoke(if (vx < 0) 1 else -1)
            return true
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        sg.onTouchEvent(e)
        if (!sg.isInProgress) gd.onTouchEvent(e)
        return true
    }
}

/**
 * Photo pager with a real sliding effect: the previous, current and next photo sit side by side and follow your finger,
 * then glide into place (or back) when you let go.
 */
class SlidePager(ctx: Context) : FrameLayout(ctx) {
    var slots: Array<ZoomImageView> = arrayOf(ZoomImageView(ctx), ZoomImageView(ctx), ZoomImageView(ctx))
        private set
    var onSingleTap: (() -> Unit)? = null
    var canMove: (Int) -> Boolean = { true }
    var onChanged: ((Int) -> Unit)? = null

    private var offset = 0f
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var vt: android.view.VelocityTracker? = null
    private var anim: ValueAnimator? = null
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop

    init {
        slots.forEach { v ->
            v.setBackgroundColor(Color.BLACK)
            v.onSingleTap = { onSingleTap?.invoke() }
            addView(v, LayoutParams(-1, -1))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); place() }

    private fun place() { for (i in 0..2) slots[i].translationX = (i - 1) * width + offset }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { anim?.end(); downX = e.x; downY = e.y; dragging = false }
            MotionEvent.ACTION_MOVE -> if (!dragging && e.pointerCount == 1 && !slots[1].zoomed()) {
                val dx = e.x - downX; val dy = e.y - downY
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.2f) {
                    dragging = true; downX = e.x
                    vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return false
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                var dx = e.x - downX
                if (!canMove(if (dx < 0) 1 else -1)) dx /= 3f
                offset = dx; place()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                vt?.recycle(); vt = null; dragging = false
                val w = width.toFloat(); var dir = 0
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    if (offset < -w / 4f || vx < -800f) dir = 1 else if (offset > w / 4f || vx > 800f) dir = -1
                }
                if (dir != 0 && !canMove(dir)) dir = 0
                settle(dir)
            }
        }
        return true
    }

    fun animateTo(dir: Int) { anim?.end(); settle(dir) }

    private fun settle(dir: Int) {
        val w = width.toFloat(); if (w == 0f) { finish(dir); return }
        val target = -dir * w
        val a = ValueAnimator.ofFloat(offset, target)
        a.duration = (120 + 160 * (abs(target - offset) / w)).toLong().coerceIn(120, 280)
        a.interpolator = android.view.animation.DecelerateInterpolator(1.6f)
        a.addUpdateListener { offset = it.animatedValue as Float; place() }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(an: android.animation.Animator) { if (anim === a) anim = null; finish(dir) }
        })
        anim = a; a.start()
    }

    private fun finish(dir: Int) {
        if (dir == 1) slots = arrayOf(slots[1], slots[2], slots[0]) else if (dir == -1) slots = arrayOf(slots[2], slots[0], slots[1])
        offset = 0f; place()
        if (dir != 0) onChanged?.invoke(dir)
    }
}

/** Animated 4-bar equalizer visualizer. */
class BarsView(ctx: Context, var color: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val phase = floatArrayOf(0f, 0.33f, 0.66f, 0.15f)
    private var t = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 900; repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }
    var active = false
        set(v) {
            field = v
            if (v) { if (!anim.isRunning) { if (anim.isPaused) anim.resume() else anim.start() } }
            else if (anim.isRunning) anim.pause()
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        val n = 4; val w = width / (n * 2f - 1f); p.color = color
        for (i in 0 until n) {
            val f = if (active) 0.25f + 0.75f * abs(kotlin.math.sin(Math.PI * (t + phase[i]))).toFloat() else 0.25f
            val h = height * f; val l = i * 2 * w
            c.drawRoundRect(l, height - h, l + w, height.toFloat(), w / 2, w / 2, p)
        }
    }

    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (active && !anim.isRunning) anim.start() }
}
