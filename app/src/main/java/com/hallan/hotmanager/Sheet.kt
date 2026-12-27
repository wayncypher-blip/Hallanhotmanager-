package com.hallan.hotmanager

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView

/** A rounded bottom sheet of icon + label rows (used for "More" menus). */
object Sheet {
    class Row(val icon: String, val label: String, val color: Int = 0, val danger: Boolean = false, val fn: () -> Unit)

    fun show(a: Activity, title: String?, rows: List<Row>) {
        val t = Th.cur
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(a, 12), U.dp(a, 14), U.dp(a, 12), U.dp(a, 8))
            background = U.round(a, t.bg, 24)
        }
        if (title != null) col.addView(U.text(a, title, 17f).apply {
            setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(U.dp(a, 8), 0, U.dp(a, 8), U.dp(a, 8))
        })
        val palette = intArrayOf(0xFF42A5F5.toInt(), 0xFF26A69A.toInt(), 0xFFFFA726.toInt(), 0xFF8E7CFF.toInt(), 0xFFEC407A.toInt(), 0xFF66BB6A.toInt())
        rows.forEachIndexed { i, r ->
            col.addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(a, 8), U.fDp(a, 9, 5), U.dp(a, 8), U.fDp(a, 9, 5))
                background = U.ripple(a, null, 0x22000000)
                val c = if (r.danger) 0xFFE53935.toInt() else if (r.color != 0) r.color else palette[i % palette.size]
                val sTileDp = U.fRaw(38, 26)
                addView(U.iconTile(a, r.icon, c, sTileDp, U.fRaw(12, 8)), LinearLayout.LayoutParams(U.dp(a, sTileDp), U.dp(a, sTileDp)))
                addView(U.text(a, r.label, 15f, if (r.danger) c else t.text).apply { setPadding(U.dp(a, 14), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { d.dismiss(); r.fn() }
            })
        }
        Fonts.apply(col); d.setContentView(ScrollView(a).apply { addView(col) })
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((a.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        d.show()
    }
}
