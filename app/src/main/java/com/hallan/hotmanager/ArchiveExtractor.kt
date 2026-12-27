package com.hallan.hotmanager

import com.github.junrar.Archive
import com.github.junrar.exception.RarException
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

/** Thrown when an archive needs a password and none / a wrong one was given. */
class WrongPassword : Exception("Wrong password (or the archive is damaged)")

/** zip, rar, 7z, tar, tar.gz/.tgz, tar.bz2, tar.xz and plain .gz. Reports progress through Cb. Zip, 7z and rar may be password-protected. */
object ArchiveExtractor {
    private class Cancelled : Exception()
    private val EXTS = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tgz", ".zip", ".rar", ".7z", ".tar", ".gz")

    fun supported(name: String): Boolean { val n = name.lowercase(); return EXTS.any { n.endsWith(it) } }

    fun baseName(name: String): String {
        val e = EXTS.firstOrNull { name.lowercase().endsWith(it) } ?: return name.substringBeforeLast('.')
        return name.dropLast(e.length).ifEmpty { "extracted" }
    }

    private fun safe(dest: File, name: String): File? {
        val out = File(dest, name); val root = dest.canonicalPath; val p = out.canonicalPath
        return if (p == root || p.startsWith(root + File.separator)) out else null   // zip-slip guard
    }

    private fun copy(i: InputStream, o: OutputStream, cb: Cb) {
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = i.read(buf); if (n < 0) break
            o.write(buf, 0, n)
            if (!cb.onBytes(n.toLong())) throw Cancelled()
        }
    }

    private class Counting(val o: OutputStream, val cb: Cb) : OutputStream() {
        override fun write(b: Int) { o.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); if (!cb.onBytes(len.toLong())) throw Cancelled() }
    }

    /** True when the archive is encrypted and needs a password to extract. */
    fun needsPassword(src: File): Boolean {
        val n = src.name.lowercase()
        return when {
            n.endsWith(".zip") -> net.lingala.zip4j.ZipFile(src).isEncrypted
            n.endsWith(".7z") -> try {
                SevenZFile(src).use { s ->
                    var e = s.nextEntry
                    while (e != null && (e.isDirectory || !e.hasStream())) e = s.nextEntry
                    if (e != null) { s.read() }
                    Unit
                }
                false
            } catch (e: PasswordRequiredException) { true }
            n.endsWith(".rar") -> Archive(src).use { a -> a.fileHeaders.any { it.isEncrypted } }
            else -> false
        }
    }

    private fun openSevenZ(src: File, pw: String?): SevenZFile = try {
        if (pw != null) SevenZFile(src, pw.toCharArray()) else SevenZFile(src)
    } catch (e: PasswordRequiredException) { throw WrongPassword() }

    private fun openRar(src: File, pw: String?): Archive = if (pw != null) Archive(src, pw) else Archive(src)

    /** Runs a 7z extraction, turning password problems into WrongPassword. */
    private inline fun sevenZGuard(password: String?, block: () -> Unit) {
        try { block() }
        catch (e: PasswordRequiredException) { throw WrongPassword() }
        catch (e: java.io.IOException) { if (password != null) throw WrongPassword() else throw e }
    }

    /** Uncompressed size where the format tells us, otherwise a rough estimate. */
    fun total(src: File): Long {
        val n = src.name.lowercase()
        return when {
            n.endsWith(".zip") -> ZipFile(src).use { z -> z.entries().asSequence().sumOf { it.size.coerceAtLeast(0L) } }
            n.endsWith(".7z") -> SevenZFile(src).use { s -> s.entries.sumOf { it.size } }
            n.endsWith(".rar") -> Archive(src).use { a -> a.fileHeaders.sumOf { it.fullUnpackSize } }
            else -> src.length() * 3
        }
    }

    fun extract(src: File, dest: File, cb: Cb, password: String? = null): Int {
        dest.mkdirs()
        var count = 0
        val n = src.name.lowercase()
        try {
            when {
                n.endsWith(".zip") -> {
                    val zf = net.lingala.zip4j.ZipFile(src)
                    if (zf.isEncrypted) {
                        if (password == null) throw WrongPassword()
                        zf.setPassword(password.toCharArray())
                        for (h in zf.fileHeaders) {
                            val out = safe(dest, h.fileName) ?: continue
                            if (h.isDirectory) { out.mkdirs(); continue }
                            out.parentFile?.mkdirs()
                            try {
                                zf.getInputStream(h).use { i -> out.outputStream().use { o -> copy(i, o, cb) } }
                            } catch (e: net.lingala.zip4j.exception.ZipException) {
                                out.delete()
                                if (e.type == net.lingala.zip4j.exception.ZipException.Type.WRONG_PASSWORD ||
                                    e.type == net.lingala.zip4j.exception.ZipException.Type.CHECKSUM_MISMATCH) throw WrongPassword()
                                throw e
                            }
                            count++
                        }
                    } else ZipFile(src).use { z ->
                        for (e in z.entries()) {
                            val out = safe(dest, e.name) ?: continue
                            if (e.isDirectory) { out.mkdirs(); continue }
                            out.parentFile?.mkdirs()
                            z.getInputStream(e).use { i -> out.outputStream().use { o -> copy(i, o, cb) } }
                            count++
                        }
                    }
                }
                n.endsWith(".7z") -> sevenZGuard(password) { openSevenZ(src, password).use { s ->
                    while (true) {
                        val e = s.nextEntry ?: break
                        val out = safe(dest, e.name) ?: continue
                        if (e.isDirectory) { out.mkdirs(); continue }
                        out.parentFile?.mkdirs()
                        out.outputStream().use { o ->
                            val buf = ByteArray(1 shl 16)
                            while (true) { val k = s.read(buf); if (k < 0) break; o.write(buf, 0, k); if (!cb.onBytes(k.toLong())) throw Cancelled() }
                        }
                        count++
                    }
                } }
                n.endsWith(".rar") -> try {
                    openRar(src, password).use { a ->
                        while (true) {
                            val h = a.nextFileHeader() ?: break
                            val out = safe(dest, h.fileName.replace('\\', '/')) ?: continue
                            if (h.isDirectory) { out.mkdirs(); continue }
                            out.parentFile?.mkdirs()
                            out.outputStream().use { o -> a.extractFile(h, Counting(o, cb)) }
                            count++
                        }
                    }
                } catch (e: RarException) {
                    // junrar may wrap our cancel signal; anything else with a password given is almost always a wrong password
                    if (e.cause is Cancelled) { /* cancelled by user */ } else if (password != null) throw WrongPassword() else throw e
                }
                else -> {
                    val raw = BufferedInputStream(FileInputStream(src), 1 shl 16)
                    val stream: InputStream = when {
                        n.endsWith(".gz") || n.endsWith(".tgz") -> GZIPInputStream(raw, 1 shl 16)
                        n.endsWith(".bz2") -> BZip2CompressorInputStream(raw)
                        n.endsWith(".xz") -> XZCompressorInputStream(raw)
                        else -> raw
                    }
                    stream.use { st ->
                        if (n.contains(".tar") || n.endsWith(".tgz")) {
                            TarArchiveInputStream(st).use { t ->
                                while (true) {
                                    val e = t.nextTarEntry ?: break
                                    val out = safe(dest, e.name) ?: continue
                                    if (e.isDirectory) { out.mkdirs(); continue }
                                    out.parentFile?.mkdirs()
                                    out.outputStream().use { o -> copy(t, o, cb) }
                                    count++
                                }
                            }
                        } else {
                            File(dest, baseName(src.name)).outputStream().use { o -> copy(st, o, cb) }; count++
                        }
                    }
                }
            }
        } catch (e: Cancelled) { /* stopped by user */ }
        return count
    }
}
