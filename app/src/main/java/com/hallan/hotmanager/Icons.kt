package com.hallan.hotmanager

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import androidx.core.graphics.PathParser

/**
 * Vector icon set drawn from 24x24 path data (stroke icons with round caps; names starting
 * with "F:" below are filled shapes). Using drawn icons instead of emoji keeps header
 * actions crisp and always visible on any theme.
 */
object Icons {
    val paths: Map<String, String> get() = data
    // "F:" prefix = filled shape, otherwise stroked outline.
    val data: Map<String, String> = linkedMapOf(
        "back" to "M15 5l-7 7 7 7",
        "close" to "M6 6l12 12M18 6L6 18",
        "check" to "M5 12l5 5 9-10",
        "grid" to "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z",
        "list" to "M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01",
        "sort" to "M7 4v16M3 16l4 4 4-4M17 20V4M13 8l4-4 4 4",
        "paste" to "M9 4h6v3H9zM9 5.5H7a2 2 0 0 0-2 2V19a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7.5a2 2 0 0 0-2-2h-2",
        "plus" to "M12 5v14M5 12h14",
        "chart" to "M5 20v-9M12 20V4M19 20v-6",
        "cloud" to "M7 18a4 4 0 0 1-.6-7.95A5.5 5.5 0 0 1 17 8.6 4.7 4.7 0 0 1 17 18z",
        "baby" to "M12 4a8.5 8.5 0 1 1 0 17a8.5 8.5 0 1 1 0-17zM9 12h.01M15 12h.01M9.5 16c1.4 1.3 3.6 1.3 5 0M12 4c-.2-1.3.8-2 2-1.6",
        "keypad" to "M6 5h.01M12 5h.01M18 5h.01M6 10h.01M12 10h.01M18 10h.01M6 15h.01M12 15h.01M18 15h.01M12 20h.01",
        "pattern" to "M6 6h0.01M12 6h0.01M18 6h0.01M6 12h0.01M12 12h0.01M18 12h0.01M6 18h0.01M12 18h0.01M18 18h0.01M6 6l6 6 6-6M12 12v6",
        "fingerprint" to "M12 4a7 7 0 0 1 7 7v2M5 11a7 7 0 0 1 2-5M8.5 20c.8-1.5 1-3 1-5v-3a2.5 2.5 0 0 1 5 0v3c0 1.5.3 3 1 4.5M12 13v2c0 2-.3 3.5-1 5",
        "star" to "M12 3l2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1L3.2 9.5l6.1-.9z",
        "star_on" to "F:M12 3l2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1L3.2 9.5l6.1-.9z",
        "lock" to "M6.5 10.5h11a1.5 1.5 0 0 1 1.5 1.5v6.5a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 18.5V12a1.5 1.5 0 0 1 1.5-1.5zM8.5 10.5V8a3.5 3.5 0 0 1 7 0v2.5",
        "unlock" to "M6.5 10.5h11a1.5 1.5 0 0 1 1.5 1.5v6.5a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 18.5V12a1.5 1.5 0 0 1 1.5-1.5zM8.5 10.5V8a3.5 3.5 0 0 1 6.7-1.4",
        "play" to "F:M8.2 5.65c0-.86.95-1.38 1.68-.91l9.12 5.85a1.08 1.08 0 0 1 0 1.82l-9.12 5.85c-.73.47-1.68-.05-1.68-.91V5.65z",
        "pause" to "F:M7.4 5.5A1.5 1.5 0 0 1 8.9 4h.2a1.5 1.5 0 0 1 1.5 1.5v13A1.5 1.5 0 0 1 9.1 20h-.2a1.5 1.5 0 0 1-1.5-1.5v-13zM13.4 5.5A1.5 1.5 0 0 1 14.9 4h.2a1.5 1.5 0 0 1 1.5 1.5v13a1.5 1.5 0 0 1-1.5 1.5h-.2a1.5 1.5 0 0 1-1.5-1.5v-13z",
        "next" to "F:M5.8 6.45c0-.82.91-1.31 1.6-.86l7.5 4.95a1.03 1.03 0 0 1 0 1.72l-7.5 4.95c-.69.45-1.6-.04-1.6-.86V6.45zM16.6 5.6a1.1 1.1 0 0 1 2.2 0v12.8a1.1 1.1 0 0 1-2.2 0V5.6z",
        "prev" to "F:M18.2 6.45c0-.82-.91-1.31-1.6-.86l-7.5 4.95a1.03 1.03 0 0 0 0 1.72l7.5 4.95c.69.45 1.6-.04 1.6-.86V6.45zM5.2 5.6a1.1 1.1 0 0 1 2.2 0v12.8a1.1 1.1 0 0 1-2.2 0V5.6z",
        "search" to "M11 4a7 7 0 1 1 0 14a7 7 0 1 1 0-14zM16.5 16.5L21 21",
        "more" to "M12 5h.01M12 12h.01M12 19h.01",
        "crop" to "M6 2v14a2 2 0 0 0 2 2h14M2 6h14a2 2 0 0 1 2 2v14",
        "share" to "M18 8a3 3 0 1 1 0-6a3 3 0 1 1 0 6zM6 15a3 3 0 1 1 0-6a3 3 0 1 1 0 6zM18 22a3 3 0 1 1 0-6a3 3 0 1 1 0 6zM8.6 13.5l6.8 4M15.4 6.5l-6.8 4",
        "trash" to "M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3",
        "info" to "M12 3a9 9 0 1 1 0 18a9 9 0 1 1 0-18zM12 11v6M12 7.5h.01",
        "save" to "M5 4h11l3 3v13H5zM8 4v5h7V4M8 20v-6h8v6",
        "edit" to "M4 20l1-4L16 5l3 3L8 19zM14 7l3 3",
        "shuffle" to "M3 7h4l10 10h4M3 17h4l3-3M14 10l3-3h4M18 4l3 3-3 3M18 14l3 3-3 3",
        "repeat" to "M4 11V9a3 3 0 0 1 3-3h11M15 3l3 3-3 3M20 13v2a3 3 0 0 1-3 3H6M9 21l-3-3 3-3",
        "repeat1" to "M4 11V9a3 3 0 0 1 3-3h11M15 3l3 3-3 3M20 13v2a3 3 0 0 1-3 3H6M9 21l-3-3 3-3M11.5 10l1-.8v5",
        "rotate" to "M20 12a8 8 0 1 1-2.5-5.8M20 4v5h-5",
        "refresh" to "M20 12a8 8 0 1 1-2.5-5.8M20 4v5h-5",
        "eq" to "M4 8h10M18 8h2M4 16h2M10 16h10M14 6v4M6 14v4",
        "speed" to "M4 17a8 8 0 1 1 16 0M12 17l4-5",
        "queue" to "M4 6.5h11M4 11.5h11M4 16.5h7M16 14.3c0-.5.55-.8.98-.52l3.8 2.45c.4.26.4.84 0 1.1l-3.8 2.45c-.43.28-.98-.02-.98-.52V14.3z",
        "music" to "M9 18V6l10-2v12M9 18a3 3 0 1 1-6 0a3 3 0 1 1 6 0zM19 16a3 3 0 1 1-6 0a3 3 0 1 1 6 0z",
        "folder" to "M3 6a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
        "volume" to "M4 10v4h4l5 4V6L8 10zM16 9a4 4 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11",
        "subtitle" to "M4 6h16v12H4zM7 11h3M12 11h5M7 15h6M15 15h2",
        "brightness" to "M12 8a4 4 0 1 1 0 8a4 4 0 1 1 0-8zM12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.4 1.4M17.6 17.6L19 19M5 19l1.4-1.4M17.6 6.4L19 5",
        "settings" to "M12 9a3 3 0 1 1 0 6a3 3 0 1 1 0-6zM19 12h2M3 12h2M12 3v2M12 19v2M5.6 5.6L7 7M17 17l1.4 1.4M5.6 18.4L7 17M17 7l1.4-1.4",
        "headphones" to "M4 14v-2a8 8 0 0 1 16 0v2M4 14h3v6H4zM17 14h3v6h-3z",
        "fit" to "M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5",
        "pip" to "M3 5h18v14H3zM12 12h7v5h-7z",
        "clean" to "M5 19l5-5M12 4l1.5 3L17 8.5 13.5 10 12 13l-1.5-3L7 8.5 10.5 7zM17 14l.8 1.7 1.7.8-1.7.8L17 19l-.8-1.7-1.7-.8 1.7-.8z",
        "download" to "M12 4v12M7 11l5 5 5-5M5 20h14",
        "home" to "M4 11l8-7 8 7M6 10v10h12V10",
        "image" to "M4 5h16v14H4zM4 16l5-5 4 4 3-3 4 4M15 9h.01",
        "eject" to "M12 5l8 9H4zM5 19h14",
        "film" to "M4 5h16v14H4zM8 5v14M16 5v14M4 9h4M4 15h4M16 9h4M16 15h4",
        "doc" to "M7 3h7l5 5v13H7zM14 3v5h5M10 13h6M10 17h6",
        "archive" to "M4 4h16v5H4zM5 9h14v11H5zM10 13h4",
        "box" to "M12 3l8 4v10l-8 4-8-4V7zM4 7l8 4 8-4M12 11v10",
        "user" to "M12 4a4 4 0 1 1 0 8a4 4 0 1 1 0-8zM4 20a8 8 0 0 1 16 0",
        "users" to "M9 8a3 3 0 1 1 0 6a3 3 0 1 1 0-6zM3 20a6 6 0 0 1 12 0M17 9a2.5 2.5 0 1 1 0 5M17 15a5 5 0 0 1 5 5",
        "phone" to "M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM11 18h2",
        "mail" to "M4 6h16v12H4zM4 7l8 6 8-6",
        "chat" to "M4 5h16v11H9l-5 4zM8 9h8M8 12h5",
        "globe" to "M12 3a9 9 0 1 1 0 18a9 9 0 1 1 0-18zM3 12h18M12 3c3 3 3 15 0 18M12 3c-3 3-3 15 0 18",
        "send" to "M21 4L3 11l6 2 2 6 3-4 4 3zM9 13l12-9",
        "channel" to "M4 10v4h3l8 4V6L7 10zM19 9v6",
        "pin" to "M12 21s-7-6.2-7-11a7 7 0 1 1 14 0c0 4.8-7 11-7 11zM12 7a3 3 0 1 1 0 6a3 3 0 1 1 0-6z",
        "wifi" to "M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01",
        "copy" to "M9 9h11v11H9zM5 15V4h11",
        "move" to "M5 12h14M13 6l6 6-6 6",
        "back10" to "M11.6 6V3.5L7.5 6.9l4.1 3.4V7.8a5.8 5.8 0 1 1-5.65 7.15",
        "fwd10" to "M12.4 6V3.5l4.1 3.4-4.1 3.4V7.8a5.8 5.8 0 1 0 5.65 7.15",
        "heart" to "M12 20s-8-4.7-8-10.5A4.5 4.5 0 0 1 12 7a4.5 4.5 0 0 1 8 2.5C20 15.3 12 20 12 20z",
        "text" to "M5 6V4h14v2M12 4v16M9 20h6",
        "wand" to "M15 4V2M15 16v-2M8 9h2M20 9h2M17.8 11.8L19 13M17.8 6.2L19 5M3 21l9-9M12.2 6.2L11 5",
        "sliders" to "M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M1 14h6M9 8h6M17 16h6",
        "brush" to "M9.06 11.9l8.07-8.06a2.85 2.85 0 1 1 4.03 4.03l-8.06 8.08M7.07 14.94c-1.66 0-3 1.35-3 3.02 0 1.33-2.5 1.52-2 2.02 1.08 1.1 2.49 2.02 4 2.02 2.2 0 4-1.8 4-4.04a3.01 3.01 0 0 0-3-3.02z",
        "flip_h" to "M12 3v18M8 7l-5 5 5 5V7zM16 7l5 5-5 5V7z",
        "flip_v" to "M3 12h18M7 8l5-5 5 5H7zM7 16l5 5 5-5H7z",
        "undo" to "M9 14L4 9l5-5M4 9h10.5a5.5 5.5 0 0 1 5.5 5.5v0a5.5 5.5 0 0 1-5.5 5.5H11",
        "redo" to "M15 14l5-5-5-5M20 9H9.5A5.5 5.5 0 0 0 4 14.5v0A5.5 5.5 0 0 0 9.5 20H13",
        "scissors" to "M6 6a3 3 0 1 1 0 6 3 3 0 0 1 0-6zM6 18a3 3 0 1 1 0 6 3 3 0 0 1 0-6zM20 4L8.12 15.88M14.47 14.48L20 20M8.12 8.12L12 12",
        "sticker" to "M12 3a9 9 0 1 1-9 9c0-5 4-9 9-9zM8.5 10h.01M15.5 10h.01M8 14c1.2 1.8 3.2 2.5 5.5 2M15 20.5V16a1 1 0 0 1 1-1h4.5",
        "mute" to "M11 5L6 9H2v6h4l5 4V5zM22 9l-6 6M16 9l6 6",
        "fx" to "M12 3l1.9 4.6L18.5 9l-4.6 1.9L12 15.5l-1.9-4.6L5.5 9l4.6-1.4zM5 17l1 2 2 1-2 1-1 2-1-2-2-1 2-1z",
        "layers" to "M12 2L2 7l10 5 10-5-10-5zM2 17l10 5 10-5M2 12l10 5 10-5",
        "cutout" to "M12 4a3.2 3.2 0 1 1 0 6.4A3.2 3.2 0 0 1 12 4zM7 19c.4-3.3 2.3-5.2 5-5.2s4.6 1.9 5 5.2M3 7V4h3M21 7V4h-3M3 17v3h3M21 17v3h-3",
        "backdrop" to "M3 5h18v14H3zM3 16l5-5 4 4 3-3 6 4M16 9a1.5 1.5 0 1 1 0 .01",
        "transition" to "M3 6h9v12H3zM12 8h9v8h-9zM8 12h8M14 9l3 3-3 3",
        "font" to "M4 19L10.5 5h1L18 19M6.2 14.5h8.6M17 9h4M19 7v4",
        "sparkle" to "M12 2l1.8 5.2L19 9l-5.2 1.8L12 16l-1.8-5.2L5 9l5.2-1.8zM19 15l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8z",
        "frame" to "M4 6a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2zM8 8h8v8H8z",
        "shield" to "M12 3l7 3v5c0 5-3.4 9.2-7 10-3.6-.8-7-5-7-10V6l7-3zM9 12l2 2 4-4",
        "terminal" to "M4 5h16v14H4zM7 9l3 3-3 3M12 15h5",
        "eye_off" to "M3 3l18 18M10.6 10.6a2 2 0 0 0 2.8 2.8M9.9 5.1A10.4 10.4 0 0 1 12 5c6 0 9.5 7 9.5 7a16 16 0 0 1-3.1 4.2M6.6 6.6A16.2 16.2 0 0 0 2.5 12S6 19 12 19a10.4 10.4 0 0 0 4.9-1.2",
    )

    /** Maps the old emoji / glyph labels that callers pass to U.bar onto icon names. */
    private val aliases = mapOf(
        "\u229e" to "grid", "\u21c5" to "sort", "\ud83d\udccb" to "paste", "\uff0b" to "plus", "+" to "plus", "\u2606" to "star", "\u2605" to "star_on",
        "\ud83d\uddc2" to "folder", "\u25b6" to "music", "\ud83d\uddd1" to "trash", "\ud83d\udd04" to "refresh", "\ud83e\uddf9" to "clean", "\ud83c\udf9a" to "eq",
        "\u21bb" to "rotate", "\u27f3" to "rotate", "\u24d8" to "info", "\u2197" to "share", "\u2699" to "settings", "\ud83d\udd13" to "unlock",
        "\ud83d\udd12" to "lock", "\ud83d\udcca" to "chart", "\u2601" to "cloud", "\ud83d\udc76" to "baby", "\ud83c\udfa7" to "headphones", "\ud83d\udcac" to "subtitle", "\u26f6" to "fit", "\u29c9" to "pip", "\u2715" to "close",
    )

    /** Spoken / long-press names for the header actions. */
    val labels = mapOf(
        "grid" to "Grid / list view", "sort" to "Sort", "paste" to "Paste", "plus" to "New", "star" to "Favorite",
        "star_on" to "Favorite", "folder" to "Folders", "music" to "Music player", "trash" to "Delete", "refresh" to "Rescan",
        "clean" to "Auto-clean", "eq" to "Equalizer", "rotate" to "Rotate", "info" to "Properties", "share" to "Share",
        "settings" to "Options", "speed" to "Playback speed", "more" to "More", "unlock" to "Lock now", "lock" to "Lock", "headphones" to "Audio only",
        "subtitle" to "Subtitles", "fit" to "Resize", "pip" to "Picture-in-picture", "close" to "Close", "check" to "Select all", "shuffle" to "Invert selection",
        "wand" to "MWeditor", "sliders" to "Adjustments", "brush" to "Draw", "flip_h" to "Flip horizontal", "flip_v" to "Flip vertical",
        "undo" to "Undo", "redo" to "Redo", "scissors" to "Trim / Cut", "sticker" to "Stickers", "mute" to "Mute audio", "fx" to "Effects", "layers" to "Compare", "cutout" to "AI Cutout", "backdrop" to "Locations", "transition" to "Transitions", "font" to "Fonts", "sparkle" to "Enhance", "frame" to "Frame", "shield" to "MWCvpn", "terminal" to "Terminal", "eye_off" to "EXIF Cleaner",
    )

    fun nameFor(label: String): String? = aliases[label] ?: if (data.containsKey(label)) label else null

    /** Closed shapes get a soft translucent fill under the outline for a modern two-tone look. */
    private val duo = setOf("grid", "folder", "star", "lock", "save", "paste", "info", "trash", "film", "doc", "archive", "box",
        "user", "users", "baby", "pin", "phone", "mail", "chat", "globe", "image", "heart", "pip", "subtitle", "channel", "music", "shield")

    private val cache = HashMap<String, Path>()

    fun path(name: String): Path? {
        val raw = data[name] ?: return null
        return cache.getOrPut(name) {
            try { PathParser.createPathFromPathData(raw.removePrefix("F:")) ?: Path() } catch (e: Exception) { Path() }
        }
    }

    fun filled(name: String) = data[name]?.startsWith("F:") == true

    class IconView(c: Context, var iconName: String, var tint: Int = Color.WHITE) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 2f
        }

        fun set(name: String) { iconName = name; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val p = path(iconName) ?: return
            val s = minOf(width, height) / 24f
            canvas.save()
            canvas.translate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
            canvas.scale(s, s)
            if (iconName in duo) {
                paint.style = Paint.Style.FILL; paint.color = (tint and 0xFFFFFF) or 0x40000000
                canvas.drawPath(p, paint)
            }
            paint.color = tint
            paint.style = if (filled(iconName)) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = 1.9f
            canvas.drawPath(p, paint)
            canvas.restore()
        }
    }

    fun view(c: Context, name: String, sizeDp: Int = 24, tint: Int = Color.WHITE): IconView =
        IconView(c, name, tint).apply { layoutParams = android.widget.LinearLayout.LayoutParams(U.dp(c, sizeDp), U.dp(c, sizeDp)) }
}
