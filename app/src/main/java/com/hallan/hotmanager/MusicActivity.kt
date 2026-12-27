package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.graphics.Outline
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.graphics.ColorUtils
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.File

class MusicActivity : BaseActivity() {
    private var ctrl: MediaController? = null
    private var fut: ListenableFuture<MediaController>? = null
    private val tracks = mutableListOf<File>()
    private lateinit var adapter: TrackRows
    private lateinit var art: ImageView
    private var lastArt: String? = null
    private lateinit var tvTitle: TextView
    private lateinit var tvSub: TextView
    private lateinit var tvTime: TextView
    private lateinit var tvLyric: TextView
    private var lrc: Lrc? = null
    private lateinit var seek: SeekBar
    private lateinit var bPlay: Icons.IconView
    private lateinit var bPlayBox: View
    private lateinit var bShuf: Icons.IconView
    private lateinit var bRep: Icons.IconView
    private lateinit var bSpeed: TextView
    private lateinit var disc: View
    private lateinit var spin: ObjectAnimator
    private lateinit var bars: BarsView
    private lateinit var card: LinearLayout
    private var cardColor = 0
    private var lastPlaying: Boolean? = null
    private val h = Handler(Looper.getMainLooper())
    private var startPath: String? = null
    private var started = false
    private var loaded = false
    private var seeking = false
    private val speeds = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 2f)
    private val ticker = object : Runnable { override fun run() { progress(); h.postDelayed(this, 500) } }

    /** Round icon button with ripple and press feedback. */
    private fun iconBtn(name: String, box: Int, icon: Int, tint: Int, fill: Int = 0, fn: () -> Unit): Pair<View, Icons.IconView> {
        val iv = Icons.IconView(this, name, tint)
        val f = FrameLayout(this).apply {
            background = U.ripple(context, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }, (Th.cur.accent and 0xFFFFFF) or 0x44000000)
            addView(iv, FrameLayout.LayoutParams(U.dp(context, icon), U.dp(context, icon), Gravity.CENTER))
            setOnClickListener { fn() }; Anim.press(this, 0.88f)
        }
        val cell = FrameLayout(this)
        cell.addView(f, FrameLayout.LayoutParams(U.dp(this, box), U.dp(this, box), Gravity.CENTER))
        return cell to iv
    }

    private fun chip(label: String, fn: () -> Unit) = U.text(this, label, 13f).apply {
        gravity = Gravity.CENTER; setPadding(U.dp(context, 14), U.dp(context, 8), U.dp(context, 14), U.dp(context, 8))
        background = U.ripple(context, U.round(context, (Th.cur.text and 0xFFFFFF) or 0x1A000000, 18), (Th.cur.accent and 0xFFFFFF) or 0x44000000)
        setOnClickListener { fn() }; Anim.press(this, 0.92f)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Thumbs.appCtx = applicationContext
        startPath = intent.getStringExtra("path")
        val t = Th.cur
        val root = newRoot("Now Playing", listOf("\ud83c\udf9a" to { startActivity(Intent(this, EqualizerActivity::class.java)) }))

        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(t.surface, t.surface)).apply { cornerRadius = U.dp(context, 26).toFloat() }
            setPadding(U.dp(context, 18), U.dp(context, 16), U.dp(context, 18), U.dp(context, 10))
        }
        tvTitle = U.text(this, "Nothing playing", 20f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER; typeface = Fonts.face(android.graphics.Typeface.BOLD) }
        tvSub = U.text(this, "", 13f, t.sub).apply { gravity = Gravity.CENTER }
        tvTime = U.text(this, "0:00 / 0:00", 12f, t.sub).apply { gravity = Gravity.CENTER }
        tvLyric = U.text(this, "", 14f, t.accent).apply { gravity = Gravity.CENTER; maxLines = 2; minLines = 1 }
        seek = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(t.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(t.accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) {}
                override fun onStartTrackingTouch(s: SeekBar?) { seeking = true }
                override fun onStopTrackingTouch(s: SeekBar?) {
                    val c = ctrl; seeking = false
                    if (c != null && c.duration > 0) c.seekTo(c.duration * (s?.progress ?: 0) / 1000)
                }
            })
        }

        // Spinning vinyl-style cover
        val size = U.dp(this, 200)
        val discBox = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(t.bg); setStroke(U.dp(context, 4), 0x33FFFFFF) }
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
            clipToOutline = true; elevation = U.dp(context, 14).toFloat()
        }
        discBox.addView(U.text(this, "\ud83c\udfb5", 64f).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        discBox.addView(art, FrameLayout.LayoutParams(-1, -1))
        discBox.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(t.surface); setStroke(U.dp(context, 3), 0x55FFFFFF) } },
            FrameLayout.LayoutParams(U.dp(this, 30), U.dp(this, 30), Gravity.CENTER))
        disc = discBox
        spin = Anim.spin(discBox)
        val discWrap = FrameLayout(this).apply { setPadding(0, U.dp(context, 4), 0, U.dp(context, 14)) }
        discWrap.addView(discBox, FrameLayout.LayoutParams(size, size, Gravity.CENTER_HORIZONTAL))
        card.addView(discWrap, LinearLayout.LayoutParams(-1, -2))

        // Title row with dancing bars
        bars = BarsView(this, t.accent)
        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        titleRow.addView(bars, LinearLayout.LayoutParams(U.dp(this, 18), U.dp(this, 16)).apply { rightMargin = U.dp(this@MusicActivity, 10) })
        titleRow.addView(tvTitle, LinearLayout.LayoutParams(-2, -2))

        // Transport controls
        val (shufCell, shufIcon) = iconBtn("shuffle", 48, 24, t.sub) {
            val c = ctrl ?: return@iconBtn
            if (c.mediaItemCount == 0 && tracks.isNotEmpty()) {
                val rIdx = tracks.indices.random()
                play(c, rIdx)
                c.sendCustomCommand(SessionCommand(PlaybackService.ACT_SHUFFLE_ON, Bundle.EMPTY), Bundle.EMPTY)
                toast("Shuffle ON (${tracks.size} tracks)")
            } else {
                val nextOn = !c.shuffleModeEnabled
                c.sendCustomCommand(SessionCommand(PlaybackService.ACT_SHUFFLE, Bundle.EMPTY), Bundle.EMPTY)
                toast(if (nextOn) "Shuffle ON (${maxOf(c.mediaItemCount, tracks.size)} tracks)" else "Shuffle OFF")
            }
        }
        val (prevCell, _) = iconBtn("prev", 52, 28, t.text) { ctrl?.seekToPrevious() }
        val (playCell, playIcon) = iconBtn("play", 68, 32, android.graphics.Color.WHITE, t.accent) {
            val c = ctrl ?: return@iconBtn
            if (c.mediaItemCount == 0 && tracks.isNotEmpty()) play(c, 0)
            else if (c.isPlaying) c.pause() else c.play()
        }
        val (nextCell, _) = iconBtn("next", 52, 28, t.text) { ctrl?.seekToNext() }
        val (repCell, repIcon) = iconBtn("repeat", 48, 24, t.sub) {
            ctrl?.let { it.repeatMode = when (it.repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF } }
        }
        bShuf = shufIcon; bPlay = playIcon; bRep = repIcon; bPlayBox = playCell
        val main = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf(shufCell, prevCell, playCell, nextCell, repCell).forEach { main.addView(it, LinearLayout.LayoutParams(0, U.dp(this, 72), 1f)) }

        // Chips
        bSpeed = chip("1\u00d7") { cycleSpeed() }
        val chips = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 6), 0, U.dp(context, 4)) }
        listOf(bSpeed, chip("Sleep") { sleepDialog() }, chip("Lyrics") { lyricsDialog() }, chip("Queue") { queueDialog() }, chip("Playlists") { playlistsDialog() })
            .forEach { chips.addView(it, LinearLayout.LayoutParams(-2, -2).apply { setMargins(U.dp(this@MusicActivity, 3), 0, U.dp(this@MusicActivity, 3), 0) }) }

        listOf<View>(titleRow, tvSub, tvLyric, seek, tvTime, main, HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }).forEach { card.addView(it) }
        root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(U.dp(this@MusicActivity, 12), U.dp(this@MusicActivity, 12), U.dp(this@MusicActivity, 12), U.dp(this@MusicActivity, 4)) })

        adapter = TrackRows()
        root.addView(ListView(this).apply {
            divider = null; adapter = this@MusicActivity.adapter; isFastScrollEnabled = true; overScrollMode = View.OVER_SCROLL_NEVER
            setOnItemClickListener { _, _, i, _ -> ctrl?.let { play(it, i) } }
            setOnItemLongClickListener { _, _, i, _ -> trackMenu(i); true }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        Anim.rise(card, 40, 30, 520)

        val handedQueue = Opener.pendingAudioQueue.also { Opener.pendingAudioQueue = null }
        Thread {
            val fromHanded = handedQueue
                ?.map { File(it) }
                ?.filter { it.isFile && it.length() > 0L && U.ext(it.name) in U.AUDIO }
                .orEmpty()
            val files = when {
                fromHanded.isNotEmpty() && (startPath == null || fromHanded.any { samePath(it.path, startPath) }) -> fromHanded
                startPath != null -> {
                    val curFile = File(startPath!!)
                    val direct = curFile.parentFile?.listFiles()
                        ?.filter { it.isFile && it.length() > 0L && U.ext(it.name) in U.AUDIO }
                        ?.sortedBy { it.name.lowercase() }
                        .orEmpty()
                    if (direct.isNotEmpty()) direct else listOf(curFile).filter { it.exists() }
                }
                else -> Scan.get(android.os.Environment.getExternalStorageDirectory().path, 2)
                    .filter { it.isFile && it.length() > 0L }
                    .sortedBy { it.name.lowercase() }
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    tracks.clear(); tracks.addAll(files)
                    adapter.notifyDataSetChanged(); loaded = true; ready()
                }
            }
        }.start()

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        fut = MediaController.Builder(this, token).buildAsync().also { f ->
            f.addListener({
                val c = f.get(); ctrl = c
                c.addListener(object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) { sync() } })
                ready()
            }, ContextCompat.getMainExecutor(this))
        }
    }

    /** Track list with cover thumbnails and a dancing-bars marker on the current song. */
    private inner class TrackRows : BaseAdapter() {
        var hi = -1
        var playing = false
        private var maxSeen = -1
        private inner class TH(val root: LinearLayout, val img: ImageView, val num: TextView, val bars: BarsView, val title: TextView, val sub: TextView)
        override fun getCount() = tracks.size
        override fun getItem(p: Int): Any = tracks[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
            val t = Th.cur
            val th = (cv?.tag as? TH) ?: run {
                val ctx = this@MusicActivity
                val img = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, U.dp(ctx, 10).toFloat()) } }
                }
                val num = U.text(ctx, "", 14f, t.sub).apply { gravity = Gravity.CENTER }
                val bv = BarsView(ctx, t.accent).apply { visibility = View.GONE }
                val box = FrameLayout(ctx).apply { background = U.round(ctx, (t.accent and 0xFFFFFF) or 0x22000000, 10) }
                box.addView(num, FrameLayout.LayoutParams(-1, -1)); box.addView(img, FrameLayout.LayoutParams(-1, -1))
                box.addView(bv, FrameLayout.LayoutParams(U.dp(ctx, 20), U.dp(ctx, 18), Gravity.CENTER))
                val title = U.text(ctx, "", 16f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
                val sub = U.text(ctx, "", 12f, t.sub).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(title); col.addView(sub)
                val root = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(ctx, 14), U.dp(ctx, 7), U.dp(ctx, 14), U.dp(ctx, 7)) }
                root.addView(box, LinearLayout.LayoutParams(U.dp(ctx, 48), U.dp(ctx, 48)).apply { rightMargin = U.dp(ctx, 14) })
                root.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                Fonts.apply(root)
                TH(root, img, num, bv, title, sub).also { root.tag = it }
            }
            val f = tracks[p]
            val cur = p == hi
            th.title.text = f.nameWithoutExtension; th.sub.text = f.parentFile?.name ?: ""
            th.title.setTextColor(if (cur) t.accent else t.text)
            th.root.background = U.ripple(this@MusicActivity, GradientDrawable().apply { setColor(if (cur) (t.accent and 0xFFFFFF) or 0x1A000000 else 0); cornerRadius = U.dp(this@MusicActivity, 14).toFloat() }, (t.accent and 0xFFFFFF) or 0x33000000)
            th.num.text = (p + 1).toString(); th.num.visibility = if (cur) View.GONE else View.VISIBLE
            th.bars.visibility = if (cur) View.VISIBLE else View.GONE; th.bars.active = cur && playing
            th.img.setImageDrawable(null); th.img.tag = f.path
            Thumbs.load(f.path, 120, { th.img.tag == f.path }) { bm -> if (th.img.tag == f.path) { th.img.setImageBitmap(bm); th.num.visibility = View.GONE } }
            th.root.animate().cancel()
            if (p > maxSeen) {
                maxSeen = p; th.root.alpha = 0f; th.root.translationY = U.dp(this@MusicActivity, 22).toFloat()
                th.root.animate().alpha(1f).translationY(0f).setDuration(320).setStartDelay(if (p < 10) p * 30L else 0L).setInterpolator(DecelerateInterpolator(1.5f)).start()
            } else { th.root.alpha = 1f; th.root.translationY = 0f }
            return th.root
        }
    }

    /** Tints the top of the player card with the album art's average color, fading between songs. */
    private fun tintCard(bm: Bitmap?) {
        val t = Th.cur
        val target = if (bm == null) t.surface else ColorUtils.blendARGB(Bitmap.createScaledBitmap(bm, 1, 1, true).getPixel(0, 0), t.surface, 0.35f)
        val from = if (cardColor == 0) t.surface else cardColor
        cardColor = target
        ValueAnimator.ofObject(android.animation.ArgbEvaluator(), from, target).apply {
            duration = 600
            addUpdateListener { (card.background as? GradientDrawable)?.colors = intArrayOf(it.animatedValue as Int, t.surface) }
            start()
        }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); recreate() }
    override fun onStart() { super.onStart(); h.post(ticker) }
    override fun onStop() { h.removeCallbacks(ticker); super.onStop() }
    override fun onDestroy() { fut?.let { MediaController.releaseFuture(it) }; super.onDestroy() }

    private fun samePath(a: String?, b: String?): Boolean =
        a != null && b != null && (a == b || runCatching { File(a).canonicalPath == File(b).canonicalPath }.getOrDefault(false))

    private fun ready() {
        val c = ctrl ?: return
        if (startPath != null && !started) {
            started = true
            val cur = File(startPath!!)
            if (loaded) {
                val i = tracks.indexOfFirst { samePath(it.path, startPath) }.coerceAtLeast(0)
                if (tracks.isNotEmpty()) play(c, i)
            } else {
                // Start playing the tapped track immediately before folder scan completes
                c.setMediaItem(item(cur))
                c.prepare()
                c.play()
            }
        } else if (loaded && startPath != null && c.mediaItemCount == 1 && tracks.size > 1) {
            // Merge remaining folder/category tracks seamlessly around the playing track
            val idx = tracks.indexOfFirst { samePath(it.path, startPath) }
            if (idx >= 0 && samePath(c.currentMediaItem?.mediaId, startPath)) {
                val before = tracks.subList(0, idx).map { item(it) }
                val after = if (idx + 1 < tracks.size) tracks.subList(idx + 1, tracks.size).map { item(it) } else emptyList()
                if (before.isNotEmpty()) c.addMediaItems(0, before)
                if (after.isNotEmpty()) c.addMediaItems(after)
                if (c.shuffleModeEnabled) {
                    c.sendCustomCommand(SessionCommand(PlaybackService.ACT_RESHUFFLE, Bundle.EMPTY), Bundle.EMPTY)
                }
            }
        } else if (loaded && startPath == null && c.mediaItemCount == 0 && tracks.isNotEmpty()) {
            c.setMediaItems(tracks.map { item(it) }, 0, 0L)
            c.prepare()
            if (c.shuffleModeEnabled) {
                c.sendCustomCommand(SessionCommand(PlaybackService.ACT_RESHUFFLE, Bundle.EMPTY), Bundle.EMPTY)
            }
        }
        sync()
    }

    private fun play(c: MediaController, index: Int) {
        if (tracks.isEmpty()) return
        val safeIdx = index.coerceIn(0, tracks.lastIndex)
        val items = tracks.map { f ->
            MediaItem.Builder().setMediaId(f.path).setUri(Uri.fromFile(f))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(f.nameWithoutExtension).setArtist(f.parentFile?.name).setArtworkUri(Uri.fromFile(f)).build()).build()
        }
        if (c.mediaItemCount == items.size && items.isNotEmpty() && samePath(c.getMediaItemAt(0).mediaId, items[0].mediaId)) {
            c.seekTo(safeIdx, 0L)
        } else {
            c.setMediaItems(items, safeIdx, 0L)
        }
        if (c.repeatMode == Player.REPEAT_MODE_OFF && items.size > 1) {
            c.repeatMode = Player.REPEAT_MODE_ALL
        }
        if (c.shuffleModeEnabled) {
            c.sendCustomCommand(SessionCommand(PlaybackService.ACT_RESHUFFLE, Bundle.EMPTY), Bundle.EMPTY)
        }
        c.prepare(); c.play()
    }

    private fun sync() {
        val c = ctrl ?: return
        val t = Th.cur
        tvTitle.text = c.mediaMetadata.title?.toString() ?: "Nothing playing"
        tvSub.text = c.mediaMetadata.artist?.toString() ?: ""
        val playing = c.isPlaying
        bPlay.set(if (playing) "pause" else "play")
        if (lastPlaying != playing) {
            bPlayBox.animate().cancel(); bPlayBox.scaleX = 0.8f; bPlayBox.scaleY = 0.8f
            bPlayBox.animate().scaleX(1f).scaleY(1f).setDuration(280).setInterpolator(OvershootInterpolator(3f)).start()
            lastPlaying = playing
        }
        bars.active = playing; adapter.playing = playing
        if (playing) { if (spin.isPaused) spin.resume() else if (!spin.isStarted) spin.start() } else if (spin.isRunning) spin.pause()
        bShuf.tint = if (c.shuffleModeEnabled) t.accent else t.sub; bShuf.invalidate()
        bRep.set(if (c.repeatMode == Player.REPEAT_MODE_ONE) "repeat1" else "repeat")
        bRep.tint = if (c.repeatMode == Player.REPEAT_MODE_OFF) t.sub else t.accent; bRep.invalidate()
        bSpeed.text = "${c.playbackParameters.speed}\u00d7"
        val id = c.currentMediaItem?.mediaId
        if (id != lastArt) {
            lastArt = id
            lrc = id?.let { Lrc.load(File(it)) }; tvLyric.text = ""
            if (id == null) { art.setImageBitmap(null); tintCard(null) }
            else Thread { val bm = Art.get(id); runOnUiThread { if (lastArt == id) { art.setImageBitmap(bm); tintCard(bm) } } }.start()
        }
        adapter.hi = if (id != null) tracks.indexOfFirst { samePath(it.path, id) } else -1
        adapter.notifyDataSetChanged()
    }

    private fun progress() {
        val c = ctrl ?: return
        val d = c.duration
        if (d > 0 && !seeking) seek.progress = (c.currentPosition * 1000 / d).toInt()
        tvTime.text = "${U.time(c.currentPosition)} / ${if (d > 0) U.time(d) else "--:--"}"
        val l = lrc
        if (l != null && l.synced) { val i = l.at(c.currentPosition); tvLyric.text = if (i >= 0) l.lines[i].second else "" }
    }

    private fun item(f: File) = MediaItem.Builder().setMediaId(f.path).setUri(Uri.fromFile(f))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(f.nameWithoutExtension).setArtist(f.parentFile?.name).setArtworkUri(Uri.fromFile(f)).build()).build()

    private fun playPaths(paths: List<String>) {
        val c = ctrl ?: return
        c.setMediaItems(paths.map { item(File(it)) }, 0, 0L); c.prepare(); c.play()
    }

    private fun lyricsDialog() {
        val l = lrc
        val tv = TextView(this).apply {
            text = l?.plain() ?: "No lyrics found.\n\nPut a file with the same name as the song and a .lrc (synced) or .txt extension next to it, e.g. song.mp3 \u2192 song.lrc"
            textSize = 16f; setPadding(U.dp(context, 24), U.dp(context, 16), U.dp(context, 24), U.dp(context, 16))
        }
        AlertDialog.Builder(this).setTitle("Lyrics").setView(ScrollView(this).apply { addView(tv) }).setPositiveButton("Close", null).show()
    }

    private fun queueDialog() {
        val c = ctrl ?: return
        val n = c.mediaItemCount
        if (n == 0) return toast("Queue is empty")
        val names = (0 until n).map { i -> (if (i == c.currentMediaItemIndex) "\u25b6 " else "") + (c.getMediaItemAt(i).mediaMetadata.title ?: "Track ${i + 1}") }
        AlertDialog.Builder(this).setTitle("Queue ($n)").setItems(names.toTypedArray()) { _, i ->
            AlertDialog.Builder(this).setTitle(names[i]).setItems(arrayOf("Play now", "Move up", "Move down", "Remove")) { _, w ->
                when (w) {
                    0 -> c.seekTo(i, 0L)
                    1 -> if (i > 0) c.moveMediaItem(i, i - 1)
                    2 -> if (i < n - 1) c.moveMediaItem(i, i + 1)
                    3 -> c.removeMediaItem(i)
                }
            }.show()
        }.show()
    }

    private fun playlistsDialog() {
        val names = Playlists.names(this)
        val opts = (listOf("\uff0b Save current queue as playlist") + names).toTypedArray()
        AlertDialog.Builder(this).setTitle("Playlists").setItems(opts) { _, i ->
            if (i == 0) saveQueue() else playlistActions(names[i - 1])
        }.show()
    }

    private fun saveQueue() {
        val c = ctrl ?: return
        if (c.mediaItemCount == 0) return toast("Queue is empty")
        val et = EditText(this).apply { hint = "Playlist name" }
        AlertDialog.Builder(this).setTitle("New playlist").setView(et).setPositiveButton("Save") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isNotEmpty()) { Playlists.add(this, n, (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }); toast("Saved \u201c$n\u201d") }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun playlistActions(name: String) = AlertDialog.Builder(this).setTitle(name)
        .setItems(arrayOf("Play", "Shuffle play", "Delete playlist")) { _, w ->
            if (w == 2) { Playlists.delete(this, name); toast("Deleted") }
            else { val l = Playlists.get(this, name); if (l.isEmpty()) toast("Playlist is empty") else playPaths(if (w == 1) l.shuffled() else l) }
        }.show()

    private fun trackMenu(i: Int) {
        val f = tracks.getOrNull(i) ?: return
        AlertDialog.Builder(this).setTitle(f.nameWithoutExtension).setItems(arrayOf("Play next", "Add to queue", "Add to playlist\u2026")) { _, w ->
            val c = ctrl
            when (w) {
                0 -> if (c != null) { if (c.mediaItemCount == 0) play(c, i) else { c.addMediaItem(c.currentMediaItemIndex + 1, item(f)); toast("Will play next") } }
                1 -> if (c != null) { if (c.mediaItemCount == 0) play(c, i) else { c.addMediaItem(item(f)); toast("Added to queue") } }
                2 -> addToPlaylist(f)
            }
        }.show()
    }

    private fun addToPlaylist(f: File) {
        val names = Playlists.names(this)
        AlertDialog.Builder(this).setTitle("Add to playlist").setItems((listOf("\uff0b New playlist") + names).toTypedArray()) { _, i ->
            if (i > 0) { Playlists.add(this, names[i - 1], listOf(f.path)); toast("Added") }
            else {
                val et = EditText(this).apply { hint = "Playlist name" }
                AlertDialog.Builder(this).setTitle("New playlist").setView(et).setPositiveButton("Create") { _, _ ->
                    val n = et.text.toString().trim()
                    if (n.isNotEmpty()) { Playlists.add(this, n, listOf(f.path)); toast("Added to \u201c$n\u201d") }
                }.setNegativeButton("Cancel", null).show()
            }
        }.show()
    }

    private fun cycleSpeed() {
        val c = ctrl ?: return
        val i = speeds.indexOfFirst { it == c.playbackParameters.speed }
        c.setPlaybackSpeed(speeds[(i + 1) % speeds.size])
    }

    private fun sleepDialog() {
        val opts = arrayOf("Off", "15 minutes", "30 minutes", "60 minutes"); val mins = intArrayOf(0, 15, 30, 60)
        AlertDialog.Builder(this).setTitle("Sleep timer").setItems(opts) { _, i ->
            ctrl?.sendCustomCommand(SessionCommand(PlaybackService.ACT_SLEEP, Bundle.EMPTY), Bundle().apply { putInt("min", mins[i]) })
            toast(if (i == 0) "Sleep timer off" else "Music will pause in ${mins[i]} min")
        }.show()
    }
}
