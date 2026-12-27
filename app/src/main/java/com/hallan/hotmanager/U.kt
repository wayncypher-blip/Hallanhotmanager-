package com.hallan.hotmanager

import android.content.Context
import java.io.File
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils

object U {
    val TEXT = setOf("txt","md","markdown","log","json","jsonc","xml","csv","html","htm","css","scss","sass","less",
        "js","jsx","mjs","cjs","ts","tsx","java","kt","kts","c","cpp","cc","cxx","h","hpp","hh","cs",
        "py","pyw","pyi","rb","go","rs","php","swift","dart","sql","lua","pl","scala","groovy",
        "sh","bash","zsh","bat","ps1","mk","cmake","ini","conf","yml","yaml","toml","properties","gradle","srt","cfg","env","svg","vue","svelte","diff","patch","tex")
    private val TEXT_NAMES = setOf("dockerfile","containerfile","makefile","cmakelists.txt","procfile","readme","license","changelog",".gitignore",".gitattributes",".editorconfig",".env",".bashrc",".zshrc")
    fun isTextFile(f: File): Boolean = ext(f.name) in TEXT || f.name.lowercase() in TEXT_NAMES
    val AUDIO = setOf("mp3","wav","m4a","aac","ogg","flac","opus","amr","wma")
    val VIDEO = setOf("mp4","mkv","3gp","avi","mov","webm","flv","ts","m4v")
    val IMAGE = setOf("jpg","jpeg","png","gif","webp","bmp","heic")

    fun prefs(c: Context) = c.getSharedPreferences("hhm", 0)
    fun ext(n: String) = n.substringAfterLast('.', "").lowercase()
    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()
    fun fDp(c: Context, v: Int, minDp: Int = 1) = dp(c, (v * UiScale.folderScale).toInt().coerceAtLeast(minDp))
    fun fRaw(v: Int, minDp: Int = 1) = (v * UiScale.folderScale).toInt().coerceAtLeast(minDp)
    fun tDp(c: Context, v: Int, minDp: Int = 1) = dp(c, (v * UiScale.textScale).toInt().coerceAtLeast(minDp))

    fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < 3) { v /= 1024; i++ }
        return String.format("%.1f %s", v, u[i])
    }

    fun time(ms: Long): String {
        val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
    }

    fun icon(name: String, dir: Boolean): String {
        if (dir) return "DIR"
        val e = ext(name)
        return when {
            e in IMAGE -> "IMG"; e in AUDIO -> "AUD"; e in VIDEO -> "VID"
            e in setOf("zip", "rar", "7z", "tar", "gz") -> "ZIP"; e == "apk" -> "APK"; e == "pdf" -> "PDF"
            e in TEXT -> "TXT"; else -> "FILE"
        }
    }

    fun round(c: Context, color: Int, r: Int = 16) = GradientDrawable().apply { cornerRadius = dp(c, r).toFloat(); setColor(color) }

    /** Surface card drawable with a subtle hairline perimeter for crisp elevation contrast. */
    fun cardBg(c: Context, color: Int = Th.cur.surface, r: Int = 16): GradientDrawable {
        val strokeCol = ColorUtils.blendARGB(Th.cur.text, color, 0.88f)
        return GradientDrawable().apply {
            cornerRadius = dp(c, r).toFloat()
            setColor(color)
            setStroke(1, strokeCol)
        }
    }

    fun text(c: Context, s: String, size: Float = 15f, color: Int = Th.cur.text) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color)
        setLineSpacing(dp(c, 2).toFloat(), 1.05f)
        Fonts.apply(this)
    }

    fun eyebrow(c: Context, s: String, color: Int = Th.cur.accent) = TextView(c).apply {
        text = s.uppercase()
        textSize = 11f
        tag = "eyebrow"
        setTextColor(color)
        typeface = Fonts.face(Typeface.BOLD)
        letterSpacing = 0.08f
        includeFontPadding = false
    }

    fun button(c: Context, label: String, onClick: () -> Unit) = TextView(c).apply {
        text = label; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; contentDescription = label; isClickable = true; isFocusable = true
        setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12)); Fonts.apply(this)
        typeface = Fonts.face(Typeface.BOLD)
        letterSpacing = 0.01f
        background = ripple(c, round(c, Th.cur.accent, 14), 0x55FFFFFF)
        setOnClickListener { onClick() }; Anim.press(this, 0.96f)
    }

    fun tile(c: Context, label: String) = TextView(c).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER; setTextColor(Th.cur.text); contentDescription = label; Fonts.apply(this)
        setPadding(dp(c, 6), dp(c, 20), dp(c, 6), dp(c, 20)); background = ripple(c, cardBg(c, Th.cur.surface), (Th.cur.accent and 0xFFFFFF) or 0x33000000)
    }

    /** Rounded gradient background used behind white icons (file types, home tiles, contact rows). */
    fun tileBg(c: Context, color: Int, r: Int = 12): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(ColorUtils.blendARGB(color, Color.WHITE, 0.22f), ColorUtils.blendARGB(color, Color.BLACK, 0.18f)))
            .apply { cornerRadius = dp(c, r).toFloat() }

    /** A gradient tile holding a white vector icon. */
    fun iconTile(c: Context, icon: String, color: Int, sizeDp: Int, radius: Int = 12): View = FrameLayout(c).apply {
        background = tileBg(c, color, radius)
        addView(Icons.IconView(c, icon, Color.WHITE), FrameLayout.LayoutParams(dp(c, sizeDp * 58 / 100), dp(c, sizeDp * 58 / 100), Gravity.CENTER))
    }

    fun fileIcon(name: String, dir: Boolean): String {
        if (dir) return "folder"
        val e = ext(name)
        return when {
            e in IMAGE -> "image"; e in AUDIO -> "music"; e in VIDEO -> "film"
            e in setOf("zip", "rar", "7z", "tar", "gz") -> "archive"; e == "apk" -> "box"
            else -> "doc"
        }
    }

    /** Wraps [base] in a touch ripple of [color] so taps give visible feedback. */
    fun ripple(c: Context, base: Drawable?, color: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(color), base, if (base == null) ColorDrawable(Color.WHITE) else null)

    /** Round, rippling icon button used in the top bars. */
    fun iconButton(c: Context, name: String, desc: String, tint: Int = Color.WHITE, bg: Int = 0x26FFFFFF, rip: Int = 0x66FFFFFF, onClick: () -> Unit): View =
        FrameLayout(c).apply {
            val circle = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
            background = RippleDrawable(ColorStateList.valueOf(rip), circle, null)
            contentDescription = desc; isClickable = true; isFocusable = true
            addView(Icons.IconView(c, name, tint), FrameLayout.LayoutParams(dp(c, 22), dp(c, 22), Gravity.CENTER))
            setOnClickListener { onClick() }
            setOnLongClickListener { android.widget.Toast.makeText(c, desc, android.widget.Toast.LENGTH_SHORT).show(); true }
            Anim.press(this, 0.86f)
        }

    fun bar(c: Context, title: String, actions: List<Pair<String, () -> Unit>>): LinearLayout = LinearLayout(c).apply {
        val t = Th.cur
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(t.bar, ColorUtils.blendARGB(t.bar, t.accent, 0.30f)))
        elevation = dp(c, 6).toFloat()
        setPadding(dp(c, 16), dp(c, 10), dp(c, 10), dp(c, 10))
        addView(TextView(c).apply {
            text = title; textSize = 19f; setTextColor(Color.WHITE); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            Fonts.apply(this); typeface = Fonts.face(Typeface.BOLD)
            letterSpacing = -0.015f
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actions.forEach { (label, fn) ->
            val icon = Icons.nameFor(label)
            if (icon != null) {
                addView(iconButton(c, icon, Icons.labels[icon] ?: label, onClick = fn), LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)).apply { leftMargin = dp(c, 6) })
            } else {
                addView(TextView(c).apply {
                    text = label; textSize = 18f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; contentDescription = label; isClickable = true; isFocusable = true
                    background = RippleDrawable(ColorStateList.valueOf(0x66FFFFFF), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x26FFFFFF) }, null)
                    setOnClickListener { fn() }
                }, LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)).apply { leftMargin = dp(c, 6) })
            }
        }
    }
}

object UiScale {
    val TEXT_OPTIONS = listOf(
        "Normal (100%)" to 1.0f,
        "Reduced (86%)" to 0.86f,
        "Small (76%)" to 0.76f,
        "Extra Small (66%)" to 0.66f,
    )
    val FOLDER_OPTIONS = listOf(
        "Normal (100%)" to 1.0f,
        "Reduced (82%)" to 0.82f,
        "Compact (68%)" to 0.68f,
        "Mini (56%)" to 0.56f,
    )

    @Volatile var textScale = 1.0f
        private set
    @Volatile var folderScale = 1.0f
        private set

    fun load(c: Context) {
        val p = U.prefs(c)
        textScale = p.getFloat("text_scale", 1.0f).coerceIn(0.60f, 1.15f)
        folderScale = p.getFloat("folder_scale", 1.0f).coerceIn(0.50f, 1.15f)
    }

    fun setText(c: Context, scale: Float) {
        val s = scale.coerceIn(0.60f, 1.15f)
        U.prefs(c).edit().putFloat("text_scale", s).apply()
        textScale = s
    }

    fun setFolder(c: Context, scale: Float) {
        val s = scale.coerceIn(0.50f, 1.15f)
        U.prefs(c).edit().putFloat("folder_scale", s).apply()
        folderScale = s
    }

    fun isReduced(): Boolean = textScale < 0.99f || folderScale < 0.99f

    fun toggleReduced(c: Context) {
        if (isReduced()) {
            setText(c, 1.0f)
            setFolder(c, 1.0f)
        } else {
            setText(c, 0.76f)
            setFolder(c, 0.68f)
        }
    }

    fun textPct(): Int = kotlin.math.round(textScale * 100f).toInt()
    fun folderPct(): Int = kotlin.math.round(folderScale * 100f).toInt()

    fun textDesc(): String = TEXT_OPTIONS.firstOrNull { kotlin.math.abs(it.second - textScale) < 0.02f }?.first ?: "Custom (${textPct()}%)"
    fun folderDesc(): String = FOLDER_OPTIONS.firstOrNull { kotlin.math.abs(it.second - folderScale) < 0.02f }?.first ?: "Custom (${folderPct()}%)"

    fun sig(): String = "${textPct()}_${folderPct()}"
}
