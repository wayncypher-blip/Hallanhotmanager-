package com.hallan.hotmanager

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Resumable multi-file HTTP/HTTPS download engine for MWCbroWser.
 * Supports arbitrary file types (apk, mp3, mp4, bin, exe, zip, pdf, iso, html, etc.),
 * data: base64 media URIs, Referer/Cookie authenticated media CDNs, and HLS (.m3u8) streams,
 * kept alive in the background via TransferService.
 */
object MwcDownloadEngine {

    enum class Status { DOWNLOADING, PAUSED, STOPPED, COMPLETED, FAILED }

    data class Task(
        val id: String,
        val url: String,
        var fileName: String,
        var filePath: String,
        var mimeType: String = "",
        @Volatile var status: Status = Status.DOWNLOADING,
        @Volatile var downloadedBytes: Long = 0L,
        @Volatile var totalBytes: Long = -1L,
        @Volatile var speedBytesPerSec: Long = 0L,
        @Volatile var errorMessage: String? = null,
        var createdAt: Long = System.currentTimeMillis(),
        var referer: String = ""
    ) {
        val percent: Int
            get() = when {
                status == Status.COMPLETED -> 100
                totalBytes > 0L -> ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                else -> 0
            }
    }

    private const val PREF_KEY = "mwcbrowser_downloads_v1"
    private val main = Handler(Looper.getMainLooper())
    private val tasks = CopyOnWriteArrayList<Task>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val stopFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var loaded = false

    fun downloadDir(ctx: Context): File {
        val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(pub, "MWCbroWser")
        return if (runCatching { dir.mkdirs(); dir.canWrite() }.getOrDefault(false)) dir
        else File(ctx.filesDir, "MWCbroWser").apply { mkdirs() }
    }

    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            loaded = true
            val raw = U.prefs(ctx).getString(PREF_KEY, null) ?: return
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val st = runCatching { Status.valueOf(o.optString("status", "PAUSED")) }.getOrDefault(Status.PAUSED)
                    val fixedSt = if (st == Status.DOWNLOADING) Status.PAUSED else st
                    tasks.add(
                        Task(
                            id = o.getString("id"),
                            url = o.getString("url"),
                            fileName = o.optString("fileName", "download.bin"),
                            filePath = o.optString("filePath", ""),
                            mimeType = o.optString("mimeType", ""),
                            status = fixedSt,
                            downloadedBytes = o.optLong("downloadedBytes", 0L),
                            totalBytes = o.optLong("totalBytes", -1L),
                            errorMessage = o.optString("errorMessage").takeIf { it.isNotEmpty() },
                            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                            referer = o.optString("referer", "")
                        )
                    )
                }
            }
        }
    }

    private fun save(ctx: Context) {
        runCatching {
            val arr = JSONArray()
            tasks.take(150).forEach { t ->
                arr.put(
                    JSONObject()
                        .put("id", t.id)
                        .put("url", t.url)
                        .put("fileName", t.fileName)
                        .put("filePath", t.filePath)
                        .put("mimeType", t.mimeType)
                        .put("status", t.status.name)
                        .put("downloadedBytes", t.downloadedBytes)
                        .put("totalBytes", t.totalBytes)
                        .put("errorMessage", t.errorMessage ?: "")
                        .put("createdAt", t.createdAt)
                        .put("referer", t.referer)
                )
            }
            U.prefs(ctx).edit().putString(PREF_KEY, arr.toString()).apply()
        }
    }

    fun addListener(l: () -> Unit) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun notifyListeners() {
        main.post { listeners.forEach { runCatching { it() } } }
    }

    fun allTasks(ctx: Context): List<Task> {
        ensureLoaded(ctx)
        return tasks.toList()
    }

    fun activeCount(): Int = tasks.count { it.status == Status.DOWNLOADING }

    val DOWNLOADABLE_EXTENSIONS = setOf(
        "apk", "xapk", "apks", "apkm", "aab", "ipa", "deb", "rpm", "dmg",
        "exe", "msi", "bat", "sh", "bin", "iso", "img", "rom", "hex", "elf",
        "mp3", "m4a", "wav", "flac", "ogg", "opus", "aac", "wma", "weba",
        "mp4", "m4v", "mkv", "avi", "mov", "webm", "flv", "wmv", "3gp", "ts",
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "mobi",
        "txt", "csv", "json", "xml", "sql", "db", "sqlite", "ttf", "otf",
        "png", "jpg", "jpeg", "webp", "gif", "svg", "bmp", "ico", "avif", "torrent"
    )

    fun looksLikeDownloadUrl(url: String): Boolean {
        val clean = url.trim().substringBefore('?').substringBefore('#')
        val lower = clean.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        val seg = lower.substringAfterLast('/')
        if ('.' !in seg) return false
        val ext = seg.substringAfterLast('.')
        return ext in DOWNLOADABLE_EXTENSIONS
    }

    fun guessFileName(url: String, contentDisposition: String? = null, mimeType: String? = null): String {
        val trimmed = url.trim()
        if (trimmed.startsWith("data:", ignoreCase = true)) {
            val header = trimmed.substringAfter("data:").substringBefore(",")
            val dataMime = header.substringBefore(";").trim().ifEmpty { mimeType.orEmpty() }
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(dataMime)?.takeIf { it.isNotBlank() } ?: "bin"
            return "media_${System.currentTimeMillis()}.$ext"
        }
        if (!contentDisposition.isNullOrBlank()) {
            val utf8 = Regex("filename\\*\\s*=\\s*UTF-8''([^;\\r\\n]+)", RegexOption.IGNORE_CASE).find(contentDisposition)?.groupValues?.get(1)
            val plain = Regex("filename\\s*=\\s*\"?([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE).find(contentDisposition)?.groupValues?.get(1)
            val picked = (utf8 ?: plain)?.trim()?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            if (!picked.isNullOrBlank()) return sanitizeName(picked)
        }
        val pathSeg = runCatching { Uri.parse(trimmed).lastPathSegment }.getOrNull()
            ?: trimmed.substringBefore('?').substringBefore('#').substringAfterLast('/')
        var name = sanitizeName(runCatching { URLDecoder.decode(pathSeg, "UTF-8") }.getOrDefault(pathSeg))
        if (name.isBlank() || name == "/") name = "download_${System.currentTimeMillis()}"
        if (!name.contains('.') && !mimeType.isNullOrBlank()) {
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType.substringBefore(';').trim())
            if (!ext.isNullOrBlank()) name += ".$ext"
        }
        if (!name.contains('.')) {
            val qMime = Regex("(?:mime|mime_type)=([a-z]+(?:%2F|/)([a-z0-9.+-]+))", RegexOption.IGNORE_CASE).find(trimmed)
            val ext = qMime?.groupValues?.getOrNull(2)?.lowercase()?.let {
                when (it) {
                    "mpeg" -> "mp3"
                    "quicktime" -> "mov"
                    "x-matroska" -> "mkv"
                    else -> it
                }
            }
            if (!ext.isNullOrBlank()) name += ".$ext"
        }
        return name
    }

    private fun sanitizeName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n]+"), "_").trim().trimStart('.').take(120).ifEmpty { "file_${System.currentTimeMillis()}" }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists() && !File(dir, "$name.part").exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = if ('.' in name) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (i < 9999) {
            f = File(dir, "${base}_($i)$ext")
            if (!f.exists() && !File(dir, "${f.name}.part").exists()) return f
            i++
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
    }

    fun startDownload(
        ctx: Context,
        url: String,
        suggestedName: String? = null,
        mimeType: String? = null,
        userAgent: String? = null,
        cookies: String? = null,
        referer: String? = null
    ): Task {
        ensureLoaded(ctx)
        val dir = downloadDir(ctx)
        val initialName = if (!suggestedName.isNullOrBlank()) sanitizeName(suggestedName) else guessFileName(url, null, mimeType)
        val dest = uniqueFile(dir, initialName)
        val task = Task(
            id = UUID.randomUUID().toString(),
            url = url.trim(),
            fileName = dest.name,
            filePath = dest.path,
            mimeType = mimeType.orEmpty(),
            status = Status.DOWNLOADING,
            referer = referer.orEmpty()
        )
        tasks.add(0, task)
        save(ctx)
        notifyListeners()
        if (task.url.startsWith("data:", ignoreCase = true)) {
            saveDataUriWorker(ctx.applicationContext, task)
        } else {
            launchWorker(ctx.applicationContext, task, userAgent, cookies)
        }
        return task
    }

    private fun saveDataUriWorker(ctx: Context, task: Task) {
        Thread {
            try {
                val raw = task.url
                val comma = raw.indexOf(',')
                if (comma <= 5) error("Invalid data URI")
                val meta = raw.substring(5, comma)
                val payload = raw.substring(comma + 1)
                val isB64 = meta.contains(";base64", ignoreCase = true)
                val bytes = if (isB64) Base64.decode(payload, Base64.DEFAULT)
                else URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                val finalFile = File(task.filePath)
                finalFile.parentFile?.mkdirs()
                FileOutputStream(finalFile).use { it.write(bytes) }
                task.downloadedBytes = finalFile.length()
                task.totalBytes = finalFile.length()
                task.status = Status.COMPLETED
                task.errorMessage = null
                save(ctx)
                MediaScannerConnection.scanFile(ctx, arrayOf(finalFile.path), arrayOf(task.mimeType.ifEmpty { null }), null)
                notifyListeners()
            } catch (e: Exception) {
                task.status = Status.FAILED
                task.errorMessage = e.message ?: "Save failed"
                save(ctx)
                notifyListeners()
            }
        }.apply { isDaemon = true; start() }
    }

    fun pause(ctx: Context, id: String) {
        pauseFlags[id]?.set(true)
        tasks.firstOrNull { it.id == id }?.let {
            if (it.status == Status.DOWNLOADING) {
                it.status = Status.PAUSED
                it.speedBytesPerSec = 0L
                save(ctx)
                notifyListeners()
            }
        }
    }

    fun resume(ctx: Context, id: String, userAgent: String? = null, cookies: String? = null) {
        ensureLoaded(ctx)
        val t = tasks.firstOrNull { it.id == id } ?: return
        if (t.status == Status.DOWNLOADING || t.status == Status.COMPLETED) return
        t.status = Status.DOWNLOADING
        t.errorMessage = null
        t.speedBytesPerSec = 0L
        save(ctx)
        notifyListeners()
        if (t.url.startsWith("data:", ignoreCase = true)) {
            saveDataUriWorker(ctx.applicationContext, t)
        } else {
            launchWorker(ctx.applicationContext, t, userAgent, cookies)
        }
    }

    fun stop(ctx: Context, id: String) {
        stopFlags[id]?.set(true)
        pauseFlags[id]?.set(true)
        tasks.firstOrNull { it.id == id }?.let {
            it.status = Status.STOPPED
            it.speedBytesPerSec = 0L
            runCatching { File(it.filePath + ".part").delete() }
            save(ctx)
            notifyListeners()
        }
    }

    fun removeTask(ctx: Context, id: String, deleteCompletedFile: Boolean = false) {
        stopFlags[id]?.set(true)
        pauseFlags[id]?.set(true)
        val t = tasks.firstOrNull { it.id == id } ?: return
        runCatching { File(t.filePath + ".part").delete() }
        if (deleteCompletedFile) runCatching { File(t.filePath).delete() }
        tasks.remove(t)
        save(ctx)
        notifyListeners()
    }

    fun clearFinished(ctx: Context) {
        tasks.removeAll { it.status == Status.COMPLETED || it.status == Status.STOPPED }
        save(ctx)
        notifyListeners()
    }

    private fun openConfiguredConn(
        urlStr: String,
        userAgent: String?,
        cookies: String?,
        referer: String,
        rangeStart: Long = 0L
    ): HttpURLConnection {
        val effCookies = cookies?.takeIf { it.isNotBlank() }
            ?: runCatching { CookieManager.getInstance().getCookie(urlStr) }.getOrNull()
        return (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent ?: "Mozilla/5.0 (Linux; Android 14) MWCbroWser/1.0")
            if (!effCookies.isNullOrBlank()) setRequestProperty("Cookie", effCookies)
            if (referer.isNotBlank()) {
                setRequestProperty("Referer", referer)
                runCatching {
                    val u = URL(referer)
                    setRequestProperty("Origin", "${u.protocol}://${u.authority}")
                }
            }
            setRequestProperty("Accept", "*/*")
            if (rangeStart > 0L) setRequestProperty("Range", "bytes=$rangeStart-")
        }
    }

    private fun fetchUrlWithRedirects(
        startUrl: String,
        userAgent: String?,
        cookies: String?,
        referer: String,
        rangeStart: Long = 0L
    ): Pair<HttpURLConnection, String> {
        var curUrl = startUrl
        var redirects = 0
        while (redirects < 8) {
            val c = openConfiguredConn(curUrl, userAgent, cookies, referer, rangeStart)
            c.connect()
            val code = c.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location") ?: error("Redirect missing Location")
                curUrl = if (loc.startsWith("http")) loc else URL(URL(curUrl), loc).toString()
                c.disconnect()
                redirects++
                continue
            }
            return c to curUrl
        }
        error("Too many redirects")
    }

    private fun launchWorker(ctx: Context, task: Task, userAgent: String?, cookies: String?) {
        val paused = AtomicBoolean(false)
        val stopped = AtomicBoolean(false)
        pauseFlags[task.id] = paused
        stopFlags[task.id] = stopped

        val cancelCb = { stop(ctx, task.id) }
        TransferService.start(ctx, "Downloading ${task.fileName}")
        TransferService.registerCancel(cancelCb)

        Thread {
            var conn: HttpURLConnection? = null
            try {
                val partFile = File(task.filePath + ".part")
                partFile.parentFile?.mkdirs()
                val existingBytes = if (partFile.exists()) partFile.length() else 0L
                task.downloadedBytes = existingBytes

                val isHlsHint = task.url.substringBefore('?').substringBefore('#').lowercase().endsWith(".m3u8")
                val (activeConn, resolvedUrl) = fetchUrlWithRedirects(
                    task.url,
                    userAgent,
                    cookies,
                    task.referer,
                    if (isHlsHint) 0L else existingBytes
                )
                conn = activeConn

                val code = conn.responseCode
                if (code == 416) {
                    conn.disconnect()
                    val finalFile = File(task.filePath)
                    if (partFile.exists()) partFile.renameTo(finalFile)
                    task.downloadedBytes = finalFile.length()
                    task.totalBytes = finalFile.length()
                    task.status = Status.COMPLETED
                    task.speedBytesPerSec = 0L
                    save(ctx)
                    MediaScannerConnection.scanFile(ctx, arrayOf(finalFile.path), null, null)
                    notifyListeners()
                    return@Thread
                }
                if (code !in 200..299 && code != 206) {
                    conn.disconnect()
                    error("HTTP $code")
                }

                val ctLower = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                val isHls = isHlsHint ||
                    resolvedUrl.substringBefore('?').substringBefore('#').lowercase().endsWith(".m3u8") ||
                    ctLower.contains("mpegurl")

                if (isHls) {
                    val playlistText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    conn.disconnect()
                    conn = null
                    downloadHlsStream(ctx, resolvedUrl, playlistText, task, userAgent, cookies, paused, stopped)
                    return@Thread
                }

                val isResume = (code == 206 && existingBytes > 0L)
                if (!isResume) {
                    val cd = conn.getHeaderField("Content-Disposition")
                    val ct = conn.contentType
                    if (!ct.isNullOrBlank()) task.mimeType = ct.substringBefore(';').trim()
                    if (!cd.isNullOrBlank()) {
                        val better = guessFileName(resolvedUrl, cd, ct)
                        if (better.isNotBlank() && better != task.fileName) {
                            val newDest = uniqueFile(partFile.parentFile ?: downloadDir(ctx), better)
                            task.fileName = newDest.name
                            task.filePath = newDest.path
                        }
                    }
                }

                val targetPart = File(task.filePath + ".part")
                val cLen = conn.contentLengthLong
                task.totalBytes = when {
                    isResume && cLen > 0L -> existingBytes + cLen
                    cLen > 0L -> cLen
                    else -> task.totalBytes
                }

                val appendMode = isResume
                var totalRead = if (isResume) existingBytes else 0L
                task.downloadedBytes = totalRead
                var lastTick = System.currentTimeMillis()
                var bytesSinceTick = 0L

                conn.inputStream.use { inp ->
                    FileOutputStream(targetPart, appendMode).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (stopped.get()) {
                                task.status = Status.STOPPED
                                task.speedBytesPerSec = 0L
                                out.flush()
                                out.close()
                                runCatching { targetPart.delete() }
                                save(ctx)
                                notifyListeners()
                                return@Thread
                            }
                            if (paused.get()) {
                                task.status = Status.PAUSED
                                task.downloadedBytes = totalRead
                                task.speedBytesPerSec = 0L
                                out.flush()
                                save(ctx)
                                notifyListeners()
                                return@Thread
                            }
                            val n = inp.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            totalRead += n
                            bytesSinceTick += n
                            val now = System.currentTimeMillis()
                            val elapsed = now - lastTick
                            if (elapsed >= 220L) {
                                task.downloadedBytes = totalRead
                                task.speedBytesPerSec = (bytesSinceTick * 1000L) / elapsed
                                lastTick = now
                                bytesSinceTick = 0L
                                notifyListeners()
                                TransferService.update(
                                    ctx,
                                    task.fileName,
                                    "${U.size(totalRead)}${if (task.totalBytes > 0L) " / ${U.size(task.totalBytes)}" else ""}",
                                    task.percent
                                )
                            }
                        }
                        out.flush()
                    }
                }

                val finalFile = File(task.filePath)
                if (finalFile.exists()) finalFile.delete()
                if (!targetPart.renameTo(finalFile)) {
                    targetPart.copyTo(finalFile, overwrite = true)
                    targetPart.delete()
                }
                task.downloadedBytes = finalFile.length()
                if (task.totalBytes <= 0L) task.totalBytes = finalFile.length()
                task.speedBytesPerSec = 0L
                task.status = Status.COMPLETED
                task.errorMessage = null
                save(ctx)
                MediaScannerConnection.scanFile(ctx, arrayOf(finalFile.path), arrayOf(task.mimeType.ifEmpty { null }), null)
                notifyListeners()
            } catch (e: Exception) {
                if (stopped.get()) {
                    task.status = Status.STOPPED
                    runCatching { File(task.filePath + ".part").delete() }
                } else if (paused.get()) {
                    task.status = Status.PAUSED
                } else {
                    task.status = Status.FAILED
                    task.errorMessage = e.message ?: "Download error"
                }
                task.speedBytesPerSec = 0L
                save(ctx)
                notifyListeners()
            } finally {
                runCatching { conn?.disconnect() }
                pauseFlags.remove(task.id)
                stopFlags.remove(task.id)
                TransferService.unregisterCancel(cancelCb)
                if (task.status == Status.COMPLETED) {
                    TransferService.stop(ctx, "Download Complete", task.fileName)
                } else {
                    TransferService.stop(ctx)
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun downloadHlsStream(
        ctx: Context,
        startPlaylistUrl: String,
        initialText: String,
        task: Task,
        userAgent: String?,
        cookies: String?,
        paused: AtomicBoolean,
        stopped: AtomicBoolean
    ) {
        var playlistUrl = startPlaylistUrl
        var text = initialText

        // Follow Master Playlist -> highest-bandwidth variant
        for (hop in 0 until 2) {
            if (!text.contains("#EXT-X-STREAM-INF")) break
            val lines = text.lines()
            var bestBw = -1L
            var bestUrl: String? = null
            var curBw = 0L
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    curBw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                } else if (line.isNotEmpty() && !line.startsWith("#")) {
                    if (curBw >= bestBw || bestUrl == null) {
                        bestBw = curBw
                        bestUrl = URL(URL(playlistUrl), line).toString()
                    }
                    curBw = 0L
                }
            }
            val next = bestUrl ?: error("No HLS stream variants found")
            val (c, resolved) = fetchUrlWithRedirects(next, userAgent, cookies, task.referer, 0L)
            c.inputStream.bufferedReader(Charsets.UTF_8).use { text = it.readText() }
            c.disconnect()
            playlistUrl = resolved
        }

        data class HlsSeg(val url: String, val keyMethod: String, val keyUri: String?, val ivHex: String?, val seq: Int)
        val segs = mutableListOf<HlsSeg>()
        var curMethod = "NONE"
        var curKeyUri: String? = null
        var curIvHex: String? = null
        var mediaSeq = 0
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSeq = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    curMethod = Regex("METHOD=([^,\\s]+)").find(line)?.groupValues?.getOrNull(1) ?: "NONE"
                    if (curMethod == "SAMPLE-AES") error("DRM-protected HLS stream (SAMPLE-AES) is not supported")
                    val rawUri = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                    curKeyUri = rawUri?.let { URL(URL(playlistUrl), it).toString() }
                    curIvHex = Regex("IV=0[xX]([0-9a-fA-F]+)").find(line)?.groupValues?.getOrNull(1)
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val mapUri = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                    if (!mapUri.isNullOrBlank()) {
                        segs.add(HlsSeg(URL(URL(playlistUrl), mapUri).toString(), "NONE", null, null, mediaSeq))
                    }
                }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    segs.add(HlsSeg(URL(URL(playlistUrl), line).toString(), curMethod, curKeyUri, curIvHex, mediaSeq + segs.size))
                }
            }
        }
        if (segs.isEmpty()) error("No media segments found in HLS playlist")

        // Ensure saved video extension is playable (.ts) instead of .m3u8
        if (task.filePath.endsWith(".m3u8", ignoreCase = true)) {
            val renamed = uniqueFile(
                File(task.filePath).parentFile ?: downloadDir(ctx),
                task.fileName.replace(Regex("\\.m3u8$", RegexOption.IGNORE_CASE), ".ts")
            )
            task.fileName = renamed.name
            task.filePath = renamed.path
            task.mimeType = "video/mp2t"
            save(ctx)
        }

        val keyCache = HashMap<String, ByteArray>()
        val targetPart = File(task.filePath + ".part")
        if (targetPart.exists()) targetPart.delete()
        var totalRead = 0L
        var lastTick = System.currentTimeMillis()
        var bytesSinceTick = 0L

        FileOutputStream(targetPart, false).use { out ->
            for (idx in segs.indices) {
                if (stopped.get()) {
                    task.status = Status.STOPPED
                    task.speedBytesPerSec = 0L
                    out.flush()
                    out.close()
                    runCatching { targetPart.delete() }
                    save(ctx)
                    notifyListeners()
                    return
                }
                if (paused.get()) {
                    task.status = Status.PAUSED
                    task.speedBytesPerSec = 0L
                    out.flush()
                    save(ctx)
                    notifyListeners()
                    return
                }

                val seg = segs[idx]
                val (sc, _) = fetchUrlWithRedirects(seg.url, userAgent, cookies, task.referer, 0L)
                val segBytes = try {
                    if (sc.responseCode !in 200..299) error("HLS segment HTTP ${sc.responseCode}")
                    sc.inputStream.use { it.readBytes() }
                } finally {
                    sc.disconnect()
                }

                val finalChunk = if (seg.keyMethod == "AES-128" && !seg.keyUri.isNullOrBlank()) {
                    val keyBytes = keyCache.getOrPut(seg.keyUri) {
                        val (kc, _) = fetchUrlWithRedirects(seg.keyUri, userAgent, cookies, task.referer, 0L)
                        try {
                            kc.inputStream.use { it.readBytes() }
                        } finally {
                            kc.disconnect()
                        }
                    }
                    val iv = ByteArray(16)
                    if (!seg.ivHex.isNullOrBlank()) {
                        val padded = seg.ivHex.padStart(32, '0').takeLast(32)
                        for (b in 0 until 16) iv[b] = padded.substring(b * 2, b * 2 + 2).toInt(16).toByte()
                    } else {
                        val n = seg.seq.toLong()
                        for (b in 0 until 8) iv[15 - b] = ((n ushr (b * 8)) and 0xFFL).toByte()
                    }
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
                    cipher.doFinal(segBytes)
                } else {
                    segBytes
                }

                out.write(finalChunk)
                totalRead += finalChunk.size
                bytesSinceTick += finalChunk.size
                task.downloadedBytes = totalRead
                task.totalBytes = ((totalRead.toDouble() / (idx + 1)) * segs.size).toLong().coerceAtLeast(totalRead + 1L)
                val now = System.currentTimeMillis()
                val elapsed = now - lastTick
                if (elapsed >= 220L || idx == segs.lastIndex) {
                    if (elapsed > 0) task.speedBytesPerSec = (bytesSinceTick * 1000L) / elapsed
                    lastTick = now
                    bytesSinceTick = 0L
                    notifyListeners()
                    TransferService.update(
                        ctx,
                        task.fileName,
                        "Segment ${idx + 1}/${segs.size} · ${U.size(totalRead)}",
                        (((idx + 1) * 99) / segs.size).coerceIn(1, 99)
                    )
                }
            }
            out.flush()
        }

        val finalFile = File(task.filePath)
        if (finalFile.exists()) finalFile.delete()
        if (!targetPart.renameTo(finalFile)) {
            targetPart.copyTo(finalFile, overwrite = true)
            targetPart.delete()
        }
        task.downloadedBytes = finalFile.length()
        task.totalBytes = finalFile.length()
        task.speedBytesPerSec = 0L
        task.status = Status.COMPLETED
        task.errorMessage = null
        save(ctx)
        MediaScannerConnection.scanFile(ctx, arrayOf(finalFile.path), arrayOf(task.mimeType.ifEmpty { "video/mp2t" }), null)
        notifyListeners()
    }
}
