package com.hallan.hotmanager

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated launch splash screen that preloads all file categories and storage stats
 * in the background while displaying real smoothly-interpolated 0%–100% progress.
 */
class SplashActivity : Activity() {
    private val context: Context get() = this
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var pctText: TextView
    private lateinit var statusText: TextView
    private lateinit var ring: SplashRingView
    private lateinit var barFill: View
    private lateinit var barTrack: FrameLayout

    private var targetPct = 0
    private var shownPct = 0f
    private var launched = false
    private var loadDone = false
    private var startMs = 0L
    private var minDisplayMs = 700L
    private var ticker: Runnable? = null

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashHandler.install(this)
        Th.load(this)
        Fonts.load(this)
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val t = Th.cur
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = if (Build.VERSION.SDK_INT < 26 && !t.dark) 0x44000000 else Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !t.dark
            isAppearanceLightNavigationBars = !t.dark
        }

        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (t.dark) intArrayOf(t.bg, mixColor(t.bg, t.accent, 0.10f), t.bg)
                else intArrayOf(t.bg, mixColor(t.bg, t.accent, 0.06f), t.surface)
            )
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(U.dp(context, 32), U.dp(context, 24), U.dp(context, 32), U.dp(context, 24))
        }

        // Animated emblem + circular progress ring
        ring = SplashRingView(this, t.accent, t.dark).apply {
            val sz = U.dp(context, 148)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { bottomMargin = U.dp(context, 22) }
        }
        col.addView(ring)

        // Brand title
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 24f
            setTextColor(t.text)
            typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER
            alpha = 0f
            translationY = U.dp(context, 12).toFloat()
        }
        col.addView(title)

        val tagline = TextView(this).apply {
            text = "Fast storage, media & APK studio"
            textSize = 12.5f
            setTextColor(t.sub)
            gravity = Gravity.CENTER
            alpha = 0f
            setPadding(0, U.dp(context, 4), 0, U.dp(context, 26))
        }
        col.addView(tagline)

        // Percentage counter
        pctText = TextView(this).apply {
            text = "0%"
            textSize = 30f
            setTextColor(t.accent)
            typeface = Fonts.face(Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
        }
        col.addView(pctText)

        // Slim rounded progress bar
        barTrack = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = U.dp(context, 6).toFloat()
                setColor(if (t.dark) 0x26FFFFFF else 0x1A000000)
            }
        }
        barFill = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(t.accent, mixColor(t.accent, Color.WHITE, 0.35f))
            ).apply {
                cornerRadius = U.dp(context, 6).toFloat()
            }
        }
        barTrack.addView(barFill, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))
        col.addView(barTrack, LinearLayout.LayoutParams(U.dp(context, 220), U.dp(context, 7)).apply {
            topMargin = U.dp(context, 12)
            bottomMargin = U.dp(context, 10)
        })

        // Status subtitle
        statusText = TextView(this).apply {
            text = "Preparing workspace…"
            textSize = 12f
            setTextColor(t.sub)
            gravity = Gravity.CENTER
            maxLines = 1
        }
        col.addView(statusText)

        root.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        setContentView(root)

        // Entrance animation
        title.animate().alpha(1f).translationY(0f).setDuration(420).setInterpolator(DecelerateInterpolator()).start()
        tagline.animate().alpha(1f).setStartDelay(100).setDuration(380).start()
        ring.startAnim()

        startMs = System.currentTimeMillis()
        startProgressLoop()
        beginPreload()
    }

    private fun startProgressLoop() {
        val step = object : Runnable {
            override fun run() {
                if (launched) return
                val goal = if (loadDone) 100f else targetPct.toFloat().coerceAtMost(98f)
                val diff = goal - shownPct
                if (diff > 0.05f) {
                    val speed = if (loadDone) 0.32f else 0.16f
                    shownPct = (shownPct + maxOf(0.45f, diff * speed)).coerceAtMost(goal)
                    val p = shownPct.toInt().coerceIn(0, 100)
                    pctText.text = "$p%"
                    ring.progress = shownPct / 100f
                    val tw = barTrack.width
                    if (tw > 0) {
                        val lp = barFill.layoutParams
                        lp.width = (tw * (shownPct / 100f)).toInt().coerceAtLeast(if (p > 0) U.dp(this@SplashActivity, 8) else 0)
                        barFill.layoutParams = lp
                    }
                }
                val elapsed = System.currentTimeMillis() - startMs
                if (loadDone && shownPct >= 99.5f && elapsed >= minDisplayMs) {
                    launchMain()
                    return
                }
                ui.postDelayed(this, 16L)
            }
        }
        ticker = step
        ui.post(step)
    }

    private fun beginPreload() {
        if (!hasAccess()) {
            // No permission yet — fast animated intro straight to permission prompt
            minDisplayMs = 520L
            ui.postDelayed({ setProgress(45, "Setting up permissions…") }, 120L)
            ui.postDelayed({ setProgress(100, "Ready"); loadDone = true }, 340L)
            return
        }
        if (Scan.isWarmed(maxAgeMs = 120_000L)) {
            // Warm cache — crisp fast launch
            minDisplayMs = 420L
            setProgress(65, "Restoring cached index…")
            ui.postDelayed({ setProgress(100, "Ready"); loadDone = true }, 210L)
            return
        }
        minDisplayMs = 680L
        Thread {
            val root = Environment.getExternalStorageDirectory().path
            runCatching {
                Scan.warmAsync(this@SplashActivity) { ui.post { setProgress(100, "Ready") } }
            }
            ui.post {
                setProgress(100, "Ready")
                loadDone = true
            }
        }.apply {
            priority = Thread.MAX_PRIORITY - 1
            isDaemon = true
            start()
        }
    }

    private fun setProgress(pct: Int, msg: String) {
        if (pct > targetPct) targetPct = pct.coerceIn(0, 100)
        statusText.text = msg
    }

    private fun launchMain() {
        if (launched) return
        launched = true
        pctText.text = "100%"
        ring.progress = 1f
        val tw = barTrack.width
        if (tw > 0) {
            barFill.layoutParams = barFill.layoutParams.apply { width = tw }
        }
        startActivity(Intent(this, MainActivity::class.java))
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        ticker?.let { ui.removeCallbacks(it) }
        ring.stopAnim()
        super.onDestroy()
    }

    private fun mixColor(a: Int, b: Int, t: Float): Int {
        val inv = 1f - t
        return Color.rgb(
            (Color.red(a) * inv + Color.red(b) * t).toInt().coerceIn(0, 255),
            (Color.green(a) * inv + Color.green(b) * t).toInt().coerceIn(0, 255),
            (Color.blue(a) * inv + Color.blue(b) * t).toInt().coerceIn(0, 255)
        )
    }

    private class SplashRingView(ctx: Context, private val accent: Int, private val dark: Boolean) : View(ctx) {
        var progress: Float = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                invalidate()
            }

        private var spinDeg = 0f
        private var pulse = 0f
        private var spinAnim: ValueAnimator? = null
        private var pulseAnim: ValueAnimator? = null

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (dark) 0x26FFFFFF else 0x1A000000
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = accent
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val iconBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x44FFFFFF
        }
        private val emblemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val clipPath = Path()
        private val appIconDrawable: Drawable? =
            runCatching { ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher_round) }.getOrNull()
                ?: runCatching { ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher) }.getOrNull()
        private val arcRect = RectF()
        private var lastSize = 0

        fun startAnim() {
            spinAnim = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 2400L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    spinDeg = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1400L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    pulse = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopAnim() {
            spinAnim?.cancel()
            pulseAnim?.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val size = min(w, h)
            val cx = w / 2f
            val cy = h / 2f
            val stroke = size * 0.052f
            val r = size * 0.42f

            if (width != lastSize) {
                lastSize = width
                arcPaint.shader = SweepGradient(cx, cy, intArrayOf(
                    accent, Color.argb(255, 255, 196, 112), accent
                ), null)
                badgePaint.shader = LinearGradient(
                    cx - r * 0.55f, cy - r * 0.55f, cx + r * 0.55f, cy + r * 0.55f,
                    accent, Color.argb(255, 255, 138, 76), Shader.TileMode.CLAMP
                )
            }

            // Ambient pulse glow
            glowPaint.color = (accent and 0x00FFFFFF) or ((24 + (pulse * 28).toInt()) shl 24)
            canvas.drawCircle(cx, cy, r * (0.95f + pulse * 0.14f), glowPaint)

            // Outer ring track
            trackPaint.strokeWidth = stroke
            canvas.drawCircle(cx, cy, r, trackPaint)

            // Progress arc
            arcPaint.strokeWidth = stroke
            arcRect.set(cx - r, cy - r, cx + r, cy + r)
            val sweep = (progress * 360f).coerceAtLeast(8f)
            canvas.save()
            canvas.rotate(-90f, cx, cy)
            canvas.drawArc(arcRect, 0f, sweep, false, arcPaint)
            canvas.restore()

            // Orbiting shimmer dot
            val rad = Math.toRadians(spinDeg.toDouble())
            val dx = cx + (r * cos(rad)).toFloat()
            val dy = cy + (r * sin(rad)).toFloat()
            orbitPaint.alpha = (160 + pulse * 95).toInt()
            canvas.drawCircle(dx, dy, stroke * 0.65f, orbitPaint)

            // User's real app icon centered cleanly inside the animated splash ring
            val br = r * 0.72f * (0.96f + pulse * 0.04f)
            val iconDr = appIconDrawable
            if (iconDr != null) {
                clipPath.reset()
                clipPath.addCircle(cx, cy, br, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(clipPath)
                iconDr.setBounds((cx - br).toInt(), (cy - br).toInt(), (cx + br).toInt(), (cy + br).toInt())
                iconDr.draw(canvas)
                canvas.restore()
                iconBorderPaint.strokeWidth = stroke * 0.28f
                canvas.drawCircle(cx, cy, br, iconBorderPaint)
            } else {
                val bRect = RectF(cx - br, cy - br, cx + br, cy + br)
                canvas.drawRoundRect(bRect, br * 0.42f, br * 0.42f, badgePaint)
                emblemPaint.textSize = br * 1.1f
                val fm = emblemPaint.fontMetrics
                val ty = cy - (fm.ascent + fm.descent) / 2f
                canvas.drawText("H", cx, ty, emblemPaint)
            }
        }
    }
}
