package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Built-in PDF viewer backed by Android's native PdfRenderer (no third-party native bloat). */
class PdfViewerActivity : BaseActivity() {
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var curBitmap: Bitmap? = null
    private var pageIndex = 0
    private var pageCount = 0
    private var zoom = 1.0f
    private var invert = false
    private lateinit var file: File
    private lateinit var iv: ImageView
    private lateinit var pageTv: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        file = File(path)
        if (!file.isFile) { toast("PDF file not found"); finish(); return }
        val title = intent.getStringExtra("title") ?: file.name

        val root = newRoot(
            title,
            listOf(
                "share" to { sharePdf() },
                "more" to { showMenu() }
            )
        )

        val t = Th.cur
        iv = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "PDF page preview"
        }
        val hScroll = HorizontalScrollView(this).apply {
            isFillViewport = true
            addView(iv, LinearLayout.LayoutParams(-2, -2))
        }
        val vScroll = ScrollView(this).apply {
            setBackgroundColor(if (t.dark) 0xFF0E1014.toInt() else 0xFFE5E7EB.toInt())
            addView(hScroll)
        }
        root.addView(vScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(t.surface)
            elevation = U.dp(context, 8).toFloat()
            setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 8))
        }
        fun btn(label: String, desc: String, fn: () -> Unit) = TextView(this).apply {
            text = label; textSize = 13f; setTextColor(t.text); gravity = Gravity.CENTER
            contentDescription = desc
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
            background = U.ripple(context, U.round(context, t.bg, 10), (t.accent and 0xFFFFFF) or 0x33000000)
            setOnClickListener { fn() }
        }
        bar.addView(btn("Prev", "Previous page") { if (pageIndex > 0) { pageIndex--; renderPage() } })
        pageTv = U.text(this, "0 / 0", 13f).apply {
            gravity = Gravity.CENTER
            typeface = Fonts.face(Typeface.BOLD)
            contentDescription = "Current page, tap to jump"
            setOnClickListener { jumpDialog() }
        }
        bar.addView(pageTv, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(btn("Next", "Next page") { if (pageIndex < pageCount - 1) { pageIndex++; renderPage() } })
        bar.addView(btn("−", "Zoom out") { zoom = (zoom - 0.25f).coerceAtLeast(0.75f); renderPage() },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = U.dp(this@PdfViewerActivity, 6) })
        bar.addView(btn("+", "Zoom in") { zoom = (zoom + 0.25f).coerceAtMost(3.0f); renderPage() },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = U.dp(this@PdfViewerActivity, 4) })
        root.addView(bar)
        setContentView(root)

        runCatching {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = fd
            renderer = PdfRenderer(fd)
            pageCount = renderer?.pageCount ?: 0
            if (pageCount > 0) renderPage() else toast("PDF has no pages")
        }.onFailure {
            toast("Unable to open PDF: ${it.message ?: "invalid or password-protected"}")
            finish()
        }
    }

    private fun renderPage() {
        val r = renderer ?: return
        if (pageIndex !in 0 until pageCount) return
        val page = r.openPage(pageIndex)
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(480)
        val targetW = (screenW * zoom).toInt().coerceIn(240, 3200)
        val targetH = ((targetW.toFloat() / page.width.coerceAtLeast(1)) * page.height).toInt().coerceIn(240, 4800)
        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        page.close()
        curBitmap?.recycle()
        curBitmap = bmp
        iv.setImageBitmap(bmp)
        iv.colorFilter = if (invert) {
            ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        } else null
        pageTv.text = "${pageIndex + 1} / $pageCount"
    }

    private fun jumpDialog() {
        if (pageCount <= 0) return
        val et = EditText(this).apply {
            hint = "Page 1..$pageCount"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("${pageIndex + 1}")
        }
        AlertDialog.Builder(this).setTitle("Go to page").setView(et)
            .setPositiveButton("Go") { _, _ ->
                val p = (et.text.toString().toIntOrNull() ?: return@setPositiveButton).coerceIn(1, pageCount) - 1
                pageIndex = p
                renderPage()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showMenu() {
        val opts = arrayOf(
            if (invert) "Night Invert: ON (turn off)" else "Night Invert: OFF (turn on)",
            "Go to Page",
            "Print PDF",
            "Open in External App"
        )
        AlertDialog.Builder(this).setTitle(file.name).setItems(opts) { _, w ->
            when (w) {
                0 -> { invert = !invert; renderPage() }
                1 -> jumpDialog()
                2 -> printPdf()
                3 -> Opener.external(this, file)
            }
        }.show()
    }

    private fun sharePdf() {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            val i = Intent(Intent.ACTION_SEND).setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share PDF"))
        }.onFailure { toast("Cannot share PDF") }
    }

    private fun printPdf() {
        val pm = getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes?,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) { callback.onLayoutCancelled(); return }
                val info = PrintDocumentInfo.Builder(file.name)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(pageCount)
                    .build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                runCatching {
                    FileInputStream(file).use { inp ->
                        FileOutputStream(destination.fileDescriptor).use { out ->
                            inp.copyTo(out)
                        }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                }.onFailure { callback.onWriteFailed(it.message) }
            }
        }
        pm.print(file.name, adapter, null)
    }

    override fun onDestroy() {
        curBitmap?.recycle(); curBitmap = null
        runCatching { renderer?.close() }; renderer = null
        runCatching { pfd?.close() }; pfd = null
        super.onDestroy()
    }
}
