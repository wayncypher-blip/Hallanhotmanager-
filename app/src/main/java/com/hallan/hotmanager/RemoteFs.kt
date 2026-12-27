package com.hallan.hotmanager

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session as JschSession
import com.jcraft.jsch.UserInfo
import java.net.URLDecoder
import java.security.MessageDigest
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session as SmbSession
import com.hierynomus.smbj.share.DiskShare
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One file or folder on a remote server. [id] is a path (FTP, SFTP) or a file id (Google Drive). */
class RItem(
    val id: String,
    val name: String,
    val dir: Boolean,
    val size: Long,
    val mtime: Long,
    val mime: String = "",
    val rawName: String = name,
    val parents: List<String> = emptyList()
)

/** In-app clipboard for copying or moving files & folders inside a cloud storage account. */
object CloudClip {
    var profileKey: String = ""
    var fromDirId: String = ""
    var items: List<RItem> = emptyList()
    var move: Boolean = false

    fun clear() {
        profileKey = ""
        fromDirId = ""
        items = emptyList()
        move = false
    }
}

/** A server the app can browse like a folder: FTP, FTPS, SFTP or Google Drive. Calls block, so run them on a background thread. */
interface RemoteFs {
    val rootId: String
    fun list(dirId: String): List<RItem>
    fun search(query: String): List<RItem> = emptyList()
    fun download(item: RItem, dest: File, cb: Cb): Boolean
    fun upload(src: File, dirId: String, cb: Cb): Boolean
    fun updateFile(item: RItem, src: File, cb: Cb): Boolean = upload(src, item.parents.firstOrNull() ?: rootId, cb)
    fun createFile(dirId: String, name: String, data: ByteArray = ByteArray(0), mime: String = "text/plain"): Boolean
    fun mkdir(dirId: String, name: String): Boolean
    fun mkdirAndReturnId(dirId: String, name: String): String?
    fun delete(item: RItem): Boolean
    fun rename(item: RItem, name: String): Boolean
    fun copyWithin(item: RItem, destDirId: String): Boolean
    fun moveWithin(item: RItem, fromDirId: String, destDirId: String): Boolean
    fun close()
}

class AuthExpired : IOException("Sign-in expired")

private fun copyStream(i: InputStream, o: OutputStream, cb: Cb): Boolean {
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = i.read(buf); if (n < 0) return true
        o.write(buf, 0, n)
        if (!cb.onBytes(n.toLong())) return false
    }
}

private fun join(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"

/** Saved connection. Passwords are stored encrypted with a key that never leaves the phone's secure hardware store. */
class Profile(
    val key: String,
    val label: String,
    val type: String,
    val host: String,
    val port: Int,
    val user: String,
    val pass: String,
    val path: String,
    val keyPath: String = "",
    val useHttp: Boolean = false
) {
    val kindName: String get() = when (type) {
        "ftp" -> "FTP"; "ftps" -> "FTPS"; "sftp" -> "SFTP"; "webdav" -> "WebDAV"; "smb" -> "SMB"; else -> "Google Drive"
    }
}

object Remotes {
    private const val KEY = "net_list"

    fun load(c: Context): List<Profile> = try {
        val a = JSONArray(U.prefs(c).getString(KEY, "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Profile(
                o.getString("key"), o.getString("label"), o.getString("type"), o.optString("host"), o.optInt("port"), o.optString("user"),
                o.optString("pass").let { p -> if (p.isEmpty()) "" else runCatching { Secret.dec(p) }.getOrDefault("") }, o.optString("path", "/"), o.optString("keyPath", ""), o.optBoolean("useHttp", false)
            )
        }
    } catch (e: Exception) { emptyList() }

    fun save(c: Context, list: List<Profile>) {
        val a = JSONArray()
        list.forEach { p ->
            a.put(
                JSONObject().put("key", p.key).put("label", p.label).put("type", p.type).put("host", p.host).put("port", p.port)
                    .put("user", p.user).put("pass", if (p.pass.isEmpty()) "" else Secret.enc(p.pass)).put("path", p.path).put("keyPath", p.keyPath).put("useHttp", p.useHttp)
            )
        }
        U.prefs(c).edit().putString(KEY, a.toString()).apply()
    }

    fun open(p: Profile, token: String? = null, ctx: Context? = null): RemoteFs = when (p.type) {
        "sftp" -> SftpFs(p, ctx)
        "webdav" -> WebDavFs(p)
        "smb" -> SmbFs(p)
        "gdrive" -> DriveFs(token?.takeIf { it.isNotBlank() } ?: throw AuthExpired())
        else -> FtpFs(p, p.type == "ftps")
    }
}

object Secret {
    private const val ALIAS = "hhm_net"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        )
        return g.generateKey()
    }
    fun enc(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }
    fun dec(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        return String(c.doFinal(b, 12, b.size - 12))
    }
}

// ---------------------------------------------------------------- FTP / FTPS

class FtpFs(private val p: Profile, private val secure: Boolean) : RemoteFs {
    private var ftp: FTPClient? = null
    override val rootId: String = p.path.ifEmpty { "/" }

    @Synchronized private fun client(): FTPClient {
        ftp?.let { if (it.isConnected && runCatching { it.sendNoOp() }.getOrDefault(false)) return it }
        runCatching { ftp?.disconnect() }
        val c = if (secure) FTPSClient("TLS", false) else FTPClient()
        c.connectTimeout = 15000; c.defaultTimeout = 30000; c.controlEncoding = "UTF-8"
        c.connect(p.host, if (p.port > 0) p.port else 21)
        if (!FTPReply.isPositiveCompletion(c.replyCode)) { c.disconnect(); throw IOException("Server refused the connection") }
        if (c is FTPSClient) { c.execPBSZ(0); c.execPROT("P") }
        val user = p.user.ifEmpty { "anonymous" }
        if (!c.login(user, if (p.user.isEmpty()) "anonymous@" else p.pass)) { c.disconnect(); throw IOException("Wrong user name or password") }
        c.enterLocalPassiveMode(); c.setFileType(FTP.BINARY_FILE_TYPE); c.setBufferSize(256 * 1024)
        ftp = c
        return c
    }

    @Synchronized override fun list(dirId: String): List<RItem> {
        val c = client()
        return (c.listFiles(dirId) ?: emptyArray()).filter { it.name != "." && it.name != ".." }
            .map { RItem(join(dirId, it.name), it.name, it.isDirectory, it.size, it.timestamp?.timeInMillis ?: 0L, parents = listOf(dirId)) }
    }

    @Synchronized override fun download(item: RItem, dest: File, cb: Cb): Boolean {
        val c = client()
        val s = c.retrieveFileStream(item.id) ?: return false
        var ok = false
        try { FileOutputStream(dest).use { ok = copyStream(s, it, cb) } } finally { runCatching { s.close() } }
        if (!ok) { runCatching { c.disconnect() }; ftp = null; dest.delete(); return false }
        return c.completePendingCommand()
    }

    @Synchronized override fun upload(src: File, dirId: String, cb: Cb): Boolean {
        val c = client()
        val o = c.storeFileStream(join(dirId, src.name)) ?: return false
        var ok = false
        try { FileInputStream(src).use { ok = copyStream(it, o, cb) } } finally { runCatching { o.close() } }
        if (!ok) { runCatching { c.disconnect() }; ftp = null; return false }
        return c.completePendingCommand()
    }

    @Synchronized override fun createFile(dirId: String, name: String, data: ByteArray, mime: String): Boolean {
        val c = client()
        val o = c.storeFileStream(join(dirId, name)) ?: return false
        try { ByteArrayInputStream(data).use { it.copyTo(o) } } finally { runCatching { o.close() } }
        return c.completePendingCommand()
    }

    @Synchronized override fun mkdir(dirId: String, name: String) = client().makeDirectory(join(dirId, name))

    @Synchronized override fun mkdirAndReturnId(dirId: String, name: String): String? {
        val target = join(dirId, name)
        return if (client().makeDirectory(target)) target else runCatching { if (list(target).isNotEmpty() || true) target else null }.getOrNull()
    }

    @Synchronized override fun delete(item: RItem): Boolean {
        val c = client()
        if (!item.dir) return c.deleteFile(item.id)
        list(item.id).forEach { if (!delete(it)) return false }
        return c.removeDirectory(item.id)
    }

    @Synchronized override fun rename(item: RItem, name: String) =
        client().rename(item.id, join(item.id.substringBeforeLast('/', "/"), name))

    @Synchronized override fun copyWithin(item: RItem, destDirId: String): Boolean {
        if (item.dir) {
            val nd = mkdirAndReturnId(destDirId, item.name) ?: return false
            for (ch in list(item.id)) if (!copyWithin(ch, nd)) return false
            return true
        }
        val tmp = File.createTempFile("ftpcp_", ".tmp")
        return try {
            val okDl = download(item, tmp, object : Cb { override fun onBytes(n: Long) = true })
            if (!okDl) false
            else {
                val c = client()
                val o = c.storeFileStream(join(destDirId, item.name)) ?: return false
                var okUp = false
                try { FileInputStream(tmp).use { okUp = copyStream(it, o, object : Cb { override fun onBytes(n: Long) = true }) } } finally { runCatching { o.close() } }
                okUp && c.completePendingCommand()
            }
        } finally { tmp.delete() }
    }

    @Synchronized override fun moveWithin(item: RItem, fromDirId: String, destDirId: String): Boolean {
        if (fromDirId == destDirId) return true
        return client().rename(item.id, join(destDirId, item.name))
    }

    @Synchronized override fun close() { runCatching { ftp?.logout() }; runCatching { ftp?.disconnect() }; ftp = null }
}

// ---------------------------------------------------------------- SFTP (SSH with TOFU Host-Key Pinning & Private Key Auth)

object SftpHostKeyStore {
    private const val PREF = "hhm_ssh_hosts"
    fun fingerprint(keyBytes: ByteArray): String =
        "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(keyBytes), Base64.NO_WRAP or Base64.NO_PADDING)
    private fun id(host: String, type: String) = "$host|$type"
    fun get(c: Context, host: String, type: String): String? =
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(id(host, type), null)
    fun put(c: Context, host: String, type: String, b64Key: String) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(id(host, type), b64Key).apply()
    }
    fun clearHost(c: Context, host: String, port: Int) {
        val prefs = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val ed = prefs.edit()
        val target = if (port > 0 && port != 22) "[$host]:$port" else host
        prefs.all.keys.filter { it.startsWith("$target|") || it.startsWith("$host|") }.forEach { ed.remove(it) }
        ed.apply()
    }
}

private class TofuHostKeyRepo(private val ctx: Context) : HostKeyRepository {
    override fun check(host: String, key: ByteArray): Int {
        val incoming = Base64.encodeToString(key, Base64.NO_WRAP)
        val types = listOf("ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ssh-rsa", "ssh-dss", "any")
        val saved = types.firstNotNullOfOrNull { SftpHostKeyStore.get(ctx, host, it) } ?: return HostKeyRepository.NOT_INCLUDED
        return if (saved == incoming) HostKeyRepository.OK else HostKeyRepository.CHANGED
    }
    override fun add(hostkey: HostKey, ui: UserInfo?) {
        SftpHostKeyStore.put(ctx, hostkey.host, hostkey.type, hostkey.key)
    }
    override fun remove(host: String, type: String?) { SftpHostKeyStore.clearHost(ctx, host, 22) }
    override fun remove(host: String, type: String?, key: ByteArray?) { SftpHostKeyStore.clearHost(ctx, host, 22) }
    override fun getKnownHostsRepositoryID(): String = "hhm_tofu"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

class SftpFs(private val p: Profile, private val ctx: Context? = null) : RemoteFs {
    private var session: JschSession? = null
    private var ch: ChannelSftp? = null
    override val rootId: String = p.path.ifEmpty { "." }

    @Synchronized private fun sftp(): ChannelSftp {
        ch?.let { if (it.isConnected && session?.isConnected == true) return it }
        close()
        val jsch = JSch()
        if (ctx != null) jsch.hostKeyRepository = TofuHostKeyRepo(ctx.applicationContext)
        if (p.keyPath.isNotBlank()) {
            val keyFile = File(p.keyPath)
            if (!keyFile.isFile) throw IOException("SSH private key file not found: ${p.keyPath}")
            if (p.pass.isNotEmpty()) jsch.addIdentity(p.keyPath, p.pass)
            else jsch.addIdentity(p.keyPath)
        }
        val port = if (p.port > 0) p.port else 22
        val s = jsch.getSession(p.user, p.host, port)
        if (p.keyPath.isBlank()) s.setPassword(p.pass)
        s.setConfig("StrictHostKeyChecking", if (ctx != null) "ask" else "yes")
        s.setConfig("PreferredAuthentications", if (p.keyPath.isNotBlank()) "publickey,password,keyboard-interactive" else "password,keyboard-interactive")
        s.userInfo = object : UserInfo {
            override fun getPassphrase(): String? = p.pass.ifEmpty { null }
            override fun getPassword(): String? = p.pass.ifEmpty { null }
            override fun promptPassword(message: String?): Boolean = false
            override fun promptPassphrase(message: String?): Boolean = false
            override fun promptYesNo(message: String?): Boolean = true
            override fun showMessage(message: String?) {}
        }
        s.timeout = 30000
        try {
            s.connect(15000)
        } catch (e: Exception) {
            if (e.message?.contains("HostKey has been changed", ignoreCase = true) == true) {
                throw IOException("SSH host key changed! Possible MITM attack. Reset trusted host key in Cloud settings if expected.")
            }
            throw e
        }
        val c = s.openChannel("sftp") as ChannelSftp
        c.connect(15000)
        session = s; ch = c
        return c
    }

    @Synchronized override fun list(dirId: String): List<RItem> {
        val c = sftp()
        val base = if (dirId == ".") c.pwd() else dirId
        return (c.ls(base) as Iterable<*>).filterIsInstance<ChannelSftp.LsEntry>()
            .filter { it.filename != "." && it.filename != ".." }
            .map { RItem(join(base, it.filename), it.filename, it.attrs.isDir, it.attrs.size, it.attrs.mTime * 1000L, parents = listOf(base)) }
    }

    @Synchronized override fun download(item: RItem, dest: File, cb: Cb): Boolean {
        val c = sftp(); var ok = false
        c.get(item.id).use { i -> FileOutputStream(dest).use { ok = copyStream(i, it, cb) } }
        if (!ok) dest.delete()
        return ok
    }

    @Synchronized override fun upload(src: File, dirId: String, cb: Cb): Boolean {
        val c = sftp()
        val base = if (dirId == ".") c.pwd() else dirId
        var ok = false
        c.put(join(base, src.name), ChannelSftp.OVERWRITE).use { o -> FileInputStream(src).use { ok = copyStream(it, o, cb) } }
        return ok
    }

    @Synchronized override fun createFile(dirId: String, name: String, data: ByteArray, mime: String): Boolean {
        val c = sftp()
        val base = if (dirId == ".") c.pwd() else dirId
        c.put(join(base, name), ChannelSftp.OVERWRITE).use { it.write(data) }
        return true
    }

    @Synchronized override fun mkdir(dirId: String, name: String): Boolean {
        val c = sftp(); c.mkdir(join(if (dirId == ".") c.pwd() else dirId, name)); return true
    }

    @Synchronized override fun mkdirAndReturnId(dirId: String, name: String): String? {
        val c = sftp()
        val base = if (dirId == ".") c.pwd() else dirId
        val target = join(base, name)
        runCatching { c.mkdir(target) }
        return target
    }

    @Synchronized override fun delete(item: RItem): Boolean {
        val c = sftp()
        if (!item.dir) { c.rm(item.id); return true }
        list(item.id).forEach { delete(it) }
        c.rmdir(item.id); return true
    }

    @Synchronized override fun rename(item: RItem, name: String): Boolean {
        sftp().rename(item.id, join(item.id.substringBeforeLast('/', "/"), name)); return true
    }

    @Synchronized override fun copyWithin(item: RItem, destDirId: String): Boolean {
        val c = sftp()
        val base = if (destDirId == ".") c.pwd() else destDirId
        if (item.dir) {
            val nd = mkdirAndReturnId(base, item.name) ?: return false
            for (chItem in list(item.id)) if (!copyWithin(chItem, nd)) return false
            return true
        }
        val tmp = File.createTempFile("sftpcp_", ".tmp")
        return try {
            if (!download(item, tmp, object : Cb { override fun onBytes(n: Long) = true })) false
            else {
                var ok = false
                c.put(join(base, item.name), ChannelSftp.OVERWRITE).use { o -> FileInputStream(tmp).use { ok = copyStream(it, o, object : Cb { override fun onBytes(n: Long) = true }) } }
                ok
            }
        } finally { tmp.delete() }
    }

    @Synchronized override fun moveWithin(item: RItem, fromDirId: String, destDirId: String): Boolean {
        val c = sftp()
        val destBase = if (destDirId == ".") c.pwd() else destDirId
        val target = join(destBase, item.name)
        if (target == item.id) return true
        c.rename(item.id, target)
        return true
    }

    @Synchronized override fun close() { runCatching { ch?.disconnect() }; runCatching { session?.disconnect() }; ch = null; session = null }
}

// ---------------------------------------------------------------- Google Drive (REST v3)

class DriveFs(private val token: String) : RemoteFs {
    override val rootId = "root"
    private val api = "https://www.googleapis.com/drive/v3/files"
    private val folderMime = "application/vnd.google-apps.folder"
    private var resolvedRootId: String? = null

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun open(method: String, url: String, json: String? = null): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 60000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (method == "PATCH") { c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", "PATCH") } else c.requestMethod = method
        if (json != null) {
            c.doOutput = true; c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            c.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }
        return c
    }

    private fun ok(c: HttpURLConnection): HttpURLConnection {
        val code = c.responseCode
        if (code == 401) throw AuthExpired()
        if (code !in 200..299) {
            val errRaw = runCatching { c.errorStream?.readBytes()?.toString(Charsets.UTF_8) }.getOrNull().orEmpty()
            val msg = runCatching { JSONObject(errRaw).optJSONObject("error")?.optString("message") }.getOrNull()?.takeIf { it.isNotBlank() }
            throw IOException(msg ?: "Google Drive HTTP $code")
        }
        return c
    }

    private fun resolveId(id: String): String {
        if (id != "root") return id
        resolvedRootId?.let { return it }
        val r = runCatching {
            val c = ok(open("GET", "$api/root?fields=id"))
            JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).optString("id")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "root"
        resolvedRootId = r
        return r
    }

    private fun exportInfo(mime: String): Pair<String, String>? = when (mime) {
        "application/vnd.google-apps.document" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to ".docx"
        "application/vnd.google-apps.spreadsheet" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to ".xlsx"
        "application/vnd.google-apps.presentation" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation" to ".pptx"
        else -> if (mime.startsWith("application/vnd.google-apps.") && mime != folderMime) "application/pdf" to ".pdf" else null
    }

    private fun parseItems(json: JSONObject): List<RItem> {
        val out = ArrayList<RItem>()
        val a = json.optJSONArray("files") ?: JSONArray()
        for (i in 0 until a.length()) {
            val f = a.getJSONObject(i)
            val mime = f.optString("mimeType")
            val dir = mime == folderMime
            val rawName = f.getString("name")
            val ex = exportInfo(mime)
            val displayName = rawName + (if (ex != null && !rawName.endsWith(ex.second)) ex.second else "")
            val parentsArr = f.optJSONArray("parents")
            val parents = ArrayList<String>()
            if (parentsArr != null) {
                for (pIdx in 0 until parentsArr.length()) parents.add(parentsArr.optString(pIdx))
            }
            out.add(RItem(f.getString("id"), displayName, dir, f.optString("size", "-1").toLongOrNull() ?: -1L, parseTime(f.optString("modifiedTime")), mime, rawName, parents))
        }
        return out
    }

    override fun list(dirId: String): List<RItem> {
        val out = ArrayList<RItem>(); var page: String? = null
        do {
            val url = "$api?q=" + enc("'$dirId' in parents and trashed=false") + "&pageSize=1000&fields=" +
                enc("nextPageToken,files(id,name,mimeType,size,modifiedTime,parents)") + (page?.let { "&pageToken=" + enc(it) } ?: "")
            val c = ok(open("GET", url))
            val o = JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            out.addAll(parseItems(o))
            page = o.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return out
    }

    override fun search(query: String): List<RItem> {
        val clean = query.replace("\\", "\\\\").replace("'", "\\'")
        val url = "$api?q=" + enc("name contains '$clean' and trashed=false") + "&pageSize=200&fields=" +
            enc("files(id,name,mimeType,size,modifiedTime,parents)")
        val c = ok(open("GET", url))
        val o = JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        return parseItems(o)
    }

    private fun parseTime(s: String): Long = try {
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(s.take(19))?.time ?: 0L
    } catch (e: Exception) { 0L }

    override fun download(item: RItem, dest: File, cb: Cb): Boolean {
        val ex = exportInfo(item.mime)
        val url = if (ex != null) "$api/${item.id}/export?mimeType=${enc(ex.first)}" else "$api/${item.id}?alt=media"
        val c = ok(open("GET", url)); var res = false
        c.inputStream.use { i -> FileOutputStream(dest).use { res = copyStream(i, it, cb) } }
        if (!res) dest.delete()
        return res
    }

    override fun upload(src: File, dirId: String, cb: Cb): Boolean {
        val meta = JSONObject().put("name", src.name).put("parents", JSONArray().put(dirId)).toString()
        val start = ok(open("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable", meta))
        val loc = start.getHeaderField("Location") ?: return false
        val c = URL(loc).openConnection() as HttpURLConnection
        c.requestMethod = "PUT"; c.connectTimeout = 15000; c.readTimeout = 120000; c.doOutput = true
        c.setFixedLengthStreamingMode(src.length())
        var res = false
        c.outputStream.use { o -> FileInputStream(src).use { res = copyStream(it, o, cb) } }
        if (!res) return false
        ok(c); return true
    }

    override fun updateFile(item: RItem, src: File, cb: Cb): Boolean {
        val start = ok(open("PATCH", "https://www.googleapis.com/upload/drive/v3/files/${item.id}?uploadType=resumable", "{}"))
        val loc = start.getHeaderField("Location") ?: return false
        val c = URL(loc).openConnection() as HttpURLConnection
        c.requestMethod = "PUT"; c.connectTimeout = 15000; c.readTimeout = 120000; c.doOutput = true
        c.setFixedLengthStreamingMode(src.length())
        var res = false
        c.outputStream.use { o -> FileInputStream(src).use { res = copyStream(it, o, cb) } }
        if (!res) return false
        ok(c); return true
    }

    override fun createFile(dirId: String, name: String, data: ByteArray, mime: String): Boolean {
        val meta = JSONObject().put("name", name).put("mimeType", mime).put("parents", JSONArray().put(dirId)).toString()
        val start = ok(open("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable", meta))
        val loc = start.getHeaderField("Location") ?: return false
        val c = URL(loc).openConnection() as HttpURLConnection
        c.requestMethod = "PUT"; c.connectTimeout = 15000; c.readTimeout = 60000; c.doOutput = true
        c.setFixedLengthStreamingMode(data.size)
        c.outputStream.use { if (data.isNotEmpty()) it.write(data) }
        ok(c); return true
    }

    override fun mkdir(dirId: String, name: String) = mkdirAndReturnId(dirId, name) != null

    override fun mkdirAndReturnId(dirId: String, name: String): String? {
        val c = ok(open("POST", "$api?fields=id", JSONObject().put("name", name).put("mimeType", folderMime).put("parents", JSONArray().put(dirId)).toString()))
        return JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).optString("id").takeIf { it.isNotBlank() }
    }

    /** Moves the item to the Google Drive bin (it can still be restored there). */
    override fun delete(item: RItem): Boolean { ok(open("PATCH", "$api/${item.id}?fields=id", JSONObject().put("trashed", true).toString())); return true }

    override fun rename(item: RItem, name: String): Boolean { ok(open("PATCH", "$api/${item.id}?fields=id", JSONObject().put("name", name).toString())); return true }

    override fun copyWithin(item: RItem, destDirId: String): Boolean {
        val destId = resolveId(destDirId)
        if (!item.dir) {
            val body = JSONObject().put("name", item.rawName).put("parents", JSONArray().put(destId)).toString()
            ok(open("POST", "$api/${item.id}/copy?fields=id", body))
            return true
        }
        val newDirId = mkdirAndReturnId(destId, item.rawName) ?: return false
        for (ch in list(item.id)) {
            if (!copyWithin(ch, newDirId)) return false
        }
        return true
    }

    override fun moveWithin(item: RItem, fromDirId: String, destDirId: String): Boolean {
        val addP = resolveId(destDirId)
        val remP = if (item.parents.isNotEmpty()) item.parents.joinToString(",") else resolveId(fromDirId)
        if (addP == remP) return true
        ok(open("PATCH", "$api/${item.id}?addParents=${enc(addP)}&removeParents=${enc(remP)}&fields=id", "{}"))
        return true
    }

    override fun close() {}
}


// ---------------------------------------------------------------- WebDAV (Nextcloud / OwnCloud / NAS / LAN)

class WebDavFs(private val p: Profile) : RemoteFs {
    private val scheme = if (p.useHttp) "http" else "https"
    private val port = if (p.port > 0) p.port else if (p.useHttp) 80 else 443
    private val origin = "$scheme://${p.host}:$port"
    override val rootId: String = normalizeDir(p.path.ifEmpty { "/" })

    private val authHeader: String? = if (p.user.isNotEmpty()) {
        "Basic " + Base64.encodeToString("${p.user}:${p.pass}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    } else null

    private fun normalizeDir(path: String): String {
        val t = if (path.startsWith("/")) path else "/$path"
        return if (t.endsWith("/")) t else "$t/"
    }

    private fun encodePath(path: String): String =
        path.split("/").joinToString("/") { seg ->
            if (seg.isEmpty()) "" else URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }

    private fun conn(method: String, remotePath: String, extraHeaders: Map<String, String> = emptyMap()): HttpURLConnection {
        val c = URL(origin + encodePath(remotePath)).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 60000
        authHeader?.let { c.setRequestProperty("Authorization", it) }
        extraHeaders.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return c
    }

    override fun list(dirId: String): List<RItem> {
        val dir = normalizeDir(dirId)
        val c = conn("PROPFIND", dir, mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8"))
        c.doOutput = true
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:displayname/><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        if (code == 401 || code == 403) throw IOException("WebDAV authentication failed ($code)")
        if (code !in 200..299) throw IOException("WebDAV PROPFIND failed ($code)")
        return c.inputStream.use { parsePropfind(it, dir) }
    }

    override fun download(item: RItem, dest: File, cb: Cb): Boolean {
        val c = conn("GET", item.id)
        if (c.responseCode !in 200..299) return false
        var ok = false
        c.inputStream.use { inp -> FileOutputStream(dest).use { out -> ok = copyStream(inp, out, cb) } }
        if (!ok) dest.delete()
        return ok
    }

    override fun upload(src: File, dirId: String, cb: Cb): Boolean {
        val c = conn("PUT", normalizeDir(dirId) + src.name)
        c.doOutput = true
        c.setFixedLengthStreamingMode(src.length())
        var ok = false
        c.outputStream.use { out -> FileInputStream(src).use { inp -> ok = copyStream(inp, out, cb) } }
        return ok && c.responseCode in 200..299
    }

    override fun createFile(dirId: String, name: String, data: ByteArray, mime: String): Boolean {
        val c = conn("PUT", normalizeDir(dirId) + name, mapOf("Content-Type" to mime))
        c.doOutput = true
        c.outputStream.use { it.write(data) }
        return c.responseCode in 200..299
    }

    override fun mkdir(dirId: String, name: String): Boolean {
        val c = conn("MKCOL", normalizeDir(normalizeDir(dirId) + name))
        return c.responseCode in 200..299 || c.responseCode == 405
    }

    override fun mkdirAndReturnId(dirId: String, name: String): String? {
        val target = normalizeDir(normalizeDir(dirId) + name)
        return if (mkdir(dirId, name)) target else null
    }

    override fun delete(item: RItem): Boolean {
        val c = conn("DELETE", item.id)
        return c.responseCode in 200..299 || c.responseCode == 404
    }

    override fun rename(item: RItem, name: String): Boolean {
        val trimmed = item.id.trimEnd('/')
        val parent = trimmed.substringBeforeLast('/', "").let { if (it.isEmpty()) "/" else "$it/" }
        val destPath = parent + name + if (item.dir) "/" else ""
        val c = conn("MOVE", item.id, mapOf("Destination" to (origin + encodePath(destPath)), "Overwrite" to "T"))
        return c.responseCode in 200..299
    }

    override fun copyWithin(item: RItem, destDirId: String): Boolean {
        val destPath = normalizeDir(destDirId) + item.name + if (item.dir) "/" else ""
        val c = conn("COPY", item.id, mapOf("Destination" to (origin + encodePath(destPath)), "Overwrite" to "T"))
        return c.responseCode in 200..299
    }

    override fun moveWithin(item: RItem, fromDirId: String, destDirId: String): Boolean {
        val destPath = normalizeDir(destDirId) + item.name + if (item.dir) "/" else ""
        val c = conn("MOVE", item.id, mapOf("Destination" to (origin + encodePath(destPath)), "Overwrite" to "T"))
        return c.responseCode in 200..299
    }

    override fun close() {}

    companion object {
        fun parsePropfind(xml: InputStream, currentDir: String): List<RItem> {
            val out = mutableListOf<RItem>()
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val xp = factory.newPullParser()
            xp.setInput(xml, "UTF-8")
            val normCur = currentDir.trimEnd('/')
            var inResp = false; var tag = ""; var href = ""; var name = ""; var isDir = false; var size = 0L; var mtime = 0L
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val ln = xp.name.lowercase()
                        tag = ln
                        if (ln == "response") { inResp = true; href = ""; name = ""; isDir = false; size = 0L; mtime = 0L }
                        else if (inResp && ln == "collection") isDir = true
                    }
                    XmlPullParser.TEXT -> if (inResp) {
                        val txt = xp.text?.trim() ?: ""
                        if (txt.isNotEmpty()) when (tag) {
                            "href" -> href += txt
                            "displayname" -> name = txt
                            "getcontentlength" -> size = txt.toLongOrNull() ?: 0L
                            "getlastmodified" -> mtime = runCatching {
                                java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", java.util.Locale.US).parse(txt)?.time ?: 0L
                            }.getOrDefault(0L)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (xp.name.lowercase() == "response" && inResp) {
                            inResp = false
                            val decoded = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
                            val cleanPath = decoded.substringAfter("://", decoded).let {
                                if (decoded.contains("://")) "/" + it.substringAfter("/", "") else decoded
                            }
                            if (cleanPath.trimEnd('/') != normCur && cleanPath.isNotEmpty()) {
                                val disp = name.ifBlank { cleanPath.trimEnd('/').substringAfterLast('/') }
                                if (disp.isNotEmpty()) {
                                    val id = if (isDir && !cleanPath.endsWith("/")) "$cleanPath/" else cleanPath
                                    out.add(RItem(id, disp, isDir, if (isDir) 0L else size, mtime, parents = listOf(currentDir)))
                                }
                            }
                        }
                        tag = ""
                    }
                }
                ev = xp.next()
            }
            return out
        }
    }
}

class SmbFs(private val p: Profile) : RemoteFs {
    private val cleanBase = p.path.trim('/')
    private val shareName = cleanBase.substringBefore('/', cleanBase).ifBlank { "SharedDocs" }
    override val rootId: String = cleanBase.substringAfter('/', "").trim('/')

    private val cfg = SmbConfig.builder()
        .withTimeout(30, TimeUnit.SECONDS)
        .withSoTimeout(30, TimeUnit.SECONDS)
        .build()
    private val client = SMBClient(cfg)
    private var conn: Connection? = null
    private var session: SmbSession? = null
    private var disk: DiskShare? = null

    private fun ensure(): DiskShare {
        val cur = disk
        if (cur != null && cur.isConnected) return cur
        close()
        val c = client.connect(p.host, if (p.port > 0) p.port else 445)
        conn = c
        val auth = if (p.user.isBlank()) {
            AuthenticationContext.anonymous()
        } else {
            val slash = p.user.indexOf('\\')
            if (slash > 0) {
                AuthenticationContext(p.user.substring(slash + 1), p.pass.toCharArray(), p.user.substring(0, slash))
            } else {
                AuthenticationContext(p.user, p.pass.toCharArray(), null)
            }
        }
        val s = c.authenticate(auth)
        session = s
        val d = s.connectShare(shareName) as? DiskShare
            ?: throw IOException("Share '$shareName' is not a disk share")
        disk = d
        return d
    }

    private fun toSmb(id: String): String = id.trim('/').replace('/', '\\')
    private fun joinId(dirId: String, name: String): String {
        val cleanDir = dirId.trim('/')
        return if (cleanDir.isEmpty()) name else "$cleanDir/$name"
    }

    override fun list(dirId: String): List<RItem> {
        val d = ensure()
        val smbDir = toSmb(dirId)
        val entries = d.list(smbDir)
        val out = ArrayList<RItem>(entries.size)
        for (e in entries) {
            val name = e.fileName ?: continue
            if (name == "." || name == "..") continue
            val isDir = (e.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            val childId = joinId(dirId, name)
            val mtime = runCatching { e.lastWriteTime.toEpochMillis() }.getOrDefault(0L)
            out.add(RItem(childId, name, isDir, if (isDir) 0L else e.endOfFile, mtime, parents = listOf(dirId)))
        }
        return out
    }

    override fun download(item: RItem, dest: File, cb: Cb): Boolean {
        val d = ensure()
        val f = d.openFile(
            toSmb(item.id),
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null
        )
        return f.use { smbFile ->
            smbFile.inputStream.use { inp ->
                FileOutputStream(dest).use { out ->
                    copyStream(inp, out, cb)
                }
            }
        }
    }

    override fun upload(src: File, dirId: String, cb: Cb): Boolean {
        val d = ensure()
        val smbPath = toSmb(joinId(dirId, src.name))
        val f = d.openFile(
            smbPath,
            EnumSet.of(AccessMask.GENERIC_WRITE),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            null
        )
        return f.use { smbFile ->
            smbFile.outputStream.use { out ->
                FileInputStream(src).use { inp ->
                    copyStream(inp, out, cb)
                }
            }
        }
    }

    override fun createFile(dirId: String, name: String, data: ByteArray, mime: String): Boolean {
        val d = ensure()
        val smbPath = toSmb(joinId(dirId, name))
        val f = d.openFile(
            smbPath,
            EnumSet.of(AccessMask.GENERIC_WRITE),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            null
        )
        f.use { smbFile ->
            smbFile.outputStream.use { it.write(data) }
        }
        return true
    }

    override fun mkdir(dirId: String, name: String): Boolean {
        ensure().mkdir(toSmb(joinId(dirId, name)))
        return true
    }

    override fun mkdirAndReturnId(dirId: String, name: String): String? {
        val id = joinId(dirId, name)
        return if (mkdir(dirId, name)) id else null
    }

    override fun delete(item: RItem): Boolean {
        val d = ensure()
        val pth = toSmb(item.id)
        if (item.dir) d.rmdir(pth, true) else d.rm(pth)
        return true
    }

    override fun rename(item: RItem, name: String): Boolean {
        val d = ensure()
        val oldPth = toSmb(item.id)
        val parent = item.id.trim('/').substringBeforeLast('/', "")
        val newId = joinId(parent, name)
        val newPth = toSmb(newId)
        if (item.dir) {
            d.openDirectory(
                oldPth,
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            ).use { dir -> dir.rename(newPth, true) }
        } else {
            d.openFile(
                oldPth,
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            ).use { f -> f.rename(newPth, true) }
        }
        return true
    }

    override fun copyWithin(item: RItem, destDirId: String): Boolean = false

    override fun moveWithin(item: RItem, fromDirId: String, destDirId: String): Boolean {
        val d = ensure()
        val oldPth = toSmb(item.id)
        val newPth = toSmb(joinId(destDirId, item.name))
        if (item.dir) {
            d.openDirectory(
                oldPth,
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            ).use { dir -> dir.rename(newPth, true) }
        } else {
            d.openFile(
                oldPth,
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            ).use { f -> f.rename(newPth, true) }
        }
        return true
    }

    override fun close() {
        runCatching { disk?.close() }; disk = null
        runCatching { session?.close() }; session = null
        runCatching { conn?.close() }; conn = null
    }
}
