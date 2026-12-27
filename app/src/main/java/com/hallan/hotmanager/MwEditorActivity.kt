package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * MWeditor Creative Studio Hub:
 * Clean, graphical & iconic workspace organized into Create, Utilities, and Library tabs:
 * - Video & Motion Studio (Media3 Effects, Transitions, Timed Subtitles, Fonts, Audio Mix)
 * - Photo & Retouch Studio (Live Filter Previews, 13-Ch Adjust, Fonts, Draw, Frames)
 * - AI Cutout & Virtual Locations (Background Remover -> Town, Beach, Studio & 14+ scenes)
 * - Creative Utilities (Collage, PDF Scan, Precision Crop, Batch Watermark, Audio Extractor)
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MwEditorActivity : BaseActivity() {
    private lateinit var navBar: LinearLayout
    private lateinit var contentCol: LinearLayout
    private var activeSection = 0 // 0 = Create, 1 = Utilities, 2 = Library
    private var pickMode = 0 // 1 = photo, 2 = video, 3 = crop, 4 = extract audio, 5 = cutout, 6 = subtitles, 7 = transitions

    private var cachedVideos = listOf<File>()
    private var cachedPhotos = listOf<File>()
    private var cachedExports = listOf<File>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = newRoot("MWeditor Studio", listOf("refresh" to { Scan.invalidate(); loadMediaAsync() }))
        val t = Th.cur

        // Compact Iconic Section Switcher (replaces billboard stack)
        navBar = LinearLayout(this).apply {
            setBackgroundColor(t.surface)
            setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 8))
            elevation = U.dp(context, 2).toFloat()
        }
        val sections = listOf(
            "wand" to "Studio",
            "grid" to "Toolkit",
            "folder" to "Media & Exports"
        )
        sections.forEachIndexed { idx, (ic, lbl) ->
            val tab = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 8))
                addView(Icons.IconView(context, ic, Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 17), U.dp(context, 17)).apply {
                    rightMargin = U.dp(this@MwEditorActivity, 6)
                })
                addView(U.text(context, lbl, 12.5f, Color.WHITE).apply {
                    typeface = Fonts.face(Typeface.BOLD)
                    maxLines = 1
                })
                setOnClickListener {
                    activeSection = idx
                    styleNav()
                    renderSection()
                }
            }
            navBar.addView(tab, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (idx < 2) rightMargin = U.dp(this@MwEditorActivity, 6)
            })
        }
        root.addView(navBar)

        contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 14), U.dp(context, 14), U.dp(context, 14), U.dp(context, 28))
        }
        root.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(contentCol) }, LinearLayout.LayoutParams(-1, 0, 1f))
        addBanner(root)
        setContentView(root)

        styleNav()
        renderSection()
        loadMediaAsync()
    }

    override fun onResume() {
        super.onResume()
        loadExportsAsync()
    }

    private fun styleNav() {
        val t = Th.cur
        for (i in 0 until navBar.childCount) {
            val tab = navBar.getChildAt(i) as LinearLayout
            val on = i == activeSection
            tab.background = U.round(this, if (on) t.accent else t.bg, 12)
            (tab.getChildAt(0) as Icons.IconView).tint = if (on) Color.WHITE else t.sub
            (tab.getChildAt(1) as TextView).setTextColor(if (on) Color.WHITE else t.text)
        }
    }

    private fun renderSection() {
        contentCol.removeAllViews()
        when (activeSection) {
            0 -> renderCreateStudio()
            1 -> renderToolkitGrid()
            else -> renderLibrarySection()
        }
    }

    // ---------- TAB 0: Iconic Create Studio ----------
    private fun renderCreateStudio() {
        val t = Th.cur

        // Dual Primary Iconic Launchers: Video Studio + Photo Studio
        val dual = LinearLayout(this)
        fun heroCard(icon: String, badge: String, title: String, desc: String, c1: Int, c2: Int, fn: () -> Unit): View {
            val wrap = FrameLayout(this).apply {
                background = U.ripple(this@MwEditorActivity, GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(c1, c2)).apply {
                    cornerRadius = U.dp(context, 18).toFloat()
                }, 0x44FFFFFF)
                clipToOutline = true
                setOnClickListener { fn() }
                Anim.press(this, 0.96f)
            }
            wrap.addView(ShimmerSweepView(this), FrameLayout.LayoutParams(-1, -1))
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(U.dp(context, 14), U.dp(context, 14), U.dp(context, 14), U.dp(context, 14))
                val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                val ic = Icons.IconView(context, icon, Color.WHITE)
                Anim.floatY(ic, 2f, 2200)
                top.addView(FrameLayout(context).apply {
                    background = U.round(context, 0x33FFFFFF, 12)
                    setPadding(U.dp(context, 9), U.dp(context, 9), U.dp(context, 9), U.dp(context, 9))
                    addView(ic, FrameLayout.LayoutParams(U.dp(context, 24), U.dp(context, 24)))
                })
                top.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
                top.addView(U.text(context, badge, 9.5f, Color.WHITE).apply {
                    typeface = Fonts.face(Typeface.BOLD)
                    background = U.round(context, 0x33000000, 8)
                    setPadding(U.dp(context, 7), U.dp(context, 3), U.dp(context, 7), U.dp(context, 3))
                })
                addView(top)
                addView(U.text(context, title, 16f, Color.WHITE).apply {
                    typeface = Fonts.face(Typeface.BOLD); setPadding(0, U.dp(context, 12), 0, U.dp(context, 2))
                })
                addView(U.text(context, desc, 11f, 0xDEFFFFFF.toInt()).apply { maxLines = 2 })
            }
            wrap.addView(inner, FrameLayout.LayoutParams(-1, -2))
            return wrap
        }

        dual.addView(
            heroCard("film", "PRO FX", "Video Studio", "Looks, Motion FX, Subtitles & Audio", 0xFF651FFF.toInt(), 0xFF3949AB.toInt()) {
                chooseMedia(isVideo = true, targetTab = 0)
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwEditorActivity, 5) }
        )
        dual.addView(
            heroCard("image", "30 LOOKS", "Photo Studio", "Filters, 16-Ch Adjust, Draw & Frame", 0xFFFF6D00.toInt(), 0xFFD84315.toInt()) {
                chooseMedia(isVideo = false, targetTab = 2)
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = U.dp(this@MwEditorActivity, 5) }
        )
        contentCol.addView(dual, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwEditorActivity, 10) })

        // Featured Full-Width Graphical Banner: AI Cutout & Virtual Locations Studio
        val cutoutHero = FrameLayout(this).apply {
            background = U.ripple(this@MwEditorActivity, GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF00897B.toInt(), 0xFF0277BD.toInt())).apply {
                cornerRadius = U.dp(context, 18).toFloat()
            }, 0x44FFFFFF)
            clipToOutline = true
            setOnClickListener { chooseMedia(isVideo = false, targetTab = 0, pickTag = 5) }
            Anim.press(this, 0.97f)
        }
        cutoutHero.addView(ShimmerSweepView(this), FrameLayout.LayoutParams(-1, -1))
        val chRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(context, 15), U.dp(context, 14), U.dp(context, 15), U.dp(context, 14))
            addView(FrameLayout(context).apply {
                background = U.round(context, 0x33FFFFFF, 14)
                setPadding(U.dp(context, 11), U.dp(context, 11), U.dp(context, 11), U.dp(context, 11))
                addView(Icons.IconView(context, "cutout", Color.WHITE), FrameLayout.LayoutParams(U.dp(context, 28), U.dp(context, 28)))
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@MwEditorActivity, 13) })
            val txtCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            txtCol.addView(U.text(context, "AI Background Remover & Locations", 15f, Color.WHITE).apply {
                typeface = Fonts.face(Typeface.BOLD)
            })
            txtCol.addView(U.text(context, "Remove background cleanly with Keep+/Erase- & place into 37 realistic photo scenes", 11.5f, 0xE2FFFFFF.toInt()).apply {
                setPadding(0, U.dp(context, 2), 0, 0)
            })
            addView(txtCol, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Icons.IconView(context, "backdrop", 0xCCFFFFFF.toInt()), LinearLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20)).apply {
                leftMargin = U.dp(this@MwEditorActivity, 8)
            })
        }
        cutoutHero.addView(chRow, FrameLayout.LayoutParams(-1, -2))
        contentCol.addView(cutoutHero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwEditorActivity, 16) })

        // Iconic Quick Modules Row (Direct Entry into Studio Tools — no text clutter)
        contentCol.addView(U.eyebrow(this, "Quick Studio Modules", t.sub).apply {
            textSize = 11f; setPadding(U.dp(context, 2), 0, 0, U.dp(context, 8))
        })

        val modGrid = GridLayout(this).apply { columnCount = if (resources.configuration.screenWidthDp >= 600) 4 else 2 }
        val modules = listOf(
            Triple("backdrop", "Real Locations", "37 Photo & Studio Scenes") to (0xFF00897B.toInt() to { chooseMedia(false, 1, 1) }),
            Triple("transition", "Transitions", "Intro, Join & Outro FX") to (0xFF5C6BC0.toInt() to { chooseMedia(true, 4, 7) }),
            Triple("subtitle", "Subtitles & SRT", "Timed Captions + Fonts") to (0xFF26A69A.toInt() to { chooseMedia(true, 5, 6) }),
            Triple("sparkle", "Photo Retouch", "Curves, HSL & Spot Heal") to (0xFFFFA726.toInt() to { chooseMedia(false, 3, 1) })
        )
        val cols = modGrid.columnCount
        modules.forEachIndexed { idx, (meta, act) ->
            val card = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = U.ripple(context, U.cardBg(context, t.surface, 14), (act.first and 0xFFFFFF) or 0x33000000)
                setPadding(U.dp(context, 10), U.dp(context, 10), U.dp(context, 10), U.dp(context, 10))
                addView(U.iconTile(context, meta.first, act.first, 36, 10), LinearLayout.LayoutParams(U.dp(context, 36), U.dp(context, 36)).apply {
                    rightMargin = U.dp(this@MwEditorActivity, 9)
                })
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                col.addView(U.text(context, meta.second, 13f).apply { typeface = Fonts.face(Typeface.BOLD); maxLines = 1 })
                col.addView(U.text(context, meta.third, 10.5f, t.sub).apply { maxLines = 1 })
                addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { act.second() }
                Anim.press(this, 0.96f)
            }
            modGrid.addView(card, GridLayout.LayoutParams(GridLayout.spec(idx / cols), GridLayout.spec(idx % cols, 1f)).apply {
                width = 0
                setMargins(U.dp(this@MwEditorActivity, 4), U.dp(this@MwEditorActivity, 4), U.dp(this@MwEditorActivity, 4), U.dp(this@MwEditorActivity, 4))
            })
        }
        contentCol.addView(modGrid, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwEditorActivity, 16) })

        // Compact Recent Strip (Tap any photo or video directly!)
        contentCol.addView(sectionHeader("Jump Back In", "View Library") {
            activeSection = 2; styleNav(); renderSection()
        })
        val recentStrip = LinearLayout(this)
        val mixed = (cachedVideos.take(4).map { it to true } + cachedPhotos.take(6).map { it to false })
            .sortedByDescending { it.first.lastModified() }.take(8)
        if (mixed.isEmpty()) {
            recentStrip.addView(U.text(this, "Tap Video Studio, Photo Studio, or AI Cutout above to start.", 12f, t.sub))
        } else {
            mixed.forEach { (f, isVid) ->
                val card = FrameLayout(this).apply {
                    background = U.cardBg(context, t.surface, 12)
                    clipToOutline = true
                    setOnClickListener { openEditor(f.path, isVid, initialTab = if (isVid) 0 else 2) }
                    Anim.press(this, 0.95f)
                }
                card.addView(Tiles.thumb(this, f, 82, 82), FrameLayout.LayoutParams(-1, -1))
                card.addView(U.iconTile(this, if (isVid) "film" else "image", if (isVid) 0xFF7C4DFF.toInt() else 0xFFFF7043.toInt(), 22, 7),
                    FrameLayout.LayoutParams(U.dp(this, 22), U.dp(this, 22), Gravity.TOP or Gravity.END).apply {
                        topMargin = U.dp(this@MwEditorActivity, 5); rightMargin = U.dp(this@MwEditorActivity, 5)
                    })
                recentStrip.addView(card, LinearLayout.LayoutParams(U.dp(this, 82), U.dp(this, 82)).apply {
                    rightMargin = U.dp(this@MwEditorActivity, 8)
                })
            }
        }
        contentCol.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(recentStrip) })
    }

    // ---------- TAB 1: Iconic Utilities Toolkit ----------
    private fun renderToolkitGrid() {
        val t = Th.cur
        contentCol.addView(U.eyebrow(this, "Creative Utilities & Export Tools", t.sub).apply {
            textSize = 11f; setPadding(U.dp(context, 2), 0, 0, U.dp(context, 10))
        })
        val cols = if (resources.configuration.screenWidthDp >= 600) 3 else 2
        val grid = GridLayout(this).apply { columnCount = cols }
        val tools = listOf(
            Triple("cutout", "Remove BG Cutout", "Auto AI, Keep+ & Edge Trim") to (0xFF00897B.toInt() to { chooseMedia(false, 0, 5) }),
            Triple("backdrop", "BG Locations (37)", "Travel, Nature, Studio & Blur") to (0xFF00BFA5.toInt() to { chooseMedia(false, 1, 1) }),
            Triple("image", "Frame Grabber", "Video Frame -> HD PNG") to (0xFF29B6F6.toInt() to { chooseFileForTool(true, "Frame Grabber", 8) { grabVideoFrame(it) } }),
            Triple("film", "Key-Frame Burst", "Export 8 PNG Frames") to (0xFF5C6BC0.toInt() to { chooseFileForTool(true, "Key-Frame Burst", 9) { exportVideoBurst(it) } }),
            Triple("speed", "Video FX & Motion", "28 Looks, Ramps & Keyframes") to (0xFFFF7043.toInt() to { chooseMedia(true, 1, 2) }),
            Triple("crop", "Canvas & Aspect", "9:16 Reels, 16:9, PiP Logo") to (0xFF7E57C2.toInt() to { chooseMedia(true, 8, 2) }),
            Triple("sparkle", "Color Palette", "Extract Hex Swatches") to (0xFFFFB300.toInt() to { chooseFileForTool(false, "Color Palette", 10) { extractColorPalette(it) } }),
            Triple("doc", "AI OCR Scanner", "Photo to Editable Text") to (0xFF00838F.toInt() to { chooseFileForTool(false, "AI OCR Scanner", 11) { runOfflineOcr(it) } }),
            Triple("wand", "AI Photo Tagger", "Offline Object Labels") to (0xFF8E24AA.toInt() to { chooseFileForTool(false, "AI Photo Tagger", 12) { runOfflineTagger(it) } }),
            Triple("check", "AI Blur Check", "Sharpness Quality Score") to (0xFF43A047.toInt() to { chooseFileForTool(false, "AI Blur Check", 13) { runOfflineQualityCheck(it) } }),
            Triple("grid", "Collage Grid", "2 to 4 Photo Layout") to (0xFF26A69A.toInt() to { startCollage() }),
            Triple("doc", "Scan & PDF", "Color or B&W Docs") to (0xFFEF5350.toInt() to { startPhotosToPdf() }),
            Triple("crop", "Precision Crop", "Rotate, Flip, Aspect") to (0xFF42A5F5.toInt() to { chooseFileForTool(false, "Precision Crop", 3) { startActivity(Intent(this, CropActivity::class.java).putExtra("path", it.path)) } }),
            Triple("music", "Extract Audio", "Video to M4A Track") to (0xFFFFCA28.toInt() to { chooseFileForTool(true, "Extract Audio", 4) { extractAudio(it) } }),
            Triple("layers", "Batch Watermark", "Resize & Stamp All") to (0xFFAB47BC.toInt() to { startBatchPhotoTool() }),
            Triple("clean", "Clean Cache", "Free Studio Temp Files") to (0xFF78909C.toInt() to { clearStudioCache() })
        )
        tools.forEachIndexed { idx, (meta, act) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = U.ripple(context, U.cardBg(context, t.surface, 16), (act.first and 0xFFFFFF) or 0x33000000)
                setPadding(U.dp(context, 14), U.dp(context, 14), U.dp(context, 14), U.dp(context, 14))
                addView(U.iconTile(context, meta.first, act.first, 42, 12), LinearLayout.LayoutParams(U.dp(context, 42), U.dp(context, 42)))
                addView(U.text(context, meta.second, 14f).apply {
                    typeface = Fonts.face(Typeface.BOLD); setPadding(0, U.dp(context, 10), 0, U.dp(context, 2))
                })
                addView(U.text(context, meta.third, 11f, t.sub))
                setOnClickListener { act.second() }
                Anim.press(this, 0.96f)
            }
            grid.addView(card, GridLayout.LayoutParams(GridLayout.spec(idx / cols), GridLayout.spec(idx % cols, 1f)).apply {
                width = 0
                setMargins(U.dp(this@MwEditorActivity, 4), U.dp(this@MwEditorActivity, 4), U.dp(this@MwEditorActivity, 4), U.dp(this@MwEditorActivity, 4))
            })
        }
        contentCol.addView(grid)
    }

    // ---------- TAB 2: Media & Studio Exports Library ----------
    private fun renderLibrarySection() {
        val t = Th.cur

        contentCol.addView(sectionHeader("Recent Videos", "All Videos") {
            startActivity(Intent(this, FileListActivity::class.java).putExtra("cat", 3).putExtra("title", "Videos"))
        })
        val vidRow = LinearLayout(this)
        fillThumbRow(vidRow, cachedVideos, isVideo = true)
        contentCol.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(vidRow) },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwEditorActivity, 14) })

        contentCol.addView(sectionHeader("Recent Photos", "All Photos") {
            startActivity(Intent(this, FileListActivity::class.java).putExtra("cat", 1).putExtra("title", "Images"))
        })
        val picRow = LinearLayout(this)
        fillThumbRow(picRow, cachedPhotos, isVideo = false)
        contentCol.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(picRow) },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwEditorActivity, 16) })

        contentCol.addView(sectionHeader("MWeditor Exports", "Open Folder") {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MWeditor").apply { mkdirs() }
            startActivity(Intent(this, FileListActivity::class.java).putExtra("cat", 0).putExtra("title", "MWeditor Exports").putExtra("path", dir.path))
        })
        if (cachedExports.isEmpty()) {
            contentCol.addView(U.text(this, "Saved videos, cutouts, collages, PDFs, and audio exports appear here.", 12f, t.sub))
        } else {
            cachedExports.forEach { f ->
                val r = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = U.ripple(context, U.cardBg(context, t.surface, 14), (t.accent and 0xFFFFFF) or 0x33000000)
                    setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 8))
                    setOnClickListener { Opener.open(this@MwEditorActivity, f.path, cachedExports.map { it.path }) }
                    addView(Tiles.thumb(context, f, 44), LinearLayout.LayoutParams(U.dp(context, 44), U.dp(context, 44)).apply { rightMargin = U.dp(context, 12) })
                    val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(U.text(context, f.name, 13f).apply { typeface = Fonts.face(Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    col.addView(U.text(context, "${U.size(f.length())} · ${f.parentFile?.parentFile?.name ?: "Saved"}", 11f, t.sub))
                    addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(U.iconButton(context, "share", "Share", t.accent, 0x1A000000, 0x33000000) {
                        runCatching {
                            val uri = FileProvider.getUriForFile(this@MwEditorActivity, "$packageName.provider", f)
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("*/*").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share Export"))
                        }
                    }, LinearLayout.LayoutParams(U.dp(context, 36), U.dp(context, 36)))
                }
                contentCol.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwEditorActivity, 6) })
            }
        }
    }

    private fun fillThumbRow(row: LinearLayout, files: List<File>, isVideo: Boolean) {
        val t = Th.cur
        if (files.isEmpty()) {
            row.addView(U.text(this, if (isVideo) "No recent videos indexed" else "No recent photos indexed", 12f, t.sub))
            return
        }
        files.forEach { f ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = U.ripple(context, U.cardBg(context, t.surface, 12), (t.accent and 0xFFFFFF) or 0x33000000)
                setPadding(U.dp(context, 6), U.dp(context, 6), U.dp(context, 6), U.dp(context, 6))
                addView(Tiles.thumb(context, f, 88, 68), LinearLayout.LayoutParams(U.dp(context, 88), U.dp(context, 68)))
                addView(U.text(context, f.name, 10.5f).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    setPadding(U.dp(context, 2), U.dp(context, 5), U.dp(context, 2), 0)
                })
                setOnClickListener { openEditor(f.path, isVideo) }
                Anim.press(this, 0.94f)
            }
            row.addView(card, LinearLayout.LayoutParams(U.dp(this, 100), -2).apply { rightMargin = U.dp(this@MwEditorActivity, 8) })
        }
    }

    private fun sectionHeader(title: String, action: String, fn: () -> Unit): View = LinearLayout(this).apply {
        val t = Th.cur
        gravity = Gravity.CENTER_VERTICAL
        setPadding(U.dp(context, 2), 0, U.dp(context, 2), U.dp(context, 8))
        addView(U.eyebrow(context, title, t.sub).apply { textSize = 11.5f }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(U.text(context, action, 12f, t.accent).apply { typeface = Fonts.face(Typeface.BOLD); setOnClickListener { fn() } })
    }

    // ---------- Media Chooser & Loaders ----------
    private var pendingTargetTab = 0

    private fun chooseFileForTool(isVideo: Boolean, title: String, pickTag: Int, onPicked: (File) -> Unit) {
        val sd = Environment.getExternalStorageDirectory().path
        val cat = if (isVideo) 3 else 1
        Thread {
            val files = Scan.get(sd, cat).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(30)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val opts = arrayOf(
                    if (isVideo) "Browse System Video Picker" else "Browse System Photo Picker",
                    "Select From Recent ${if (isVideo) "Videos" else "Photos"} (${files.size})"
                )
                AlertDialog.Builder(this)
                    .setTitle(title)
                    .setItems(opts) { _, w ->
                        if (w == 0 || files.isEmpty()) {
                            pickMode = pickTag
                            launchSystemPicker(if (isVideo) "video/*" else "image/*")
                        } else {
                            AlertDialog.Builder(this)
                                .setTitle("Select ${if (isVideo) "Video" else "Photo"}")
                                .setItems(files.map { "${it.name} (${U.size(it.length())})" }.toTypedArray()) { _, i ->
                                    onPicked(files[i])
                                }.setNegativeButton("Cancel", null).show()
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    private fun chooseMedia(isVideo: Boolean, targetTab: Int = 0, pickTag: Int = if (isVideo) 2 else 1) {
        pendingTargetTab = targetTab
        val sd = Environment.getExternalStorageDirectory().path
        val cat = if (isVideo) 3 else 1
        Thread {
            val files = Scan.get(sd, cat).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(30)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val options = arrayOf(
                    if (isVideo) "Browse System Video Picker" else "Browse System Photo Picker",
                    "Select From Recent Device ${if (isVideo) "Videos" else "Photos"} (${files.size})"
                )
                AlertDialog.Builder(this)
                    .setTitle(if (isVideo) "Open Video in MWeditor" else "Open Photo in MWeditor")
                    .setItems(options) { _, w ->
                        if (w == 0 || files.isEmpty()) {
                            pickMode = pickTag
                            launchSystemPicker(if (isVideo) "video/*" else "image/*")
                        } else {
                            AlertDialog.Builder(this)
                                .setTitle("Select ${if (isVideo) "Video" else "Photo"}")
                                .setItems(files.map { "${it.name} (${U.size(it.length())})" }.toTypedArray()) { _, i ->
                                    openEditor(files[i].path, isVideo, pendingTargetTab)
                                }.setNegativeButton("Cancel", null).show()
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    private fun launchSystemPicker(mime: String) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
        startActivityForResult(intent, 201)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 201 || res != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            val isVid = pickMode in setOf(2, 4, 6, 7, 8, 9)
            val file = copyUriToCache(uri, if (isVid) "video" else "image")
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (file == null) { toast("Unable to open selected file"); return@runOnUiThread }
                when (pickMode) {
                    1 -> openEditor(file.path, isVideo = false, initialTab = pendingTargetTab)
                    2 -> openEditor(file.path, isVideo = true, initialTab = pendingTargetTab)
                    3 -> startActivity(Intent(this, CropActivity::class.java).putExtra("path", file.path))
                    4 -> extractAudio(file)
                    5 -> openEditor(file.path, isVideo = false, initialTab = 0) // Remove BG
                    6 -> openEditor(file.path, isVideo = true, initialTab = 5)  // Subtitles
                    7 -> openEditor(file.path, isVideo = true, initialTab = 4)  // Transitions
                    8 -> grabVideoFrame(file)
                    9 -> exportVideoBurst(file)
                    10 -> extractColorPalette(file)
                11 -> runOfflineOcr(file)
                12 -> runOfflineTagger(file)
                13 -> runOfflineQualityCheck(file)
                }
            }
        }.start()
    }

    private fun grabVideoFrame(video: File) {
        toast("Extracting HD frame…")
        Thread {
            val saved = runCatching {
                val mmr = android.media.MediaMetadataRetriever()
                try {
                    mmr.setDataSource(video.path)
                    val durMs = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 2000L
                    val bmp = mmr.getFrameAtTime((durMs / 2L) * 1000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST) ?: return@runCatching null
                    val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor").apply { mkdirs() }
                    val out = FileOps.unique(outDir, "${video.nameWithoutExtension}_frame.png")
                    out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bmp.recycle()
                    android.media.MediaScannerConnection.scanFile(this, arrayOf(out.path), null, null)
                    out
                } finally { mmr.release() }
            }.getOrNull()
            runOnUiThread {
                toast(if (saved != null) "Saved ${saved.name}" else "Could not extract frame")
                if (saved != null) loadExportsAsync()
            }
        }.start()
    }

    private fun exportVideoBurst(video: File) {
        toast("Exporting 8 key frames…")
        Thread {
            var count = 0
            val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor/Burst_${video.nameWithoutExtension}").apply { mkdirs() }
            val mmr = android.media.MediaMetadataRetriever()
            try {
                mmr.setDataSource(video.path)
                val durMs = (mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 4000L).coerceAtLeast(1000L)
                val step = durMs / 8L
                for (i in 0 until 8) {
                    val bmp = mmr.getFrameAtTime((i * step) * 1000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val out = File(outDir, String.format("frame_%02d.png", i + 1))
                    out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, it) }
                    bmp.recycle()
                    count++
                }
                android.media.MediaScannerConnection.scanFile(this, arrayOf(outDir.path), null, null)
            } finally { runCatching { mmr.release() } }
            runOnUiThread {
                toast(if (count > 0) "Saved $count frames to Pictures/MWeditor/${outDir.name}" else "Could not extract frames")
                loadExportsAsync()
            }
        }.start()
    }

    private fun runOfflineOcr(image: File) {
        toast("Scanning text offline with ML Kit OCR…")
        Thread {
            val bmp = android.graphics.BitmapFactory.decodeFile(image.path)
            if (bmp == null) { runOnUiThread { toast("Could not decode image") }; return@Thread }
            OfflineAi.recognizeText(bmp) { text ->
                if (isFinishing || isDestroyed) return@recognizeText
                if (text.isBlank()) return@recognizeText toast("No readable text found")
                AlertDialog.Builder(this).setTitle("Extracted Text (Offline OCR)")
                    .setMessage(text.take(3000))
                    .setPositiveButton("Copy All") { _, _ ->
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("ocr_text", text))
                        toast("Copied extracted text")
                    }
                    .setNeutralButton("Open in Editor") { _, _ ->
                        val out = File(File(cacheDir, "ocr").apply { mkdirs() }, "${image.nameWithoutExtension}_ocr.txt")
                        out.writeText(text, Charsets.UTF_8)
                        startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path))
                    }
                    .setNegativeButton("Close", null).show()
            }
        }.start()
    }

    private fun runOfflineTagger(image: File) {
        toast("Tagging photo offline…")
        Thread {
            val bmp = android.graphics.BitmapFactory.decodeFile(image.path)
            if (bmp == null) { runOnUiThread { toast("Could not decode image") }; return@Thread }
            OfflineAi.labelImage(bmp) { tags ->
                if (isFinishing || isDestroyed) return@labelImage
                val msg = if (tags.isEmpty()) "No confident labels detected."
                else tags.take(12).joinToString("\n") { (name, conf) -> "• $name  (${(conf * 100).toInt()}%)" }
                AlertDialog.Builder(this).setTitle("AI Photo Tags (${image.name})")
                    .setMessage(msg).setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private fun runOfflineQualityCheck(image: File) {
        toast("Checking sharpness offline…")
        Thread {
            val bmp = android.graphics.BitmapFactory.decodeFile(image.path)
            if (bmp == null) { runOnUiThread { toast("Could not decode image") }; return@Thread }
            val score = OfflineAi.sharpnessScore(bmp)
            val label = OfflineAi.sharpnessLabel(score)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                AlertDialog.Builder(this).setTitle("AI Quality & Sharpness")
                    .setMessage("File: ${image.name}\nResolution: ${bmp.width} × ${bmp.height}\nSharpness Score: ${String.format(Locale.US, "%.1f", score)}\nVerdict: $label")
                    .setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private fun extractColorPalette(image: File) {
        Thread {
            val hexes = runCatching {
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = android.graphics.BitmapFactory.decodeFile(image.path, opts) ?: return@runCatching emptyList<Pair<String, Int>>()
                val counts = HashMap<Int, Int>()
                val stepX = (bmp.width / 24).coerceAtLeast(1)
                val stepY = (bmp.height / 24).coerceAtLeast(1)
                var y = 0
                while (y < bmp.height) {
                    var x = 0
                    while (x < bmp.width) {
                        val c = bmp.getPixel(x, y)
                        val r = (android.graphics.Color.red(c) / 24) * 24
                        val g = (android.graphics.Color.green(c) / 24) * 24
                        val b = (android.graphics.Color.blue(c) / 24) * 24
                        val q = android.graphics.Color.rgb(r, g, b)
                        counts[q] = (counts[q] ?: 0) + 1
                        x += stepX
                    }
                    y += stepY
                }
                bmp.recycle()
                counts.entries.sortedByDescending { it.value }.take(6).map { (col, _) ->
                    String.format("#%06X", col and 0xFFFFFF) to col
                }
            }.getOrDefault(emptyList())
            runOnUiThread {
                if (hexes.isEmpty()) return@runOnUiThread toast("Could not extract colors")
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(U.dp(context, 18), U.dp(context, 12), U.dp(context, 18), U.dp(context, 8))
                }
                hexes.forEach { (hex, col) ->
                    val row = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(U.dp(context, 10), U.dp(context, 9), U.dp(context, 10), U.dp(context, 9))
                        background = U.ripple(context, U.round(context, Th.cur.surface, 12), (col and 0xFFFFFF) or 0x33000000)
                        addView(View(context).apply { background = U.round(context, col, 8) }, LinearLayout.LayoutParams(U.dp(context, 36), U.dp(context, 36)).apply { rightMargin = U.dp(this@MwEditorActivity, 12) })
                        addView(U.text(context, hex, 15f).apply { typeface = Fonts.face(Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
                        addView(U.text(context, "Tap to copy", 11f, Th.cur.sub))
                        setOnClickListener {
                            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("Color", hex))
                            toast("Copied $hex")
                        }
                    }
                    box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwEditorActivity, 6) })
                }
                AlertDialog.Builder(this).setTitle("Extracted Palette · ${image.name}").setView(box).setPositiveButton("Done", null).show()
            }
        }.start()
    }

    private fun openEditor(path: String, isVideo: Boolean, initialTab: Int = if (isVideo) 0 else 2) {
        val cls = if (isVideo) VideoEditorActivity::class.java else PhotoEditorActivity::class.java
        startActivity(Intent(this, cls).putExtra("path", path).putExtra("tab", initialTab))
    }

    private fun copyUriToCache(uri: Uri, kind: String): File? {
        return try {
            var name = "${kind}_${System.currentTimeMillis()}"
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
            val safe = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val outDir = File(cacheDir, "mweditor_in").apply { mkdirs() }
            val out = File(outDir, safe)
            contentResolver.openInputStream(uri)?.use { inp ->
                FileOutputStream(out).use { os -> inp.copyTo(os) }
            } ?: return null
            if (out.exists() && out.length() > 0) out else null
        } catch (_: Exception) { null }
    }

    private fun loadMediaAsync() {
        val sd = Environment.getExternalStorageDirectory().path
        Thread {
            val vids = Scan.get(sd, 3).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(14)
            val imgs = Scan.get(sd, 1).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(14)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                cachedVideos = vids
                cachedPhotos = imgs
                if (activeSection == 0 || activeSection == 2) renderSection()
            }
        }.start()
        loadExportsAsync()
    }

    private fun loadExportsAsync() {
        Thread {
            val dirs = listOf(
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MWeditor"),
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor"),
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MWeditor"),
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "MWeditor")
            )
            val list = dirs.flatMap { it.listFiles()?.toList().orEmpty() }
                .filter { it.isFile && it.length() > 0 }
                .sortedByDescending { it.lastModified() }
                .take(15)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                cachedExports = list
                if (activeSection == 2) renderSection()
            }
        }.start()
    }

    private fun clearStudioCache() {
        val d = File(cacheDir, "mweditor_in")
        val bytes = d.listFiles()?.sumOf { it.length() } ?: 0L
        d.deleteRecursively()
        toast("Cleared ${U.size(bytes)} of studio temporary cache")
    }

    // ---------- Collage Maker ----------
    private fun startCollage() {
        val sd = Environment.getExternalStorageDirectory().path
        Thread {
            val imgs = Scan.get(sd, 1).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(40)
            runOnUiThread {
                if (imgs.size < 2) { toast("At least 2 photos are required"); return@runOnUiThread }
                val sel = BooleanArray(imgs.size)
                AlertDialog.Builder(this)
                    .setTitle("Select 2 to 4 Photos for Collage")
                    .setMultiChoiceItems(imgs.map { it.name }.toTypedArray(), sel) { _, i, checked -> sel[i] = checked }
                    .setPositiveButton("Create Collage") { _, _ ->
                        val picked = imgs.filterIndexed { idx, _ -> sel[idx] }.take(4)
                        if (picked.size < 2) { toast("Select at least 2 photos"); return@setPositiveButton }
                        buildCollage(picked)
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    private fun buildCollage(files: List<File>) {
        toast("Generating high-resolution collage\u2026")
        Thread {
            val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = FileOps.unique(outDir, "Collage_$stamp.jpg")
            val canvasSize = 1800
            val gap = 24
            val out = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            cv.drawColor(Color.WHITE)
            val n = files.size
            val rects: List<RectF> = when (n) {
                2 -> listOf(
                    RectF(gap.toFloat(), gap.toFloat(), canvasSize / 2f - gap / 2f, (canvasSize - gap).toFloat()),
                    RectF(canvasSize / 2f + gap / 2f, gap.toFloat(), (canvasSize - gap).toFloat(), (canvasSize - gap).toFloat())
                )
                3 -> listOf(
                    RectF(gap.toFloat(), gap.toFloat(), canvasSize / 2f - gap / 2f, (canvasSize - gap).toFloat()),
                    RectF(canvasSize / 2f + gap / 2f, gap.toFloat(), (canvasSize - gap).toFloat(), canvasSize / 2f - gap / 2f),
                    RectF(canvasSize / 2f + gap / 2f, canvasSize / 2f + gap / 2f, (canvasSize - gap).toFloat(), (canvasSize - gap).toFloat())
                )
                else -> listOf(
                    RectF(gap.toFloat(), gap.toFloat(), canvasSize / 2f - gap / 2f, canvasSize / 2f - gap / 2f),
                    RectF(canvasSize / 2f + gap / 2f, gap.toFloat(), (canvasSize - gap).toFloat(), canvasSize / 2f - gap / 2f),
                    RectF(gap.toFloat(), canvasSize / 2f + gap / 2f, canvasSize / 2f - gap / 2f, (canvasSize - gap).toFloat()),
                    RectF(canvasSize / 2f + gap / 2f, canvasSize / 2f + gap / 2f, (canvasSize - gap).toFloat(), (canvasSize - gap).toFloat())
                )
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            files.forEachIndexed { idx, f ->
                val bm = Thumbs.full(f.path, 1200) ?: return@forEachIndexed
                val dst = rects[idx]
                val dstRatio = dst.width() / dst.height()
                val srcRatio = bm.width.toFloat() / bm.height
                val srcRect = if (srcRatio > dstRatio) {
                    val sw = (bm.height * dstRatio).toInt()
                    val sx = (bm.width - sw) / 2
                    Rect(sx, 0, sx + sw, bm.height)
                } else {
                    val sh = (bm.width / dstRatio).toInt()
                    val sy = (bm.height - sh) / 2
                    Rect(0, sy, bm.width, sy + sh)
                }
                cv.drawBitmap(bm, srcRect, dst, paint)
                bm.recycle()
            }
            val ok = runCatching {
                FileOutputStream(outFile).use { out.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                true
            }.getOrDefault(false)
            out.recycle()
            runOnUiThread {
                if (ok) {
                    MediaScannerConnection.scanFile(this, arrayOf(outFile.path), null, null); Scan.invalidate()
                    loadExportsAsync()
                    AlertDialog.Builder(this).setTitle("Collage Exported")
                        .setMessage("Saved to Pictures/MWeditor/${outFile.name}")
                        .setPositiveButton("Open in Photo Studio") { _, _ -> openEditor(outFile.path, false, 1) }
                        .setNegativeButton("Done", null).show()
                } else toast("Failed to save collage")
            }
        }.start()
    }

    // ---------- Scan & Photos to PDF ----------
    private fun startPhotosToPdf() {
        val sd = Environment.getExternalStorageDirectory().path
        Thread {
            val imgs = Scan.get(sd, 1).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(40)
            runOnUiThread {
                if (imgs.isEmpty()) { toast("No photos found on device"); return@runOnUiThread }
                val sel = BooleanArray(imgs.size)
                val scanMode = CheckBox(this).apply { text = "Apply High-Contrast B&W Document Scan Enhancement" }
                AlertDialog.Builder(this)
                    .setTitle("Select Photos for PDF Export")
                    .setMultiChoiceItems(imgs.map { it.name }.toTypedArray(), sel) { _, i, c -> sel[i] = c }
                    .setView(scanMode.apply { setPadding(U.dp(context, 20), U.dp(context, 8), U.dp(context, 20), 0) })
                    .setPositiveButton("Generate PDF") { _, _ ->
                        val picked = imgs.filterIndexed { i, _ -> sel[i] }
                        if (picked.isEmpty()) return@setPositiveButton
                        exportPhotosPdf(picked, scanMode.isChecked)
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    private fun exportPhotosPdf(files: List<File>, docScanEnhance: Boolean) {
        toast("Building PDF document (${files.size} page(s))\u2026")
        Thread {
            val doc = PdfDocument()
            var pages = 0
            try {
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                if (docScanEnhance) {
                    val m = ColorMatrix().apply {
                        setSaturation(0f)
                        postConcat(ColorMatrix(floatArrayOf(1.6f, 0f, 0f, 0f, -55f, 0f, 1.6f, 0f, 0f, -55f, 0f, 0f, 1.6f, 0f, -55f, 0f, 0f, 0f, 1f, 0f)))
                    }
                    paint.colorFilter = ColorMatrixColorFilter(m)
                }
                files.forEachIndexed { idx, f ->
                    val bm = Thumbs.full(f.path, 1600) ?: return@forEachIndexed
                    val pageW = 1240; val pageH = 1754
                    val info = PdfDocument.PageInfo.Builder(pageW, pageH, idx + 1).create()
                    val page = doc.startPage(info)
                    val cv = page.canvas
                    cv.drawColor(Color.WHITE)
                    val margin = 48f
                    val scale = minOf((pageW - 2 * margin) / bm.width, (pageH - 2 * margin) / bm.height)
                    val dw = bm.width * scale; val dh = bm.height * scale
                    val left = (pageW - dw) / 2f; val top = (pageH - dh) / 2f
                    cv.drawBitmap(bm, null, RectF(left, top, left + dw, top + dh), paint)
                    doc.finishPage(page)
                    bm.recycle()
                    pages++
                }
                if (pages == 0) throw IllegalStateException("No readable images selected")
                val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "MWeditor").apply { mkdirs() }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val prefix = if (docScanEnhance) "Scan_" else "Document_"
                val pdfFile = FileOps.unique(outDir, "$prefix$stamp.pdf")
                FileOutputStream(pdfFile).use { doc.writeTo(it) }
                runOnUiThread {
                    MediaScannerConnection.scanFile(this, arrayOf(pdfFile.path), null, null); Scan.invalidate()
                    loadExportsAsync()
                    toast("Saved to Documents/MWeditor/${pdfFile.name}")
                }
            } catch (e: Exception) {
                runOnUiThread { toast("PDF generation error: ${e.message ?: "failed"}") }
            } finally { doc.close() }
        }.start()
    }

    // ---------- Batch Watermark & Resizer ----------
    private fun startBatchPhotoTool() {
        val sd = Environment.getExternalStorageDirectory().path
        Thread {
            val imgs = Scan.get(sd, 1).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(40)
            runOnUiThread {
                if (imgs.isEmpty()) { toast("No photos found on device"); return@runOnUiThread }
                val sel = BooleanArray(imgs.size)
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 20), U.dp(context, 8), U.dp(context, 20), 0) }
                val et = EditText(this).apply { hint = "Corner Watermark (optional, e.g. \u00a9 Studio)" }
                val cb1080 = CheckBox(this).apply { text = "Resize longest side to 1080px HD"; isChecked = true }
                box.addView(et); box.addView(cb1080)
                AlertDialog.Builder(this)
                    .setTitle("Batch Watermark & Resize")
                    .setMultiChoiceItems(imgs.map { it.name }.toTypedArray(), sel) { _, i, c -> sel[i] = c }
                    .setView(box)
                    .setPositiveButton("Process Selected") { _, _ ->
                        val picked = imgs.filterIndexed { i, _ -> sel[i] }
                        if (picked.isEmpty()) return@setPositiveButton
                        runBatchWatermark(picked, et.text.toString().trim(), if (cb1080.isChecked) 1080 else 2048)
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    private fun runBatchWatermark(files: List<File>, watermark: String, maxSide: Int) {
        toast("Processing ${files.size} image(s)\u2026")
        Thread {
            val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWeditor").apply { mkdirs() }
            var done = 0
            files.forEach { f ->
                val raw = Thumbs.full(f.path, maxSide) ?: return@forEach
                val scale = if (max(raw.width, raw.height) > maxSide) maxSide.toFloat() / max(raw.width, raw.height) else 1f
                val w = max(1, (raw.width * scale).toInt()); val h = max(1, (raw.height * scale).toInt())
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val cv = Canvas(out)
                cv.drawBitmap(raw, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
                raw.recycle()
                if (watermark.isNotEmpty()) {
                    val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0xE6FFFFFF.toInt(); textSize = max(24f, w * 0.032f)
                        typeface = Fonts.face(Typeface.BOLD)
                        setShadowLayer(4f, 1.5f, 1.5f, 0xBB000000.toInt())
                    }
                    cv.drawText(watermark, w * 0.035f, h - h * 0.04f, tp)
                }
                val dest = FileOps.unique(outDir, "${f.nameWithoutExtension}_batch.jpg")
                runCatching { FileOutputStream(dest).use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }; done++ }
                out.recycle()
                MediaScannerConnection.scanFile(this, arrayOf(dest.path), null, null)
            }
            runOnUiThread {
                Scan.invalidate(); loadExportsAsync()
                toast("Batch complete: $done of ${files.size} saved to Pictures/MWeditor")
            }
        }.start()
    }

    // ---------- Extract Audio ----------
    private fun extractAudio(videoFile: File) {
        val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MWeditor").apply { mkdirs() }
        val outFile = FileOps.unique(outDir, videoFile.nameWithoutExtension + "_audio.m4a")
        toast("Extracting audio stream\u2026")
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(videoFile)))
            .setRemoveVideo(true)
            .build()
        val transformer = Transformer.Builder(this)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                    MediaScannerConnection.scanFile(this@MwEditorActivity, arrayOf(outFile.path), null, null)
                    Scan.invalidate(); loadExportsAsync()
                    toast("Audio saved: Music/MWeditor/${outFile.name}")
                }
                override fun onError(composition: androidx.media3.transformer.Composition, exportResult: ExportResult, exportException: ExportException) {
                    outFile.delete()
                    toast("Extraction failed: ${exportException.localizedMessage ?: "unsupported codec"}")
                }
            }).build()
        transformer.start(item, outFile.path)
    }
}
