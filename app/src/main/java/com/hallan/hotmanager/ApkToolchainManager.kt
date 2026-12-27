package com.hallan.hotmanager

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages downloadable APK Studio build dependencies (apktool.jar, smali.jar, baksmali.jar,
 * uber-apk-signer.jar) stored in app-private storage, plus system/Termux java & aapt2 detection
 * and live-streamed apktool build execution.
 */
object ApkToolchainManager {

    data class ToolDep(
        val id: String,
        val fileName: String,
        val title: String,
        val description: String,
        val url: String
    )

    val DEPS = listOf(
        ToolDep(
            id = "apktool",
            fileName = "apktool.jar",
            title = "Apktool v2.11.0",
            description = "Full resource/XML decoder & compiler (official iBotPeaches release)",
            url = "https://github.com/iBotPeaches/Apktool/releases/download/v2.11.0/apktool_2.11.0.jar"
        ),
        ToolDep(
            id = "baksmali",
            fileName = "baksmali.jar",
            title = "Baksmali v2.5.2",
            description = "DEX bytecode disassembler to editable .smali source files",
            url = "https://bitbucket.org/JesusFreke/smali/downloads/baksmali-2.5.2.jar"
        ),
        ToolDep(
            id = "smali",
            fileName = "smali.jar",
            title = "Smali v2.5.2",
            description = "Assembler that compiles modified .smali back into classes.dex",
            url = "https://bitbucket.org/JesusFreke/smali/downloads/smali-2.5.2.jar"
        ),
        ToolDep(
            id = "signer",
            fileName = "uber-apk-signer.jar",
            title = "Uber APK Signer v1.3.0",
            description = "External zipalign + multi-scheme APK signing utility",
            url = "https://github.com/patrickfav/uber-apk-signer/releases/download/v1.3.0/uber-apk-signer-1.3.0.jar"
        )
    )

    fun dir(ctx: Context): File = File(ctx.noBackupFilesDir, "apk_toolchain").apply { mkdirs() }

    fun fileFor(ctx: Context, dep: ToolDep): File = File(dir(ctx), dep.fileName)

    fun isInstalled(ctx: Context, dep: ToolDep): Boolean {
        val f = fileFor(ctx, dep)
        return f.exists() && f.length() > 16_384L
    }

    fun installedCount(ctx: Context): Int = DEPS.count { isInstalled(ctx, it) }

    fun sha256(file: File): String = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    fun findJavaBinary(): String? {
        val candidates = listOf(
            "/data/data/com.termux/files/usr/bin/java",
            "/system/bin/java",
            "java"
        )
        for (c in candidates) {
            if (c.startsWith("/")) {
                if (File(c).canExecute()) return c
            } else {
                val ok = runCatching {
                    val p = ProcessBuilder(c, "-version").redirectErrorStream(true).start()
                    p.waitFor() == 0
                }.getOrDefault(false)
                if (ok) return c
            }
        }
        return null
    }

    fun findAapt2Binary(ctx: Context): String? {
        val local = File(dir(ctx), "aapt2")
        if (local.exists() && local.canExecute()) return local.path
        val candidates = listOf(
            "/data/data/com.termux/files/usr/bin/aapt2",
            "aapt2"
        )
        for (c in candidates) {
            if (c.startsWith("/")) {
                if (File(c).canExecute()) return c
            } else {
                val ok = runCatching {
                    val p = ProcessBuilder(c, "version").redirectErrorStream(true).start()
                    p.waitFor() == 0
                }.getOrDefault(false)
                if (ok) return c
            }
        }
        return null
    }

    fun download(
        ctx: Context,
        dep: ToolDep,
        cancelFlag: AtomicBoolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        onDone: (Result<File>) -> Unit
    ) {
        Thread {
            val dest = fileFor(ctx, dep)
            val tmp = File(dir(ctx), dep.fileName + ".part")
            val result = runCatching {
                var currentUrl = dep.url
                var conn: HttpURLConnection? = null
                var redirects = 0
                while (redirects < 6) {
                    val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000
                        readTimeout = 30_000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "HallanHotManager/APKStudio")
                    }
                    c.connect()
                    val code = c.responseCode
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val next = c.getHeaderField("Location") ?: error("Redirect missing Location")
                        c.disconnect()
                        currentUrl = next
                        redirects++
                        continue
                    }
                    if (code !in 200..299) {
                        c.disconnect()
                        error("HTTP $code downloading ${dep.fileName}")
                    }
                    conn = c
                    break
                }
                val activeConn = conn ?: error("Too many redirects")
                val total = activeConn.contentLengthLong
                var downloaded = 0L
                activeConn.inputStream.use { inp ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(16 * 1024)
                        var lastUi = 0L
                        while (true) {
                            if (cancelFlag.get()) error("Download cancelled")
                            val n = inp.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 120L) {
                                lastUi = now
                                onProgress(downloaded, total)
                            }
                        }
                    }
                }
                activeConn.disconnect()
                onProgress(downloaded, total)
                if (tmp.length() < 16_384L) error("Downloaded file is unexpectedly small")
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                dest
            }.onFailure {
                runCatching { tmp.delete() }
            }
            onDone(result)
        }.start()
    }

    fun importFromUri(ctx: Context, uri: Uri, targetName: String): Result<File> = runCatching {
        val clean = targetName.replace(Regex("[^A-Za-z0-9._-]+"), "_")
        val dest = File(dir(ctx), clean)
        ctx.contentResolver.openInputStream(uri)?.use { inp ->
            FileOutputStream(dest).use { out -> inp.copyTo(out) }
        } ?: error("Cannot read selected file")
        if (clean == "aapt2") dest.setExecutable(true)
        dest
    }

    /**
     * Runs `java -jar apktool.jar b <projectDir> -o <outApk>` when a local Java runtime
     * (e.g., Termux openjdk-17) and apktool.jar are installed, streaming console output live.
     */
    fun runApktoolBuild(
        ctx: Context,
        projectDir: File,
        outApk: File,
        onLine: (String) -> Unit,
        onDone: (Boolean, String) -> Unit
    ) {
        val java = findJavaBinary()
        val apktool = fileFor(ctx, DEPS[0])
        if (!apktool.exists()) {
            onDone(false, "apktool.jar is not downloaded yet. Open Dependencies Manager to download it.")
            return
        }
        if (java == null) {
            onDone(false, "No standalone Java runtime found on this device. Install openjdk-17 in Termux (`pkg install openjdk-17 aapt2`), or use the built-in Pure-Kotlin APK Compiler & Signer which works offline immediately.")
            return
        }
        Thread {
            val aapt2 = findAapt2Binary(ctx)
            val cmd = mutableListOf(java, "-Xmx512m", "-jar", apktool.path, "b", projectDir.path, "-o", outApk.path)
            if (aapt2 != null) {
                cmd.add("--aapt")
                cmd.add(aapt2)
            }
            onLine("$ " + cmd.joinToString(" "))
            val res = runCatching {
                val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
                BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null) {
                        onLine(line!!)
                    }
                }
                val code = proc.waitFor()
                code == 0 && outApk.exists()
            }
            val ok = res.getOrDefault(false)
            val msg = if (ok) "apktool build finished successfully!" else (res.exceptionOrNull()?.message ?: "apktool exited with an error")
            onDone(ok, msg)
        }.start()
    }
}
