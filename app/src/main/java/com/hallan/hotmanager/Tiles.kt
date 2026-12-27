package com.hallan.hotmanager

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import java.io.File

/** Small file preview tiles: a real thumbnail for photos, videos, music and apps, otherwise a coloured icon. */
object Tiles {
    private fun tint(f: File): Int { val e = U.ext(f.name)
        return when { e in U.IMAGE -> 0xFFFF7043.toInt(); e in U.AUDIO -> 0xFFFFCA28.toInt(); e in U.VIDEO -> 0xFF26A69A.toInt(); e == "apk" -> 0xFF42A5F5.toInt()
            e == "pdf" -> 0xFFEF5350.toInt(); e in setOf("zip", "rar", "7z") -> 0xFF66BB6A.toInt(); else -> 0xFF90A4AE.toInt() } }

    fun thumb(c: Context, f: File, sizeDp: Int, heightDp: Int = sizeDp): View {
        Thumbs.appCtx = c.applicationContext
        val box = FrameLayout(c).apply { background = U.tileBg(c, tint(f), 10) }
        box.addView(Icons.IconView(c, U.fileIcon(f.name, false), Color.WHITE), FrameLayout.LayoutParams(U.dp(c, minOf(sizeDp, heightDp) * 5 / 10), U.dp(c, minOf(sizeDp, heightDp) * 5 / 10), Gravity.CENTER))
        val iv = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; tag = f.path
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, U.dp(c, 10).toFloat()) }
            }
        }
        box.addView(iv, FrameLayout.LayoutParams(-1, -1))
        val e = U.ext(f.name)
        if (e in U.IMAGE || e in U.VIDEO || e in U.AUDIO || e == "apk")
            Thumbs.load(f.path, maxOf(sizeDp, heightDp) * 3, { iv.tag == f.path }) { b -> if (iv.tag == f.path) iv.setImageBitmap(b) }
        return box
    }
}
