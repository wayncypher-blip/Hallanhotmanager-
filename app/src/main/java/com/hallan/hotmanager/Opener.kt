package com.hallan.hotmanager

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

object Opener {
    @Volatile var pendingAudioQueue: List<String>? = null
    @Volatile var pendingVideoQueue: List<String>? = null

    fun open(act: Activity, path: String, siblings: List<String>? = null, after: () -> Unit = {}) {
        val f = File(path); val ext = U.ext(f.name)
        when {
            f.isDirectory -> act.startActivity(Intent(act, FileListActivity::class.java).putExtra("path", path).putExtra("title", f.name))
            ext in U.IMAGE -> {
                val imgs = (siblings ?: listOf(path)).filter { U.ext(it.substringAfterLast('/')) in U.IMAGE }
                val i = imgs.indexOf(path).coerceAtLeast(0)
                val from = maxOf(0, i - 150); val to = minOf(imgs.size, i + 151)
                act.startActivity(Intent(act, ImageViewerActivity::class.java)
                    .putStringArrayListExtra("list", ArrayList(imgs.subList(from, to))).putExtra("index", i - from))
            }
            ext in U.AUDIO -> {
                pendingAudioQueue = siblings?.filter { U.ext(it.substringAfterLast('/')) in U.AUDIO }?.takeIf { it.size > 1 }
                act.startActivity(Intent(act, MusicActivity::class.java).putExtra("path", path))
            }
            ext == "pdf" -> act.startActivity(Intent(act, PdfViewerActivity::class.java).putExtra("path", path).putExtra("title", f.name))
            ext in setOf("db", "sqlite", "sqlite3") -> act.startActivity(Intent(act, SqliteViewerActivity::class.java).putExtra("path", path))
            ext == "ts" && isLooksLikeText(f) -> act.startActivity(Intent(act, TextEditorActivity::class.java).putExtra("path", path))
            ext in U.VIDEO -> {
                pendingVideoQueue = siblings?.filter { U.ext(it.substringAfterLast('/')) in U.VIDEO }?.takeIf { it.size > 1 }
                act.startActivity(Intent(act, VideoActivity::class.java).putExtra("path", path))
            }
            U.isTextFile(f) -> act.startActivity(Intent(act, TextEditorActivity::class.java).putExtra("path", path))
            ArchiveExtractor.supported(f.name) -> extractDialog(act, f, after)
            ext == "apk" -> apkDialog(act, f, after)
            ext in setOf("apks", "xapk", "apkm") -> SplitApkInstaller.dialog(act, f, after)
            else -> external(act, f)
        }
    }

    private fun isLooksLikeText(f: File): Boolean = runCatching {
        val buf = ByteArray(512)
        val n = f.inputStream().use { it.read(buf) }
        if (n <= 0) return@runCatching true
        if (buf[0].toInt() == 0x47) return@runCatching false
        var bad = 0
        for (i in 0 until n) {
            val b = buf[i].toInt() and 0xFF
            if (b == 0) return@runCatching false
            if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) bad++
        }
        bad * 10 <= n
    }.getOrDefault(false)

    private fun apkDialog(act: Activity, f: File, after: () -> Unit) {
        AlertDialog.Builder(act).setTitle(f.name)
            .setItems(arrayOf("Install APK", "Inspect & Mod in APK Studio", "Extract APK as ZIP")) { _, w ->
                when (w) {
                    0 -> installApk(act, f)
                    1 -> act.startActivity(Intent(act, ApkStudioActivity::class.java).putExtra("apk_path", f.path))
                    2 -> extractDialog(act, f, after)
                }
            }.show()
    }

    fun openHex(act: Activity, f: File) {
        act.startActivity(Intent(act, HexViewerActivity::class.java).putExtra("path", f.path))
    }

    fun external(act: Activity, f: File) {
        try {
            val uri = FileProvider.getUriForFile(act, "${act.packageName}.provider", f)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(U.ext(f.name)) ?: "*/*"
            act.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        } catch (e: Exception) { Toast.makeText(act, "No app can open this file", Toast.LENGTH_SHORT).show() }
    }

    fun installApk(act: Activity, f: File) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(act).setTitle("Allow installing apps")
                .setMessage("Turn on \u201cAllow from this source\u201d for Hallan Hot Manager, then tap the APK again.")
                .setPositiveButton("Open settings") { _, _ ->
                    act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
                }.setNegativeButton("Cancel", null).show()
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(act, "${act.packageName}.provider", f)
            act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { Toast.makeText(act, "Can't install this APK", Toast.LENGTH_SHORT).show() }
    }

    fun extractDialog(act: Activity, f: File, after: () -> Unit) {
        AlertDialog.Builder(act).setTitle(f.name).setMessage("Extract to a folder next to this archive?")
            .setPositiveButton("Extract") { _, _ -> beginExtract(act, f, after) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun beginExtract(act: Activity, f: File, after: () -> Unit) {
        Thread {
            val needs = runCatching { ArchiveExtractor.needsPassword(f) }.getOrDefault(false)
            act.runOnUiThread { if (needs) askPassword(act, f, null, after) else runExtract(act, f, null, after) }
        }.start()
    }

    private fun askPassword(act: Activity, f: File, error: String?, after: () -> Unit) {
        val et = EditText(act).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(act).setTitle("\ud83d\udd11 Password needed")
            .setMessage(error ?: "${f.name} is password-protected.").setView(et)
            .setPositiveButton("Extract") { _, _ -> runExtract(act, f, et.text.toString(), after) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runExtract(act: Activity, f: File, password: String?, after: () -> Unit) {
        Thread {
            val total = runCatching { ArchiveExtractor.total(f) }.getOrDefault(f.length())
            act.runOnUiThread {
                val t = Transfer(act, "Extracting\u2026", total); t.show()
                Thread {
                    val dest = FileOps.unique(f.parentFile ?: File("/"), ArchiveExtractor.baseName(f.name))
                    val r = runCatching { ArchiveExtractor.extract(f, dest, t, password) }
                    val msg = t.finish()
                    val wrong = r.exceptionOrNull() is WrongPassword
                    if (r.isFailure) dest.deleteRecursively()
                    act.runOnUiThread {
                        if (wrong) askPassword(act, f, "Wrong password. Try again.", after)
                        else {
                            Toast.makeText(act, r.fold({ n -> "Extracted $n files \u00b7 $msg" }, { e -> "Failed: ${e.message}" }), Toast.LENGTH_LONG).show()
                            after()
                        }
                    }
                }.start()
            }
        }.start()
    }
}
