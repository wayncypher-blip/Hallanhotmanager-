package com.hallan.hotmanager

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.TextWatcher
import android.text.method.KeyListener
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class TextEditorActivity : BaseActivity() {
    private companion object {
        const val MAX = 5 * 1024 * 1024
        const val MAX_HIGHLIGHT_CHARS = 280_000
    }

    private enum class Lang(val label: String, val badge: String, val accent: Int, val kind: String) {
        PYTHON("Python", "PY", 0xFF3B82F6.toInt(), "Code"),
        KOTLIN("Kotlin", "KT", 0xFFA855F7.toInt(), "Code"),
        JAVA("Java", "JAVA", 0xFFF59E0B.toInt(), "Code"),
        JS("JavaScript", "JS", 0xFFEAB308.toInt(), "Code"),
        TS("TypeScript", "TS", 0xFF2563EB.toInt(), "Code"),
        CPP("C / C++", "C++", 0xFF0284C7.toInt(), "Code"),
        CSHARP("C#", "C#", 0xFF7C3AED.toInt(), "Code"),
        GO("Go", "GO", 0xFF06B6D4.toInt(), "Code"),
        RUST("Rust", "RS", 0xFFEA580C.toInt(), "Code"),
        DART("Dart", "DART", 0xFF0D9488.toInt(), "Code"),
        SWIFT("Swift", "SWIFT", 0xFFF97316.toInt(), "Code"),
        PHP("PHP", "PHP", 0xFF6366F1.toInt(), "Code"),
        RUBY("Ruby", "RB", 0xFFDC2626.toInt(), "Code"),
        SQL("SQL", "SQL", 0xFFEC4899.toInt(), "Query"),
        HTML("HTML", "HTML", 0xFFE34F26.toInt(), "Markup"),
        XML("XML / SVG", "XML", 0xFF14B8A6.toInt(), "Markup"),
        CSS("CSS / Style", "CSS", 0xFF38BDF8.toInt(), "Style"),
        JSON("JSON", "JSON", 0xFF22D3EE.toInt(), "Data"),
        YAML("YAML / Config", "CONF", 0xFF84CC16.toInt(), "Config"),
        SHELL("Shell / Script", "SH", 0xFF22C55E.toInt(), "Script"),
        MARKDOWN("Markdown", "MD", 0xFF94A3B8.toInt(), "Docs"),
        DIFF("Diff / Patch", "DIFF", 0xFFFB7185.toInt(), "Patch"),
        TEXT("Plain Text", "TXT", 0xFF64748B.toInt(), "Text");
    }

    private class SynColorSpan(color: Int) : ForegroundColorSpan(color)
    private class SynStyleSpan(style: Int) : StyleSpan(style)
    private class FindMatchSpan(color: Int) : BackgroundColorSpan(color)
    private class SpanSpec(val start: Int, val end: Int, val color: Int, val bold: Boolean = false, val italic: Boolean = false)

    private var path: String? = null
    private var truncated = false
    private var editing = false
    private var wordWrap = true
    private var ideDark = true
    private var lang = Lang.TEXT
    private var userPinnedLang = false

    private lateinit var root: LinearLayout
    private lateinit var et: EditText
    private lateinit var gutterTv: TextView
    private lateinit var dividerView: View
    private lateinit var vScroll: ScrollView
    private lateinit var codeSlot: FrameLayout
    private lateinit var editorShell: LinearLayout
    private lateinit var langStrip: LinearLayout
    private lateinit var langDot: View
    private lateinit var langTitleTv: TextView
    private lateinit var statsTv: TextView
    private lateinit var findBar: LinearLayout
    private lateinit var findEt: EditText
    private lateinit var findCountTv: TextView

    private lateinit var modeBtn: TextView
    private lateinit var saveBtn: TextView
    private lateinit var findBtn: TextView
    private lateinit var wrapBtn: TextView
    private lateinit var themeBtn: TextView

    private var editKeyListener: KeyListener? = null
    private lateinit var codeFace: Typeface
    private val ui = Handler(Looper.getMainLooper())
    private val hlGen = AtomicInteger(0)
    private var applyingSpans = false
    private var pendingHl: Runnable? = null
    private var matches: List<IntRange> = emptyList()
    private var matchIndex = -1

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        path = intent.getStringExtra("path")
        lang = detectLang(path, "")
        wordWrap = lang == Lang.TEXT || lang == Lang.MARKDOWN
        ideDark = true
        codeFace = runCatching { Typeface.createFromAsset(assets, "fonts/JetBrainsMono-Regular.ttf") }.getOrDefault(Typeface.MONOSPACE)

        root = newRoot(path?.let { File(it).name } ?: "New code / text file")

        // Compact VS Code / Android Studio top toolbar
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
        }
        fun pillBtn(label: String, bgColor: Int, txtColor: Int, fn: () -> Unit) = TextView(this).apply {
            text = label; textSize = 12f; setTextColor(txtColor); gravity = Gravity.CENTER
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 11), U.dp(context, 6), U.dp(context, 11), U.dp(context, 6))
            background = U.ripple(context, U.round(context, bgColor, 9), 0x44FFFFFF)
            setOnClickListener { fn() }
        }
        modeBtn = pillBtn("Edit", Th.cur.accent, Color.WHITE) { setEditing(!editing) }
        saveBtn = pillBtn("Save", Th.cur.surface, Th.cur.text) { save() }
        findBtn = pillBtn("Find", Th.cur.surface, Th.cur.text) { toggleFindBar() }
        wrapBtn = pillBtn("Wrap", Th.cur.surface, Th.cur.text) { toggleWrap() }
        themeBtn = pillBtn("Dark", Th.cur.surface, Th.cur.text) { toggleIdeTheme() }

        val gapLp = { w: Int -> LinearLayout.LayoutParams(w, -2).apply { rightMargin = U.dp(this@TextEditorActivity, 6) } }
        bar.addView(modeBtn, gapLp(-2))
        bar.addView(saveBtn, gapLp(-2))
        if (lang == Lang.MARKDOWN) {
            val mdBtn = pillBtn("Preview", Th.cur.surface, Th.cur.text) { showMarkdownPreview() }
            bar.addView(mdBtn, gapLp(-2))
        }
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(findBtn, gapLp(-2))
        bar.addView(wrapBtn, gapLp(-2))
        bar.addView(themeBtn, LinearLayout.LayoutParams(-2, -2))
        root.addView(bar)

        // Language Identification & Status Strip
        langStrip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(context, 12), U.dp(context, 6), U.dp(context, 12), U.dp(context, 6))
        }
        val langPickRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { pickLanguageDialog() }
        }
        langDot = View(this)
        langTitleTv = TextView(this).apply {
            textSize = 11.5f; typeface = Fonts.face(Typeface.BOLD); tag = "nofont"
        }
        langPickRow.addView(langDot, LinearLayout.LayoutParams(U.dp(this, 8), U.dp(this, 8)).apply { rightMargin = U.dp(this@TextEditorActivity, 7) })
        langPickRow.addView(langTitleTv)
        langStrip.addView(langPickRow, LinearLayout.LayoutParams(0, -2, 1f))
        statsTv = TextView(this).apply {
            textSize = 11f; typeface = codeFace; tag = "nofont"
        }
        langStrip.addView(statsTv)
        root.addView(langStrip)

        // Collapsible Find-in-File Bar (Ctrl+F)
        findBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(U.dp(context, 10), U.dp(context, 5), U.dp(context, 10), U.dp(context, 5))
        }
        findEt = EditText(this).apply {
            hint = "Find in file\u2026"; textSize = 13f; setSingleLine(true); tag = "nofont"
            typeface = codeFace
            setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { refreshFindMatches(jumpFirst = true) }
            })
        }
        findCountTv = TextView(this).apply {
            text = "0/0"; textSize = 11f; typeface = codeFace; tag = "nofont"
            setPadding(U.dp(context, 8), 0, U.dp(context, 6), 0)
        }
        fun navBtn(txt: String, fn: () -> Unit) = TextView(this).apply {
            text = txt; textSize = 12f; typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
            setPadding(U.dp(context, 9), U.dp(context, 5), U.dp(context, 9), U.dp(context, 5))
            setOnClickListener { fn() }
        }
        findBar.addView(findEt, LinearLayout.LayoutParams(0, -2, 1f))
        findBar.addView(findCountTv)
        findBar.addView(navBtn("\u25B2") { stepMatch(-1) })
        findBar.addView(navBtn("\u25BC") { stepMatch(1) })
        findBar.addView(navBtn("\u2715") { toggleFindBar(forceClose = true) })
        root.addView(findBar)

        // Code Viewport: Gutter + Divider + Code Pane inside shared ScrollView
        editorShell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        gutterTv = TextView(this).apply {
            typeface = codeFace; textSize = 13.5f; gravity = Gravity.END or Gravity.TOP; tag = "nofont"
            includeFontPadding = false
            setLineSpacing(0f, 1.25f)
            setPadding(U.dp(context, 8), U.dp(context, 10), U.dp(context, 8), U.dp(context, 24))
            minWidth = U.dp(context, 38)
            text = "1"
        }
        dividerView = View(this)
        et = EditText(this).apply {
            typeface = codeFace; textSize = 13.5f; gravity = Gravity.TOP or Gravity.START; background = null; tag = "nofont"
            includeFontPadding = false
            setLineSpacing(0f, 1.25f)
            setPadding(U.dp(context, 10), U.dp(context, 10), U.dp(context, 14), U.dp(context, 24))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = false; maxLines = Int.MAX_VALUE
        }
        editKeyListener = et.keyListener
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (applyingSpans) return
                val cur = s?.toString() ?: ""
                if (!userPinnedLang) {
                    val detected = detectLang(path, cur)
                    if (detected != lang) { lang = detected; updateLangHeader() }
                }
                et.post { syncGutterAndStats() }
                scheduleHighlight(if (cur.length > 4000) 260L else 120L)
                if (findBar.visibility == View.VISIBLE) refreshFindMatches(jumpFirst = false)
            }
        })

        codeSlot = FrameLayout(this)
        val innerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(gutterTv, LinearLayout.LayoutParams(-2, -2))
            addView(dividerView, LinearLayout.LayoutParams(U.dp(this@TextEditorActivity, 1), -1))
            addView(codeSlot, LinearLayout.LayoutParams(0, -2, 1f))
        }
        vScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(innerRow, FrameLayout.LayoutParams(-1, -2))
        }
        editorShell.addView(vScroll, LinearLayout.LayoutParams(-1, -1))
        root.addView(editorShell, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        mountEditorForWrapMode()
        applyIdeTheme()
        updateLangHeader()

        if (path == null) {
            setEditing(true)
            et.post { syncGutterAndStats() }
        } else {
            Thread {
                val bytes = NativeBridge.readBytes(path!!, MAX + 1)
                runOnUiThread {
                    if (bytes == null) { toast("Can't read file"); finish(); return@runOnUiThread }
                    truncated = bytes.size > MAX
                    val content = String(bytes, 0, minOf(bytes.size, MAX), Charsets.UTF_8)
                    if (!userPinnedLang) {
                        lang = detectLang(path, content)
                        wordWrap = lang == Lang.TEXT || lang == Lang.MARKDOWN
                        mountEditorForWrapMode()
                    }
                    applyingSpans = true
                    et.setText(content)
                    applyingSpans = false
                    updateLangHeader()
                    if (truncated) Toast.makeText(this, "File larger than 5 MB: view only (first 5 MB)", Toast.LENGTH_LONG).show()
                    setEditing(false)
                    et.post { syncGutterAndStats() }
                    scheduleHighlight(0L)
                }
            }.start()
        }
    }

    override fun onDestroy() {
        pendingHl?.let { ui.removeCallbacks(it) }
        super.onDestroy()
    }

    private fun mountEditorForWrapMode() {
        (et.parent as? ViewGroup)?.removeView(et)
        codeSlot.removeAllViews()
        et.isSingleLine = false
        et.maxLines = Int.MAX_VALUE
        et.setHorizontallyScrolling(!wordWrap)
        if (wordWrap) {
            codeSlot.addView(et, FrameLayout.LayoutParams(-1, -2))
        } else {
            val hScroll = HorizontalScrollView(this).apply {
                isFillViewport = true
                isHorizontalScrollBarEnabled = true
                addView(et, FrameLayout.LayoutParams(-2, -2))
            }
            codeSlot.addView(hScroll, FrameLayout.LayoutParams(-1, -2))
        }
        wrapBtn.text = if (wordWrap) "Wrap ON" else "Wrap OFF"
        et.post { syncGutterAndStats() }
    }

    private fun showMarkdownPreview() {
        val raw = et.text?.toString() ?: ""
        val html = renderMarkdownToSafeHtml(raw)
        val tv = TextView(this).apply {
            text = if (android.os.Build.VERSION.SDK_INT >= 24) {
                android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY)
            } else {
                @Suppress("DEPRECATION")
                android.text.Html.fromHtml(html)
            }
            textSize = 14.5f
            setTextColor(Th.cur.text)
            setLineSpacing(U.dp(context, 3).toFloat(), 1.15f)
            setPadding(U.dp(context, 18), U.dp(context, 14), U.dp(context, 18), U.dp(context, 18))
            setTextIsSelectable(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Markdown Preview")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null)
            .show()
    }

    private fun renderMarkdownToSafeHtml(md: String): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun inline(s: String): String {
            var o = esc(s)
            o = Regex("`([^`]+)`").replace(o) { "<tt>${it.groupValues[1]}</tt>" }
            o = Regex("\\*\\*([^*]+)\\*\\*").replace(o) { "<b>${it.groupValues[1]}</b>" }
            o = Regex("\\*([^*]+)\\*").replace(o) { "<i>${it.groupValues[1]}</i>" }
            o = Regex("~~([^~]+)~~").replace(o) { "<s>${it.groupValues[1]}</s>" }
            return o
        }
        val sb = StringBuilder()
        var inCode = false
        for (line in md.replace("\r\n", "\n").split("\n")) {
            val t = line.trim()
            if (t.startsWith("```")) {
                if (!inCode) { sb.append("<tt>"); inCode = true }
                else { sb.append("</tt><br/>"); inCode = false }
                continue
            }
            if (inCode) { sb.append(esc(line)).append("<br/>"); continue }
            when {
                t.startsWith("### ") -> sb.append("<h3>").append(inline(t.drop(4))).append("</h3>")
                t.startsWith("## ") -> sb.append("<h2>").append(inline(t.drop(3))).append("</h2>")
                t.startsWith("# ") -> sb.append("<h1>").append(inline(t.drop(2))).append("</h1>")
                t.startsWith("> ") -> sb.append("<blockquote><i>").append(inline(t.drop(2))).append("</i></blockquote>")
                t.startsWith("- ") || t.startsWith("* ") -> sb.append("&bull; ").append(inline(t.drop(2))).append("<br/>")
                t == "---" || t == "***" -> sb.append("<br/>────────<br/>")
                t.isEmpty() -> sb.append("<br/>")
                else -> sb.append(inline(line)).append("<br/>")
            }
        }
        if (inCode) sb.append("</tt>")
        return sb.toString()
    }

    private fun toggleWrap() {
        wordWrap = !wordWrap
        mountEditorForWrapMode()
    }

    private fun toggleIdeTheme() {
        ideDark = !ideDark
        applyIdeTheme()
        scheduleHighlight(0L)
        if (findBar.visibility == View.VISIBLE) refreshFindMatches(jumpFirst = false)
    }

    private fun applyIdeTheme() {
        val edBg = if (ideDark) 0xFF1E1E24.toInt() else 0xFFFFFFFF.toInt()
        val gutBg = if (ideDark) 0xFF25252D.toInt() else 0xFFF5F6F8.toInt()
        val stripBg = if (ideDark) 0xFF282832.toInt() else 0xFFEAECEF.toInt()
        val divCol = if (ideDark) 0xFF32323E.toInt() else 0xFFDCDFE4.toInt()
        val gutTxt = if (ideDark) 0xFF6E7681.toInt() else 0xFF9AA0A6.toInt()
        val edTxt = if (ideDark) 0xFFD4D4D4.toInt() else 0xFF24292E.toInt()
        val subTxt = if (ideDark) 0xFF9CA3AF.toInt() else 0xFF4B5563.toInt()

        editorShell.setBackgroundColor(edBg)
        gutterTv.setBackgroundColor(gutBg)
        gutterTv.setTextColor(gutTxt)
        dividerView.setBackgroundColor(divCol)
        et.setTextColor(edTxt)
        et.setHintTextColor(gutTxt)

        langStrip.setBackgroundColor(stripBg)
        langTitleTv.setTextColor(edTxt)
        statsTv.setTextColor(subTxt)

        findBar.setBackgroundColor(stripBg)
        findEt.setTextColor(edTxt)
        findEt.setHintTextColor(gutTxt)
        findEt.background = U.round(this, edBg, 8)
        findCountTv.setTextColor(subTxt)
        for (i in 2 until findBar.childCount) {
            (findBar.getChildAt(i) as? TextView)?.setTextColor(edTxt)
        }
        themeBtn.text = if (ideDark) "Dark" else "Light"
    }

    private fun updateLangHeader() {
        val ext = path?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() && !it.contains('/') }
        val extTag = if (ext != null) ".$ext" else lang.badge
        val kindSuffix = if (lang == Lang.TEXT) "" else " · ${lang.kind}"
        langTitleTv.text = "${lang.label} ($extTag)$kindSuffix  ▾"
        langDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(lang.accent) }
        syncGutterAndStats()
    }

    private fun pickLanguageDialog() {
        val all = Lang.values()
        val labels = all.map { "${it.label} (${it.kind})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Syntax Language")
            .setSingleChoiceItems(labels, all.indexOf(lang)) { dlg, which ->
                lang = all[which]
                userPinnedLang = true
                updateLangHeader()
                scheduleHighlight(0L)
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun syncGutterAndStats() {
        val txt = et.text ?: ""
        val layout = et.layout
        val totalLen = txt.length
        var logical = 1
        for (i in 0 until totalLen) if (txt[i] == '\n') logical++
        statsTv.text = "$logical ln · ${U.size(totalLen.toLong())} · ${if (editing) "EDIT" else "VIEW"}"

        if (layout == null) {
            val sb = StringBuilder()
            for (n in 1..logical) {
                if (n > 1) sb.append('\n')
                sb.append(n)
            }
            gutterTv.text = sb.toString()
            return
        }

        val vLines = layout.lineCount.coerceAtLeast(1)
        val sb = StringBuilder(vLines * 5)
        var lineNum = 1
        for (i in 0 until vLines) {
            if (i > 0) sb.append('\n')
            val start = layout.getLineStart(i)
            val isNewLogical = (i == 0) || (start > 0 && start <= totalLen && txt[start - 1] == '\n')
            if (isNewLogical) {
                sb.append(lineNum)
                lineNum++
            }
        }
        gutterTv.text = sb.toString()
    }

    private fun setEditing(on: Boolean) {
        editing = on && !truncated
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.isSingleLine = false
        et.maxLines = Int.MAX_VALUE
        et.setHorizontallyScrolling(!wordWrap)
        if (editing) {
            et.keyListener = editKeyListener
            et.isFocusableInTouchMode = true
            et.setCursorVisible(true)
            et.showSoftInputOnFocus = true
            et.requestFocus()
        } else {
            et.keyListener = null
            et.setCursorVisible(false)
            et.showSoftInputOnFocus = false
            et.setTextIsSelectable(true)
        }
        modeBtn.text = if (editing) "Viewer" else "Edit"
        modeBtn.alpha = if (truncated) 0.4f else 1f
        saveBtn.alpha = if (editing) 1f else 0.45f
        syncGutterAndStats()
    }

    private fun toggleFindBar(forceClose: Boolean = false) {
        val show = !forceClose && findBar.visibility != View.VISIBLE
        findBar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            findEt.requestFocus()
            refreshFindMatches(jumpFirst = true)
        } else {
            clearFindSpans()
            matches = emptyList()
            matchIndex = -1
            findCountTv.text = "0/0"
        }
    }

    private fun clearFindSpans() {
        val ed = et.text ?: return
        applyingSpans = true
        ed.getSpans(0, ed.length, FindMatchSpan::class.java).forEach { ed.removeSpan(it) }
        applyingSpans = false
    }

    private fun refreshFindMatches(jumpFirst: Boolean) {
        val q = findEt.text?.toString() ?: ""
        val txt = et.text?.toString() ?: ""
        if (q.isEmpty()) {
            clearFindSpans()
            matches = emptyList(); matchIndex = -1; findCountTv.text = "0/0"
            return
        }
        val found = ArrayList<IntRange>()
        var idx = txt.indexOf(q, 0, ignoreCase = true)
        while (idx >= 0 && found.size < 800) {
            found.add(idx until (idx + q.length))
            idx = txt.indexOf(q, idx + q.length.coerceAtLeast(1), ignoreCase = true)
        }
        matches = found
        matchIndex = if (found.isEmpty()) -1 else if (jumpFirst) 0 else matchIndex.coerceIn(0, found.size - 1)
        paintFindSpans()
        if (jumpFirst && matchIndex >= 0) scrollToMatch(matches[matchIndex])
    }

    private fun stepMatch(delta: Int) {
        if (matches.isEmpty()) return
        matchIndex = (matchIndex + delta + matches.size) % matches.size
        paintFindSpans()
        scrollToMatch(matches[matchIndex])
    }

    private fun paintFindSpans() {
        val ed = et.text ?: return
        applyingSpans = true
        ed.getSpans(0, ed.length, FindMatchSpan::class.java).forEach { ed.removeSpan(it) }
        val hitCol = if (ideDark) 0x55515C6A else 0x55FDE047
        val activeCol = if (ideDark) 0xAAEA580C.toInt() else 0xAAFB923C.toInt()
        matches.forEachIndexed { i, r ->
            if (r.first >= 0 && r.last + 1 <= ed.length) {
                ed.setSpan(FindMatchSpan(if (i == matchIndex) activeCol else hitCol), r.first, r.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        applyingSpans = false
        findCountTv.text = if (matches.isEmpty()) "0/0" else "${matchIndex + 1}/${matches.size}"
    }

    private fun scrollToMatch(r: IntRange) {
        val layout = et.layout ?: return
        val line = layout.getLineForOffset(r.first.coerceIn(0, et.length()))
        val y = (layout.getLineTop(line) - U.dp(this, 48)).coerceAtLeast(0)
        vScroll.smoothScrollTo(0, y)
    }

    private fun scheduleHighlight(delayMs: Long) {
        pendingHl?.let { ui.removeCallbacks(it) }
        val r = Runnable {
            val snap = et.text?.toString() ?: return@Runnable
            val targetLang = lang
            val dark = ideDark
            val gen = hlGen.incrementAndGet()
            Thread {
                val sample = if (snap.length > MAX_HIGHLIGHT_CHARS) snap.substring(0, MAX_HIGHLIGHT_CHARS) else snap
                val spans = tokenize(sample, targetLang, dark)
                ui.post {
                    if (isFinishing || isDestroyed || hlGen.get() != gen) return@post
                    val ed = et.text ?: return@post
                    if (ed.length != snap.length || (ed.isNotEmpty() && ed.toString() != snap)) return@post
                    applyingSpans = true
                    ed.getSpans(0, ed.length, SynColorSpan::class.java).forEach { ed.removeSpan(it) }
                    ed.getSpans(0, ed.length, SynStyleSpan::class.java).forEach { ed.removeSpan(it) }
                    for (sp in spans) {
                        if (sp.start >= 0 && sp.end <= ed.length && sp.start < sp.end) {
                            ed.setSpan(SynColorSpan(sp.color), sp.start, sp.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            val st = when {
                                sp.bold && sp.italic -> Typeface.BOLD_ITALIC
                                sp.bold -> Typeface.BOLD
                                sp.italic -> Typeface.ITALIC
                                else -> 0
                            }
                            if (st != 0) ed.setSpan(SynStyleSpan(st), sp.start, sp.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                    applyingSpans = false
                }
            }.start()
        }
        pendingHl = r
        if (delayMs <= 0L) ui.post(r) else ui.postDelayed(r, delayMs)
    }

    private fun save() {
        if (!editing) return
        val p = path
        if (p != null) return write(p)
        val name = EditText(this).apply { hint = "script.py or notes.txt" }
        AlertDialog.Builder(this).setTitle("Save as (in Download)").setView(name).setPositiveButton("Save") { _, _ ->
            val n = name.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
            val f = File(dir, n)
            path = f.path
            barTitle?.text = f.name
            if (!userPinnedLang) {
                lang = detectLang(path, et.text?.toString() ?: "")
                updateLangHeader()
                scheduleHighlight(0L)
            }
            write(path!!)
        }.setNegativeButton("Cancel", null).show()
    }

    private fun write(p: String) = Thread {
        val ok = NativeBridge.writeBytes(p, et.text.toString().toByteArray(Charsets.UTF_8))
        runOnUiThread { toast(if (ok) "Saved" else "Save failed") }
    }.start()

    // ---------- Language Detection (Extension + Content Heuristics) ----------

    private fun detectLang(filePath: String?, content: String): Lang {
        val name = filePath?.substringAfterLast('/')?.lowercase() ?: ""
        when (name) {
            "dockerfile", "containerfile" -> return Lang.SHELL
            "makefile", "cmakelists.txt", "procfile" -> return Lang.SHELL
            ".gitignore", ".gitattributes", ".editorconfig", ".env" -> return Lang.YAML
            ".bashrc", ".zshrc", ".profile" -> return Lang.SHELL
            "build.gradle", "settings.gradle" -> return Lang.JAVA
            "build.gradle.kts", "settings.gradle.kts" -> return Lang.KOTLIN
        }
        val ext = name.substringAfterLast('.', "")
        val byExt = when (ext) {
            "py", "pyw", "pyi" -> Lang.PYTHON
            "kt", "kts" -> Lang.KOTLIN
            "java", "groovy" -> Lang.JAVA
            "js", "mjs", "cjs", "jsx" -> Lang.JS
            "ts", "tsx" -> Lang.TS
            "c", "h", "cpp", "cc", "cxx", "hpp", "hh", "ino" -> Lang.CPP
            "cs" -> Lang.CSHARP
            "go" -> Lang.GO
            "rs" -> Lang.RUST
            "dart" -> Lang.DART
            "swift" -> Lang.SWIFT
            "php" -> Lang.PHP
            "rb" -> Lang.RUBY
            "sql" -> Lang.SQL
            "html", "htm", "vue", "svelte" -> Lang.HTML
            "xml", "svg", "plist", "manifest" -> Lang.XML
            "css", "scss", "sass", "less" -> Lang.CSS
            "json", "jsonc" -> Lang.JSON
            "yml", "yaml", "toml", "ini", "conf", "cfg", "properties", "env", "gradle" -> Lang.YAML
            "sh", "bash", "zsh", "bat", "ps1", "mk", "cmake" -> Lang.SHELL
            "md", "markdown" -> Lang.MARKDOWN
            "diff", "patch" -> Lang.DIFF
            else -> null
        }
        if (byExt != null) return byExt

        val head = content.take(4096)
        if (head.isBlank()) return Lang.TEXT
        val low = head.lowercase()
        val firstLine = head.lineSequence().firstOrNull()?.trim()?.lowercase() ?: ""
        return when {
            firstLine.startsWith("#!") && firstLine.contains("python") -> Lang.PYTHON
            firstLine.startsWith("#!") && (firstLine.contains("sh") || firstLine.contains("bash") || firstLine.contains("zsh")) -> Lang.SHELL
            firstLine.startsWith("#!") && firstLine.contains("node") -> Lang.JS
            low.contains("<?php") -> Lang.PHP
            low.contains("<!doctype html") || low.contains("<html") -> Lang.HTML
            low.trimStart().startsWith("<?xml") || low.contains("<manifest") || low.contains("<resources") || low.contains("<svg") -> Lang.XML
            (head.trimStart().startsWith("{") || head.trimStart().startsWith("[")) && Regex("\"[^\"\\n]+\"\\s*:").containsMatchIn(head) -> Lang.JSON
            Regex("^\\s*(def |class |from \\S+ import |elif |except )", RegexOption.MULTILINE).containsMatchIn(head) &&
                Regex(":\\s*(#.*)?$", RegexOption.MULTILINE).containsMatchIn(head) -> Lang.PYTHON
            Regex("\\bfun \\w+\\(").containsMatchIn(head) && (head.contains("val ") || head.contains("var ") || head.contains("package ")) -> Lang.KOTLIN
            Regex("\\bpublic\\s+class\\s+").containsMatchIn(head) && head.contains(";") -> Lang.JAVA
            Regex("^#include\\s+[<\"]", RegexOption.MULTILINE).containsMatchIn(head) -> Lang.CPP
            Regex("\\b(const|let|function)\\s+\\w+").containsMatchIn(head) && (head.contains("=>") || head.contains("console.log")) -> Lang.JS
            Regex("\\b(SELECT|INSERT|UPDATE|CREATE TABLE)\\b", RegexOption.IGNORE_CASE).containsMatchIn(head) &&
                Regex("\\b(FROM|INTO|WHERE|VALUES)\\b", RegexOption.IGNORE_CASE).containsMatchIn(head) -> Lang.SQL
            Regex("^#{1,3}\\s+\\w+", RegexOption.MULTILINE).containsMatchIn(head) && (head.contains("```") || head.contains("**")) -> Lang.MARKDOWN
            else -> Lang.TEXT
        }
    }

    // ---------- IDE Syntax Tokenizer (VS Code Dark+ / IntelliJ Light) ----------

    private fun tokenize(src: String, lang: Lang, dark: Boolean): List<SpanSpec> {
        if (src.isEmpty() || lang == Lang.TEXT) return emptyList()
        val n = src.length
        val out = ArrayList<SpanSpec>(minOf(4096, n / 8 + 16))
        val claimed = BooleanArray(n)

        val colKw = if (dark) 0xFFC586C0.toInt() else 0xFFAF00DB.toInt()
        val colType = if (dark) 0xFF4EC9B0.toInt() else 0xFF267F99.toInt()
        val colBuilt = if (dark) 0xFF569CD6.toInt() else 0xFF0000FF.toInt()
        val colStr = if (dark) 0xFFCE9178.toInt() else 0xFFA31515.toInt()
        val colCom = if (dark) 0xFF6A9955.toInt() else 0xFF008000.toInt()
        val colNum = if (dark) 0xFFB5CEA8.toInt() else 0xFF098658.toInt()
        val colFn = if (dark) 0xFFDCDCAA.toInt() else 0xFF795E26.toInt()
        val colAttr = if (dark) 0xFF9CDCFE.toInt() else 0xFF0451A5.toInt()
        val colAnno = if (dark) 0xFFFFD700.toInt() else 0xFF808000.toInt()
        val colDel = if (dark) 0xFFF48771.toInt() else 0xFFDC2626.toInt()

        fun mark(s: Int, e: Int, color: Int, bold: Boolean = false, italic: Boolean = false) {
            if (s < 0 || e > n || s >= e) return
            out.add(SpanSpec(s, e, color, bold, italic))
            for (k in s until e) claimed[k] = true
        }

        if (lang == Lang.DIFF) {
            var lineStart = 0
            while (lineStart < n) {
                var lineEnd = src.indexOf('\n', lineStart)
                if (lineEnd < 0) lineEnd = n
                if (lineEnd > lineStart) {
                    val ch = src[lineStart]
                    when {
                        src.startsWith("@@", lineStart) -> mark(lineStart, lineEnd, colBuilt, bold = true)
                        src.startsWith("+++", lineStart) || src.startsWith("---", lineStart) -> mark(lineStart, lineEnd, colAnno, bold = true)
                        ch == '+' -> mark(lineStart, lineEnd, colType)
                        ch == '-' -> mark(lineStart, lineEnd, colDel)
                    }
                }
                lineStart = lineEnd + 1
            }
            return out
        }

        if (lang == Lang.MARKDOWN) {
            var lineStart = 0
            var inFence = false
            while (lineStart < n) {
                var lineEnd = src.indexOf('\n', lineStart)
                if (lineEnd < 0) lineEnd = n
                val line = src.substring(lineStart, lineEnd)
                val tr = line.trimStart()
                if (tr.startsWith("```")) {
                    mark(lineStart, lineEnd, colStr)
                    inFence = !inFence
                } else if (inFence) {
                    mark(lineStart, lineEnd, colAttr)
                } else if (tr.startsWith("#")) {
                    mark(lineStart, lineEnd, colBuilt, bold = true)
                } else if (tr.startsWith(">")) {
                    mark(lineStart, lineEnd, colCom, italic = true)
                } else {
                    if (tr.startsWith("- ") || tr.startsWith("* ")) {
                        val bIdx = lineStart + (line.length - tr.length)
                        mark(bIdx, bIdx + 1, colKw, bold = true)
                    }
                    var p = lineStart
                    while (p < lineEnd) {
                        if (src[p] == '`') {
                            val q = src.indexOf('`', p + 1)
                            if (q in (p + 1) until lineEnd) { mark(p, q + 1, colStr); p = q + 1; continue }
                        }
                        if (p + 1 < lineEnd && src[p] == '*' && src[p + 1] == '*') {
                            val q = src.indexOf("**", p + 2)
                            if (q in (p + 2) until lineEnd) { mark(p, q + 2, colFn, bold = true); p = q + 2; continue }
                        }
                        p++
                    }
                }
                lineStart = lineEnd + 1
            }
            return out
        }

        if (lang == Lang.HTML || lang == Lang.XML) {
            var i = 0
            while (i < n) {
                if (src.startsWith("<!--", i)) {
                    val end = src.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
                    mark(i, end, colCom, italic = true)
                    i = end
                } else if (src[i] == '"' || src[i] == '\'') {
                    val q = src[i]
                    var j = i + 1
                    while (j < n && src[j] != q && src[j] != '\n') j++
                    if (j < n && src[j] == q) j++
                    mark(i, j, colStr)
                    i = j
                } else if (src[i] == '<') {
                    var j = i + 1
                    if (j < n && (src[j] == '/' || src[j] == '?' || src[j] == '!')) j++
                    val nameStart = j
                    while (j < n && (src[j].isLetterOrDigit() || src[j] == ':' || src[j] == '-' || src[j] == '_')) j++
                    if (j > nameStart) mark(i, j, colBuilt, bold = true)
                    i = j
                } else if (src[i].isLetter() || src[i] == '_') {
                    var j = i
                    while (j < n && (src[j].isLetterOrDigit() || src[j] == ':' || src[j] == '-' || src[j] == '_')) j++
                    var k = j
                    while (k < n && src[k] == ' ') k++
                    if (k < n && src[k] == '=') mark(i, j, colAttr)
                    i = j
                } else {
                    i++
                }
            }
            return out
        }

        val hashComments = lang in setOf(Lang.PYTHON, Lang.SHELL, Lang.YAML, Lang.RUBY)
        val slashComments = lang in setOf(Lang.KOTLIN, Lang.JAVA, Lang.JS, Lang.TS, Lang.CPP, Lang.CSHARP, Lang.GO, Lang.RUST, Lang.DART, Lang.SWIFT, Lang.PHP, Lang.CSS, Lang.JSON)
        val dashComments = lang == Lang.SQL
        val tripleQuotes = lang in setOf(Lang.PYTHON, Lang.KOTLIN, Lang.SWIFT)

        // Pass 1: Comments & Strings
        var i = 0
        while (i < n) {
            val c = src[i]
            if (hashComments && c == '#') {
                val end = src.indexOf('\n', i).let { if (it < 0) n else it }
                mark(i, end, colCom, italic = true)
                i = end
                continue
            }
            if (dashComments && c == '-' && i + 1 < n && src[i + 1] == '-') {
                val end = src.indexOf('\n', i).let { if (it < 0) n else it }
                mark(i, end, colCom, italic = true)
                i = end
                continue
            }
            if (slashComments && c == '/' && i + 1 < n) {
                if (src[i + 1] == '/') {
                    val end = src.indexOf('\n', i).let { if (it < 0) n else it }
                    mark(i, end, colCom, italic = true)
                    i = end
                    continue
                }
                if (src[i + 1] == '*') {
                    val end = src.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                    mark(i, end, colCom, italic = true)
                    i = end
                    continue
                }
            }
            if (tripleQuotes && (src.startsWith("\"\"\"", i) || src.startsWith("'''", i))) {
                val delim = src.substring(i, i + 3)
                var j = i + 3
                while (j < n) {
                    if (src[j] == '\\') { j += 2; continue }
                    if (src.startsWith(delim, j)) { j += 3; break }
                    j++
                }
                mark(i, minOf(j, n), colStr)
                i = j
                continue
            }
            if (c == '"' || c == '\'' || (c == '`' && lang in setOf(Lang.JS, Lang.TS, Lang.GO, Lang.SHELL, Lang.SQL))) {
                var j = i + 1
                while (j < n) {
                    val ch = src[j]
                    if (ch == '\\') { j += 2; continue }
                    if (ch == c) { j++; break }
                    if (ch == '\n' && c != '`') break
                    j++
                }
                var isJsonKey = false
                if (lang == Lang.JSON && c == '"') {
                    var k = j
                    while (k < n && (src[k] == ' ' || src[k] == '\t')) k++
                    if (k < n && src[k] == ':') isJsonKey = true
                }
                mark(i, minOf(j, n), if (isJsonKey) colAttr else colStr)
                i = j
                continue
            }
            i++
        }

        if (lang == Lang.YAML) {
            var lineStart = 0
            while (lineStart < n) {
                var lineEnd = src.indexOf('\n', lineStart)
                if (lineEnd < 0) lineEnd = n
                if (lineStart < n && !claimed[lineStart]) {
                    val trStart = (lineStart until lineEnd).firstOrNull { !src[it].isWhitespace() } ?: lineEnd
                    if (trStart < lineEnd && src[trStart] == '[') {
                        mark(trStart, lineEnd, colBuilt, bold = true)
                    } else {
                        val sep = (trStart until lineEnd).firstOrNull { src[it] == ':' || src[it] == '=' }
                        if (sep != null && sep > trStart && !claimed[trStart]) {
                            mark(trStart, sep, colAttr, bold = true)
                        }
                    }
                }
                lineStart = lineEnd + 1
            }
        }

        // Pass 2: Annotations / Decorators / C Preprocessor
        var p = 0
        while (p < n) {
            if (claimed[p]) { p++; continue }
            if (src[p] == '@' && (p == 0 || !src[p - 1].isLetterOrDigit())) {
                var j = p + 1
                while (j < n && !claimed[j] && (src[j].isLetterOrDigit() || src[j] == '_' || src[j] == '.')) j++
                if (j > p + 1) { mark(p, j, colAnno); p = j; continue }
            }
            if (lang == Lang.CPP && src[p] == '#') {
                var j = p + 1
                while (j < n && !claimed[j] && src[j].isLetter()) j++
                if (j > p + 1) { mark(p, j, colKw, bold = true); p = j; continue }
            }
            p++
        }

        val kwSet = keywordsFor(lang)
        val biSet = builtinsFor(lang)

        // Pass 3: Identifiers & Numbers
        var k = 0
        while (k < n) {
            if (claimed[k]) { k++; continue }
            val c = src[k]
            if (c.isLetter() || c == '_') {
                var j = k + 1
                while (j < n && !claimed[j] && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                val word = src.substring(k, j)
                var nextNonSp = j
                while (nextNonSp < n && src[nextNonSp] == ' ') nextNonSp++
                when {
                    lang == Lang.CSS && nextNonSp < n && src[nextNonSp] == ':' -> mark(k, j, colAttr)
                    word in kwSet || (lang == Lang.SQL && word.uppercase() in kwSet) -> mark(k, j, colKw, bold = true)
                    word in biSet -> mark(k, j, colBuilt)
                    word[0].isUpperCase() && word.any { it.isLowerCase() } -> mark(k, j, colType)
                    nextNonSp < n && src[nextNonSp] == '(' -> mark(k, j, colFn)
                }
                k = j
            } else if (c.isDigit() && (k == 0 || (!src[k - 1].isLetterOrDigit() && src[k - 1] != '_'))) {
                var j = k + 1
                while (j < n && !claimed[j] && (src[j].isLetterOrDigit() || src[j] == '.' || src[j] == '_')) j++
                mark(k, j, colNum)
                k = j
            } else {
                k++
            }
        }
        return out
    }

    private fun keywordsFor(l: Lang): Set<String> = when (l) {
        Lang.PYTHON -> setOf("False","None","True","and","as","assert","async","await","break","class","continue","def","del","elif","else","except","finally","for","from","global","if","import","in","is","lambda","nonlocal","not","or","pass","raise","return","try","while","with","yield","match","case")
        Lang.KOTLIN -> setOf("package","import","class","interface","object","fun","val","var","override","private","public","protected","internal","open","data","sealed","enum","companion","init","if","else","when","for","while","do","return","break","continue","try","catch","finally","throw","is","as","in","out","by","suspend","inline","lateinit","const","this","super")
        Lang.JAVA -> setOf("package","import","public","private","protected","class","interface","enum","extends","implements","static","final","void","abstract","synchronized","if","else","switch","case","default","for","while","do","return","break","continue","try","catch","finally","throw","throws","new","instanceof","this","super")
        Lang.JS, Lang.TS -> setOf("import","from","export","default","const","let","var","function","class","extends","implements","interface","type","enum","async","await","return","if","else","switch","case","for","while","do","break","continue","try","catch","finally","throw","new","typeof","instanceof","in","of","as","this","super","public","private","readonly")
        Lang.CPP -> setOf("include","define","ifdef","ifndef","endif","pragma","class","struct","enum","union","namespace","using","template","typename","public","private","protected","virtual","override","const","constexpr","static","inline","void","auto","return","if","else","switch","case","default","for","while","do","break","continue","try","catch","throw","new","delete","sizeof","typedef")
        Lang.CSHARP -> setOf("using","namespace","class","struct","interface","enum","public","private","protected","internal","static","readonly","override","virtual","async","await","var","void","if","else","switch","case","for","foreach","while","return","try","catch","finally","throw","new","this","base")
        Lang.GO -> setOf("package","import","func","var","const","type","struct","interface","map","chan","go","defer","select","if","else","switch","case","default","for","range","return","break","continue","fallthrough")
        Lang.RUST -> setOf("fn","let","mut","const","static","struct","enum","trait","impl","pub","mod","use","crate","self","super","match","if","else","for","while","loop","in","return","break","continue","async","await","where","type","unsafe")
        Lang.DART -> setOf("import","library","part","class","mixin","extension","enum","typedef","abstract","final","const","var","late","void","async","await","sync","yield","if","else","switch","case","for","while","do","return","break","continue","try","catch","on","finally","throw","new","this","super","extends","implements","with")
        Lang.SWIFT -> setOf("import","class","struct","enum","protocol","extension","func","let","var","private","public","internal","open","override","init","deinit","if","else","guard","switch","case","default","for","in","while","repeat","return","break","continue","try","catch","throw","throws","async","await","self","super")
        Lang.PHP -> setOf("function","class","interface","trait","extends","implements","public","private","protected","static","final","namespace","use","if","elseif","else","switch","case","default","for","foreach","while","do","return","break","continue","try","catch","finally","throw","new","echo","require","require_once","include")
        Lang.RUBY -> setOf("def","class","module","end","do","if","elsif","else","unless","case","when","while","until","for","in","begin","rescue","ensure","raise","return","yield","break","next","require","include","attr_accessor")
        Lang.SQL -> setOf("SELECT","FROM","WHERE","INSERT","INTO","VALUES","UPDATE","SET","DELETE","CREATE","TABLE","ALTER","DROP","JOIN","INNER","LEFT","RIGHT","ON","GROUP","BY","ORDER","HAVING","LIMIT","OFFSET","AS","AND","OR","NOT","IN","IS","NULL","DISTINCT","UNION","CASE","WHEN","THEN","ELSE","END","PRIMARY","KEY")
        Lang.SHELL -> setOf("if","then","elif","else","fi","for","in","do","done","while","until","case","esac","function","return","exit","export","local","readonly","echo","printf","cd","ls","mkdir","rm","cp","mv","grep","awk","sed","FROM","RUN","COPY","WORKDIR","ENV","EXPOSE","CMD","ENTRYPOINT")
        Lang.CSS -> setOf("import","media","keyframes","supports","important")
        else -> emptySet()
    }

    private fun builtinsFor(l: Lang): Set<String> = when (l) {
        Lang.PYTHON -> setOf("print","len","range","enumerate","zip","map","filter","sorted","list","dict","set","tuple","str","int","float","bool","open","isinstance","type","super","self","cls","__name__","__init__","Exception","ValueError","TypeError")
        Lang.KOTLIN, Lang.JAVA -> setOf("true","false","null","Int","Long","Float","Double","Boolean","String","Char","Byte","Unit","Any","Nothing","List","Map","Set","println","print","TODO","runCatching","apply","let","also","with")
        Lang.JS, Lang.TS -> setOf("true","false","null","undefined","NaN","Infinity","console","window","document","Promise","Array","Object","String","Number","Boolean","Math","JSON","fetch","setTimeout")
        Lang.JSON -> setOf("true","false","null")
        Lang.CPP, Lang.CSHARP, Lang.GO, Lang.RUST, Lang.DART, Lang.SWIFT, Lang.PHP, Lang.RUBY -> setOf("true","false","null","nil","nullptr","int","long","float","double","bool","boolean","char","string","str","u8","u32","u64","i32","i64","usize","Option","Result","Some","None","Ok","Err","fmt","println")
        Lang.SQL -> setOf("COUNT","SUM","AVG","MIN","MAX","COALESCE","NOW","INT","VARCHAR","TEXT","BOOLEAN","TIMESTAMP")
        else -> setOf("true","false","null")
    }
}
