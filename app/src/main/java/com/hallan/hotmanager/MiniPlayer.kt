package com.hallan.hotmanager

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

/**
 * "Now playing" bar shown at the bottom of the file screens while music is playing:
 * cover, title, live progress line and previous / play-pause / next buttons.
 * Tapping the bar opens the full player.
 */
class MiniPlayer(private val a: Activity) {
    private val t = Th.cur
    private val h = Handler(Looper.getMainLooper())
    private var fut: ListenableFuture<MediaController>? = null
    private var mc: MediaController? = null
    private var curId: String? = null
    private val title = U.text(a, "", 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; typeface = Fonts.face(Typeface.BOLD) }
    private val sub = U.text(a, "", 11f, t.sub).apply { maxLines = 1 }
    private val art = ImageView(a).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
        background = U.round(a, (t.accent and 0xFFFFFF) or 0x33000000, 12)
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, U.dp(a, 12).toFloat()) } }
    }
    private val bars = BarsView(a, t.accent)
    private val progress = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000; progressTintList = ColorStateList.valueOf(t.accent); progressBackgroundTintList = ColorStateList.valueOf((t.text and 0xFFFFFF) or 0x22000000)
    }
    private lateinit var playIcon: Icons.IconView
    private val ticker = object : Runnable {
        override fun run() {
            val c = mc
            if (c != null && c.duration > 0) progress.progress = (c.currentPosition * 1000 / c.duration).toInt()
            h.postDelayed(this, 500)
        }
    }

    val view: LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE; elevation = U.dp(a, 8).toFloat()
        background = U.ripple(a, GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(t.surface, t.accent, 0.16f), t.surface)).apply { cornerRadius = U.dp(a, 22).toFloat() }, (t.accent and 0xFFFFFF) or 0x33000000)
        clipToOutline = true
        setOnClickListener { a.startActivity(Intent(a, MusicActivity::class.java)) }
    }

    init {
        fun ctl(icon: String, size: Int, fn: () -> Unit): Pair<View, Icons.IconView> {
            val iv = Icons.IconView(a, icon, t.text)
            val f = FrameLayout(a).apply {
                background = U.ripple(a, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0) }, (t.accent and 0xFFFFFF) or 0x44000000)
                addView(iv, FrameLayout.LayoutParams(U.dp(a, size), U.dp(a, size), Gravity.CENTER)); setOnClickListener { fn() }; Anim.press(this, 0.86f)
            }
            return f to iv
        }
        val (prev, _) = ctl("prev", 20) { mc?.seekToPrevious() }
        val (play, pi) = ctl("play", 24) { mc?.let { if (it.isPlaying) it.pause() else it.play() } }
        val (next, _) = ctl("next", 20) { mc?.seekToNext() }
        playIcon = pi
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(title); col.addView(sub)
        val row = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(a, 10), U.dp(a, 8), U.dp(a, 4), U.dp(a, 6))
            addView(art, LinearLayout.LayoutParams(U.dp(a, 44), U.dp(a, 44)).apply { rightMargin = U.dp(a, 12) })
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            addView(bars, LinearLayout.LayoutParams(U.dp(a, 16), U.dp(a, 14)).apply { rightMargin = U.dp(a, 6); leftMargin = U.dp(a, 6) })
            addView(prev, LinearLayout.LayoutParams(U.dp(a, 42), U.dp(a, 42)))
            addView(play, LinearLayout.LayoutParams(U.dp(a, 46), U.dp(a, 46)))
            addView(next, LinearLayout.LayoutParams(U.dp(a, 42), U.dp(a, 42)))
        }
        view.addView(row)
        view.addView(progress, LinearLayout.LayoutParams(-1, U.dp(a, 3)))
        Fonts.apply(view)
    }

    fun start() {
        h.post(ticker)
        if (fut != null) return
        val f = MediaController.Builder(a, SessionToken(a, ComponentName(a, PlaybackService::class.java))).buildAsync()
        fut = f
        f.addListener({
            runCatching {
                val c = f.get(); mc = c
                c.addListener(object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) { sync() } })
                sync()
            }
        }, ContextCompat.getMainExecutor(a))
    }

    fun stop() {
        h.removeCallbacks(ticker)
        fut?.let { MediaController.releaseFuture(it) }; fut = null; mc = null
    }

    private fun sync() {
        val c = mc ?: return
        val show = c.mediaItemCount > 0
        if (show && view.visibility != View.VISIBLE) { view.visibility = View.VISIBLE; Anim.rise(view, 0, 40, 380) }
        else if (!show) view.visibility = View.GONE
        title.text = (c.mediaMetadata.title ?: "").toString()
        sub.text = (c.mediaMetadata.artist ?: "Now playing").toString()
        playIcon.set(if (c.isPlaying) "pause" else "play"); bars.active = c.isPlaying
        val id = c.currentMediaItem?.mediaId
        if (id != curId) {
            curId = id; art.setImageBitmap(null)
            if (id != null) Thread { val bm = Art.get(id, 160); a.runOnUiThread { if (curId == id) art.setImageBitmap(bm) } }.start()
        }
    }
}
