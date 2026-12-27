package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.GaussianBlur
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class VideoTrimBar(c: Context) : View(c) {
    var thumbs: List<Bitmap> = emptyList()
        set(v) { field = v; invalidate() }
    var durationMs: Long = 1000L
        set(v) { field = max(1L, v); invalidate() }
    var startMs: Long = 0L
        set(v) { field = v.coerceIn(0L, max(0L, endMs - 300L)); invalidate() }
    var endMs: Long = 1000L
        set(v) { field = v.coerceIn(min(durationMs, startMs + 300L), durationMs); invalidate() }
    var playheadMs: Long = 0L
        set(v) { field = v.coerceIn(0L, durationMs); invalidate() }
    var onRangeChange: ((Long, Long, Boolean) -> Unit)? = null
    var onSeek: ((Long) -> Unit)? = null

    private var dragMode = 0
    private val padX = U.dp(c, 16).toFloat()
    private val dimPaint = Paint().apply { color = 0xAA0B0C10.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Th.cur.accent; style = Paint.Style.STROKE; strokeWidth = U.dp(c, 3).toFloat() }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Th.cur.accent }
    private val playPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = U.dp(c, 2).toFloat() }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= padX * 2f) return
        val innerW = w - padX * 2f
        val top = U.dp(context, 4).toFloat(); val bot = h - U.dp(context, 4).toFloat()
        if (thumbs.isNotEmpty()) {
            val tw = innerW / thumbs.size
            thumbs.forEachIndexed { idx, bm ->
                if (!bm.isRecycled) cv.drawBitmap(bm, null, RectF(padX + idx * tw, top, padX + (idx + 1) * tw, bot), null)
            }
        } else {
            cv.drawRect(padX, top, w - padX, bot, Paint().apply { color = 0xFF232630.toInt() })
        }
        val sx = padX + (startMs.toFloat() / durationMs) * innerW
        val ex = padX + (endMs.toFloat() / durationMs) * innerW
        if (sx > padX) cv.drawRect(padX, top, sx, bot, dimPaint)
        if (ex < w - padX) cv.drawRect(ex, top, w - padX, bot, dimPaint)
        cv.drawRect(sx, top, ex, bot, borderPaint)
        val hw = U.dp(context, 10).toFloat()
        cv.drawRoundRect(RectF(sx - hw / 2f, top - 2f, sx + hw / 2f, bot + 2f), 8f, 8f, handlePaint)
        cv.drawRoundRect(RectF(ex - hw / 2f, top - 2f, ex + hw / 2f, bot + 2f), 8f, 8f, handlePaint)
        val px = padX + (playheadMs.toFloat() / durationMs) * innerW
        cv.drawLine(px, 0f, px, h, playPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val innerW = max(1f, width - padX * 2f)
        val ms = (((e.x - padX) / innerW).coerceIn(0f, 1f) * durationMs).toLong()
        val sx = padX + (startMs.toFloat() / durationMs) * innerW
        val ex = padX + (endMs.toFloat() / durationMs) * innerW
        val slop = U.dp(context, 28).toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragMode = when {
                    abs(e.x - sx) < slop -> 1
                    abs(e.x - ex) < slop -> 2
                    else -> 3
                }
                handleMove(ms, false)
            }
            MotionEvent.ACTION_MOVE -> handleMove(ms, false)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handleMove(ms, true); dragMode = 0
            }
        }
        return true
    }

    private fun handleMove(ms: Long, done: Boolean) {
        when (dragMode) {
            1 -> { startMs = ms.coerceIn(0L, max(0L, endMs - 400L)); onRangeChange?.invoke(startMs, endMs, done); onSeek?.invoke(startMs) }
            2 -> { endMs = ms.coerceIn(min(durationMs, startMs + 400L), durationMs); onRangeChange?.invoke(startMs, endMs, done); onSeek?.invoke(endMs) }
            3 -> { playheadMs = ms; onSeek?.invoke(ms) }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class VideoEditorActivity : BaseActivity() {

    data class SubtitleCue(
        var startMs: Long,
        var endMs: Long,
        var text: String
    )

    private lateinit var path: String
    private lateinit var playerView: PlayerView
    private lateinit var stageOverlay: View
    private lateinit var trimBar: VideoTrimBar
    private lateinit var timeLabel: TextView
    private lateinit var playBtn: View
    private lateinit var tabBar: LinearLayout
    private lateinit var panel: LinearLayout
    private var player: ExoPlayer? = null

    private var durationMs = 1000L
    private var trimStartMs = 0L
    private var trimEndMs = 1000L
    // 0=Trim, 1=Looks, 2=FX, 3=Adjust, 4=Trans, 5=Subtitles, 6=Text, 7=Motion, 8=Canvas, 9=Audio, 10=Location
    private var activeTab = 0
    private var videoLocationIdx = 2
    private var videoCustomBg: Bitmap? = null

    // Look & Motion Effects
    private var colorFilterIdx = 0
    private var colorStrength = 1.0f
    private var motionFxIdx = 0

    // Adjust Parameters
    private var adjBright = 0f
    private var adjContrast = 0f
    private var adjSat = 0f
    private var adjHue = 0f
    private var adjBlur = 0f
    private var adjVignette = 0f
    private var adjWarmth = 0f
    private var adjExposure = 0f
    private var activeAdjKey = "bright"

    // Transitions
    private var transIntro = 1
    private var transJoin = 1
    private var transOutro = 1
    private var transDurMs = 700L

    // Timed Subtitles & Caption Styling
    private val subtitles = ArrayList<SubtitleCue>()
    private var subFontIdx = 0
    private var subStyleIdx = 1
    private var subSizeScale = 1.0f
    private var subPosY = 0

    // Title & Font Overlay
    private var titleText = ""
    private var titleFontIdx = 0
    private var titleStyleIdx = 1
    private var titleGridPos = 7
    private var titleColor = Color.WHITE
    private var titleScale = 1.0f
    private var titleAnim = 1

    // Speed, Speed Ramp, Keyframes, Stabilize, Beat-Sync, PiP, Canvas
    private var speed = 1.0f
    private var speedRamp = 0 // 0=Constant, 1=Slow->Fast, 2=Fast->Slow, 3=Pulse, 4=Hero Ramp, 5=Bullet Time
    private var keyframeMode = 0 // 0=Off, 1=ZoomIn, 2=ZoomOut, 3=PanLR, 4=PanRL, 5=TiltUp, 6=TiltDown
    private var stabilizeOn = false
    private var beatBpm = 0
    private var pipLogoBmp: Bitmap? = null
    private var pipLogoCorner = 1
    private var pipLogoScale = 0.22f
    private var pipLogoAlpha = 225
    private var rotDeg = 0
    private var flipH = false
    private var flipV = false
    private var aspectMode = 0 // 0=Orig, 1=16:9, 2=9:16, 3=1:1, 4=4:5, 5=21:9

    // Audio & Merge
    private var muted = false
    private var origVolume = 1.0f
    private var bgAudioPath: String? = null
    private var bgAudioName = ""
    private var audioReplace = true
    private var mergeClipPath: String? = null
    private var mergeClipName = ""

    private val handler = Handler(Looper.getMainLooper())
    private var exporting = false
    private val hScrollOffsets = HashMap<String, Int>()
    private var lastLiveSpeedApplied = 1.0f

    private val COLOR_LOOKS = listOf(
        "Original" to (0xFF546E7A.toInt() to 0xFF37474F.toInt()),
        "Vivid Pop" to (0xFFFF5252.toInt() to 0xFFFF9800.toInt()),
        "Cinema" to (0xFF00897B.toInt() to 0xFF1E3A5F.toInt()),
        "Sunset" to (0xFFFF7043.toInt() to 0xFFD84315.toInt()),
        "Arctic" to (0xFF29B6F6.toInt() to 0xFF0277BD.toInt()),
        "Noir B&W" to (0xFF616161.toInt() to 0xFF111111.toInt()),
        "Sepia" to (0xFFA1887F.toInt() to 0xFF5D4037.toInt()),
        "Teal-Orng" to (0xFFFF8A65.toInt() to 0xFF00695C.toInt()),
        "Neon Night" to (0xFFE040FB.toInt() to 0xFF311B92.toInt()),
        "Golden" to (0xFFFFCA28.toInt() to 0xFFE65100.toInt()),
        "Cyber Pink" to (0xFFEC407A.toInt() to 0xFF4A148C.toInt()),
        "Moody" to (0xFF455A64.toInt() to 0xFF1C262B.toInt()),
        "Pastel" to (0xFFF48FB1.toInt() to 0xFF81D4FA.toInt()),
        "Emerald" to (0xFF43A047.toInt() to 0xFF1B5E20.toInt()),
        "Crimson" to (0xFFE53935.toInt() to 0xFF7F0000.toInt()),
        "Kodak" to (0xFFFFB300.toInt() to 0xFFBF360C.toInt()),
        "Bleach" to (0xFF90A4AE.toInt() to 0xFF455A64.toInt()),
        "Twilight" to (0xFF5C6BC0.toInt() to 0xFF1A237E.toInt()),
        "Teal Noir" to (0xFF00838F.toInt() to 0xFF102027.toInt()),
        "Vintage 90s" to (0xFFD7CCC8.toInt() to 0xFF8D6E63.toInt()),
        "Warm Port" to (0xFFFFAB91.toInt() to 0xFFBF360C.toInt()),
        "Cold Steel" to (0xFF78909C.toInt() to 0xFF263238.toInt()),
        "Fuji Velvia" to (0xFF00C853.toInt() to 0xFF2962FF.toInt()),
        "Vaporwave" to (0xFFFF4081.toInt() to 0xFF00E5FF.toInt()),
        "Obsidian" to (0xFF424242.toInt() to 0xFF000000.toInt()),
        "Sepia Gold" to (0xFFFFD54F.toInt() to 0xFF6D4C41.toInt()),
        "Dreamy Soft" to (0xFFF8BBD0.toInt() to 0xFFCE93D8.toInt()),
        "Docu Film" to (0xFF9E9D24.toInt() to 0xFF33691E.toInt())
    )

    private val MOTION_FX = listOf(
        Triple("None", "fx", 0xFF607D8B.toInt()),
        Triple("Soft Blur", "sparkle", 0xFF42A5F5.toInt()),
        Triple("Cinema 2.39", "frame", 0xFF263238.toInt()),
        Triple("Vignette", "layers", 0xFF546E7A.toInt()),
        Triple("VHS Retro", "film", 0xFFEC407A.toInt()),
        Triple("Beat Flash", "brightness", 0xFFFFB300.toInt()),
        Triple("Slow Zoom", "crop", 0xFF7E57C2.toInt()),
        Triple("Shake", "speed", 0xFFEF5350.toInt()),
        Triple("Warm Glow", "wand", 0xFFFF7043.toInt()),
        Triple("RGB Glitch", "layers", 0xFFFF1744.toInt()),
        Triple("Film Grain", "sparkle", 0xFFBCAAA4.toInt()),
        Triple("Vig Pulse", "brightness", 0xFF37474F.toInt()),
        Triple("Spotlight", "crop", 0xFFFFD54F.toInt()),
        Triple("Polaroid", "frame", 0xFFECEFF1.toInt()),
        Triple("Dream Halo", "sparkle", 0xFFF48FB1.toInt()),
        Triple("Scope 1.85", "frame", 0xFF455A64.toInt())
    )

    private val TRANSITIONS = listOf("None", "Fade", "Slide", "Zoom", "Flash", "Curtain", "Whip Pan", "Blur Fade", "Iris", "Glitch")
    private val SUB_FONT_NAMES = listOf("App Bold", "Clean Sans", "Serif", "Mono", "Impact", "Script")
    private val SUB_STYLE_NAMES = listOf("Shadow", "Pill Tag", "Broadcast", "Neon", "Yellow Cut")

    private fun evalRampSpeed(prog: Float): Float {
        if (speedRamp == 0) return speed
        val p = prog.coerceIn(0f, 1f)
        return when (speedRamp) {
            1 -> 0.5f + p * 1.5f
            2 -> 2.0f - p * 1.5f
            4 -> {
                val distCenter = abs(p - 0.5f) * 2f
                0.45f + distCenter * distCenter * 1.85f
            }
            5 -> {
                val bell = sin(p * PI).toFloat()
                1.5f - bell * 1.15f
            }
            else -> 0.7f + abs(sin(p * PI * 3)).toFloat() * 1.1f
        }.coerceIn(0.25f, 3.0f)
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                val pos = p.currentPosition
                if (pos >= trimEndMs && p.isPlaying) p.seekTo(trimStartMs)
                if (speedRamp > 0 && p.isPlaying) {
                    val clipLen = max(1L, trimEndMs - trimStartMs).toFloat()
                    val prog = ((pos - trimStartMs).coerceAtLeast(0L) / clipLen).coerceIn(0f, 1f)
                    val targetSp = evalRampSpeed(prog)
                    if (abs(targetSp - lastLiveSpeedApplied) > 0.05f) {
                        lastLiveSpeedApplied = targetSp
                        runCatching { p.playbackParameters = PlaybackParameters(targetSp) }
                    }
                }
                trimBar.playheadMs = pos
                updateTrimLabel(pos)
                stageOverlay.invalidate()
            }
            handler.postDelayed(this, 60)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        path = intent.getStringExtra("path") ?: run { finish(); return }
        activeTab = intent.getIntExtra("tab", 0).coerceIn(0, 10)

        val root = newRoot(File(path).name, listOf("refresh" to { resetAll() }, "save" to { showExportOptions() }))
        val t = Th.cur

        val stage = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply { useController = false }
        stage.addView(playerView, FrameLayout.LayoutParams(-1, -1))

        stageOverlay = object : View(this) {
            override fun onDraw(cv: Canvas) {
                val p = player ?: return
                val curMs = (p.currentPosition - trimStartMs).coerceAtLeast(0L)
                val clipLen = max(1L, trimEndMs - trimStartMs)
                drawOverlaysToCanvas(cv, width.toFloat(), height.toFloat(), curMs, clipLen, isExport = false)
            }
        }
        stage.addView(stageOverlay, FrameLayout.LayoutParams(-1, -1))

        playBtn = U.iconButton(this, "play", "Play / Pause", Color.WHITE, 0x77000000, 0x44FFFFFF) {
            val p = player ?: return@iconButton
            if (p.isPlaying) p.pause() else {
                if (p.currentPosition >= trimEndMs - 100) p.seekTo(trimStartMs)
                p.play()
            }
        }
        stage.addView(playBtn, FrameLayout.LayoutParams(U.dp(this, 48), U.dp(this, 48), Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = U.dp(this@VideoEditorActivity, 12); bottomMargin = U.dp(this@VideoEditorActivity, 12)
        })

        timeLabel = U.text(this, "0:00 / 0:00", 11f, Color.WHITE).apply {
            background = U.round(context, 0x99000000.toInt(), 10)
            setPadding(U.dp(context, 9), U.dp(context, 4), U.dp(context, 9), U.dp(context, 4))
            typeface = Fonts.face(Typeface.BOLD)
        }
        stage.addView(timeLabel, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = U.dp(this@VideoEditorActivity, 12); bottomMargin = U.dp(this@VideoEditorActivity, 14)
        })
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        trimBar = VideoTrimBar(this).apply {
            onRangeChange = { s, e, _ -> trimStartMs = s; trimEndMs = e; updateTrimLabel(player?.currentPosition ?: s) }
            onSeek = { ms -> player?.seekTo(ms); stageOverlay.invalidate() }
        }
        root.addView(trimBar, LinearLayout.LayoutParams(-1, U.dp(this, 48)).apply {
            setMargins(U.dp(this@VideoEditorActivity, 10), U.dp(this@VideoEditorActivity, 5), U.dp(this@VideoEditorActivity, 10), U.dp(this@VideoEditorActivity, 3))
        })

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(t.surface)
            setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 8))
            elevation = U.dp(context, 6).toFloat()
        }
        root.addView(panel)

        val tabMeta = listOf(
            "scissors" to "Trim",
            "fx" to "Looks",
            "sparkle" to "FX",
            "sliders" to "Adjust",
            "transition" to "Trans",
            "subtitle" to "Subtitles",
            "font" to "Text",
            "speed" to "Motion",
            "frame" to "Canvas",
            "music" to "Audio",
            "backdrop" to "Location"
        )
        tabBar = LinearLayout(this).apply {
            setBackgroundColor(t.bar)
            setPadding(U.dp(context, 4), U.dp(context, 5), U.dp(context, 4), U.dp(context, 6))
        }
        tabMeta.forEachIndexed { idx, (ic, lbl) ->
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
            tabBar.addView(col, LinearLayout.LayoutParams(U.dp(context, 64), -2).apply { rightMargin = U.dp(context, 3) })
        }
        root.addView(hScroll("vid_main_tabs", tabBar).apply { setBackgroundColor(t.bar) })
        setContentView(root)

        initPlayer()
        loadFilmstrip()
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

    private fun initPlayer() {
        player = ExoPlayer.Builder(this).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
            repeatMode = Player.REPEAT_MODE_ONE
            // Attach Media3 PreviewingVideoGraph upfront so subsequent live Filter/Adjust/Keyframe taps apply seamlessly!
            runCatching { setVideoEffects(buildVideoEffects(includeOverlayAndAspect = false)) }
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY && duration > 0 && trimEndMs == 1000L && durationMs == 1000L) {
                        durationMs = duration; trimEndMs = durationMs
                        trimBar.durationMs = durationMs; trimBar.endMs = trimEndMs
                        updateTrimLabel(0L)
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    toast("Preview codec note — FX still burn into export")
                }
            })
            prepare()
        }
        playerView.player = player
        handler.post(tick)
    }

    private fun loadFilmstrip() {
        Thread {
            val list = ArrayList<Bitmap>()
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(path)
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1000L
                for (i in 0 until 10) {
                    val us = (dur * 1000L * i) / 10L
                    r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { bm ->
                        list.add(Bitmap.createScaledBitmap(bm, 96, 72, true))
                        if (!bm.isRecycled) bm.recycle()
                    }
                }
            } catch (_: Exception) {}
            finally { runCatching { r.release() } }
            runOnUiThread { if (!isFinishing && !isDestroyed) trimBar.thumbs = list }
        }.start()
    }

    private fun updateTrimLabel(pos: Long) {
        val spTag = if (speedRamp > 0) "RAMP" else String.format(Locale.US, "%.2fx", speed)
        timeLabel.text = "${U.time(pos)} | ${U.time(trimStartMs)}-${U.time(trimEndMs)} · $spTag"
    }

    // ---------- Canvas Overlay Drawing (Shared Live & MP4 Burn-In) ----------
    private fun drawOverlaysToCanvas(cv: Canvas, fw: Float, fh: Float, clipTimeMs: Long, clipDurMs: Long, isExport: Boolean) {
        val unit = min(fw, fh)

        // 0. Live Aspect Ratio Framing Mask (Preview Stage Only — Export crops physically via Presentation)
        if (!isExport && aspectMode > 0) {
            val targetAr = when (aspectMode) {
                1 -> 16f / 9f
                2 -> 9f / 16f
                3 -> 1f
                4 -> 4f / 5f
                else -> 21f / 9f
            }
            val curAr = fw / max(1f, fh)
            val cropRect = if (curAr > targetAr) {
                val cw = fh * targetAr
                RectF((fw - cw) / 2f, 0f, (fw + cw) / 2f, fh)
            } else {
                val ch = fw / targetAr
                RectF(0f, (fh - ch) / 2f, fw, (fh + ch) / 2f)
            }
            val maskP = Paint().apply { color = 0xAA000000.toInt() }
            if (cropRect.top > 1f) {
                cv.drawRect(0f, 0f, fw, cropRect.top, maskP)
                cv.drawRect(0f, cropRect.bottom, fw, fh, maskP)
            }
            if (cropRect.left > 1f) {
                cv.drawRect(0f, cropRect.top, cropRect.left, cropRect.bottom, maskP)
                cv.drawRect(cropRect.right, cropRect.top, fw, cropRect.bottom, maskP)
            }
            cv.drawRect(cropRect, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xCCFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f
            })
        }

        // 1. Lens & Motion Overlay Effects
        val vigAmt = max(adjVignette, if (motionFxIdx == 3) 0.72f else 0f)
        if (vigAmt > 0.02f) {
            cv.drawRect(0f, 0f, fw, fh, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    fw / 2f, fh / 2f, max(fw, fh) * 0.72f,
                    intArrayOf(Color.TRANSPARENT, Color.argb((vigAmt * 210).toInt().coerceIn(0, 230), 0, 0, 0)),
                    floatArrayOf(0.45f, 1f), Shader.TileMode.CLAMP
                )
            })
        }
        if (motionFxIdx == 2 || motionFxIdx == 15) {
            val barH = fh * (if (motionFxIdx == 2) 0.135f else 0.08f)
            val bp = Paint().apply { color = Color.BLACK }
            cv.drawRect(0f, 0f, fw, barH, bp)
            cv.drawRect(0f, fh - barH, fw, fh, bp)
        } else if (motionFxIdx == 4) {
            val lp = Paint().apply { color = 0x22FFFFFF }
            var y = 0f
            while (y < fh) { cv.drawRect(0f, y, fw, y + max(1.5f, fh * 0.003f), lp); y += max(6f, fh * 0.016f) }
            val recP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xCCFFFFFF.toInt(); textSize = max(16f, unit * 0.042f); typeface = Typeface.MONOSPACE
            }
            cv.drawCircle(fw * 0.07f, fh * 0.075f, max(4f, unit * 0.012f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt() })
            cv.drawText("REC  ${U.time(clipTimeMs)}", fw * 0.10f, fh * 0.088f, recP)
        } else if (motionFxIdx == 5) {
            val beat = abs(sin((clipTimeMs / 450.0) * PI)).toFloat()
            val alpha = ((beat * beat * beat) * 75).toInt().coerceIn(0, 95)
            if (alpha > 4) cv.drawColor(Color.argb(alpha, 255, 255, 255))
        } else if (motionFxIdx == 9) {
            if ((clipTimeMs / 180L) % 3L == 0L) {
                val bandY = ((clipTimeMs * 7L) % max(100L, fh.toLong())).toFloat()
                cv.drawRect(0f, bandY, fw, bandY + fh * 0.045f, Paint().apply { color = 0x38FF1744 })
                cv.drawRect(0f, (bandY + fh * 0.18f) % fh, fw, (bandY + fh * 0.21f) % fh, Paint().apply { color = 0x3800E5FF })
            }
        } else if (motionFxIdx == 10) {
            val seed = (clipTimeMs / 65L)
            val gp = Paint().apply { color = 0x2AFFFFFF }
            for (k in 0..38) {
                val gx = ((seed * 1931L + k * 7919L) % 1000L) / 1000f * fw
                val gy = ((seed * 3571L + k * 4211L) % 1000L) / 1000f * fh
                cv.drawCircle(gx, gy, 2.2f, gp)
            }
        } else if (motionFxIdx == 11) {
            val p = (0.35f + 0.35f * abs(sin(clipTimeMs / 550.0))).toFloat()
            val vp = Paint().apply {
                shader = RadialGradient(fw / 2f, fh / 2f, max(fw, fh) * 0.72f, Color.TRANSPARENT, Color.argb((p * 220).toInt(), 0, 0, 0), Shader.TileMode.CLAMP)
            }
            cv.drawRect(0f, 0f, fw, fh, vp)
        } else if (motionFxIdx == 12) {
            val sp = Paint().apply {
                shader = RadialGradient(fw / 2f, fh * 0.48f, minOf(fw, fh) * 0.45f, intArrayOf(0x00000000, 0xCC000000.toInt()), floatArrayOf(0.5f, 1f), Shader.TileMode.CLAMP)
            }
            cv.drawRect(0f, 0f, fw, fh, sp)
        } else if (motionFxIdx == 13) {
            val bp = Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = minOf(fw, fh) * 0.055f }
            cv.drawRect(0f, 0f, fw, fh, bp)
            cv.drawRect(0f, fh * 0.90f, fw, fh, Paint().apply { color = Color.WHITE })
        } else if (motionFxIdx == 8) {
            cv.drawRect(0f, 0f, fw, fh, Paint().apply {
                shader = LinearGradient(0f, 0f, fw, fh, 0x38FFB74D, 0x22FF5252, Shader.TileMode.CLAMP)
            })
        } else if (motionFxIdx == 14) {
            cv.drawRect(0f, 0f, fw, fh, Paint().apply {
                shader = RadialGradient(fw * 0.5f, fh * 0.35f, max(fw, fh) * 0.8f, 0x28F8BBD0, 0x18CE93D8, Shader.TileMode.CLAMP)
            })
        }

        // 1b. Beat-Sync BPM Pulse Flash
        if (beatBpm > 0) {
            val periodMs = 60_000.0 / beatBpm
            val phase = (clipTimeMs % periodMs) / periodMs
            val flash = exp(-phase * 14.0).toFloat()
            val alpha = (flash * 72f).toInt().coerceIn(0, 85)
            if (alpha > 3) cv.drawColor(Color.argb(alpha, 255, 255, 255))
        }

        // 1c. PiP / Brand Logo Watermark Overlay
        pipLogoBmp?.let { logo ->
            if (!logo.isRecycled) {
                val targetW = (minOf(fw, fh) * pipLogoScale).coerceAtLeast(36f)
                val targetH = targetW * (logo.height.toFloat() / max(1f, logo.width.toFloat()))
                val pad = minOf(fw, fh) * 0.045f
                val lx = if (pipLogoCorner == 0 || pipLogoCorner == 2) pad else fw - targetW - pad
                val ly = if (pipLogoCorner == 0 || pipLogoCorner == 1) pad else fh - targetH - pad
                val lp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = pipLogoAlpha.coerceIn(30, 255) }
                cv.drawBitmap(logo, null, RectF(lx, ly, lx + targetW, ly + targetH), lp)
            }
        }

        // 2. Timed Transitions Overlay (Intro & Outro)
        val td = max(200L, transDurMs)
        val inProg = (clipTimeMs / td.toFloat()).coerceIn(0f, 1f)
        val outProg = ((clipDurMs - clipTimeMs) / td.toFloat()).coerceIn(0f, 1f)
        fun drawTransCover(mode: Int, vis: Float) {
            if (mode == 0 || vis <= 0.01f) return
            when (mode) {
                1 -> cv.drawColor(Color.argb((vis * 255).toInt().coerceIn(0, 255), 0, 0, 0))
                4 -> cv.drawColor(Color.argb((vis * 245).toInt().coerceIn(0, 255), 255, 255, 255))
                5 -> {
                    val ch = (fh * 0.5f) * vis
                    val cp = Paint().apply { color = Color.BLACK }
                    cv.drawRect(0f, 0f, fw, ch, cp); cv.drawRect(0f, fh - ch, fw, fh, cp)
                }
                6 -> {
                    val sweep = fw * vis
                    val streakP = Paint().apply {
                        shader = LinearGradient(0f, 0f, fw, 0f,
                            intArrayOf(Color.argb((vis * 210).toInt().coerceIn(0, 255), 10, 12, 18),
                                Color.argb((vis * 90).toInt().coerceIn(0, 255), 255, 255, 255),
                                Color.argb((vis * 210).toInt().coerceIn(0, 255), 10, 12, 18)),
                            null, Shader.TileMode.CLAMP)
                    }
                    cv.drawRect(0f, 0f, fw, fh, streakP)
                    val bandP = Paint().apply { color = Color.argb((vis * 140).toInt().coerceIn(0, 255), 255, 255, 255) }
                    for (k in 0..7) {
                        val y = fh * (0.08f + k * 0.115f)
                        val bx = ((k * 173f + (1f - vis) * fw * 1.6f) % fw)
                        cv.drawRect(bx - sweep * 0.35f, y, bx + sweep * 0.45f, y + max(3f, fh * 0.008f), bandP)
                    }
                }
                7 -> {
                    val hazeA = (vis * 235).toInt().coerceIn(0, 255)
                    val veil = Paint().apply {
                        shader = RadialGradient(fw / 2f, fh / 2f, max(fw, fh) * 0.75f,
                            Color.argb((hazeA * 0.65f).toInt(), 220, 228, 240),
                            Color.argb(hazeA, 18, 20, 28), Shader.TileMode.CLAMP)
                    }
                    cv.drawRect(0f, 0f, fw, fh, veil)
                }
                8 -> {
                    val maxR = hypot(fw / 2.0, fh / 2.0).toFloat() * 1.05f
                    val holeR = max(0f, maxR * (1f - vis))
                    val irisPath = Path().apply {
                        fillType = Path.FillType.EVEN_ODD
                        addRect(0f, 0f, fw, fh, Path.Direction.CW)
                        if (holeR > 1f) addCircle(fw / 2f, fh / 2f, holeR, Path.Direction.CCW)
                    }
                    cv.drawPath(irisPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
                }
                9 -> {
                    val a = (vis * 200).toInt().coerceIn(0, 255)
                    cv.drawColor(Color.argb((vis * 110).toInt().coerceIn(0, 255), 8, 8, 14))
                    val seed = (clipTimeMs / 35L)
                    for (k in 0..9) {
                        val y = ((seed * 149L + k * 97L) % 100L) / 100f * fh
                        val bh = max(4f, fh * (0.025f + ((k * 31) % 5) * 0.014f))
                        val col = when (k % 3) {
                            0 -> Color.argb(a, 255, 23, 68)
                            1 -> Color.argb(a, 0, 229, 255)
                            else -> Color.argb((a * 0.85f).toInt(), 255, 255, 255)
                        }
                        val ox = (((seed + k * 17L) % 7L) - 3L) * fw * 0.05f * vis
                        cv.drawRect(ox, y, fw + ox, y + bh, Paint().apply { color = col })
                    }
                }
            }
        }
        if (clipTimeMs < td && transIntro > 0) drawTransCover(transIntro, 1f - inProg)
        if (clipDurMs - clipTimeMs < td && transOutro > 0) drawTransCover(transOutro, 1f - outProg)

        // 3. Title & Font Overlay
        if (titleText.isNotEmpty()) {
            val animAlpha = if (titleAnim == 1) (clipTimeMs / 650f).coerceIn(0f, 1f) else 1f
            val slideOffY = if (titleAnim == 2) (1f - (clipTimeMs / 550f).coerceIn(0f, 1f)) * (unit * 0.08f) else 0f
            val popScale = if (titleAnim == 3) (0.6f + 0.4f * (clipTimeMs / 450f).coerceIn(0f, 1f)) else 1f

            val ts = max(20f, unit * 0.068f * titleScale * popScale)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = ts; color = titleColor; alpha = (255 * animAlpha).toInt().coerceIn(0, 255)
                typeface = resolveFont(titleFontIdx); textAlign = Paint.Align.CENTER
            }
            val tw = tp.measureText(titleText); val fm = tp.fontMetrics; val th = fm.descent - fm.ascent
            val gx = titleGridPos % 3; val gy = titleGridPos / 3
            val cx = when (gx) { 0 -> fw * 0.08f + tw / 2f; 2 -> fw * 0.92f - tw / 2f; else -> fw * 0.5f }
            val cy = when (gy) { 0 -> fh * 0.14f; 1 -> fh * 0.5f; else -> fh * 0.84f } + slideOffY
            val rect = RectF(cx - tw / 2f - ts * 0.45f, cy - th / 2f - ts * 0.22f, cx + tw / 2f + ts * 0.45f, cy + th / 2f + ts * 0.22f)

            when (titleStyleIdx) {
                1 -> cv.drawRoundRect(rect, ts * 0.3f, ts * 0.3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((210 * animAlpha).toInt(), 0, 0, 0) })
                2 -> tp.setShadowLayer(ts * 0.35f, 0f, 0f, titleColor)
                3 -> cv.drawRoundRect(rect, ts * 0.22f, ts * 0.22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = titleColor; style = Paint.Style.STROKE; strokeWidth = max(2f, ts * 0.07f); alpha = (230 * animAlpha).toInt() })
                4 -> cv.drawRoundRect(rect, ts * 0.28f, ts * 0.28f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((110 * animAlpha).toInt(), 255, 255, 255) })
                5 -> cv.drawRoundRect(rect, ts * 0.3f, ts * 0.3f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, 0xFFFF5A1F.toInt(), 0xFF7C4DFF.toInt(), Shader.TileMode.CLAMP)
                    alpha = (230 * animAlpha).toInt()
                })
                else -> tp.setShadowLayer(4f, 1.5f, 2f, 0xDD000000.toInt())
            }
            val base = cy - (fm.ascent + fm.descent) / 2f
            cv.drawText(titleText, cx, base, tp)
        }

        // 4. Timed Multi-Cue Subtitles
        val activeCues = subtitles.filter { clipTimeMs in it.startMs..it.endMs }
        if (activeCues.isNotEmpty()) {
            val captionText = activeCues.joinToString("\n") { it.text }
            val ts = max(18f, unit * 0.056f * subSizeScale)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = ts; typeface = resolveFont(subFontIdx); textAlign = Paint.Align.CENTER
                color = if (subStyleIdx == 4) 0xFFFFEB3B.toInt() else Color.WHITE
            }
            val lines = captionText.split("\n")
            val fm = tp.fontMetrics; val lh = (fm.descent - fm.ascent) * 1.15f
            val maxW = lines.maxOfOrNull { tp.measureText(it) } ?: 60f
            val totalH = lh * lines.size
            val cy = when (subPosY) { 1 -> fh * 0.50f; 2 -> fh * 0.14f; else -> fh * 0.87f }
            val rect = RectF(fw / 2f - maxW / 2f - ts * 0.55f, cy - totalH / 2f - ts * 0.28f, fw / 2f + maxW / 2f + ts * 0.55f, cy + totalH / 2f + ts * 0.28f)

            when (subStyleIdx) {
                1 -> cv.drawRoundRect(rect, ts * 0.34f, ts * 0.34f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt() })
                2 -> cv.drawRect(rect, Paint().apply { color = 0xE6111319.toInt() })
                3 -> tp.setShadowLayer(ts * 0.35f, 0f, 0f, 0xFF00E5FF.toInt())
                4 -> tp.setShadowLayer(4f, 0f, 2f, Color.BLACK)
                else -> tp.setShadowLayer(5f, 0f, 2f, 0xE6000000.toInt())
            }
            lines.forEachIndexed { i, ln ->
                val base = cy - totalH / 2f + (i + 0.5f) * lh - (fm.ascent + fm.descent) / 2f
                cv.drawText(ln, fw / 2f, base, tp)
            }
        }
    }

    private fun resolveFont(idx: Int): Typeface = when (idx) {
        1 -> Typeface.create("sans-serif", Typeface.BOLD)
        2 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        3 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        4 -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
        5 -> Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        else -> Fonts.face(Typeface.BOLD)
    }

    // ---------- Media3 Effect Pipeline (Preview + Export) ----------
    private fun buildVideoEffects(includeOverlayAndAspect: Boolean, exportTargetHeight: Int = 0): List<Effect> {
        val fx = ArrayList<Effect>()
        val s = colorStrength.coerceIn(0f, 1f)

        fun lerpRgb(r: Float, g: Float, b: Float) {
            fx.add(RgbAdjustment.Builder()
                .setRedScale(1f + (r - 1f) * s)
                .setGreenScale(1f + (g - 1f) * s)
                .setBlueScale(1f + (b - 1f) * s).build())
        }

        // 28 Color Looks with live Look Strength blending
        if (s > 0.02f) {
            when (colorFilterIdx) {
                1 -> fx.add(HslAdjustment.Builder().adjustSaturation(38f * s).build())
                2 -> { fx.add(Contrast(0.22f * s)); fx.add(HslAdjustment.Builder().adjustSaturation(-12f * s).adjustHue(-4f * s).build()) }
                3 -> lerpRgb(1.18f, 1.03f, 0.84f)
                4 -> lerpRgb(0.85f, 1.02f, 1.22f)
                5 -> fx.add(RgbFilter.createGrayscaleFilter())
                6 -> { fx.add(RgbFilter.createGrayscaleFilter()); lerpRgb(1.16f, 1.02f, 0.82f) }
                7 -> lerpRgb(1.16f, 1.04f, 1.10f)
                8 -> { fx.add(Contrast(0.25f * s)); fx.add(HslAdjustment.Builder().adjustHue(18f * s).adjustSaturation(35f * s).build()) }
                9 -> lerpRgb(1.20f, 1.12f, 0.82f)
                10 -> lerpRgb(1.18f, 0.92f, 1.24f)
                11 -> { fx.add(Contrast(0.18f * s)); fx.add(HslAdjustment.Builder().adjustSaturation(-32f * s).build()) }
                12 -> { fx.add(Brightness(0.08f * s)); fx.add(HslAdjustment.Builder().adjustSaturation(-18f * s).build()) }
                13 -> lerpRgb(0.88f, 1.18f, 0.94f)
                14 -> lerpRgb(1.24f, 0.92f, 0.88f)
                15 -> { fx.add(Contrast(0.14f * s)); lerpRgb(1.14f, 1.06f, 0.88f) }
                16 -> { fx.add(Contrast(0.32f * s)); fx.add(HslAdjustment.Builder().adjustSaturation(-45f * s).build()) }
                17 -> lerpRgb(0.94f, 0.92f, 1.22f)
                18 -> { fx.add(Contrast(0.28f * s)); lerpRgb(0.84f, 1.06f, 1.12f); fx.add(HslAdjustment.Builder().adjustSaturation(-24f * s).build()) }
                19 -> { fx.add(Brightness(0.05f * s)); fx.add(Contrast(-0.08f * s)); lerpRgb(1.14f, 1.08f, 0.88f) }
                20 -> { fx.add(Brightness(0.04f * s)); lerpRgb(1.16f, 1.04f, 0.92f) }
                21 -> { fx.add(Contrast(0.24f * s)); lerpRgb(0.86f, 0.98f, 1.18f); fx.add(HslAdjustment.Builder().adjustSaturation(-28f * s).build()) }
                22 -> { fx.add(Contrast(0.18f * s)); fx.add(HslAdjustment.Builder().adjustSaturation(46f * s).build()) }
                23 -> { fx.add(HslAdjustment.Builder().adjustHue(-22f * s).adjustSaturation(42f * s).build()); lerpRgb(1.16f, 0.88f, 1.28f) }
                24 -> { fx.add(Contrast(0.45f * s)); fx.add(Brightness(-0.08f * s)); fx.add(HslAdjustment.Builder().adjustSaturation(-55f * s).build()) }
                25 -> { fx.add(RgbFilter.createGrayscaleFilter()); lerpRgb(1.24f, 1.08f, 0.76f) }
                26 -> { fx.add(Brightness(0.10f * s)); fx.add(GaussianBlur(1.4f * s)); lerpRgb(1.08f, 0.96f, 1.12f) }
                27 -> { fx.add(Contrast(0.16f * s)); lerpRgb(1.05f, 1.08f, 0.86f); fx.add(HslAdjustment.Builder().adjustSaturation(-16f * s).build()) }
            }
        }

        // Manual Adjustments (8 Channels)
        val combinedBright = (adjBright + adjExposure * 0.55f).coerceIn(-0.8f, 0.8f)
        if (abs(combinedBright) > 0.01f) fx.add(Brightness(combinedBright))
        if (abs(adjContrast) > 0.01f) fx.add(Contrast(adjContrast.coerceIn(-0.8f, 0.8f)))
        if (abs(adjWarmth) > 0.02f) {
            fx.add(RgbAdjustment.Builder()
                .setRedScale((1f + adjWarmth * 0.22f).coerceIn(0.6f, 1.4f))
                .setGreenScale(1f)
                .setBlueScale((1f - adjWarmth * 0.22f).coerceIn(0.6f, 1.4f)).build())
        }
        if (abs(adjSat) > 0.5f || abs(adjHue) > 0.5f) {
            fx.add(HslAdjustment.Builder().adjustSaturation(adjSat).adjustHue(adjHue).build())
        }

        val blurVal = max(adjBlur, if (motionFxIdx == 1) 4.5f else 0f)
        if (blurVal > 0.25f) fx.add(GaussianBlur(blurVal.coerceIn(0.5f, 12f)))

        // Rotate & Flip
        if (rotDeg != 0 || flipH || flipV) {
            fx.add(ScaleAndRotateTransformation.Builder()
                .setRotationDegrees((360f - rotDeg) % 360f)
                .setScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f).build())
        }

        // Motion & Geometric Transition Transform (Ken Burns Zoom, Keyframes, Stabilize, Shake, Slide, Whip Pan)
        val clipDurUs = max(1L, trimEndMs - trimStartMs) * 1000L
        val tdUs = max(200_000L, transDurMs * 1000L)
        if (motionFxIdx == 6 || motionFxIdx == 7 || keyframeMode > 0 || stabilizeOn || transIntro in listOf(2, 3, 6) || transOutro in listOf(2, 3, 6)) {
            fx.add(object : MatrixTransformation {
                override fun getMatrix(presentationTimeUs: Long): Matrix {
                    val m = Matrix()
                    var sx = 1f; var sy = 1f; var tx = 0f; var ty = 0f
                    val prog = (presentationTimeUs.toFloat() / clipDurUs).coerceIn(0f, 1f)
                    if (stabilizeOn) { sx *= 1.06f; sy *= 1.06f }
                    when (keyframeMode) {
                        1 -> { val z = 1.0f + prog * 0.28f; sx *= z; sy *= z }
                        2 -> { val z = 1.28f - prog * 0.28f; sx *= z; sy *= z }
                        3 -> { sx *= 1.18f; sy *= 1.18f; tx += (prog - 0.5f) * 0.22f }
                        4 -> { sx *= 1.18f; sy *= 1.18f; tx += (0.5f - prog) * 0.22f }
                        5 -> { sx *= 1.18f; sy *= 1.18f; ty += (0.5f - prog) * 0.22f }
                        6 -> { sx *= 1.18f; sy *= 1.18f; ty += (prog - 0.5f) * 0.22f }
                    }
                    if (motionFxIdx == 6) {
                        val z = 1f + prog * 0.22f; sx *= z; sy *= z
                    } else if (motionFxIdx == 7) {
                        tx += (sin(presentationTimeUs / 85_000.0) * 0.035).toFloat()
                        ty += (sin(presentationTimeUs / 110_000.0 + 1.2) * 0.035).toFloat()
                    }
                    if (presentationTimeUs < tdUs) {
                        val t = 1f - (presentationTimeUs.toFloat() / tdUs).coerceIn(0f, 1f)
                        if (transIntro == 2) tx += t * 1.4f
                        else if (transIntro == 3) { val z = 1f + t * 0.65f; sx *= z; sy *= z }
                        else if (transIntro == 6) { val e = t * t; tx -= e * 1.8f; sx *= 1f + e * 0.25f }
                    }
                    val remUs = clipDurUs - presentationTimeUs
                    if (remUs in 0 until tdUs) {
                        val t = 1f - (remUs.toFloat() / tdUs).coerceIn(0f, 1f)
                        if (transOutro == 2) ty -= t * 1.4f
                        else if (transOutro == 3) { val z = 1f + t * 0.65f; sx *= z; sy *= z }
                        else if (transOutro == 6) { val e = t * t; tx += e * 1.8f; sx *= 1f + e * 0.25f }
                    }
                    m.postScale(sx, sy)
                    m.postTranslate(tx, ty)
                    return m
                }
            })
        }

        if (includeOverlayAndAspect) {
            when (aspectMode) {
                1 -> fx.add(Presentation.createForAspectRatio(16f / 9f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
                2 -> fx.add(Presentation.createForAspectRatio(9f / 16f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
                3 -> fx.add(Presentation.createForAspectRatio(1f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
                4 -> fx.add(Presentation.createForAspectRatio(4f / 5f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
                5 -> fx.add(Presentation.createForAspectRatio(21f / 9f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
            }
            if (exportTargetHeight > 0) fx.add(Presentation.createForHeight(exportTargetHeight))

        } else if (fx.isEmpty()) {
            // Keep PreviewingVideoGraph active from initialization so future taps apply instantly
            fx.add(RgbAdjustment.Builder().build())
        }
        return fx
    }

    private fun applyLivePreview() {
        val p = player ?: return
        p.volume = if (muted) 0f else origVolume.coerceIn(0f, 1f)
        if (speedRamp == 0) {
            lastLiveSpeedApplied = speed
            runCatching { p.playbackParameters = PlaybackParameters(speed) }
        }
        runCatching {
            p.setVideoEffects(buildVideoEffects(includeOverlayAndAspect = false))
            if (!p.isPlaying) {
                // Trigger frame re-render immediately when user edits sliders while paused
                p.seekTo(p.currentPosition)
            }
        }
        stageOverlay.invalidate()
        updateTrimLabel(p.currentPosition)
    }

    private fun selectTab(idx: Int) {
        activeTab = idx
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
        renderToolPanel()
    }

    private fun renderToolPanel() {
        panel.removeAllViews()
        val t = Th.cur
        when (activeTab) {
            // ---------- 0: Trim & Precision Split ----------
            0 -> {
                val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun b(ic: String, lbl: String, col: Int = t.bg, tc: Int = t.text, fn: () -> Unit) = r.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, col, 10)
                    setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
                    addView(Icons.IconView(context, ic, tc), LinearLayout.LayoutParams(U.dp(context, 15), U.dp(context, 15)).apply { rightMargin = U.dp(context, 5) })
                    addView(U.text(context, lbl, 11.5f, tc).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                b("scissors", "Set Start", t.accent, Color.WHITE) {
                    val cur = player?.currentPosition ?: 0L
                    if (cur < trimEndMs - 400L) { trimStartMs = cur; trimBar.startMs = cur; updateTrimLabel(cur) }
                }
                b("scissors", "Set End") {
                    val cur = player?.currentPosition ?: durationMs
                    if (cur > trimStartMs + 400L) { trimEndMs = cur; trimBar.endMs = cur; updateTrimLabel(cur) }
                }
                b("play", "Play Clip", 0xFF00897B.toInt(), Color.WHITE) {
                    player?.let { it.seekTo(trimStartMs); it.play() }
                }
                b("back10", "-5s") { player?.let { it.seekTo(max(0L, it.currentPosition - 5000L)) } }
                b("prev", "-0.2s") { player?.let { it.seekTo(max(0L, it.currentPosition - 200L)) } }
                b("next", "+0.2s") { player?.let { it.seekTo(min(durationMs, it.currentPosition + 200L)) } }
                b("fwd10", "+5s") { player?.let { it.seekTo(min(durationMs, it.currentPosition + 5000L)) } }
                b("refresh", "Full Clip") {
                    trimStartMs = 0L; trimEndMs = durationMs; trimBar.startMs = 0L; trimBar.endMs = durationMs; updateTrimLabel(player?.currentPosition ?: 0L)
                }
                panel.addView(hScroll("vid_trim", r))
            }

            // ---------- 1: 28 Color Looks + Look Strength ----------
            1 -> {
                val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                top.addView(U.eyebrow(this, "28 Color Looks · ${COLOR_LOOKS.getOrNull(colorFilterIdx)?.first ?: "Original"}", t.sub).apply {
                    textSize = 10f
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (colorFilterIdx > 0) {
                    top.addView(U.text(this, "${(colorStrength * 100).toInt()}%", 11f, t.accent).apply { typeface = Fonts.face(Typeface.BOLD) })
                }
                panel.addView(top, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })

                val colorRow = LinearLayout(this)
                COLOR_LOOKS.forEachIndexed { idx, (name, cols) ->
                    val on = colorFilterIdx == idx
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        background = U.round(context, if (on) t.accent else t.bg, 11)
                        setPadding(U.dp(context, 4), U.dp(context, 4), U.dp(context, 4), U.dp(context, 5))
                        addView(FrameLayout(context).apply {
                            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(cols.first, cols.second)).apply { cornerRadius = U.dp(context, 8).toFloat() }
                            addView(Icons.IconView(context, if (idx == 0) "film" else "fx", Color.WHITE), FrameLayout.LayoutParams(U.dp(context, 18), U.dp(context, 18), Gravity.CENTER))
                        }, LinearLayout.LayoutParams(U.dp(context, 58), U.dp(context, 40)))
                        addView(U.text(context, name, 9.5f, if (on) Color.WHITE else t.text).apply {
                            typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL); maxLines = 1
                            setPadding(0, U.dp(context, 3), 0, 0)
                        })
                        setOnClickListener { colorFilterIdx = idx; applyLivePreview(); renderToolPanel() }
                    }
                    colorRow.addView(card, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                }
                panel.addView(hScroll("vid_looks", colorRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })

                if (colorFilterIdx > 0) {
                    panel.addView(slider("Look Strength %", 0, 100, (colorStrength * 100).toInt()) { v, _ ->
                        colorStrength = v / 100f; applyLivePreview()
                    })
                }
            }

            // ---------- 2: 16 Motion & Lens FX + Live Beat-Sync BPM ----------
            2 -> {
                panel.addView(U.eyebrow(this, "16 Motion & Lens Overlays", t.sub).apply { textSize = 10f; setPadding(0, 0, 0, U.dp(context, 5)) })
                val fxRow = LinearLayout(this)
                MOTION_FX.forEachIndexed { idx, (name, ic, col) ->
                    val on = motionFxIdx == idx
                    val safeIc = if (Icons.paths.containsKey(ic)) ic else "fx"
                    val card = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        background = U.round(context, if (on) col else t.bg, 10)
                        setPadding(U.dp(context, 9), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                        addView(Icons.IconView(context, safeIc, if (on) Color.WHITE else col), LinearLayout.LayoutParams(U.dp(context, 15), U.dp(context, 15)).apply { rightMargin = U.dp(context, 5) })
                        addView(U.text(context, name, 11f, if (on) Color.WHITE else t.text).apply { typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL) })
                        setOnClickListener { motionFxIdx = idx; applyLivePreview(); renderToolPanel() }
                    }
                    fxRow.addView(card, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                }
                panel.addView(hScroll("vid_mfx", fxRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 6) })

                val bpmRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                bpmRow.addView(U.text(this, "Beat-Sync:", 11f, t.sub).apply { typeface = Fonts.face(Typeface.BOLD) }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                listOf(0 to "Off", 90 to "90 BPM", 110 to "110", 120 to "120", 128 to "128", 140 to "140").forEach { (bpm, lbl) ->
                    val on = beatBpm == bpm
                    bpmRow.addView(U.text(this, lbl, 10.5f, if (on) Color.WHITE else t.text).apply {
                        typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
                        background = U.round(context, if (on) t.accent else t.bg, 9)
                        setPadding(U.dp(context, 9), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                        setOnClickListener { beatBpm = bpm; stageOverlay.invalidate(); renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                }
                panel.addView(hScroll("vid_bpm", bpmRow))
            }

            // ---------- 3: 8-Channel Live Video Adjust ----------
            3 -> {
                data class VAdj(val key: String, val icon: String, val lbl: String, val min: Int, val max: Int, val cur: Int, val fn: (Int) -> Unit)
                val list = listOf(
                    VAdj("bright", "brightness", "Bright", -60, 60, (adjBright * 100).toInt()) { adjBright = it / 100f },
                    VAdj("contrast", "sliders", "Contrast", -60, 60, (adjContrast * 100).toInt()) { adjContrast = it / 100f },
                    VAdj("sat", "sparkle", "Saturate", -100, 100, adjSat.toInt()) { adjSat = it.toFloat() },
                    VAdj("hue", "fx", "Hue", -180, 180, adjHue.toInt()) { adjHue = it.toFloat() },
                    VAdj("warmth", "brightness", "Warmth", -100, 100, (adjWarmth * 100).toInt()) { adjWarmth = it / 100f },
                    VAdj("expose", "wand", "Expose", -60, 60, (adjExposure * 100).toInt()) { adjExposure = it / 100f },
                    VAdj("blur", "backdrop", "Blur", 0, 100, (adjBlur * 10).toInt()) { adjBlur = it / 10f },
                    VAdj("vig", "frame", "Vignette", 0, 100, (adjVignette * 100).toInt()) { adjVignette = it / 100f }
                )
                val active = list.firstOrNull { it.key == activeAdjKey } ?: list.first()
                val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                top.addView(U.text(this, active.lbl, 11.5f, t.accent).apply { typeface = Fonts.face(Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(U.text(this, "Reset Tone", 11f, t.text).apply {
                    background = U.round(context, t.bg, 9); setPadding(U.dp(context, 9), U.dp(context, 4), U.dp(context, 9), U.dp(context, 4))
                    setOnClickListener {
                        adjBright = 0f; adjContrast = 0f; adjSat = 0f; adjHue = 0f
                        adjWarmth = 0f; adjExposure = 0f; adjBlur = 0f; adjVignette = 0f
                        applyLivePreview(); renderToolPanel()
                    }
                })
                panel.addView(top)
                panel.addView(slider(active.lbl, active.min, active.max, active.cur) { v, _ -> active.fn(v); applyLivePreview() })

                val rail = LinearLayout(this)
                list.forEach { a ->
                    val on = a.key == activeAdjKey
                    val safeIc = if (Icons.paths.containsKey(a.icon)) a.icon else "sliders"
                    rail.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                        background = U.round(context, if (on) t.accent else t.bg, 10)
                        setPadding(U.dp(context, 8), U.dp(context, 6), U.dp(context, 8), U.dp(context, 6))
                        addView(Icons.IconView(context, safeIc, if (on) Color.WHITE else t.text), LinearLayout.LayoutParams(U.dp(context, 17), U.dp(context, 17)))
                        addView(U.text(context, a.lbl, 9.5f, if (on) Color.WHITE else t.text).apply { setPadding(0, U.dp(context, 3), 0, 0) })
                        setOnClickListener { activeAdjKey = a.key; renderToolPanel() }
                    }, LinearLayout.LayoutParams(U.dp(context, 60), -2).apply { rightMargin = U.dp(context, 5) })
                }
                panel.addView(hScroll("vid_adj_rail", rail))
            }

            // ---------- 4: Transitions Studio (Intro, Clip Join, Outro + Live Preview Buttons) ----------
            4 -> {
                fun transRow(lbl: String, selected: Int, onPick: (Int) -> Unit) {
                    val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                    r.addView(U.text(this, lbl, 11f, t.sub).apply { typeface = Fonts.face(Typeface.BOLD) }, LinearLayout.LayoutParams(U.dp(this, 48), -2))
                    TRANSITIONS.forEachIndexed { idx, name ->
                        val on = selected == idx
                        r.addView(U.text(this, name, 11f, if (on) Color.WHITE else t.text).apply {
                            background = U.round(context, if (on) t.accent else t.bg, 9)
                            setPadding(U.dp(context, 10), U.dp(context, 5), U.dp(context, 10), U.dp(context, 5))
                            setOnClickListener { onPick(idx); applyLivePreview(); renderToolPanel() }
                        }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                    }
                    panel.addView(hScroll("vid_tr_$lbl", r), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })
                }
                transRow("Intro", transIntro) { transIntro = it }
                transRow("Join", transJoin) { transJoin = it }
                transRow("Outro", transOutro) { transOutro = it }
                val durRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                durRow.addView(slider("Duration", 250, 2000, transDurMs.toInt()) { v, _ -> transDurMs = v.toLong(); stageOverlay.invalidate() }, LinearLayout.LayoutParams(0, -2, 1f))
                durRow.addView(U.text(this, "Preview In", 10f, Color.WHITE).apply {
                    background = U.round(context, 0xFF00897B.toInt(), 8); setPadding(U.dp(context, 8), U.dp(context, 4), U.dp(context, 8), U.dp(context, 4))
                    setOnClickListener { player?.let { it.seekTo(trimStartMs); it.play() } }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 4) })
                durRow.addView(U.text(this, "Out", 10f, Color.WHITE).apply {
                    background = U.round(context, 0xFF5C6BC0.toInt(), 8); setPadding(U.dp(context, 8), U.dp(context, 4), U.dp(context, 8), U.dp(context, 4))
                    setOnClickListener { player?.let { it.seekTo(max(trimStartMs, trimEndMs - transDurMs - 300L)); it.play() } }
                })
                panel.addView(durRow)
            }

            // ---------- 5: Timed Subtitles & Captions Studio ----------
            5 -> {
                val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun sbtn(ic: String, lbl: String, col: Int = t.bg, tc: Int = t.text, fn: () -> Unit) = actions.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, col, 10)
                    setPadding(U.dp(context, 9), U.dp(context, 6), U.dp(context, 9), U.dp(context, 6))
                    addView(Icons.IconView(context, ic, tc), LinearLayout.LayoutParams(U.dp(context, 14), U.dp(context, 14)).apply { rightMargin = U.dp(context, 4) })
                    addView(U.text(context, lbl, 11f, tc).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })

                sbtn("plus", "+ Cue", t.accent, Color.WHITE) { addOrEditCueDialog(-1) }
                sbtn("wand", "Auto Script") { autoScriptCuesDialog() }
                sbtn("font", SUB_FONT_NAMES[subFontIdx]) { subFontIdx = (subFontIdx + 1) % SUB_FONT_NAMES.size; stageOverlay.invalidate(); renderToolPanel() }
                sbtn("sparkle", SUB_STYLE_NAMES[subStyleIdx]) { subStyleIdx = (subStyleIdx + 1) % SUB_STYLE_NAMES.size; stageOverlay.invalidate(); renderToolPanel() }
                sbtn("fit", listOf("Bot", "Mid", "Top")[subPosY]) { subPosY = (subPosY + 1) % 3; stageOverlay.invalidate(); renderToolPanel() }
                sbtn("folder", "Import .SRT") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 305) }
                if (subtitles.isNotEmpty()) sbtn("save", "Save .SRT") { exportSrtFile() }
                panel.addView(hScroll("vid_sub_actions", actions), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 6) })

                val cueRow = LinearLayout(this)
                if (subtitles.isEmpty()) {
                    cueRow.addView(U.text(this, "No subtitles yet — tap + Cue at playhead, Auto Script, or Import .SRT", 11f, t.sub))
                } else {
                    subtitles.forEachIndexed { idx, cue ->
                        cueRow.addView(LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL; background = U.round(context, t.bg, 10)
                            setPadding(U.dp(context, 9), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                            addView(U.text(context, "${U.time(cue.startMs)}-${U.time(cue.endMs)}", 9.5f, t.accent).apply { typeface = Fonts.face(Typeface.BOLD) })
                            addView(U.text(context, cue.text, 11f, t.text).apply { maxLines = 1 })
                            setOnClickListener { player?.seekTo(trimStartMs + cue.startMs); addOrEditCueDialog(idx) }
                        }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                    }
                }
                panel.addView(hScroll("vid_sub_cues", cueRow))
                panel.addView(slider("Caption Size %", 60, 180, (subSizeScale * 100).toInt()) { v, _ -> subSizeScale = v / 100f; stageOverlay.invalidate() })
            }

            // ---------- 6: Title, Font & Badge Overlay ----------
            6 -> {
                val r1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun tb(ic: String, lbl: String, col: Int = t.bg, tc: Int = t.text, fn: () -> Unit) = r1.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, col, 10)
                    setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                    addView(Icons.IconView(context, ic, tc), LinearLayout.LayoutParams(U.dp(context, 14), U.dp(context, 14)).apply { rightMargin = U.dp(context, 5) })
                    addView(U.text(context, lbl, 11f, tc).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })

                tb("edit", if (titleText.isEmpty()) "Add Title" else "Edit: ${titleText.take(10)}", t.accent, Color.WHITE) { editTitleDialog() }
                tb("font", "Font: ${SUB_FONT_NAMES[titleFontIdx]}") { titleFontIdx = (titleFontIdx + 1) % SUB_FONT_NAMES.size; stageOverlay.invalidate(); renderToolPanel() }
                tb("sparkle", "Style: ${PhotoEditorCanvas.STYLE_NAMES[titleStyleIdx]}") { titleStyleIdx = (titleStyleIdx + 1) % PhotoEditorCanvas.STYLE_NAMES.size; stageOverlay.invalidate(); renderToolPanel() }
                tb("transition", "Anim: ${listOf("Static", "Fade", "Slide", "Pop")[titleAnim]}") { titleAnim = (titleAnim + 1) % 4; stageOverlay.invalidate(); renderToolPanel() }
                tb("grid", "Pos: ${listOf("TL", "TC", "TR", "ML", "Mid", "MR", "BL", "BC", "BR")[titleGridPos]}") { titleGridPos = (titleGridPos + 1) % 9; stageOverlay.invalidate(); renderToolPanel() }
                panel.addView(hScroll("vid_title", r1), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 5) })
                panel.addView(slider("Title Size %", 50, 200, (titleScale * 100).toInt()) { v, _ -> titleScale = v / 100f; stageOverlay.invalidate() })
            }

            // ---------- 7: Motion, Speed Ramps, Keyframes & Stabilizer ----------
            7 -> {
                val r1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f, 3.0f).forEach { sp ->
                    val on = speedRamp == 0 && abs(speed - sp) < 0.05f
                    r1.addView(U.text(this, "${sp}x", 11.5f, if (on) Color.WHITE else t.text).apply {
                        typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
                        background = U.round(context, if (on) t.accent else t.bg, 9)
                        setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                        setOnClickListener { speedRamp = 0; speed = sp; applyLivePreview(); renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                }
                listOf("Slow→Fast" to 1, "Fast→Slow" to 2, "Pulse" to 3, "Hero Ramp" to 4, "Bullet Time" to 5).forEach { (lbl, mode) ->
                    val on = speedRamp == mode
                    r1.addView(U.text(this, lbl, 11f, if (on) Color.WHITE else t.text).apply {
                        background = U.round(context, if (on) 0xFF7C4DFF.toInt() else t.bg, 9)
                        setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                        setOnClickListener { speedRamp = mode; applyLivePreview(); renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                }
                panel.addView(hScroll("vid_speed", r1), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 6) })

                val r2 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                val kfNames = listOf("KF Off", "Zoom In", "Zoom Out", "Pan L→R", "Pan R→L", "Tilt Up", "Tilt Dn")
                kfNames.forEachIndexed { idx, nm ->
                    val on = keyframeMode == idx
                    r2.addView(U.text(this, nm, 11f, if (on) Color.WHITE else t.text).apply {
                        background = U.round(context, if (on) t.accent else t.bg, 9)
                        setPadding(U.dp(context, 9), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
                        setOnClickListener { keyframeMode = idx; applyLivePreview(); renderToolPanel() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })
                }
                r2.addView(U.text(this, if (stabilizeOn) "Stabilize ON" else "Stabilize", 11f, if (stabilizeOn) Color.WHITE else t.text).apply {
                    background = U.round(context, if (stabilizeOn) 0xFF00897B.toInt() else t.bg, 9)
                    setPadding(U.dp(context, 10), U.dp(context, 5), U.dp(context, 10), U.dp(context, 5))
                    setOnClickListener { stabilizeOn = !stabilizeOn; applyLivePreview(); renderToolPanel() }
                })
                panel.addView(hScroll("vid_kf", r2))
            }

            // ---------- 8: Canvas Aspect, Rotate/Flip & PiP Logo Overlay ----------
            8 -> {
                val r1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun cb(lbl: String, on: Boolean = false, col: Int = t.accent, fn: () -> Unit) = r1.addView(U.text(this, lbl, 11f, if (on) Color.WHITE else t.text).apply {
                    typeface = Fonts.face(if (on) Typeface.BOLD else Typeface.NORMAL)
                    background = U.round(context, if (on) col else t.bg, 9)
                    setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 5) })

                listOf("Orig" to 0, "16:9" to 1, "9:16" to 2, "1:1" to 3, "4:5" to 4, "21:9" to 5).forEach { (nm, m) ->
                    cb(nm, aspectMode == m) { aspectMode = m; stageOverlay.invalidate(); renderToolPanel() }
                }
                cb("Rot 90\u00b0") { rotDeg = (rotDeg + 90) % 360; applyLivePreview() }
                cb("Flip H", flipH) { flipH = !flipH; applyLivePreview(); renderToolPanel() }
                cb("Flip V", flipV) { flipV = !flipV; applyLivePreview(); renderToolPanel() }
                panel.addView(hScroll("vid_aspect", r1), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 6) })

                val r2 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                cb("+ PiP Logo", pipLogoBmp != null, 0xFF7C4DFF.toInt()) {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 306)
                }
                if (pipLogoBmp != null) {
                    cb("Corner: ${listOf("TL", "TR", "BL", "BR")[pipLogoCorner]}") {
                        pipLogoCorner = (pipLogoCorner + 1) % 4; stageOverlay.invalidate(); renderToolPanel()
                    }
                    cb("Size") {
                        pipLogoScale = when { pipLogoScale < 0.18f -> 0.24f; pipLogoScale < 0.28f -> 0.34f; else -> 0.14f }
                        stageOverlay.invalidate(); renderToolPanel()
                    }
                    cb("Remove Logo", true, 0xFFEF5350.toInt()) {
                        pipLogoBmp = null; stageOverlay.invalidate(); renderToolPanel()
                    }
                }
                cb("Grab HD PNG", false) { captureCurrentFramePng() }
                cb("8-Frame Burst", false) { exportFrameBurst() }
                panel.addView(hScroll("vid_pip", r2))
            }

            // ---------- 9: Audio Mix, Volume, Append Merge & Extract ----------
            9 -> {
                val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun ab(ic: String, lbl: String, col: Int = t.bg, tc: Int = t.text, fn: () -> Unit) = r.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = U.round(context, col, 10)
                    setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
                    addView(Icons.IconView(context, ic, tc), LinearLayout.LayoutParams(U.dp(context, 15), U.dp(context, 15)).apply { rightMargin = U.dp(context, 5) })
                    addView(U.text(context, lbl, 11f, tc).apply { typeface = Fonts.face(Typeface.BOLD) })
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })

                ab(if (muted) "mute" else "volume", if (muted) "Muted" else "Audio On", if (muted) 0xFFEF5350.toInt() else t.bg, if (muted) Color.WHITE else t.text) {
                    muted = !muted; applyLivePreview(); renderToolPanel()
                }
                ab("music", if (bgAudioName.isEmpty()) "Add Music" else "Track: ${bgAudioName.take(10)}", t.accent, Color.WHITE) { pickAudioTrack() }
                if (bgAudioPath != null) {
                    ab("sliders", if (audioReplace) "Replace Audio" else "Mix Both") { audioReplace = !audioReplace; renderToolPanel() }
                }
                ab("plus", if (mergeClipName.isEmpty()) "Merge Clip" else "Join: ${mergeClipName.take(10)}") { pickMergeClip() }
                ab("download", "Extract M4A") { exportAudioOnly() }
                ab("image", "Grab Frame") { grabFrame() }
                panel.addView(hScroll("vid_audio", r), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 4) })
                if (!muted) {
                    panel.addView(slider("Volume %", 0, 100, (origVolume * 100).toInt()) { v, _ ->
                        origVolume = v / 100f; player?.volume = origVolume
                    })
                }
            }

            10 -> {
                val sceneName = LocationSceneRenderer.LOCATIONS.getOrNull(videoLocationIdx)?.name ?: "London Dusk"
                panel.addView(U.text(this, "Background replacement · $sceneName", 13f, t.text).apply {
                    typeface = Fonts.face(Typeface.BOLD)
                    setPadding(0, 0, 0, U.dp(context, 6))
                })
                val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                fun action(label: String, color: Int = t.accent, onClick: () -> Unit) {
                    actions.addView(U.text(this, label, 11f, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        typeface = Fonts.face(Typeface.BOLD)
                        background = U.round(context, color, 9)
                        setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
                        setOnClickListener { onClick() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(context, 6) })
                }
                action("Choose Location") {
                    val choices = LocationSceneRenderer.LOCATIONS.drop(2).map { it.name }.toTypedArray()
                    AlertDialog.Builder(this@VideoEditorActivity)
                        .setTitle("Video Background Location")
                        .setItems(choices) { _, index ->
                            videoLocationIdx = index + 2
                            if (videoLocationIdx == LocationSceneRenderer.LOCATIONS.lastIndex && videoCustomBg == null) {
                                pickVideoCustomBackground()
                            } else {
                                renderToolPanel()
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                action("Choose Photo BG", 0xFFEF5350.toInt()) { pickVideoCustomBackground() }
                action("Replace in Full Clip", 0xFF00897B.toInt()) { exportVideoWithLocation() }
                panel.addView(hScroll("vid_location_actions", actions))
                panel.addView(U.text(
                    this,
                    "Exports the selected trimmed clip at 720p/15 fps with original audio. AI segmentation is person-focused; processing can take several minutes. Existing Looks/FX are not included in this export.",
                    10.5f,
                    t.sub
                ).apply { setPadding(0, U.dp(context, 6), 0, 0) })
            }
        }
    }

    private fun slider(label: String, minVal: Int, maxVal: Int, cur: Int, onChange: (Int, Boolean) -> Unit): View {
        val t = Th.cur
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(U.text(this, label, 11f, t.sub), LinearLayout.LayoutParams(U.dp(this, 98), -2))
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
        row.addView(valTv, LinearLayout.LayoutParams(U.dp(this, 40), -2))
        return row
    }

    // ---------- Dialogs for Title, Subtitle Cue, Auto Script & SRT ----------
    private fun editTitleDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 18), U.dp(context, 10), U.dp(context, 18), 0) }
        val et = EditText(this).apply { setText(titleText); hint = "Title or Watermark text" }
        box.addView(et)
        val cRow = LinearLayout(this).apply { setPadding(0, U.dp(context, 10), 0, 0) }
        intArrayOf(Color.WHITE, Color.BLACK, 0xFFFF5A1F.toInt(), 0xFFFFCA28.toInt(), 0xFF66BB6A.toInt(), 0xFF29B6F6.toInt(), 0xFFEC407A.toInt()).forEach { col ->
            cRow.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col); setStroke(U.dp(context, 2), if (titleColor == col) Th.cur.accent else 0x55888888) }
                setOnClickListener { titleColor = col; stageOverlay.invalidate() }
            }, LinearLayout.LayoutParams(U.dp(context, 28), U.dp(context, 28)).apply { rightMargin = U.dp(context, 8) })
        }
        box.addView(cRow)
        AlertDialog.Builder(this).setTitle("Title & Badge Text").setView(box)
            .setPositiveButton("Apply") { _, _ -> titleText = et.text.toString().trim(); stageOverlay.invalidate(); renderToolPanel() }
            .setNeutralButton("Clear") { _, _ -> titleText = ""; stageOverlay.invalidate(); renderToolPanel() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun addOrEditCueDialog(editIdx: Int) {
        val curRel = ((player?.currentPosition ?: trimStartMs) - trimStartMs).coerceAtLeast(0L)
        val existing = subtitles.getOrNull(editIdx)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 18), U.dp(context, 8), U.dp(context, 18), 0) }
        val etText = EditText(this).apply { setText(existing?.text ?: ""); hint = "Subtitle caption text" }
        val etStart = EditText(this).apply {
            setText(String.format(Locale.US, "%.1f", (existing?.startMs ?: curRel) / 1000.0))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; hint = "Start seconds"
        }
        val etEnd = EditText(this).apply {
            val defEnd = existing?.endMs ?: min(trimEndMs - trimStartMs, curRel + 3000L)
            setText(String.format(Locale.US, "%.1f", defEnd / 1000.0))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; hint = "End seconds"
        }
        box.addView(etText)
        box.addView(U.text(this, "Start & End (seconds from clip start)", 11f, Th.cur.sub))
        val row = LinearLayout(this)
        row.addView(etStart, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(etEnd, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)

        val dlg = AlertDialog.Builder(this).setTitle(if (editIdx >= 0) "Edit Subtitle Cue" else "Add Subtitle Cue").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val txt = etText.text.toString().trim()
                if (txt.isEmpty()) return@setPositiveButton
                val sMs = ((etStart.text.toString().toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(0L)
                val eMs = ((etEnd.text.toString().toDoubleOrNull() ?: 3.0) * 1000).toLong().coerceAtLeast(sMs + 300L)
                if (editIdx >= 0) subtitles[editIdx].apply { startMs = sMs; endMs = eMs; text = txt }
                else subtitles.add(SubtitleCue(sMs, eMs, txt))
                subtitles.sortBy { it.startMs }
                stageOverlay.invalidate(); renderToolPanel()
            }
            .setNegativeButton("Cancel", null)
        if (editIdx >= 0) dlg.setNeutralButton("Delete") { _, _ -> subtitles.removeAt(editIdx); stageOverlay.invalidate(); renderToolPanel() }
        dlg.show()
    }

    private fun autoScriptCuesDialog() {
        val et = EditText(this).apply {
            hint = "Paste lines or sentences (each line/sentence becomes a timed subtitle)"
            minLines = 3
        }
        AlertDialog.Builder(this).setTitle("Auto-Split Script Into Timed Cues")
            .setView(LinearLayout(this).apply { setPadding(U.dp(context, 18), U.dp(context, 8), U.dp(context, 18), 0); addView(et) })
            .setPositiveButton("Generate Cues") { _, _ ->
                val raw = et.text.toString().trim()
                if (raw.isEmpty()) return@setPositiveButton
                val parts = raw.split(Regex("\\n|(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.isEmpty()) return@setPositiveButton
                subtitles.clear()
                val total = max(1500L, trimEndMs - trimStartMs)
                val slice = total / parts.size
                parts.forEachIndexed { i, line ->
                    subtitles.add(SubtitleCue(i * slice, min(total, (i + 1) * slice - 80L), line))
                }
                stageOverlay.invalidate(); renderToolPanel()
                toast("Generated ${parts.size} timed subtitle cue(s)")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun parseSrt(raw: String): List<SubtitleCue> {
        val out = ArrayList<SubtitleCue>()
        val blocks = raw.replace("\r", "").split(Regex("\\n\\n+"))
        val re = Regex("(\\d+):(\\d+):(\\d+)[,.](\\d+)\\s*-->\\s*(\\d+):(\\d+):(\\d+)[,.](\\d+)")
        for (b in blocks) {
            val lines = b.lines().filter { it.isNotBlank() }
            if (lines.size < 2) continue
            val mLineIdx = lines.indexOfFirst { re.containsMatchIn(it) }
            if (mLineIdx < 0) continue
            val m = re.find(lines[mLineIdx]) ?: continue
            val g = m.groupValues
            fun toMs(off: Int) = (g[off].toLong() * 3600 + g[off + 1].toLong() * 60 + g[off + 2].toLong()) * 1000L + g[off + 3].padEnd(3, '0').take(3).toLong()
            val text = lines.drop(mLineIdx + 1).joinToString("\n").trim()
            if (text.isNotEmpty()) out.add(SubtitleCue(toMs(1), toMs(5), text))
        }
        return out
    }

    private fun exportSrtFile() {
        val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "MWeditor").apply { mkdirs() }
        val file = FileOps.unique(outDir, File(path).nameWithoutExtension + "_subtitles.srt")
        fun fmt(ms: Long): String {
            val h = ms / 3_600_000; val m = (ms % 3_600_000) / 60_000; val s = (ms % 60_000) / 1000; val rem = ms % 1000
            return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, rem)
        }
        val sb = StringBuilder()
        subtitles.forEachIndexed { idx, c ->
            sb.append(idx + 1).append('\n')
            sb.append(fmt(c.startMs)).append(" --> ").append(fmt(c.endMs)).append('\n')
            sb.append(c.text).append("\n\n")
        }
        file.writeText(sb.toString())
        MediaScannerConnection.scanFile(this, arrayOf(file.path), null, null)
        toast("Saved SRT: Documents/MWeditor/${file.name}")
    }

    // ---------- Media Pickers & Audio / Merge ----------
    private fun pickAudioTrack() {
        val sd = Environment.getExternalStorageDirectory().path
        Thread {
            val files = Scan.get(sd, 2).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(25)
            runOnUiThread {
                val opts = arrayOf("Browse Device Audio Picker", "Pick From Indexed Music (${files.size})")
                AlertDialog.Builder(this).setTitle("Background Audio Track").setItems(opts) { _, w ->
                    if (w == 0 || files.isEmpty()) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), 301)
                    else AlertDialog.Builder(this).setTitle("Select Track").setItems(files.map { it.name }.toTypedArray()) { _, i ->
                        bgAudioPath = files[i].path; bgAudioName = files[i].name; renderToolPanel()
                    }.show()
                }.setNeutralButton("Clear") { _, _ -> bgAudioPath = null; bgAudioName = ""; renderToolPanel() }.show()
            }
        }.start()
    }

    private fun pickMergeClip() {
        val sd = Environment.getExternalStorageDirectory().path
        Thread {
            val files = Scan.get(sd, 3).filter { it.isFile && it.path != path }.sortedByDescending { it.lastModified() }.take(25)
            runOnUiThread {
                val opts = arrayOf("Browse Device Video Picker", "Pick From Indexed Videos (${files.size})")
                AlertDialog.Builder(this).setTitle("Append Video Clip").setItems(opts) { _, w ->
                    if (w == 0 || files.isEmpty()) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 302)
                    else AlertDialog.Builder(this).setTitle("Select Clip").setItems(files.map { it.name }.toTypedArray()) { _, i ->
                        mergeClipPath = files[i].path; mergeClipName = files[i].name; renderToolPanel()
                    }.show()
                }.setNeutralButton("Remove Join") { _, _ -> mergeClipPath = null; mergeClipName = ""; renderToolPanel() }.show()
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            if (req == 305) {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val cues = parseSrt(raw)
                runOnUiThread {
                    if (cues.isEmpty()) toast("Could not parse .SRT cues")
                    else { subtitles.clear(); subtitles.addAll(cues); stageOverlay.invalidate(); renderToolPanel(); toast("Loaded ${cues.size} subtitles") }
                }
                return@Thread
            }
            if (req == 306) {
                val bm = runCatching { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
                runOnUiThread {
                    if (bm == null) toast("Could not load overlay image")
                    else { pipLogoBmp = bm; stageOverlay.invalidate(); renderToolPanel(); toast("PiP logo overlay added!") }
                }
                return@Thread
            }
            if (req == 307) {
                val bm = runCatching { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
                runOnUiThread {
                    if (bm == null) toast("Could not load background photo")
                    else {
                        videoCustomBg?.recycle()
                        videoCustomBg = bm
                        videoLocationIdx = LocationSceneRenderer.LOCATIONS.lastIndex
                        renderToolPanel()
                        toast("Custom video background selected")
                    }
                }
                return@Thread
            }
            var name = "media_${System.currentTimeMillis()}"
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
            val outDir = File(cacheDir, "mweditor_in").apply { mkdirs() }
            val out = File(outDir, name.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
            contentResolver.openInputStream(uri)?.use { i -> FileOutputStream(out).use { o -> i.copyTo(o) } }
            runOnUiThread {
                if (req == 301) { bgAudioPath = out.path; bgAudioName = out.name }
                else if (req == 302) { mergeClipPath = out.path; mergeClipName = out.name }
                renderToolPanel()
            }
        }.start()
    }

    private fun grabFrame() {
        val posUs = (player?.currentPosition ?: trimStartMs) * 1000L
        toast("Capturing frame\u2026")
        Thread {
            val r = MediaMetadataRetriever()
            val bm = try { r.setDataSource(path); r.getFrameAtTime(posUs, MediaMetadataRetriever.OPTION_CLOSEST) } catch (_: Exception) { null }
            finally { runCatching { r.release() } }
            if (bm == null) { runOnUiThread { toast("Frame capture failed") }; return@Thread }
            val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor").apply { mkdirs() }
            val out = FileOps.unique(outDir, "${File(path).nameWithoutExtension}_frame.jpg")
            FileOutputStream(out).use { bm.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bm.recycle()
            MediaScannerConnection.scanFile(this, arrayOf(out.path), null, null); Scan.invalidate()
            runOnUiThread { toast("Saved to Pictures/MWeditor/${out.name}") }
        }.start()
    }

    private fun resetAll() {
        trimStartMs = 0L; trimEndMs = durationMs; trimBar.startMs = 0L; trimBar.endMs = durationMs
        colorFilterIdx = 0; colorStrength = 1.0f; motionFxIdx = 0
        adjBright = 0f; adjContrast = 0f; adjSat = 0f; adjHue = 0f; adjWarmth = 0f; adjExposure = 0f; adjBlur = 0f; adjVignette = 0f
        transIntro = 1; transJoin = 1; transOutro = 1; transDurMs = 700L
        subtitles.clear(); titleText = ""; speed = 1f; speedRamp = 0; keyframeMode = 0; stabilizeOn = false; beatBpm = 0
        pipLogoBmp = null; rotDeg = 0; flipH = false; flipV = false
        aspectMode = 0; muted = false; origVolume = 1.0f; bgAudioPath = null; bgAudioName = ""; mergeClipPath = null; mergeClipName = ""
        applyLivePreview(); renderToolPanel(); toast("Studio reset")
    }

    private fun openProVideoToolsDialog() {
        val kfNames = arrayOf("Off", "Zoom In", "Zoom Out", "Pan L→R", "Pan R→L", "Tilt Up", "Tilt Down")
        val rampNames = arrayOf("Constant", "Slow→Fast", "Fast→Slow", "Pulse", "Hero Ramp", "Bullet Time")
        val items = arrayOf(
            "Keyframe Zoom / Pan Curve (${kfNames.getOrElse(keyframeMode) { "Off" }})",
            "Speed Ramp Curve (${rampNames.getOrElse(speedRamp) { "Constant" }})",
            "Stabilize / Anti-Shake Crop (${if (stabilizeOn) "ON" else "OFF"})",
            "Beat-Sync BPM Pulse (${if (beatBpm == 0) "OFF" else "$beatBpm BPM"})",
            "PiP / Brand Logo Overlay (${if (pipLogoBmp == null) "None" else "Active"})",
            "Smart Timed Captions Generator (Paste Script → Subtitles)"
        )
        AlertDialog.Builder(this).setTitle("Pro Video Studio Tools")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> AlertDialog.Builder(this).setTitle("Keyframe Motion").setSingleChoiceItems(kfNames, keyframeMode) { d, i ->
                        keyframeMode = i; applyLivePreview(); toast("Keyframe: ${kfNames[i]}"); d.dismiss()
                    }.show()
                    1 -> AlertDialog.Builder(this).setTitle("Speed Ramp Curve").setSingleChoiceItems(rampNames, speedRamp) { d, i ->
                        speedRamp = i; applyLivePreview(); toast("Speed ramp: ${rampNames[i]}"); d.dismiss()
                    }.show()
                    2 -> { stabilizeOn = !stabilizeOn; applyLivePreview(); toast("Anti-shake crop ${if (stabilizeOn) "enabled (1.06×)" else "disabled"}") }
                    3 -> {
                        val bpms = arrayOf("Off", "90 BPM", "110 BPM", "120 BPM", "128 BPM", "140 BPM")
                        val vals = intArrayOf(0, 90, 110, 120, 128, 140)
                        AlertDialog.Builder(this).setTitle("Beat-Sync Pulse").setItems(bpms) { _, i ->
                            beatBpm = vals[i]; stageOverlay.invalidate(); toast("Beat pulse: ${bpms[i]}")
                        }.show()
                    }
                    4 -> {
                        val opts = arrayOf("Pick Logo / Image PNG", "Move Corner (TL / TR / BL / BR)", "Toggle Size (Small / Medium / Large)", "Remove Logo")
                        AlertDialog.Builder(this).setTitle("PiP / Logo Overlay").setItems(opts) { _, i ->
                            when (i) {
                                0 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 306)
                                1 -> { pipLogoCorner = (pipLogoCorner + 1) % 4; stageOverlay.invalidate(); toast("Corner updated") }
                                2 -> { pipLogoScale = when { pipLogoScale < 0.18f -> 0.24f; pipLogoScale < 0.28f -> 0.34f; else -> 0.14f }; stageOverlay.invalidate(); toast("Logo size updated") }
                                3 -> { pipLogoBmp = null; stageOverlay.invalidate(); toast("Removed overlay") }
                            }
                        }.show()
                    }
                    5 -> openSmartCaptionsDialog()
                }
            }
            .setNegativeButton("Done", null).show()
    }

    private fun openSmartCaptionsDialog() {
        val et = EditText(this).apply {
            hint = "Enter one caption line per row.\nLines will be evenly timed across your trimmed clip."
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
        }
        AlertDialog.Builder(this).setTitle("Smart Timed Captions")
            .setView(et)
            .setPositiveButton("Generate Cues") { _, _ ->
                val lines = et.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (lines.isEmpty()) return@setPositiveButton toast("Enter at least one line")
                val clipLen = max(2000L, trimEndMs - trimStartMs)
                val step = clipLen / lines.size
                subtitles.clear()
                lines.forEachIndexed { i, txt ->
                    subtitles.add(SubtitleCue(i * step, min(clipLen, (i + 1) * step), txt))
                }
                stageOverlay.invalidate()
                renderToolPanel()
                toast("Generated ${subtitles.size} timed caption cues!")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pickVideoCustomBackground() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
            307
        )
    }

    private fun exportVideoWithLocation() {
        if (exporting) return toast("An export is already in progress")
        if (videoLocationIdx == LocationSceneRenderer.LOCATIONS.lastIndex && videoCustomBg == null) {
            pickVideoCustomBackground()
            return
        }
        val source = File(path)
        if (!source.isFile) return toast("Source video is unavailable")
        val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MWeditor").apply { mkdirs() }
        val output = FileOps.unique(outDir, "${source.nameWithoutExtension}_location.mp4")
        val dialogText = U.text(this, "Preparing video frames…", 13f, Th.cur.text).apply {
            setPadding(U.dp(context, 20), U.dp(context, 16), U.dp(context, 20), U.dp(context, 16))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Replacing Video Background")
            .setView(dialogText)
            .setCancelable(false)
            .create()
        dialog.show()
        exporting = true
        val selectedLocation = videoLocationIdx
        Thread {
            val result = runCatching {
                VideoBgExporter.export(
                    source,
                    output,
                    trimStartMs,
                    trimEndMs,
                    selectedLocation,
                    videoCustomBg
                ) { progress ->
                    runOnUiThread {
                        if (dialog.isShowing) dialogText.text = "Rendering replaced video background… $progress%"
                    }
                }
            }
            runOnUiThread {
                exporting = false
                if (dialog.isShowing) dialog.dismiss()
                if (result.isSuccess) {
                    MediaScannerConnection.scanFile(this, arrayOf(output.path), arrayOf("video/mp4"), null)
                    AlertDialog.Builder(this)
                        .setTitle("Background Replacement Complete")
                        .setMessage("Saved to Movies/MWeditor/${output.name}")
                        .setPositiveButton("Done", null)
                        .setNeutralButton("Share") { _, _ ->
                            runCatching {
                                val uri = FileProvider.getUriForFile(this, "$packageName.provider", output)
                                startActivity(Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("video/*")
                                        .putExtra(Intent.EXTRA_STREAM, uri)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    "Share video"
                                ))
                            }
                        }
                        .show()
                } else {
                    output.delete()
                    toast("Background replacement failed: ${result.exceptionOrNull()?.localizedMessage ?: "video processing error"}")
                }
            }
        }.start()
    }

    private fun exportAiThumbnailPng() {
        val posUs = (player?.currentPosition ?: trimStartMs).coerceAtLeast(0L) * 1000L
        toast("Generating AI cutout thumbnail…")
        Thread {
            val mmr = MediaMetadataRetriever()
            val frame = runCatching { mmr.setDataSource(path); mmr.getFrameAtTime(posUs, MediaMetadataRetriever.OPTION_CLOSEST) }.getOrNull()
            runCatching { mmr.release() }
            if (frame == null) { runOnUiThread { toast("Could not grab frame") }; return@Thread }
            OfflineAi.segmentPersonCutout(frame) { cut ->
                if (isFinishing || isDestroyed) return@segmentPersonCutout
                if (cut == null) { toast("No subject detected for AI cutout"); return@segmentPersonCutout }
                Thread {
                    val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor").apply { mkdirs() }
                    val out = FileOps.unique(outDir, "${File(path).nameWithoutExtension}_ai_thumb.png")
                    FileOutputStream(out).use { cut.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    MediaScannerConnection.scanFile(this@VideoEditorActivity, arrayOf(out.path), arrayOf("image/png"), null)
                    runOnUiThread { toast("Saved AI thumbnail: ${out.name}") }
                }.start()
            }
        }.start()
    }

    private fun showExportOptions() {
        if (exporting) { toast("Export in progress"); return }
        AlertDialog.Builder(this)
            .setTitle("Export Video Studio Project")
            .setItems(arrayOf(
                "1080p Full HD MP4 (Original Aspect)",
                "720p Fast Share MP4",
                "480p Compact MP4 (WhatsApp)",
                "TikTok / Reels Preset (9:16 · 1080p)",
                "Instagram Feed Preset (4:5 · 1080p)",
                "YouTube Preset (16:9 · 1080p)",
                "Square Post Preset (1:1 · 720p)",
                "Capture Current Frame as HD PNG",
                "Export 8 Key-Frame PNG Burst",
                "AI Cutout Thumbnail (Transparent PNG)",
                "Pro Studio FX (Keyframes · Ramps · Beat-Sync · PiP · Captions)",
                "Extract Audio Track Only (.m4a)"
            )) { _, w ->
                when (w) {
                    0 -> startExport(1080, false)
                    1 -> startExport(720, false)
                    2 -> startExport(480, false)
                    3 -> { aspectMode = 2; startExport(1080, false) }
                    4 -> { aspectMode = 4; startExport(1080, false) }
                    5 -> { aspectMode = 1; startExport(1080, false) }
                    6 -> { aspectMode = 3; startExport(720, false) }
                    7 -> captureCurrentFramePng()
                    8 -> exportFrameBurst()
                    9 -> exportAiThumbnailPng()
                    10 -> openProVideoToolsDialog()
                    else -> startExport(0, true)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun captureCurrentFramePng() {
        val posUs = (player?.currentPosition ?: trimStartMs).coerceAtLeast(0L) * 1000L
        toast("Capturing frame…")
        Thread {
            val saved = runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(path)
                    val bmp = mmr.getFrameAtTime(posUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: return@runCatching null
                    val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor").apply { mkdirs() }
                    val out = FileOps.unique(outDir, "${File(path).nameWithoutExtension}_frame_${posUs / 1000L}.png")
                    out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bmp.recycle()
                    MediaScannerConnection.scanFile(this, arrayOf(out.path), null, null)
                    out
                } finally { mmr.release() }
            }.getOrNull()
            runOnUiThread {
                toast(if (saved != null) "Saved frame: ${saved.name}" else "Failed to capture frame")
            }
        }.start()
    }

    private fun exportFrameBurst() {
        val startMs = trimStartMs
        val endMs = maxOf(trimEndMs, startMs + 500L)
        toast("Exporting 8 key frames…")
        Thread {
            var count = 0
            val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor/Frames_${File(path).nameWithoutExtension}").apply { mkdirs() }
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(path)
                val step = ((endMs - startMs) / 8L).coerceAtLeast(100L)
                for (i in 0 until 8) {
                    val bmp = mmr.getFrameAtTime((startMs + i * step) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val out = File(outDir, String.format("frame_%02d.png", i + 1))
                    out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    bmp.recycle()
                    count++
                }
                MediaScannerConnection.scanFile(this, arrayOf(outDir.path), null, null)
            } finally { runCatching { mmr.release() } }
            runOnUiThread {
                toast(if (count > 0) "Saved $count frames in Pictures/MWeditor/${outDir.name}" else "Could not extract frames")
            }
        }.start()
    }

    private fun exportAudioOnly() = startExport(0, audioOnly = true)

    private fun startExport(targetHeight: Int, audioOnly: Boolean) {
        exporting = true
        val t = Th.cur
        val outDir = File(Environment.getExternalStoragePublicDirectory(if (audioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES), "MWeditor").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = FileOps.unique(outDir, "${File(path).nameWithoutExtension}_edit_$stamp.${if (audioOnly) "m4a" else "mp4"}")

        val statusTv = U.text(this, "Preparing Studio render engine\u2026", 14f, t.text).apply { setPadding(U.dp(context, 20), U.dp(context, 16), U.dp(context, 20), U.dp(context, 16)) }
        val dlg = AlertDialog.Builder(this).setTitle(if (audioOnly) "Extracting M4A Audio" else "Rendering Video MP4").setView(statusTv).setCancelable(false).create()
        dlg.show()

        val clipConf = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(trimStartMs).setEndPositionMs(trimEndMs).build()
        val mainItem = MediaItem.Builder().setUri(Uri.fromFile(File(path))).setClippingConfiguration(clipConf).build()

        val clipLenUs = max(1L, trimEndMs - trimStartMs) * 1000L
        val vfx = ArrayList<Effect>(buildVideoEffects(includeOverlayAndAspect = true, exportTargetHeight = targetHeight))
        if (!audioOnly && (abs(speed - 1.0f) > 0.02f || speedRamp > 0)) {
            val spConst = speed
            val rampMode = speedRamp
            vfx.add(SpeedChangeEffect(object : SpeedProvider {
                override fun getSpeed(timeUs: Long): Float {
                    if (rampMode == 0) return spConst
                    val p = (timeUs.toFloat() / clipLenUs).coerceIn(0f, 1f)
                    return when (rampMode) {
                        1 -> 0.5f + p * 1.5f
                        2 -> 2.0f - p * 1.5f
                        4 -> {
                            val distCenter = abs(p - 0.5f) * 2f
                            0.45f + distCenter * distCenter * 1.85f
                        }
                        5 -> {
                            val bell = sin(p * PI).toFloat()
                            1.5f - bell * 1.15f
                        }
                        else -> 0.7f + abs(sin(p * PI * 3)).toFloat() * 1.1f
                    }
                }
                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = if (rampMode == 0) C.TIME_UNSET else timeUs + 100_000L
            }))
        }

        val removeMainAudio = audioOnly.not() && (muted || origVolume < 0.02f || (bgAudioPath != null && audioReplace))
        val mainEdited = EditedMediaItem.Builder(mainItem)
            .setRemoveVideo(audioOnly)
            .setRemoveAudio(removeMainAudio)
            .setEffects(Effects(emptyList(), if (audioOnly) emptyList() else vfx))
            .build()

        val seqItems = ArrayList<EditedMediaItem>().apply { add(mainEdited) }
        val mp = mergeClipPath
        if (!audioOnly && mp != null && File(mp).exists()) {
            val joinFx = ArrayList<Effect>()
            if (targetHeight > 0) joinFx.add(Presentation.createForHeight(targetHeight))
            val jDurUs = max(250_000L, transDurMs * 1000L)
            if (transJoin > 0) {
                joinFx.add(object : MatrixTransformation {
                    override fun getMatrix(presentationTimeUs: Long): Matrix {
                        val m = Matrix()
                        if (presentationTimeUs < jDurUs) {
                            val t = 1f - (presentationTimeUs.toFloat() / jDurUs).coerceIn(0f, 1f)
                            if (transJoin == 2) m.postTranslate(t * 1.4f, 0f)
                            else if (transJoin == 3) { val z = 1f + t * 0.5f; m.postScale(z, z) }
                        }
                        return m
                    }
                })
            }
            seqItems.add(EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(File(mp))))
                .setRemoveAudio(muted)
                .setEffects(Effects(emptyList(), joinFx)).build())
        }

        val sequences = ArrayList<EditedMediaItemSequence>().apply { add(EditedMediaItemSequence(seqItems)) }
        val bg = bgAudioPath
        if (!audioOnly && bg != null && File(bg).exists()) {
            val bgConf = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(0L).setEndPositionMs(max(1000L, trimEndMs - trimStartMs)).build()
            sequences.add(EditedMediaItemSequence(listOf(EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(File(bg))).setClippingConfiguration(bgConf).build()).setRemoveVideo(true).build())))
        }

        val holder = ProgressHolder()
        val pollHandler = Handler(Looper.getMainLooper())
        lateinit var transformer: Transformer
        val poll = object : Runnable {
            override fun run() {
                if (!exporting) return
                val st = transformer.getProgress(holder)
                if (st == Transformer.PROGRESS_STATE_AVAILABLE) statusTv.text = "Rendering Studio Export: ${holder.progress}%"
                pollHandler.postDelayed(this, 220)
            }
        }
        transformer = Transformer.Builder(this).addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                exporting = false; pollHandler.removeCallbacks(poll)
                if (dlg.isShowing) dlg.dismiss()
                MediaScannerConnection.scanFile(this@VideoEditorActivity, arrayOf(outFile.path), null, null); Scan.invalidate()
                AlertDialog.Builder(this@VideoEditorActivity).setTitle("Export Complete")
                    .setMessage("Saved ${U.size(outFile.length())} to ${outFile.parentFile?.name}/${outFile.name}")
                    .setPositiveButton("Done", null)
                    .setNeutralButton("Share") { _, _ ->
                        runCatching {
                            val u = FileProvider.getUriForFile(this@VideoEditorActivity, "$packageName.provider", outFile)
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (audioOnly) "audio/*" else "video/*").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share Export"))
                        }
                    }.show()
            }
            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                exporting = false; pollHandler.removeCallbacks(poll); if (dlg.isShowing) dlg.dismiss(); outFile.delete()
                toast("Export failed: ${exportException.localizedMessage ?: "codec error"}")
            }
        }).build()
        transformer.start(Composition.Builder(sequences).build(), outFile.path)
        pollHandler.post(poll)
    }

    override fun onStop() { super.onStop(); player?.pause() }
    override fun onDestroy() { handler.removeCallbacks(tick); player?.release(); super.onDestroy() }
}
