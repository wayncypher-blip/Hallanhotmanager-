package com.hallan.hotmanager

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * App-wide typographic system. Inter, Space Grotesk, and JetBrains Mono are bundled
 * in assets/fonts (SIL Open Font License); additional system families are available.
 */
object Fonts {
    class F(val name: String, val sample: String, val regular: String?, val bold: String?, val family: String?)

    val all = listOf(
        F("Inter", "Balanced editorial sans-serif (Default)", "Inter-Regular.ttf", "Inter-Bold.ttf", null),
        F("Space Grotesk", "Modern geometric display typography", "SpaceGrotesk-Regular.ttf", "SpaceGrotesk-Bold.ttf", null),
        F("JetBrains Mono", "Precision monospaced technical font", "JetBrainsMono-Regular.ttf", "JetBrainsMono-Bold.ttf", null),
        F("Roboto", "Standard system sans-serif", null, null, "sans-serif"),
        F("Condensed", "Compact high-density sans-serif", null, null, "sans-serif-condensed"),
        F("Serif", "Classic high-contrast editorial serif", null, null, "serif"),
        F("Humanist", "Clean rounded casual family", null, null, "casual"),
    )

    var idx = 0
    private var reg: Typeface = Typeface.DEFAULT
    private var bold: Typeface = Typeface.DEFAULT_BOLD
    private val loaded = HashMap<Int, Pair<Typeface, Typeface>>()

    private fun build(c: Context, i: Int): Pair<Typeface, Typeface> = loaded.getOrPut(i) {
        val f = all[i.coerceIn(all.indices)]
        fun asset(n: String?): Typeface? = try { n?.let { Typeface.createFromAsset(c.applicationContext.assets, "fonts/$it") } } catch (_: Exception) { null }
        val r = asset(f.regular) ?: Typeface.create(f.family ?: "sans-serif", Typeface.NORMAL)
        val b = asset(f.bold) ?: Typeface.create(f.family ?: "sans-serif", Typeface.BOLD)
        r to b
    }

    fun load(c: Context) {
        idx = U.prefs(c).getInt("font", 0).coerceIn(all.indices)
        val p = build(c, idx); reg = p.first; bold = p.second
    }

    fun set(c: Context, i: Int) { U.prefs(c).edit().putInt("font", i).apply(); load(c) }

    fun preview(c: Context, i: Int, bold: Boolean = false): Typeface = build(c, i).let { if (bold) it.second else it.first }

    fun face(style: Int): Typeface = if (style and Typeface.BOLD != 0) bold else reg

    fun apply(tv: TextView) {
        if (tv.tag != "noscale") {
            val scale = UiScale.textScale
            val prevApplied = tv.getTag(R.id.tag_applied_text_px) as? Float
            val curPx = tv.textSize
            val basePx = if (prevApplied != null && kotlin.math.abs(curPx - prevApplied) < 0.5f) {
                (tv.getTag(R.id.tag_base_text_px) as? Float) ?: curPx
            } else {
                curPx
            }
            tv.setTag(R.id.tag_base_text_px, basePx)
            val targetPx = basePx * scale
            if (kotlin.math.abs(curPx - targetPx) >= 0.25f) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetPx)
            }
            tv.setTag(R.id.tag_applied_text_px, tv.textSize)
        }
        if (tv.typeface === Typeface.MONOSPACE || tv.tag == "nofont") return
        val st = tv.typeface?.style ?: Typeface.NORMAL
        tv.typeface = face(st)
        tv.includeFontPadding = false
        val sp = tv.textSize / tv.resources.displayMetrics.scaledDensity
        if (tv.tag == "eyebrow") {
            tv.letterSpacing = 0.08f
        } else if ((st and Typeface.BOLD) != 0 && sp >= 18f) {
            tv.letterSpacing = -0.02f
        } else if (tv.letterSpacing == 0f) {
            tv.letterSpacing = 0.005f
        }
    }

    /** Applies the chosen font and clean tracking to every TextView under [v]. */
    fun apply(v: View) {
        if (v is TextView) apply(v)
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) apply(v.getChildAt(i))
            v.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) { child?.let { apply(it) } }
                override fun onChildViewRemoved(parent: View?, child: View?) {}
            })
        }
    }
}
