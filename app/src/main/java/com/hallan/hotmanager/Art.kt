package com.hallan.hotmanager

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.LruCache
import java.io.File

/** Album art: embedded picture first, then cover.jpg / folder.jpg etc. in the same folder. */
object Art {
    private val cache = LruCache<String, Bitmap>(24)
    private val misses = HashSet<String>()
    private val names = setOf("cover.jpg", "cover.jpeg", "cover.png", "folder.jpg", "folder.png", "album.jpg", "albumart.jpg", "front.jpg")

    private fun decode(data: ByteArray, max: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        var s = 1
        while (o.outWidth / s > max * 2 || o.outHeight / s > max * 2) s *= 2
        return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    @Synchronized
    fun get(path: String, max: Int = 512): Bitmap? {
        cache.get(path)?.let { return it }
        if (path in misses) return null
        var bmp: Bitmap? = null
        runCatching {
            val r = MediaMetadataRetriever()
            try { r.setDataSource(path); r.embeddedPicture?.let { bmp = decode(it, max) } } finally { r.release() }
        }
        if (bmp == null) runCatching {
            File(path).parentFile?.listFiles()?.firstOrNull { it.name.lowercase() in names }?.let { bmp = decode(it.readBytes(), max) }
        }
        val b = bmp
        if (b != null) cache.put(path, b) else misses.add(path)
        return b
    }
}
