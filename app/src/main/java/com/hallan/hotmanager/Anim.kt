package com.hallan.hotmanager

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView

/** Shared motion & transition system for responsive tactile feedback and fluid entrances. */
object Anim {
    /** Tactile spring squeeze on press and overshoot bounce on release (non-consuming). */
    fun press(v: View, to: Float = 0.94f) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(to).scaleY(to).setDuration(90).setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2.8f)).start()
            }
            false
        }
    }

    /** Smooth vertical rise with alpha reveal. */
    fun rise(v: View, delay: Long = 0, distDp: Int = 22, dur: Long = 420) {
        val d = distDp * v.resources.displayMetrics.density
        v.alpha = 0f; v.translationY = d
        v.animate().alpha(1f).translationY(0f).setStartDelay(delay).setDuration(dur).setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    /** Scale-in entrance with spring overshoot for grid tiles and hero cards. */
    fun pop(v: View, delay: Long = 0) {
        v.alpha = 0f; v.scaleX = 0.72f; v.scaleY = 0.72f
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(delay).setDuration(360).setInterpolator(OvershootInterpolator(1.4f)).start()
    }

    /** Staggered entrance across children of any container. */
    fun stagger(g: ViewGroup, step: Long = 45, start: Long = 40, maxItems: Int = 16) {
        for (i in 0 until minOf(g.childCount, maxItems)) rise(g.getChildAt(i), start + i * step)
    }

    /** Smooth numeric counter animation inside a TextView. */
    fun countUp(tv: TextView, to: Long, dur: Long = 750, fmt: (Long) -> String = { it.toString() }) {
        val a = ValueAnimator.ofFloat(0f, to.toFloat()).apply {
            duration = dur; interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { tv.text = fmt((it.animatedValue as Float).toLong()) }
        }
        a.start()
    }

    /** Gentle sinusoidal pulse for live badges and ambient indicators. */
    fun pulse(v: View, lo: Float = 0.45f, hi: Float = 0.95f, dur: Long = 1100): ObjectAnimator =
        ObjectAnimator.ofFloat(v, View.ALPHA, lo, hi).apply {
            duration = dur; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator(); start()
        }

    /** Subtle vertical hover float for featured studio cards and icons. */
    fun floatY(v: View, rangeDp: Float = 3f, dur: Long = 2200): ObjectAnimator {
        val px = rangeDp * v.resources.displayMetrics.density
        return ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, -px, px).apply {
            duration = dur; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator(); start()
        }
    }

    /** Endless turntable rotation for album art discs. */
    fun spin(v: View, dur: Long = 18000): ObjectAnimator =
        ObjectAnimator.ofFloat(v, View.ROTATION, 0f, 360f).apply {
            duration = dur; repeatCount = ValueAnimator.INFINITE; interpolator = android.view.animation.LinearInterpolator()
        }
}
