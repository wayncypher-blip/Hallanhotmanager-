package com.hallan.hotmanager

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build

object Th {
    class T(val name: String, val dark: Boolean, b: String, s: String, t: String, u: String, br: String, a: String) {
        val bg = Color.parseColor(b); val surface = Color.parseColor(s); val text = Color.parseColor(t)
        val sub = Color.parseColor(u); val bar = Color.parseColor(br); val accent = Color.parseColor(a)
    }

    val all = listOf(
        T("Light", false, "#FFFFFF", "#F1F2F5", "#14161B", "#6B7280", "#14161B", "#FF5A1F"),
        T("Dark", true, "#121316", "#1E2025", "#ECEDEF", "#9AA0A6", "#0B0C0E", "#FF5A1F"),
        T("AMOLED Black", true, "#000000", "#121212", "#FFFFFF", "#9AA0A6", "#000000", "#FF5A1F"),
        T("Ocean", true, "#0B1C2C", "#12304A", "#E6F1FA", "#8FB3CF", "#081521", "#29B6F6"),
        T("Forest", true, "#0F1F17", "#1A3326", "#E8F5EC", "#8FB89F", "#0A1610", "#43D17A"),
        T("Sunset", false, "#FFF4EC", "#FFE3D0", "#3A1D10", "#8A5A44", "#C2410C", "#EA580C"),
        T("Royal Purple", true, "#17101F", "#271A38", "#F1E9FA", "#B39DCC", "#100A17", "#A855F7"),
        T("Rose", false, "#FFF1F4", "#FFDDE5", "#3B1220", "#8F5266", "#BE123C", "#E11D48"),
        T("Crimson Red", true, "#140709", "#240E12", "#FFF1F2", "#FDA4AF", "#0E0507", "#EF4444"),
        T("Dark Pink", true, "#160A13", "#271222", "#FDF2F8", "#F9A8D4", "#0F060D", "#EC4899"),
        T("MWC Cyber", true, "#060913", "#0D1326", "#E6F4FF", "#94A3B8", "#040710", "#00D4FF"),
    )

    /** Special mode indices: -1 = Follow System, -2 = Material You Dynamic (Android 12+). */
    const val MODE_SYSTEM = -1
    const val MODE_DYNAMIC = -2

    var idx = 0
    @Volatile private var active: T = all[0]
    val cur: T get() = active

    fun load(c: Context) {
        idx = U.prefs(c).getInt("theme", MODE_SYSTEM)
        active = resolve(c, idx)
    }

    fun set(c: Context, i: Int) {
        idx = i
        U.prefs(c).edit().putInt("theme", i).apply()
        active = resolve(c, i)
    }

    private fun isSystemDark(c: Context): Boolean =
        (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun hex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

    private fun resolve(c: Context, mode: Int): T {
        val sysDark = isSystemDark(c)
        return when (mode) {
            MODE_SYSTEM -> if (sysDark) all[1] else all[0]
            MODE_DYNAMIC -> {
                val base = if (sysDark) all[1] else all[0]
                if (Build.VERSION.SDK_INT >= 31) {
                    val accent = runCatching { c.getColor(android.R.color.system_accent1_500) }.getOrDefault(base.accent)
                    T(
                        "Material You", sysDark,
                        hex(base.bg), hex(base.surface), hex(base.text),
                        hex(base.sub), hex(base.bar), hex(accent)
                    )
                } else base
            }
            else -> all[mode.coerceIn(all.indices)]
        }
    }
}
