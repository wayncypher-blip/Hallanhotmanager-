package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

class GithubBuildActivity : BaseActivity() {
    private lateinit var statusTv: TextView
    private lateinit var logTv: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot("GitHub Repo Builder", listOf("refresh" to { showPrompt() }))

        val pad = U.dp(this, 16)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        col.addView(U.text(this, "Build APK from GitHub Repository", 18f, t.text).apply {
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(0, 0, 0, U.dp(context, 8))
        })
        col.addView(U.text(this, "Enter any public GitHub repository (e.g. owner/repo or full https://github.com/owner/repo URL). Hallan will download the source zip, scan for Android gradle projects, extract build files, and stage them for APK Studio.", 13f, t.sub).apply {
            setPadding(0, 0, 0, U.dp(context, 16))
        })

        val et = EditText(this).apply {
            hint = "e.g. square/retrofit or https://github.com/square/retrofit"
            setTextColor(t.text)
            setHintTextColor(t.sub)
            background = U.cardBg(this@GithubBuildActivity, t.surface, 12)
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
        }
        col.addView(et, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 14) })

        val btn = U.text(this, "Clone & Prepare Android Project", 14f, Color.WHITE).apply {
            typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER
            background = U.round(this@GithubBuildActivity, t.accent, 12)
            setPadding(U.dp(context, 16), U.dp(context, 12), U.dp(context, 16), U.dp(context, 12))
            setOnClickListener {
                val input = et.text.toString().trim()
                if (input.isEmpty()) {
                    toast("Enter a GitHub repository URL or slug")
                    return@setOnClickListener
                }
                startCloneAndBuild(parseRepoSlug(input))
            }
        }
        col.addView(btn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(context, 20) })

        statusTv = U.text(this, "Ready to clone from GitHub", 13.5f, t.accent).apply {
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(0, 0, 0, U.dp(context, 8))
        }
        col.addView(statusTv)

        logTv = TextView(this).apply {
            text = "Logs will appear here once you start cloning a repository.\n"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFFCCE8D6.toInt())
            setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 10))
            background = U.cardBg(this@GithubBuildActivity, 0xFF0D1117.toInt(), 12)
        }
        val logScroll = ScrollView(this).apply { addView(logTv) }
        col.addView(logScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun parseRepoSlug(raw: String): String {
        var clean = raw.removePrefix("https://").removePrefix("http://").removePrefix("github.com/").trim('/')
        if (clean.endsWith(".git")) clean = clean.removeSuffix(".git")
        val parts = clean.split('/')
        if (parts.size >= 2) return "${parts[0]}/${parts[1]}"
        return clean
    }

    private fun appendLog(msg: String) {
        runOnUiThread {
            logTv.append("$msg\n")
            statusTv.text = msg
        }
    }

    private fun startCloneAndBuild(slug: String) {
        val zipUrl = "https://github.com/$slug/archive/refs/heads/main.zip"
        val masterZipUrl = "https://github.com/$slug/archive/refs/heads/master.zip"
        val outDir = File(Environment.getExternalStorageDirectory(), "Download/GitHubProjects/$slug").apply { mkdirs() }

        Thread {
            appendLog("Cloning $slug from GitHub...")
            var success = false
            var downloadedFile: File? = null

            for (urlStr in listOf(zipUrl, masterZipUrl)) {
                try {
                    val conn = URL(urlStr).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    if (conn.responseCode == 200) {
                        val tmp = File(outDir, "source.zip")
                        conn.inputStream.use { inp ->
                            FileOutputStream(tmp).use { out -> inp.copyTo(out, 64 * 1024) }
                        }
                        downloadedFile = tmp
                        success = true
                        break
                    }
                } catch (_: Exception) {}
            }

            if (!success || downloadedFile == null) {
                appendLog("Failed to download repository. Verify slug ($slug) and internet connection.")
                return@Thread
            }

            appendLog("Extracting source archive...")
            val projectRoot = File(outDir, "project").apply { mkdirs() }
            try {
                ZipInputStream(downloadedFile.inputStream()).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val name = entry.name.substringAfter('/')
                        if (name.isEmpty()) { zis.closeEntry(); continue }
                        val dest = File(projectRoot, name)
                        if (entry.isDirectory) {
                            dest.mkdirs()
                        } else {
                            dest.parentFile?.mkdirs()
                            FileOutputStream(dest).use { out -> zis.copyTo(out, 64 * 1024) }
                        }
                        zis.closeEntry()
                    }
                }
            } catch (e: Exception) {
                appendLog("Extraction error: ${e.message}")
                return@Thread
            }

            val gradleFiles = projectRoot.walkTopDown().filter { it.name == "build.gradle" || it.name == "build.gradle.kts" }.toList()
            val manifests = projectRoot.walkTopDown().filter { it.name == "AndroidManifest.xml" }.toList()

            appendLog("Scanned project: found ${gradleFiles.size} build.gradle(s), ${manifests.size} AndroidManifest(s).")
            if (manifests.isNotEmpty()) {
                val appDir = manifests.first().parentFile?.parentFile ?: projectRoot
                appendLog("Detected Android app module at: ${appDir.name}")
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("GitHub Project Cloned Successfully!")
                        .setMessage("Repository $slug has been extracted to:\n${projectRoot.path}\n\nOpen project folder in File Manager or inspect with APK Studio?")
                        .setPositiveButton("Open Folder") { _, _ ->
                            startActivity(Intent(this, FileListActivity::class.java).putExtra("path", projectRoot.path).putExtra("title", slug))
                        }
                        .setNeutralButton("APK Studio") { _, _ ->
                            val apkMatch = projectRoot.walkTopDown().filter { it.extension.lowercase() == "apk" }.firstOrNull()
                            if (apkMatch != null) {
                                startActivity(Intent(this, ApkStudioActivity::class.java).putExtra("apk_path", apkMatch.path))
                            } else {
                                toast("No prebuilt APK inside repo. Use terminal or Gradle to build.")
                                startActivity(Intent(this, TerminalActivity::class.java))
                            }
                        }
                        .setNegativeButton("Close", null)
                        .show()
                }
            } else {
                appendLog("Warning: No AndroidManifest.xml found. Repository may be a library or non-Android project.")
            }
        }.start()
    }

    private fun showPrompt() {}
}
