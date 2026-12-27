package com.hallan.hotmanager

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.media.MediaScannerConnection
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.nio.channels.FileChannel
import java.util.concurrent.Executors

object Clip { var items: List<String> = emptyList(); var move = false }

/** Semi-circular speed meter shown while copying/moving. */
class SpeedGauge(ctx: Context) : View(ctx) {
    private var speed = 0.0; private var maxSpeed = 25.0 * 1048576
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    fun set(bytesPerSec: Double, peak: Double) {
        speed = bytesPerSec
        val scales = doubleArrayOf(25.0, 50.0, 100.0, 200.0, 400.0, 800.0, 1600.0)
        maxSpeed = (scales.firstOrNull { it * 1048576 >= peak * 1.1 } ?: 3200.0) * 1048576
        invalidate()
    }
    override fun onDraw(c: Canvas) {
        val t = Th.cur; val w = width.toFloat(); val h = height.toFloat()
        val stroke = h * 0.1f; p.strokeWidth = stroke
        val r = minOf(w / 2f, h * 0.85f) - stroke
        val box = RectF(w / 2 - r, h * 0.9f - r, w / 2 + r, h * 0.9f + r)
        p.color = t.surface; c.drawArc(box, 180f, 180f, false, p)
        p.color = t.accent; c.drawArc(box, 180f, (180.0 * (speed / maxSpeed).coerceIn(0.0, 1.0)).toFloat(), false, p)
        tp.color = t.text; tp.textSize = h * 0.26f; tp.isFakeBoldText = true
        c.drawText(String.format("%.1f", speed / 1048576), w / 2, h * 0.68f, tp)
        tp.textSize = h * 0.12f; tp.isFakeBoldText = false; tp.color = t.sub
        c.drawText("MB/s", w / 2, h * 0.86f, tp)
    }
}

/**
 * Progress dialog with live speed gauge, Background minimize support, and
 * foreground-service notification so long copies/moves finish smoothly in background.
 */
class Transfer(act: Activity, private val title: String, @Volatile private var total: Long) : Cb {
    @Volatile var cancelled = false
    @Volatile var backgrounded = false
        private set
    @Volatile private var done = 0L
    @Volatile private var currentName = ""
    private val app = act.applicationContext
    private val actRef = WeakReference(act)
    private val main = Handler(Looper.getMainLooper())
    private val start = System.nanoTime()
    private var lastUi = 0L; private var lastN = 0L; private var lastT = start; private var lastB = 0L
    private var speed = 0.0; private var peak = 1.0
    private var gauge: SpeedGauge? = null; private var bar: ProgressBar? = null
    private var info: TextView? = null; private var fileTv: TextView? = null
    private var dialog: AlertDialog? = null
    private val cancelHook: () -> Unit = { cancelled = true }

    fun show() {
        TransferService.registerCancel(cancelHook)
        TransferService.start(app, title)
        val act = actRef.get() ?: return
        if (act.isFinishing || act.isDestroyed) return
        main.post {
            val a = actRef.get() ?: return@post
            if (a.isFinishing || a.isDestroyed || backgrounded) return@post
            runCatching {
                val ll = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(U.dp(a, 20), U.dp(a, 10), U.dp(a, 20), 0)
                }
                val g = SpeedGauge(a); ll.addView(g, LinearLayout.LayoutParams(-1, U.dp(a, 145)))
                val b = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    isIndeterminate = total <= 0L
                }
                val fTv = TextView(a).apply {
                    gravity = Gravity.CENTER
                    textSize = 12f
                    setSingleLine(true)
                    setTextColor(Th.cur.sub)
                    setPadding(0, U.dp(a, 6), 0, U.dp(a, 2))
                }
                val i = TextView(a).apply {
                    gravity = Gravity.CENTER
                    textSize = 13f
                    setTextColor(Th.cur.text)
                }
                ll.addView(b); ll.addView(fTv); ll.addView(i)
                gauge = g; bar = b; fileTv = fTv; info = i
                dialog = AlertDialog.Builder(a)
                    .setTitle(title)
                    .setView(ll)
                    .setCancelable(true)
                    .setPositiveButton("Background") { _, _ -> moveToBackground() }
                    .setNegativeButton("Cancel") { _, _ -> cancelled = true }
                    .setOnCancelListener { moveToBackground() }
                    .create()
                    .also {
                        it.setCanceledOnTouchOutside(false)
                        it.show()
                    }
            }
        }
    }

    fun moveToBackground() {
        if (backgrounded) return
        backgrounded = true
        main.post { runCatching { dialog?.dismiss() } }
        Toast.makeText(app, "Running in background — see notification", Toast.LENGTH_SHORT).show()
    }

    fun setTotal(newTotal: Long) {
        total = newTotal
        main.post {
            bar?.isIndeterminate = newTotal <= 0L
        }
    }

    fun setCurrentFile(name: String) {
        currentName = name
    }

    fun step(n: Long, label: String? = null): Boolean {
        if (!label.isNullOrBlank()) currentName = label
        return onBytes(n)
    }

    override fun onBytes(n: Long): Boolean {
        done += n
        val now = System.nanoTime()
        if (now - lastUi > 140_000_000L) {
            val dt = (now - lastT) / 1e9
            if (dt > 0) {
                val inst = (done - lastB) / dt
                speed = if (speed == 0.0) inst else speed * 0.55 + inst * 0.45
                peak = maxOf(peak, speed)
            }
            lastUi = now; lastT = now; lastB = done
            val d = done; val s = speed; val pk = peak; val curLabel = currentName
            if (!backgrounded) {
                main.post { update(d, s, pk, curLabel) }
            }
            if (now - lastN > 400_000_000L) {
                lastN = now
                val tot = total
                val pct = if (tot > 0L) (d * 100 / tot).toInt().coerceIn(1, 100) else 0
                val spd = if (s > 0.0) "${String.format("%.1f", s / 1048576)} MB/s" else ""
                val prefix = if (curLabel.isNotEmpty()) "$curLabel · " else ""
                val status = if (tot > 0L) {
                    "$prefix${U.size(d)} / ${U.size(tot)} ($pct%)${if (spd.isNotEmpty()) " · $spd" else ""}"
                } else {
                    "$prefix${U.size(d)}${if (spd.isNotEmpty()) " · $spd" else ""}"
                }
                TransferService.update(app, title, status, pct)
            }
        }
        return !cancelled
    }

    private fun update(d: Long, s: Double, pk: Double, curLabel: String) {
        val g = gauge ?: return
        if (dialog?.isShowing != true) return
        g.set(s, pk)
        val tot = total
        bar?.isIndeterminate = tot <= 0L
        if (tot > 0L) {
            bar?.progress = (d * 1000 / tot).toInt().coerceAtMost(1000)
        }
        if (curLabel.isNotEmpty()) fileTv?.text = curLabel
        val eta = if (s > 0 && tot > d) ((tot - d) / s).toLong() else 0L
        info?.text = if (tot > 0L) "${U.size(d)} / ${U.size(tot)}  ·  ETA ${eta}s" else U.size(d)
    }

    fun finish(): String {
        val secs = ((System.nanoTime() - start) / 1e9).coerceAtLeast(0.01)
        val summary = String.format("%s in %.1fs (avg %.1f MB/s)", U.size(done), secs, done / secs / 1048576)
        TransferService.unregisterCancel(cancelHook)
        main.post { runCatching { dialog?.dismiss() } }
        val doneTitle = if (cancelled) "$title Cancelled" else "${title.removeSuffix("…")} Complete"
        val notifyText = if (backgrounded) summary else null
        main.postDelayed({ TransferService.stop(app, if (backgrounded) doneTitle else null, notifyText) }, 350L)
        return summary
    }
}

object FileOps {
    val NOOP = object : Cb { override fun onBytes(n: Long) = true }
    private val transferExec = Executors.newCachedThreadPool()

    fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (f.exists()) { f = File(dir, "$base ($i)$ext"); i++ }
        return f
    }

    fun sizeOf(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun isSelfOrDescendant(src: File, destDir: File): Boolean = runCatching {
        val sc = src.canonicalPath.trimEnd(File.separatorChar)
        val dc = destDir.canonicalPath.trimEnd(File.separatorChar)
        dc == sc || dc.startsWith(sc + File.separatorChar)
    }.getOrDefault(false)

    /**
     * Copies a single file with atomic temp staging when overwriting, zero-copy native
     * sendfile(), FileChannel fallback, and byte-length verification.
     */
    fun copySingleFile(src: File, dst: File, cb: Cb, replace: Boolean = false): Boolean {
        if (!src.isFile || !src.canRead()) return false
        runCatching {
            if (dst.exists() && src.canonicalPath == dst.canonicalPath) return true
        }
        dst.parentFile?.mkdirs()

        val target = if (dst.exists()) {
            if (!replace) return false
            File(dst.parentFile, ".hhm_tmp_${System.nanoTime()}_${dst.name}")
        } else {
            dst
        }

        if (cb is Transfer) cb.setCurrentFile(src.name)

        var ok = runCatching { NativeBridge.copyFile(src.path, target.path, cb) }.getOrDefault(false)
        if (!ok) {
            target.delete()
            ok = fallbackStreamCopy(src, target, cb)
        }
        if (ok && src.length() != target.length()) {
            ok = false
        }
        if (!ok) {
            target.delete()
            return false
        }
        if (target != dst) {
            if (dst.exists() && !dst.delete()) {
                // Fall back to rename-overwrite if delete failed
            }
            if (!target.renameTo(dst)) {
                val moved = fallbackStreamCopy(target, dst, NOOP) && dst.length() == src.length()
                target.delete()
                if (!moved) return false
            }
        }
        runCatching { dst.setLastModified(src.lastModified()) }
        return true
    }

    private fun fallbackStreamCopy(src: File, dst: File, cb: Cb): Boolean = try {
        val buf = ByteArray(512 * 1024)
        var total = 0L
        FileInputStream(src).use { inp ->
            FileOutputStream(dst).use { out ->
                // Try NIO zero-copy FileChannel first in 1 MB chunks for speed
                val inCh = inp.channel
                val outCh = out.channel
                val sz = inCh.size()
                if (sz > 0L && tryChannelTransfer(inCh, outCh, sz, cb)) {
                    total = sz
                } else {
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        if (!cb.onBytes(n.toLong())) return false
                    }
                }
            }
        }
        total == src.length()
    } catch (_: Exception) {
        dst.delete()
        false
    }

    private fun tryChannelTransfer(inCh: FileChannel, outCh: FileChannel, size: Long, cb: Cb): Boolean {
        return try {
            var pos = 0L
            while (pos < size) {
                val step = minOf(1024L * 1024L, size - pos)
                val n = inCh.transferTo(pos, step, outCh)
                if (n <= 0L) return pos == size
                pos += n
                if (!cb.onBytes(n)) return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun copyTree(src: File, dst: File, cb: Cb, replace: Boolean = false): Boolean {
        if (src.isDirectory) {
            if (!dst.mkdirs() && !dst.isDirectory) return false
            val children = src.listFiles() ?: emptyArray()
            for (c in children) {
                if (cb is Transfer && cb.cancelled) return false
                if (!copyTree(c, File(dst, c.name), cb, replace)) return false
            }
            return true
        }
        return copySingleFile(src, dst, cb, replace)
    }

    /** Moves directory or file cleanly: atomic renameTo first, else per-file copy + verified delete. */
    fun moveTree(src: File, dst: File, cb: Cb, replace: Boolean = false): Boolean {
        if (!dst.exists() && src.renameTo(dst)) {
            val sz = sizeOf(dst)
            if (cb is Transfer) cb.setCurrentFile(dst.name)
            cb.onBytes(maxOf(sz, 1L))
            return true
        }
        if (src.isDirectory) {
            if (!dst.mkdirs() && !dst.isDirectory) return false
            val children = src.listFiles() ?: emptyArray()
            for (c in children) {
                if (cb is Transfer && cb.cancelled) return false
                if (!moveTree(c, File(dst, c.name), cb, replace)) return false
            }
            return (src.listFiles()?.isEmpty() == true) && src.delete()
        }
        if (copySingleFile(src, dst, cb, replace)) {
            return src.delete()
        }
        return false
    }

    /** Copy or move with live speed meter & background support. Asks Replace / Keep both / Skip when names clash. */
    fun transfer(act: Activity, srcs0: List<File>, destDir: File, move: Boolean, done: () -> Unit) {
        val srcs = srcs0.filter { !(move && it.parentFile == destDir) }
        if (srcs.isEmpty()) { done(); return }
        val clashes = srcs.filter { File(destDir, it.name).exists() }
        if (clashes.isEmpty()) { run(act, srcs, destDir, move, false, done); return }
        AlertDialog.Builder(act).setTitle("${clashes.size} item(s) already exist")
            .setMessage("In \"${destDir.name}\": " + clashes.take(3).joinToString { it.name } + if (clashes.size > 3) "\u2026" else "")
            .setPositiveButton("Replace") { _, _ -> run(act, srcs, destDir, move, true, done) }
            .setNeutralButton("Keep both") { _, _ -> run(act, srcs, destDir, move, false, done) }
            .setNegativeButton("Skip") { _, _ ->
                val rest = srcs.filter { it !in clashes }
                if (rest.isEmpty()) done() else run(act, rest, destDir, move, false, done)
            }.show()
    }

    private fun run(act: Activity, srcs: List<File>, destDir: File, move: Boolean, replace: Boolean, done: () -> Unit) {
        val app = act.applicationContext
        val actRef = WeakReference(act)
        val main = Handler(Looper.getMainLooper())
        val t = Transfer(act, if (move) "Moving\u2026" else "Copying\u2026", 0L)
        t.show()

        transferExec.execute {
            val total = srcs.sumOf { sizeOf(it) }
            t.setTotal(total)

            var failed = 0
            val touchedPaths = ArrayList<String>(srcs.size)
            for (s in srcs) {
                if (t.cancelled) break
                if (s.isDirectory && isSelfOrDescendant(s, destDir)) {
                    failed++
                    continue
                }
                var dst = File(destDir, s.name)
                if (dst.exists() && !replace) {
                    dst = unique(destDir, s.name)
                }
                val ok = if (move) {
                    moveTree(s, dst, t, replace)
                } else {
                    copyTree(s, dst, t, replace)
                }
                if (ok) {
                    touchedPaths.add(dst.path)
                    if (move) touchedPaths.add(s.path)
                } else {
                    failed++
                }
            }

            if (touchedPaths.isNotEmpty()) {
                runCatching {
                    MediaScannerConnection.scanFile(app, touchedPaths.toTypedArray(), null, null)
                }
                Scan.invalidate()
            }

            val msg = t.finish()
            val statusTxt = (if (t.cancelled) "Cancelled · " else "") + msg + if (failed > 0) " · $failed failed" else ""
            main.post {
                Toast.makeText(app, statusTxt, Toast.LENGTH_LONG).show()
                val curAct = actRef.get()
                if (curAct != null && !curAct.isFinishing && !curAct.isDestroyed) {
                    done()
                }
            }
        }
    }
}
