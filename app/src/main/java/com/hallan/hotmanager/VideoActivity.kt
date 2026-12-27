package com.hallan.hotmanager

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import kotlin.math.abs

/**
 * Modern video player with completely invisible full-screen gestures:
 * - Invisible vertical swipe on left half: smooth brightness with slim edge hairline meter
 * - Invisible vertical swipe on right half: smooth volume with slim edge hairline meter
 * - Invisible horizontal swipe anywhere: precision scrubbing with minimal floating time pill
 * - Double-tap left/right: stacked -10s / +10s seek with translucent ripple pulse
 * - Double-tap center: instant Play / Pause with crisp fading icon
 * - Long-press & hold: temporary 2× speed boost (restores original speed on lift)
 * - Two-finger pinch-to-zoom (1.0× to 3.0×)
 * - Plus folder playlist, sidecar subtitles, audio-only background play, PiP, rotate, and EQ.
 */
class VideoActivity : BaseActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var pv: PlayerView
    private lateinit var top: LinearLayout
    private lateinit var tvTitle: TextView
    private lateinit var gd: GestureDetector
    private lateinit var sgd: ScaleGestureDetector
    private lateinit var am: AudioManager
    private var eq: Eq.Holder? = null
    private val h = Handler(Looper.getMainLooper())

    // Minimalist transient gesture feedback layers (completely invisible at rest)
    private lateinit var seekPill: TextView
    private lateinit var speedPill: TextView
    private lateinit var centerPulse: FrameLayout
    private lateinit var centerPulseIcon: Icons.IconView
    private lateinit var fxL: LinearLayout
    private lateinit var fxLText: TextView
    private lateinit var fxR: LinearLayout
    private lateinit var fxRText: TextView
    private lateinit var edgeBright: EdgeMeter
    private lateinit var edgeVol: EdgeMeter

    private val hideSeekPill = Runnable {
        seekPill.animate().alpha(0f).setDuration(200).withEndAction { seekPill.visibility = View.GONE; seekPill.alpha = 1f }.start()
    }
    private val hideCenterPulse = Runnable {
        centerPulse.animate().alpha(0f).scaleX(1.18f).scaleY(1.18f).setDuration(220)
            .withEndAction { centerPulse.visibility = View.GONE; centerPulse.alpha = 1f; centerPulse.scaleX = 1f; centerPulse.scaleY = 1f }.start()
    }

    private var inPip = false
    private var mode = 0 // 0=idle, -1=edge ignored, 1=bright, 2=vol, 3=scrub
    private var startPos = 0L
    private var pending = -1L
    private var volF = 0f
    private var brightF = 0.5f
    private var boosted = false
    private var preBoostSpeed = 1f
    private var zoomScale = 1f
    private var scaling = false
    private var stackedSeekL = 0
    private var stackedSeekR = 0
    private val resetStackL = Runnable { stackedSeekL = 0 }
    private val resetStackR = Runnable { stackedSeekR = 0 }

    private val resizeModes = intArrayOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_FILL, AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
    private val resizeNames = arrayOf("Fit", "Fill", "Zoom")
    private var resizeIdx = 0
    private var orient = 0
    private var vault = false
    private var vids: List<File> = emptyList()
    private val extraSub = HashMap<String, File>()
    private var bgFut: ListenableFuture<MediaController>? = null
    private var locked = false
    private lateinit var chrome: FrameLayout
    private lateinit var rootView: FrameLayout
    private var listPanel: View? = null
    private var fullscreen = false
    private lateinit var unlock: View
    private lateinit var playIcon: Icons.IconView
    private var shuffleBtn: View? = null
    private var shuffleIcon: Icons.IconView? = null
    private var shuffleEnabled = false
    private var consecutiveErrors = 0

    /** Ultra-slim vertical edge meter (hidden at rest, appears smoothly only during swipe). */
    private class EdgeMeter(ctx: Context, iconName: String, private val accent: Int) : LinearLayout(ctx) {
        private val fill: View
        private val pctTv: TextView
        private val hideRun = Runnable {
            animate().alpha(0f).setDuration(240).withEndAction { visibility = View.GONE }.start()
        }
        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            alpha = 0f
            setPadding(U.dp(ctx, 8), U.dp(ctx, 10), U.dp(ctx, 8), U.dp(ctx, 10))
            background = GradientDrawable().apply {
                cornerRadius = U.dp(ctx, 20).toFloat()
                setColor(0x8A0E1015.toInt())
                setStroke(1, 0x26FFFFFF)
            }
            addView(Icons.IconView(ctx, iconName, Color.WHITE), LayoutParams(U.dp(ctx, 16), U.dp(ctx, 16)))
            val track = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = U.dp(ctx, 4).toFloat()
                    setColor(0x38FFFFFF)
                }
            }
            fill = View(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = U.dp(ctx, 4).toFloat()
                    setColor(accent)
                }
            }
            track.addView(fill, FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM))
            addView(track, LayoutParams(U.dp(ctx, 4), U.dp(ctx, 104)).apply {
                topMargin = U.dp(ctx, 8); bottomMargin = U.dp(ctx, 7)
            })
            pctTv = TextView(ctx).apply {
                textSize = 10f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                typeface = Fonts.face(Typeface.BOLD)
            }
            addView(pctTv)
        }
        fun showValue(fraction: Float, label: String, handler: Handler) {
            val f = fraction.coerceIn(0f, 1f)
            val trackH = U.dp(context, 104)
            fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { height = (trackH * f).toInt() }
            pctTv.text = label
            handler.removeCallbacks(hideRun)
            if (visibility != View.VISIBLE || alpha < 1f) {
                animate().cancel()
                visibility = View.VISIBLE
                animate().alpha(1f).setDuration(120).start()
            }
            handler.postDelayed(hideRun, 550)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val path = intent.getStringExtra("path") ?: return finish()
        vault = intent.getBooleanExtra("vault", false)
        if (vault) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        orient = U.prefs(this).getInt("vorient", 0); applyOrient()
        fullscreen = U.prefs(this).getBoolean("vfull", false)
        window.statusBarColor = Color.BLACK; window.navigationBarColor = Color.BLACK
        WindowCompat.getInsetsController(window, window.decorView).let {
            it.isAppearanceLightStatusBars = false
            it.isAppearanceLightNavigationBars = false
        }
        applyBars()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 250, 500)
            .setBackBuffer(20_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        pv = PlayerView(this).apply {
            this.player = this@VideoActivity.player
            controllerShowTimeoutMs = 3000
            setBackgroundColor(Color.BLACK)
            setShowPreviousButton(false)
            setShowNextButton(false)
            setShowRewindButton(false)
            setShowFastForwardButton(false)
            setShowShuffleButton(false)
            setShowSubtitleButton(false)
            setShowVrButton(false)
        }
        top = U.bar(this, if (vault) Vault.nameOf(this, path) else File(path).name, listOf(
            "\ud83c\udfa7" to { audioOnly() },
            "\ud83d\udcac" to { pickSubtitle() },
            "speed" to { speedDialog() },
            "\u26f6" to { cycleResize() },
            "\u27f3" to { rotate() },
            "more" to { moreDialog() }
        )).apply { setBackgroundColor(0x88000000.toInt()) }
        tvTitle = top.getChildAt(0) as TextView

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        rootView = root
        root.addView(pv, FrameLayout.LayoutParams(-1, -1))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Minimalist floating seek pill (hidden at rest)
        seekPill = TextView(this).apply {
            textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Fonts.face(Typeface.BOLD)
            visibility = View.GONE
            setPadding(U.dp(context, 16), U.dp(context, 8), U.dp(context, 16), U.dp(context, 8))
            background = GradientDrawable().apply {
                cornerRadius = U.dp(context, 22).toFloat()
                setColor(0xAA0E1015.toInt())
                setStroke(1, 0x2AFFFFFF)
            }
        }
        root.addView(seekPill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        // Tiny top-center 2x speed pill (visible only while long-pressing)
        speedPill = TextView(this).apply {
            text = "2×  ▶▶"; textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Fonts.face(Typeface.BOLD)
            visibility = View.GONE
            setPadding(U.dp(context, 14), U.dp(context, 6), U.dp(context, 14), U.dp(context, 6))
            background = GradientDrawable().apply {
                cornerRadius = U.dp(context, 20).toFloat()
                setColor(0xB80E1015.toInt())
                setStroke(1, 0x33FFFFFF)
            }
        }
        root.addView(speedPill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = U.dp(this@VideoActivity, 62)
        })

        // Slim invisible edge hairline meters for brightness (left) & volume (right)
        edgeBright = EdgeMeter(this, "brightness", 0xFFFFD54F.toInt())
        edgeVol = EdgeMeter(this, "volume", Th.cur.accent)
        root.addView(edgeBright, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = U.dp(this@VideoActivity, 20)
        })
        root.addView(edgeVol, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            rightMargin = U.dp(this@VideoActivity, 20)
        })

        // Translucent curved double-tap ripple zones (left / right)
        fun makeRipple(icon: String, g: Int): Pair<LinearLayout, TextView> {
            val tv = TextView(this).apply {
                text = "10s"; textSize = 12f; setTextColor(Color.WHITE)
                typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x36FFFFFF)
                }
                addView(Icons.IconView(context, icon, Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 28), U.dp(context, 28)))
                addView(tv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = U.dp(context, 2) })
                root.addView(this, FrameLayout.LayoutParams(U.dp(context, 92), U.dp(context, 92), g or Gravity.CENTER_VERTICAL).apply {
                    if (g == Gravity.START) leftMargin = U.dp(this@VideoActivity, 44) else rightMargin = U.dp(this@VideoActivity, 44)
                })
            }
            return box to tv
        }
        makeRipple("back10", Gravity.START).also { fxL = it.first; fxLText = it.second }
        makeRipple("fwd10", Gravity.END).also { fxR = it.first; fxRText = it.second }

        // Center play/pause pulse for double-tap center
        centerPulseIcon = Icons.IconView(this, "pause", Color.WHITE)
        centerPulse = FrameLayout(this).apply {
            visibility = View.GONE
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x660E1015.toInt()) }
            addView(centerPulseIcon, FrameLayout.LayoutParams(U.dp(context, 28), U.dp(context, 28), Gravity.CENTER))
        }
        root.addView(centerPulse, FrameLayout.LayoutParams(U.dp(this, 68), U.dp(this, 68), Gravity.CENTER))

        fun hideMedia3DupControls() {
            listOf(
                "exo_center_controls",
                "exo_minimal_controls",
                "exo_play_pause",
                "exo_prev",
                "exo_next",
                "exo_rew",
                "exo_rew_with_amount",
                "exo_ffwd",
                "exo_ffwd_with_amount"
            ).forEach { idName ->
                val vid = resources.getIdentifier(idName, "id", packageName)
                if (vid != 0) {
                    pv.findViewById<View>(vid)?.let { v ->
                        v.visibility = View.GONE
                        v.alpha = 0f
                        v.isEnabled = false
                        v.isClickable = false
                        if (v is android.view.ViewGroup) {
                            for (ci in 0 until v.childCount) {
                                v.getChildAt(ci).visibility = View.GONE
                            }
                        }
                        v.layoutParams = v.layoutParams?.apply { width = 0; height = 0 }
                    }
                }
            }
        }
        hideMedia3DupControls()
        pv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> hideMedia3DupControls() }

        // Auto-hiding playback chrome
        pv.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            hideMedia3DupControls()
            fade(top, v == View.VISIBLE)
            if (::chrome.isInitialized && !locked) fade(chrome, v == View.VISIBLE)
        })

        fun circleBtn(icon: String, desc: String, badge: String = "", fn: () -> Unit): View = FrameLayout(this).apply {
            contentDescription = desc
            background = U.ripple(context, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }, 0x44FFFFFF)
            addView(Icons.IconView(context, icon, Color.WHITE), FrameLayout.LayoutParams(U.dp(context, 22), U.dp(context, 22), Gravity.CENTER))
            if (badge.isNotEmpty()) {
                addView(TextView(context).apply {
                    text = badge
                    textSize = 8f
                    setTextColor(Color.WHITE)
                    typeface = Fonts.face(Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(0, U.dp(context, 3), 0, 0)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }
            setOnClickListener { fn() }
            Anim.press(this, 0.88f)
        }
        fun glassPill(icon: String, desc: String, fn: () -> Unit): View = FrameLayout(this).apply {
            contentDescription = desc
            background = U.ripple(
                context,
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x9E0D1017.toInt())
                    setStroke(1, 0x2BFFFFFF)
                },
                0x44FFFFFF
            )
            addView(Icons.IconView(context, icon, Color.WHITE), FrameLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20), Gravity.CENTER))
            setOnClickListener { fn() }
            Anim.press(this, 0.88f)
        }

        chrome = FrameLayout(this)
        chrome.addView(
            glassPill("queue", "Playlist") { showVideoList() },
            FrameLayout.LayoutParams(U.dp(this, 42), U.dp(this, 42), Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = U.dp(this@VideoActivity, 14)
                bottomMargin = U.dp(this@VideoActivity, 142)
            }
        )

        val shufIcon = Icons.IconView(this, "shuffle", if (shuffleEnabled) Th.cur.accent else Color.WHITE)
        shuffleIcon = shufIcon
        val shufPill = FrameLayout(this).apply {
            contentDescription = "Shuffle videos"
            background = U.ripple(
                context,
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x9E0D1017.toInt())
                    setStroke(1, 0x2BFFFFFF)
                },
                0x44FFFFFF
            )
            addView(shufIcon, FrameLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20), Gravity.CENTER))
            setOnClickListener { toggleVideoShuffle() }
            Anim.press(this, 0.88f)
        }
        shuffleBtn = shufPill
        chrome.addView(
            shufPill,
            FrameLayout.LayoutParams(U.dp(this, 42), U.dp(this, 42), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = U.dp(this@VideoActivity, 14)
                bottomMargin = U.dp(this@VideoActivity, 142)
            }
        )

        // Single sleek bottom transport bar (just above the scrubber)
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
            elevation = U.dp(context, 6).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = U.dp(context, 32).toFloat()
                setColor(0xA60D1017.toInt())
                setStroke(1, 0x2EFFFFFF)
            }
        }
        playIcon = Icons.IconView(this, "pause", Color.WHITE)
        val playPill = FrameLayout(this).apply {
            contentDescription = "Play or pause"
            background = U.ripple(
                context,
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Th.cur.accent) },
                0x55FFFFFF
            )
            elevation = U.dp(context, 4).toFloat()
            addView(playIcon, FrameLayout.LayoutParams(U.dp(context, 22), U.dp(context, 22), Gravity.CENTER))
            setOnClickListener { if (player.isPlaying) player.pause() else player.play() }
            Anim.press(this, 0.9f)
        }
        val btnSz = U.dp(context, 44)
        val gap = U.dp(context, 4)
        dock.addView(circleBtn("prev", "Previous video") { player.seekToPreviousMediaItem() }, LinearLayout.LayoutParams(btnSz, btnSz).apply { setMargins(gap, 0, gap, 0) })
        dock.addView(circleBtn("back10", "Rewind 10s", "10") { seekBy(-10_000, quiet = false) }, LinearLayout.LayoutParams(btnSz, btnSz).apply { setMargins(gap, 0, gap, 0) })
        dock.addView(playPill, LinearLayout.LayoutParams(U.dp(context, 48), U.dp(context, 48)).apply { setMargins(U.dp(context, 6), 0, U.dp(context, 6), 0) })
        dock.addView(circleBtn("fwd10", "Forward 10s", "10") { seekBy(10_000, quiet = false) }, LinearLayout.LayoutParams(btnSz, btnSz).apply { setMargins(gap, 0, gap, 0) })
        dock.addView(circleBtn("next", "Next video") { player.seekToNextMediaItem() }, LinearLayout.LayoutParams(btnSz, btnSz).apply { setMargins(gap, 0, gap, 0) })

        chrome.addView(dock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = U.dp(this@VideoActivity, 82)
        })
        unlock = glassPill("unlock", "Unlock touch") { setLocked(false) }.apply { visibility = View.GONE }
        root.addView(chrome, FrameLayout.LayoutParams(-1, -1))
        root.addView(unlock, FrameLayout.LayoutParams(U.dp(this, 44), U.dp(this, 44), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = U.dp(this@VideoActivity, 12)
        })

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sb = if (fullscreen) insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            else androidx.core.graphics.Insets.NONE
            top.setPadding(U.dp(this, 16) + sb.left, sb.top + U.dp(this, 8), U.dp(this, 8) + sb.right, U.dp(this, 8))
            insets
        }
        setContentView(root)

        // Two-finger pinch-to-zoom directly on the video surface
        sgd = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { scaling = true; return true }
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomScale = (zoomScale * detector.scaleFactor).coerceIn(1f, 3f)
                pv.scaleX = zoomScale; pv.scaleY = zoomScale
                showSeekPill(if (zoomScale <= 1.02f) "Fit" else String.format("%.1f× Zoom", zoomScale))
                return true
            }
            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scaling = false
                if (zoomScale < 1.06f) {
                    zoomScale = 1f
                    pv.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                }
            }
        })

        // Completely invisible full-screen single-finger gestures
        gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { mode = 0; pending = -1; return false }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = pv.width
                when {
                    e.x < w * 0.36f -> {
                        stackedSeekL += 10
                        h.removeCallbacks(resetStackL); h.postDelayed(resetStackL, 1200)
                        fxLText.text = "-${stackedSeekL}s"
                        seekBy(-10_000, quiet = true)
                        seekFx(fxL)
                        rootView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    e.x > w * 0.64f -> {
                        stackedSeekR += 10
                        h.removeCallbacks(resetStackR); h.postDelayed(resetStackR, 1200)
                        fxRText.text = "+${stackedSeekR}s"
                        seekBy(10_000, quiet = true)
                        seekFx(fxR)
                        rootView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    else -> {
                        val willPlay = !player.isPlaying
                        if (willPlay) player.play() else player.pause()
                        pulseCenter(if (willPlay) "play" else "pause")
                        rootView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (scaling || mode != 0) return
                preBoostSpeed = player.playbackParameters.speed
                player.setPlaybackSpeed(2f)
                boosted = true
                speedPill.alpha = 0f; speedPill.visibility = View.VISIBLE
                speedPill.animate().alpha(1f).setDuration(120).start()
                rootView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (e1 == null || inPip || scaling) return false
                val w = pv.width.toFloat(); val hh = pv.height.toFloat()
                if (mode == 0) {
                    mode = when {
                        e1.y > hh * 0.86f || e1.y < hh * 0.08f -> -1
                        abs(e2.x - e1.x) > abs(e2.y - e1.y) * 1.15f -> 3
                        e1.x < w / 2 -> 1
                        else -> 2
                    }
                    startPos = player.currentPosition
                    if (mode == 1) brightF = curBright()
                    if (mode == 2) volF = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                }
                when (mode) {
                    1 -> {
                        brightF = (brightF + dy / (hh * 0.72f)).coerceIn(0.02f, 1f)
                        setBright(brightF)
                    }
                    2 -> {
                        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        volF = (volF + dy / (hh * 0.72f) * max).coerceIn(0f, max.toFloat())
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, volF.toInt(), 0)
                        val frac = volF / max
                        edgeVol.showValue(frac, "${(frac * 100).toInt()}%", h)
                    }
                    3 -> {
                        val dur = maxOf(player.duration, 0L)
                        val span = minOf(maxOf(dur * 0.4f, 60_000f), 180_000f)
                        pending = (startPos + (e2.x - e1.x) / w * span).toLong().coerceIn(0L, dur)
                        val d = (pending - startPos) / 1000
                        val sign = if (d >= 0) "+" else ""
                        showSeekPill("${U.time(pending)} / ${U.time(dur)}   $sign${d}s")
                    }
                }
                return mode > 0
            }
        })

        shuffleEnabled = U.prefs(this).getBoolean("vshuffle", false)
        player.shuffleModeEnabled = shuffleEnabled
        shuffleIcon?.tint = if (shuffleEnabled) Th.cur.accent else Color.WHITE
        shuffleIcon?.invalidate()
        val savedRepeat = U.prefs(this).getInt("vrepeat", -1)
        player.repeatMode = if (savedRepeat in 0..2) savedRepeat else Player.REPEAT_MODE_ALL

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { tvTitle.text = mediaItem?.mediaMetadata?.title ?: "" }
            override fun onAudioSessionIdChanged(audioSessionId: Int) { eq?.release(); eq = Eq.attach(this@VideoActivity, audioSessionId) }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) consecutiveErrors = 0
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) consecutiveErrors = 0
                playIcon.set(if (isPlaying) "pause" else "play")
            }
            override fun onShuffleModeEnabledChanged(enabled: Boolean) {
                shuffleEnabled = enabled
                shuffleIcon?.tint = if (enabled) Th.cur.accent else Color.WHITE
                shuffleIcon?.invalidate()
            }
            override fun onPlayerError(error: PlaybackException) {
                val n = player.mediaItemCount
                if (n > 1 && consecutiveErrors < n - 1) {
                    consecutiveErrors++
                    val nextIdx = if (player.shuffleModeEnabled) {
                        val next = player.currentTimeline.getNextWindowIndex(player.currentMediaItemIndex, player.repeatMode, true)
                        if (next != C.INDEX_UNSET) next else (player.currentMediaItemIndex + 1) % n
                    } else {
                        (player.currentMediaItemIndex + 1) % n
                    }
                    toast("Skipped unplayable video")
                    player.seekTo(nextIdx, 0L)
                    player.prepare()
                    player.play()
                } else {
                    toast("Can't play this video")
                }
            }
        })
        eq = Eq.attach(this, player.audioSessionId)
        val file = File(path)
        vids = listOf(file)
        val handedQueue = Opener.pendingVideoQueue.also { Opener.pendingVideoQueue = null }
        val saved = U.prefs(this).getLong("vp_" + path.hashCode(), 0L)
        player.setMediaItem(item(file), if (saved > 5000) saved else 0L)
        player.prepare()
        player.playWhenReady = true
        // Load full passed playlist or sibling folder videos without delaying playback start
        Thread {
            val fromHanded = handedQueue
                ?.map { File(it) }
                ?.filter { it.isFile && it.length() > 0L && U.ext(it.name) in U.VIDEO }
                .orEmpty()
            val siblings = if (!vault && fromHanded.size > 1 && fromHanded.any { samePath(it.path, path) }) {
                fromHanded
            } else {
                file.parentFile?.listFiles()
                    ?.filter { it.isFile && it.length() > 0L && U.ext(it.name) in U.VIDEO }
                    ?.sortedBy { it.name.lowercase() }
                    .orEmpty()
            }
            if (siblings.size > 1) {
                val idx = siblings.indexOfFirst { samePath(it.path, path) }.coerceAtLeast(0)
                val beforeItems = siblings.subList(0, idx).map { item(it) }
                val afterItems = if (idx + 1 < siblings.size) siblings.subList(idx + 1, siblings.size).map { item(it) } else emptyList()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        vids = siblings
                        if (beforeItems.isNotEmpty()) player.addMediaItems(0, beforeItems)
                        if (afterItems.isNotEmpty()) player.addMediaItems(afterItems)
                        if (player.shuffleModeEnabled) applyFreshShuffleOrder()
                    }
                }
            }
        }.apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = true; start() }
    }

    private fun samePath(a: String?, b: String?): Boolean =
        a != null && b != null && (a == b || runCatching { File(a).canonicalPath == File(b).canonicalPath }.getOrDefault(false))

    private fun applyFreshShuffleOrder() {
        val count = player.mediaItemCount
        if (count <= 1) return
        val cur = player.currentMediaItemIndex.coerceIn(0, count - 1)
        val rest = (0 until count).filter { it != cur }.shuffled()
        val order = IntArray(count)
        order[0] = cur
        for (i in rest.indices) order[i + 1] = rest[i]
        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.currentTimeMillis()))
    }

    private fun toggleVideoShuffle() {
        val nextOn = !player.shuffleModeEnabled
        if (nextOn) {
            applyFreshShuffleOrder()
            if (player.repeatMode == Player.REPEAT_MODE_OFF && player.mediaItemCount > 1) {
                player.repeatMode = Player.REPEAT_MODE_ALL
            }
        }
        player.shuffleModeEnabled = nextOn
        U.prefs(this).edit().putBoolean("vshuffle", nextOn).apply()
        showSeekPill(if (nextOn) "Shuffle ON (${maxOf(player.mediaItemCount, vids.size)})" else "Shuffle OFF")
    }

    private fun item(f: File): MediaItem {
        val subFiles = (listOf("srt", "vtt").map { File(f.parentFile, f.nameWithoutExtension + "." + it) }.filter { it.exists() } + listOfNotNull(extraSub[f.path])).distinct()
        val subs = subFiles.map { sf ->
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(sf))
                .setMimeType(when (sf.extension.lowercase()) { "srt" -> MimeTypes.APPLICATION_SUBRIP; "vtt" -> MimeTypes.TEXT_VTT; else -> MimeTypes.TEXT_SSA })
                .setLanguage("und").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        }
        return MediaItem.Builder().setMediaId(f.path).setUri(Uri.fromFile(f)).setSubtitleConfigurations(subs)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(if (vault) Vault.nameOf(this, f.path) else f.name).build()).build()
    }

    private fun audioOnly() {
        if (vault) return toast("Not available in the vault")
        val i = player.currentMediaItemIndex; val pos = player.currentPosition
        val items = vids.map { item(it) }
        player.pause()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        bgFut = f
        f.addListener({
            runCatching { val c = f.get(); c.setMediaItems(items, i, pos); c.prepare(); c.play() }
            toast("Playing audio in background"); finish()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun pickSubtitle() {
        val cur = player.currentMediaItem?.mediaId ?: return
        val root = android.os.Environment.getExternalStorageDirectory()
        val subs = listOfNotNull(File(cur).parentFile, File(root, "Download"), File(root, "Subtitles")).distinct()
            .flatMap { it.listFiles()?.toList().orEmpty() }
            .filter { it.isFile && it.extension.lowercase() in setOf("srt", "vtt", "ass", "ssa") }.sortedBy { it.name.lowercase() }
        if (subs.isEmpty()) return toast("No subtitle files in this folder or Download")
        android.app.AlertDialog.Builder(this).setTitle("Choose subtitle file").setItems(subs.map { it.name }.toTypedArray()) { _, i ->
            extraSub[cur] = subs[i]
            val idx = player.currentMediaItemIndex; val pos = player.currentPosition
            player.setMediaItems(vids.map { item(it) }, idx, pos); player.prepare(); player.play()
            showSeekPill(subs[i].name)
        }.show()
    }

    private fun showSeekPill(s: String) {
        seekPill.animate().cancel(); seekPill.alpha = 1f; seekPill.text = s; seekPill.visibility = View.VISIBLE
        h.removeCallbacks(hideSeekPill); h.postDelayed(hideSeekPill, 720)
    }

    private fun pulseCenter(icon: String) {
        centerPulseIcon.set(icon)
        centerPulse.animate().cancel()
        centerPulse.alpha = 0f; centerPulse.scaleX = 0.78f; centerPulse.scaleY = 0.78f; centerPulse.visibility = View.VISIBLE
        centerPulse.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120).start()
        h.removeCallbacks(hideCenterPulse); h.postDelayed(hideCenterPulse, 300)
    }

    private fun fade(view: View, show: Boolean) {
        view.animate().cancel()
        if (show) { view.alpha = 0f; view.visibility = View.VISIBLE; view.animate().alpha(1f).setDuration(180).start() }
        else view.animate().alpha(0f).setDuration(180).withEndAction { view.visibility = View.GONE; view.alpha = 1f }.start()
    }

    private fun seekFx(v: View) {
        v.animate().cancel(); v.visibility = View.VISIBLE; v.alpha = 0f; v.scaleX = 0.65f; v.scaleY = 0.65f
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140).withEndAction {
            v.animate().alpha(0f).scaleX(1.12f).scaleY(1.12f).setStartDelay(260).setDuration(240).withEndAction {
                v.visibility = View.GONE; v.animate().setStartDelay(0)
            }.start()
        }.start()
    }

    private fun speedDialog() {
        val sp = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f)
        val cur = sp.indexOfFirst { it == player.playbackParameters.speed }
        android.app.AlertDialog.Builder(this).setTitle("Playback speed")
            .setSingleChoiceItems(sp.map { "${it}\u00d7" + if (it == 1f) " (normal)" else "" }.toTypedArray(), cur) { d, i ->
                player.setPlaybackSpeed(sp[i]); showSeekPill("${sp[i]}× speed"); d.dismiss()
            }.show()
    }

    private fun moreDialog() {
        val repLabel = when (player.repeatMode) {
            Player.REPEAT_MODE_ONE -> "Repeat One"
            Player.REPEAT_MODE_ALL -> "Repeat All"
            else -> "Repeat Off"
        }
        val opts = mutableListOf(
            "Videos in playlist (${vids.size})",
            "Shuffle: ${if (player.shuffleModeEnabled) "ON" else "OFF"}",
            "Loop mode: $repLabel",
            "Lock touch screen",
            if (fullscreen) "Show status & navigation bars" else "Full screen (hide bars)",
            "Reset zoom (1.0×)",
            "Equalizer",
            "Picture-in-picture"
        )
        if (!vault) opts.add("Edit in MWeditor (Video Editor)")
        opts.add("Close player")
        android.app.AlertDialog.Builder(this).setItems(opts.toTypedArray()) { _, i ->
            when {
                i == 0 -> showVideoList()
                i == 1 -> toggleVideoShuffle()
                i == 2 -> {
                    val nextRep = when (player.repeatMode) {
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                        else -> Player.REPEAT_MODE_ALL
                    }
                    player.repeatMode = nextRep
                    U.prefs(this).edit().putInt("vrepeat", nextRep).apply()
                    showSeekPill(when (nextRep) {
                        Player.REPEAT_MODE_ONE -> "Repeat One"
                        Player.REPEAT_MODE_ALL -> "Repeat All"
                        else -> "Repeat Off"
                    })
                }
                i == 3 -> setLocked(true)
                i == 4 -> { fullscreen = !fullscreen; U.prefs(this).edit().putBoolean("vfull", fullscreen).apply(); applyBars() }
                i == 5 -> { zoomScale = 1f; pv.animate().scaleX(1f).scaleY(1f).setDuration(160).start() }
                i == 6 -> startActivity(Intent(this, EqualizerActivity::class.java))
                i == 7 -> enterPip()
                !vault && i == 8 -> {
                    val curPath = player.currentMediaItem?.mediaId ?: intent.getStringExtra("path")
                    if (curPath != null) {
                        player.pause()
                        startActivity(Intent(this, VideoEditorActivity::class.java).putExtra("path", curPath))
                    }
                }
                else -> finish()
            }
        }.show()
    }

    private fun applyBars() {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        WindowCompat.setDecorFitsSystemWindows(window, !fullscreen)
        if (fullscreen) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else c.show(WindowInsetsCompat.Type.systemBars())
        if (::rootView.isInitialized) {
            top.setPadding(U.dp(this, 16), U.dp(this, 8), U.dp(this, 8), U.dp(this, 8))
            rootView.requestApplyInsets()
        }
    }

    private fun hideVideoList() { listPanel?.let { rootView.removeView(it) }; listPanel = null }

    private fun showVideoList() {
        if (listPanel != null) return hideVideoList()
        val cur = player.currentMediaItemIndex
        val accent = Th.cur.accent
        val scrim = FrameLayout(this).apply { setBackgroundColor(0x66000000); setOnClickListener { hideVideoList() } }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = U.round(context, 0xD9101018.toInt(), 0); isClickable = true
        }
        panel.addView(TextView(this).apply {
            text = "Videos in this folder \u00b7 ${vids.size}"; textSize = 15f; setTextColor(Color.WHITE)
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 16), U.dp(context, 16), U.dp(context, 16), U.dp(context, 10))
        })
        val lv = android.widget.ListView(this).apply {
            divider = null; setBackgroundColor(Color.TRANSPARENT)
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = vids.size
                override fun getItem(p: Int): Any = vids[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, cv: View?, parent: android.view.ViewGroup?): View = LinearLayout(this@VideoActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
                    if (p == cur) setBackgroundColor((accent and 0xFFFFFF) or 0x44000000)
                    val tb = Tiles.thumb(this@VideoActivity, vids[p], 96, 56)
                    addView(FrameLayout(context).apply {
                        addView(tb, FrameLayout.LayoutParams(-1, -1))
                        addView(Icons.IconView(context, if (p == cur) "pause" else "play", Color.WHITE).apply { alpha = 0.9f },
                            FrameLayout.LayoutParams(U.dp(context, 22), U.dp(context, 22), Gravity.CENTER))
                    }, LinearLayout.LayoutParams(U.dp(context, 96), U.dp(context, 56)))
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 12), 0, 0, 0)
                        addView(TextView(context).apply {
                            text = if (vault) Vault.nameOf(this@VideoActivity, vids[p].path) else vids[p].name
                            textSize = 13f; setTextColor(if (p == cur) accent else Color.WHITE)
                            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        addView(TextView(context).apply {
                            text = (if (p == cur) "Now playing \u00b7 " else "") + U.size(vids[p].length())
                            textSize = 11f; setTextColor(0x99FFFFFF.toInt())
                        })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
            }
            setOnItemClickListener { _, _, i, _ -> player.seekTo(i, 0L); player.play(); hideVideoList() }
            setSelection((cur - 2).coerceAtLeast(0))
        }
        panel.addView(lv, LinearLayout.LayoutParams(-1, 0, 1f))
        val w = minOf(U.dp(this, 360), (resources.displayMetrics.widthPixels * 0.8f).toInt())
        scrim.addView(panel, FrameLayout.LayoutParams(w, -1, Gravity.END))
        rootView.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        listPanel = scrim
    }

    override fun onBackPressed() { if (listPanel != null) hideVideoList() else super.onBackPressed() }

    private fun seekBy(ms: Long, quiet: Boolean) {
        val dur = maxOf(player.duration, 0L)
        val target = (player.currentPosition + ms).let { if (dur > 0L) it.coerceIn(0L, dur) else maxOf(0L, it) }
        player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        player.seekTo(target)
        if (!quiet) showSeekPill(if (ms > 0) "+10s" else "-10s")
    }

    private fun cycleResize() {
        resizeIdx = (resizeIdx + 1) % 3
        pv.resizeMode = resizeModes[resizeIdx]
        zoomScale = 1f; pv.scaleX = 1f; pv.scaleY = 1f
        showSeekPill(resizeNames[resizeIdx])
    }

    private fun applyOrient() {
        requestedOrientation = when (orient) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
    }

    private fun rotate() {
        orient = (orient + 1) % 3
        U.prefs(this).edit().putInt("vorient", orient).apply()
        applyOrient()
        showSeekPill(arrayOf("Auto-rotate", "Landscape", "Portrait")[orient])
    }

    private fun enterPip() {
        if (vault) return toast("Not available in the vault")
        if (Build.VERSION.SDK_INT < 26) return toast("Picture-in-Picture needs Android 8+")
        val vs = player.videoSize
        val ratio = if (vs.width > 0 && vs.height > 0 && vs.width.toFloat() / vs.height in 0.45f..2.3f) Rational(vs.width, vs.height) else Rational(16, 9)
        try { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build()) } catch (_: Exception) { toast("PiP unavailable") }
    }

    private fun curBright(): Float {
        val b = window.attributes.screenBrightness
        if (b >= 0) return b
        return runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
    }

    private fun setBright(v: Float) {
        val lp = window.attributes
        lp.screenBrightness = v.coerceIn(0.02f, 1f)
        window.attributes = lp
        edgeBright.showValue(lp.screenBrightness, "${(lp.screenBrightness * 100).toInt()}%", h)
    }

    private fun volStep(d: Int) {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val n = (am.getStreamVolume(AudioManager.STREAM_MUSIC) + d).coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, n, 0)
        volF = n.toFloat()
        edgeVol.showValue(n.toFloat() / max, "${n * 100 / max}%", h)
    }

    private fun setLocked(on: Boolean) {
        locked = on
        unlock.visibility = if (on) View.VISIBLE else View.GONE
        rootView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (on) {
            pv.hideController(); pv.useController = false
            top.visibility = View.GONE; chrome.visibility = View.GONE
            showSeekPill("Touch locked")
        } else {
            pv.useController = true; pv.showController()
            top.visibility = View.VISIBLE; chrome.visibility = View.VISIBLE
            showSeekPill("Unlocked")
        }
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean = when (code) {
        KeyEvent.KEYCODE_VOLUME_UP -> { volStep(1); true }
        KeyEvent.KEYCODE_VOLUME_DOWN -> { volStep(-1); true }
        KeyEvent.KEYCODE_MEDIA_NEXT -> { player.seekToNextMediaItem(); true }
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { player.seekToPreviousMediaItem(); true }
        else -> super.onKeyDown(code, e)
    }

    override fun onUserLeaveHint() { if (Build.VERSION.SDK_INT >= 26 && player.isPlaying && !vault) enterPip() }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) hideVideoList()
        pv.useController = !inPip
        top.visibility = if (inPip || locked) View.GONE else View.VISIBLE
        chrome.visibility = if (inPip || locked) View.GONE else View.VISIBLE
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!inPip && !locked && listPanel == null) {
            if (ev.pointerCount >= 2) sgd.onTouchEvent(ev)
            else gd.onTouchEvent(ev)
        }
        if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) {
            if (boosted) {
                player.setPlaybackSpeed(preBoostSpeed)
                boosted = false
                speedPill.animate().alpha(0f).setDuration(140).withEndAction { speedPill.visibility = View.GONE }.start()
            }
            if (pending >= 0) {
                player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                player.seekTo(pending)
                pending = -1
            }
            mode = 0
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun savePos() {
        val id = player.currentMediaItem?.mediaId ?: return
        val d = player.duration; val p = player.currentPosition
        U.prefs(this).edit().putLong("vp_" + id.hashCode(), if (d > 0 && p > d - 10_000) 0L else p).apply()
    }

    override fun onPause() { if (vault) Vault.lastLeave = System.currentTimeMillis(); super.onPause() }

    override fun onStop() {
        savePos()
        val pip = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode
        if (!pip) player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        bgFut?.let { f -> h.postDelayed({ MediaController.releaseFuture(f) }, 3000) }
        eq?.release()
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}
