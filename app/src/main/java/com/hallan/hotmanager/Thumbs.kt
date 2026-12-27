package com.hallan.hotmanager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process as AndroidProcess
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Async, cached thumbnails for photos, videos (frame) and music (cover art). */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(3) { r ->
        Thread({ AndroidProcess.setThreadPriority(AndroidProcess.THREAD_PRIORITY_BACKGROUND); r.run() }, "hhm-thumbs").apply { isDaemon = true }
    }
    @Volatile var appCtx: Context? = null
    private val covers = ConcurrentHashMap<String, String>()

    /** Newest photo/video inside a folder (looks one sub-folder deep) used as the folder's cover. */
    private fun findCover(dir: File, depth: Int): String? {
        val list = dir.listFiles() ?: return null
        list.filter { it.isFile && U.ext(it.name) in U.IMAGE && it.length() >= 4096 }.maxByOrNull { it.lastModified() }?.let { return it.path }
        list.filter { it.isFile && U.ext(it.name) in U.VIDEO }.maxByOrNull { it.lastModified() }?.let { return it.path }
        if (depth > 0) for (d in list.filter { it.isDirectory && !it.name.startsWith(".") }.take(8)) findCover(d, depth - 1)?.let { return it }
        return null
    }

    private fun cover(path: String): String? {
        covers[path]?.let { return it.ifEmpty { null } }
        val c = findCover(File(path), 1); covers[path] = c ?: ""; return c
    }

    private fun apk(path: String, px: Int): Bitmap? {
        val c = appCtx ?: return null
        val pm = c.packageManager
        val ai = pm.getPackageArchiveInfo(path, 0)?.applicationInfo ?: return null
        ai.sourceDir = path; ai.publicSourceDir = path
        return ai.loadIcon(pm).toBitmap(px, px)
    }
    private val ui = Handler(Looper.getMainLooper())

    /** `still()` lets us skip work for rows that were recycled; `done` runs on the UI thread. */
    fun load(path: String, px: Int, still: () -> Boolean, done: (Bitmap) -> Unit) {
        val key = "$path@$px"
        cache.get(key)?.let { done(it); return }
        pool.execute {
            if (!still()) return@execute
            val b = runCatching { make(path, px) }.getOrNull() ?: return@execute
            cache.put(key, b)
            ui.post { if (still()) done(b) }
        }
    }

    private fun make(path: String, px: Int): Bitmap? {
        if (File(path).isDirectory) { val c = cover(path) ?: return null; return make(c, px) }
        val e = U.ext(path.substringAfterLast('/'))
        return when {
            e == "apk" -> apk(path, px)
            e in U.IMAGE -> thumb(path, px)
            e in U.VIDEO -> video(path, px)
            e in U.AUDIO -> Art.get(path, px)
            else -> null
        }
    }

    private fun orientation(path: String): Int =
        runCatching { ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)

    private fun upright(b: Bitmap, path: String): Bitmap {
        val deg = when (orientation(path)) { 6 -> 90; 3 -> 180; 8 -> 270; else -> 0 }
        return if (deg == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
    }

    /** Smallest decode whose shorter side is still >= px (for cropped square thumbnails). */
    private fun thumb(path: String, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
        val ext = U.ext(path.substringAfterLast('/'))
        val use565 = ext == "jpg" || ext == "jpeg" || ext == "bmp"
        val opts = BitmapFactory.Options().apply {
            inSampleSize = s
            if (use565) inPreferredConfig = Bitmap.Config.RGB_565
        }
        val b = BitmapFactory.decodeFile(path, opts) ?: return null
        return upright(b, path)
    }

    /** Full-screen decode for the viewer: longest side kept <= maxSide. */
    fun full(path: String, maxSide: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) null else {
            var s = 1
            while (maxOf(o.outWidth, o.outHeight) / s > maxSide) s *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })?.let { upright(it, path) }
        }
    } catch (e: OutOfMemoryError) { null }

    fun rotate(b: Bitmap, deg: Int): Bitmap =
        if (deg % 360 == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true)

    private fun video(path: String, px: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(path)
            val f = if (Build.VERSION.SDK_INT >= 27) {
                runCatching { r.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, px * 2, px * 2) }.getOrNull()
                    ?: r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return null
            val s = px.toFloat() / minOf(f.width, f.height)
            return if (s < 1f) Bitmap.createScaledBitmap(f, (f.width * s).toInt().coerceAtLeast(1), (f.height * s).toInt().coerceAtLeast(1), true) else f
        } finally { r.release() }
    }
}
