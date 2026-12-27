package com.hallan.hotmanager

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

object SplitApkInstaller {
    fun dialog(act: Activity, f: File, after: () -> Unit) {
        AlertDialog.Builder(act)
            .setTitle(f.name)
            .setItems(arrayOf("Install Split APK Bundle", "Extract Bundle Contents")) { _, w ->
                when (w) {
                    0 -> install(act, f)
                    1 -> Opener.extractDialog(act, f, after)
                }
            }
            .show()
    }

    fun install(act: Activity, f: File) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(act)
                .setTitle("Allow installing apps")
                .setMessage("Turn on \u201cAllow from this source\u201d for Hallan Hot Manager, then tap ${f.name} again.")
                .setPositiveButton("Open settings") { _, _ ->
                    act.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${act.packageName}")
                        )
                    )
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val dlg = Transfer(act, "Preparing ${f.name}\u2026", f.length()).apply { show() }
        Thread {
            var session: PackageInstaller.Session? = null
            try {
                ZipFile(f).use { zip ->
                    val allEntries = zip.entries().asSequence().toList()
                    val apkEntries = allEntries.filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }
                    val obbEntries = allEntries.filter {
                        !it.isDirectory && it.name.replace('\\', '/').contains("Android/obb/", ignoreCase = true)
                    }

                    if (apkEntries.isEmpty()) {
                        throw IllegalStateException("No .apk splits found inside ${f.name}")
                    }

                    if (obbEntries.isNotEmpty()) {
                        val extRoot = Environment.getExternalStorageDirectory()
                        for (obb in obbEntries) {
                            val norm = obb.name.replace('\\', '/')
                            val rel = norm.substring(norm.indexOf("Android/obb/", ignoreCase = true))
                            val dest = File(extRoot, rel)
                            dest.parentFile?.mkdirs()
                            zip.getInputStream(obb).use { inp ->
                                FileOutputStream(dest).use { out ->
                                    inp.copyTo(out, 64 * 1024)
                                }
                            }
                        }
                    }

                    val totalSize = apkEntries.sumOf { if (it.size > 0) it.size else 0L }
                    val installer = act.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        if (totalSize > 0L) setSize(totalSize)
                        if (Build.VERSION.SDK_INT >= 31) {
                            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                        }
                    }

                    val sessionId = installer.createSession(params)
                    session = installer.openSession(sessionId)

                    val buf = ByteArray(64 * 1024)
                    apkEntries.forEachIndexed { idx, entry ->
                        val safeName = "split_${idx}_" + entry.name.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
                        val entrySize = if (entry.size > 0) entry.size else -1L
                        session!!.openWrite(safeName, 0, entrySize).use { out ->
                            zip.getInputStream(entry).use { inp ->
                                while (true) {
                                    val n = inp.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    dlg.step(n.toLong(), entry.name.substringAfterLast('/'))
                                }
                            }
                            session!!.fsync(out)
                        }
                    }

                    val statusIntent = Intent(act, SplitApkStatusReceiver::class.java)
                    val flags = if (Build.VERSION.SDK_INT >= 31) {
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                    val pi = PendingIntent.getBroadcast(act, sessionId, statusIntent, flags)
                    session!!.commit(pi.intentSender)
                    session!!.close()
                    session = null

                    act.runOnUiThread {
                        dlg.finish()
                        Toast.makeText(
                            act,
                            "Installing ${apkEntries.size} split APK(s)\u2026 confirm prompt if shown.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                runCatching { session?.abandon() }
                runCatching { session?.close() }
                act.runOnUiThread {
                    dlg.finish()
                    Toast.makeText(act, "Split APK error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}
