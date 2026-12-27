package com.hallan.hotmanager

import android.content.Context
import android.text.TextUtils
import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

class FileItem(val name: String, val path: String, val dir: Boolean, val size: Long, val mtime: Long, val count: Int = -1)

class FileAdapter(private val ctx: Context, private val items: List<FileItem>, private val selected: Set<String>) : BaseAdapter() {
    var grid = false
    private val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
    init { Thumbs.appCtx = ctx.applicationContext }

    private class H(val root: LinearLayout, val box: View, val emoji: Icons.IconView, val iv: ImageView, val badge: View, val name: TextView, val info: TextView?, val grid: Boolean, val sel: FrameLayout, val selIcon: Icons.IconView, val scaleSig: String, val radiusDp: Int)

    private var maxSeen = -1
    /** Call when a new list is shown so its rows animate in again. */
    fun resetReveal() { maxSeen = -1 }

    private fun tint(f: FileItem): Int {
        val e = U.ext(f.name)
        return when {
            f.dir -> 0xFFFFA726.toInt(); e in U.IMAGE -> 0xFFFF7043.toInt(); e in U.AUDIO -> 0xFFFFCA28.toInt()
            e in U.VIDEO -> 0xFF26A69A.toInt(); e == "apk" -> 0xFF42A5F5.toInt(); e in U.TEXT -> 0xFF8D6E63.toInt()
            e in setOf("zip", "rar", "7z", "tar", "gz") -> 0xFF66BB6A.toInt(); e == "pdf" -> 0xFFEF5350.toInt()
            else -> 0xFF90A4AE.toInt()
        }
    }

    override fun getCount() = items.size
    override fun getItem(p: Int): Any = items[p]
    override fun getItemId(p: Int) = p.toLong()

    private fun make(): H {
        val t = Th.cur
        val radiusDp = U.fRaw(12, 7)
        val sig = UiScale.sig()
        val box = FrameLayout(ctx).apply { background = U.round(ctx, t.surface, radiusDp) }
        val emoji = Icons.IconView(ctx, "doc", android.graphics.Color.WHITE)
        val iv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, U.dp(ctx, radiusDp).toFloat()) }
            }
            clipToOutline = true
        }
        val badgeSz = U.fDp(ctx, 14, 9)
        val badge = FrameLayout(ctx).apply {
            visibility = View.GONE; background = U.round(ctx, 0xAA000000.toInt(), 8); setPadding(U.fDp(ctx, 4, 2), U.fDp(ctx, 3, 2), U.fDp(ctx, 4, 2), U.fDp(ctx, 3, 2))
            addView(Icons.IconView(ctx, "folder", android.graphics.Color.WHITE), FrameLayout.LayoutParams(badgeSz, badgeSz))
        }
        val sz = if (grid) U.fDp(ctx, 40, 22) else U.fDp(ctx, 28, 16)
        box.addView(emoji, FrameLayout.LayoutParams(sz, sz, Gravity.CENTER)); box.addView(iv, FrameLayout.LayoutParams(-1, -1))
        box.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(U.fDp(ctx, 4, 2), 0, 0, U.fDp(ctx, 4, 2)) })
        // Selection marker: a ring that fills with a check mark when the item is selected.
        val selIcon = Icons.IconView(ctx, "check", android.graphics.Color.WHITE)
        val selBox = U.fDp(ctx, 22, 16)
        val selCheck = U.fDp(ctx, 14, 10)
        val sel = FrameLayout(ctx).apply { visibility = View.GONE; addView(selIcon, FrameLayout.LayoutParams(selCheck, selCheck, Gravity.CENTER)) }
        box.addView(sel, FrameLayout.LayoutParams(selBox, selBox, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, U.fDp(ctx, 4, 2), U.fDp(ctx, 4, 2)) })
        val name = TextView(ctx).apply { setTextColor(t.text); ellipsize = TextUtils.TruncateAt.END }
        val root = LinearLayout(ctx)
        if (grid) {
            root.orientation = LinearLayout.VERTICAL; root.setPadding(U.fDp(ctx, 5, 3), U.fDp(ctx, 6, 3), U.fDp(ctx, 5, 3), U.fDp(ctx, 4, 2))
            name.textSize = 12f; name.gravity = Gravity.CENTER; name.maxLines = 2
            val boxH = U.fDp(ctx, 88, 44)
            val textPad = U.tDp(ctx, 48, 28)
            root.addView(box, LinearLayout.LayoutParams(-1, boxH))
            root.addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.fDp(ctx, 4, 2) })
            root.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, boxH + textPad)
            Fonts.apply(root); val h = H(root, box, emoji, iv, badge, name, null, true, sel, selIcon, sig, radiusDp); root.tag = h; return h
        }
        root.orientation = LinearLayout.HORIZONTAL; root.gravity = Gravity.CENTER_VERTICAL
        root.setPadding(U.dp(ctx, 14), U.fDp(ctx, 8, 4), U.dp(ctx, 14), U.fDp(ctx, 8, 4))
        val rowBox = U.fDp(ctx, 52, 30)
        root.addView(box, LinearLayout.LayoutParams(rowBox, rowBox).apply { rightMargin = U.fDp(ctx, 14, 9) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        name.textSize = 16f; name.maxLines = 1
        val info = U.text(ctx, "", 12f, t.sub)
        col.addView(name); col.addView(info); root.addView(col)
        Fonts.apply(root); val h = H(root, box, emoji, iv, badge, name, info, false, sel, selIcon, sig, radiusDp); root.tag = h; return h
    }

    override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
        val h = (cv?.tag as? H)?.takeIf { it.grid == grid && it.scaleSig == UiScale.sig() } ?: make()
        val f = items[p]; val t = Th.cur
        h.emoji.set(U.fileIcon(f.name, f.dir))
        h.name.text = if (f.count >= 0 && grid) "${f.name} (${f.count})" else f.name
        h.info?.text = (if (f.count >= 0) "${f.count} item(s)  \u00b7  " else if (f.dir) "" else U.size(f.size) + "  \u00b7  ") + fmt.format(Date(f.mtime))
        val on = f.path in selected
        h.root.background = U.ripple(ctx, if (on) GradientDrawable().apply {
            cornerRadius = U.dp(ctx, 14).toFloat(); setColor((t.accent and 0xFFFFFF) or 0x38000000); setStroke(U.dp(ctx, 2), t.accent)
        } else ColorDrawable(0), (t.accent and 0xFFFFFF) or 0x33000000)
        // Once anything is selected every row shows a ring, so it is obvious what is ticked and what is not.
        if (selected.isNotEmpty()) {
            h.sel.visibility = View.VISIBLE
            h.sel.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (on) setColor(t.accent) else { setColor(0x55000000); setStroke(U.dp(ctx, 2), android.graphics.Color.WHITE) }
            }
            h.selIcon.visibility = if (on) View.VISIBLE else View.INVISIBLE
        } else h.sel.visibility = View.GONE
        h.box.alpha = if (on) 0.85f else 1f
        h.box.background = U.tileBg(ctx, tint(f), h.radiusDp)
        // Rows glide up and fade in the first time they scroll into view.
        h.root.animate().cancel()
        if (p > maxSeen) {
            maxSeen = p
            h.root.alpha = 0f; h.root.translationY = U.dp(ctx, 26).toFloat()
            h.root.animate().alpha(1f).translationY(0f).setDuration(340).setStartDelay(if (p < 12) p * 30L else 0L)
                .setInterpolator(DecelerateInterpolator(1.5f)).start()
        } else { h.root.alpha = 1f; h.root.translationY = 0f }
        h.iv.setImageDrawable(null); h.iv.tag = f.path; h.badge.visibility = View.GONE
        val e = U.ext(f.name)
        if (f.dir || e in U.IMAGE || e in U.VIDEO || e in U.AUDIO || e == "apk")
            Thumbs.load(f.path, if (grid) 240 else 130, { h.iv.tag == f.path }) { b ->
                if (h.iv.tag == f.path) { h.iv.setImageBitmap(b); if (f.dir) h.badge.visibility = View.VISIBLE }
            }
        return h.root
    }
}

class Rows(private val ctx: Context, private val data: List<Pair<String, String>>) : BaseAdapter() {
    var hi = -1
    override fun getCount() = data.size
    override fun getItem(p: Int): Any = data[p]
    override fun getItemId(p: Int) = p.toLong()
    override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
        val t = Th.cur
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(ctx, 16), U.fDp(ctx, 10, 5), U.dp(ctx, 16), U.fDp(ctx, 10, 5))
            addView(U.text(ctx, data[p].first, 16f, if (p == hi) t.accent else t.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (data[p].second.isNotEmpty())
                addView(U.text(ctx, data[p].second, 12f, t.sub).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        }
    }
}
