package com.hallan.hotmanager

import net.lingala.zip4j.ZipFile as Z4jFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.EncryptionMethod
import net.lingala.zip4j.progress.ProgressMonitor
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object Archiver {
    /**
     * Creates a zip of files/folders. Supports optional AES-256 password encryption and
     * multi-volume split archives via zip4j.
     * Returns false if cancelled or failed (caller deletes `out`).
     */
    fun zip(
        srcs: List<File>,
        out: File,
        cb: Cb,
        password: String? = null,
        splitBytes: Long = 0L
    ): Boolean {
        val pwd = password?.takeIf { it.isNotEmpty() }
        if (pwd != null || splitBytes >= 65536L) return zip4j(srcs, out, cb, pwd, splitBytes)
        var ok = true
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out), 1 shl 16)).use { z ->
            val buf = ByteArray(1 shl 16)
            fun add(f: File, rel: String): Boolean {
                if (f.isDirectory) {
                    z.putNextEntry(ZipEntry("$rel/")); z.closeEntry()
                    for (c in f.listFiles() ?: emptyArray()) if (!add(c, "$rel/${c.name}")) return false
                    return true
                }
                z.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() })
                f.inputStream().use { i ->
                    while (true) {
                        val n = i.read(buf); if (n < 0) break
                        z.write(buf, 0, n)
                        if (!cb.onBytes(n.toLong())) return false
                    }
                }
                z.closeEntry(); return true
            }
            for (s in srcs) if (!add(s, s.name)) { ok = false; break }
        }
        return ok
    }

    private fun zip4j(srcs: List<File>, out: File, cb: Cb, password: String?, splitBytes: Long): Boolean {
        if (out.exists()) out.delete()
        val zf = if (password != null) Z4jFile(out, password.toCharArray()) else Z4jFile(out)
        zf.isRunInThread = true
        val params = ZipParameters().apply {
            compressionLevel = CompressionLevel.NORMAL
            if (password != null) {
                isEncryptFiles = true
                encryptionMethod = EncryptionMethod.AES
                aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
            }
        }
        val pm = zf.progressMonitor
        val useSplit = splitBytes >= 65536L
        val ops: List<() -> Unit> = if (useSplit) {
            if (srcs.size == 1 && srcs[0].isDirectory) {
                listOf { zf.createSplitZipFileFromFolder(srcs[0], params, true, splitBytes) }
            } else {
                val allFiles = srcs.flatMap { src -> if (src.isDirectory) src.walkTopDown().filter { it.isFile }.toList() else listOf(src) }
                listOf { zf.createSplitZipFile(allFiles, params, true, splitBytes) }
            }
        } else {
            srcs.map { src -> { if (src.isDirectory) zf.addFolder(src, params) else zf.addFile(src, params) } }
        }
        for (op in ops) {
            var lastBytes = 0L
            op()
            while (pm.state == ProgressMonitor.State.BUSY) {
                val cur = pm.workCompleted
                val delta = (cur - lastBytes).coerceAtLeast(0L)
                if (delta > 0) {
                    lastBytes = cur
                    if (!cb.onBytes(delta)) {
                        pm.isCancelAllTasks = true
                        return false
                    }
                }
                Thread.sleep(60)
            }
            val rem = (pm.workCompleted - lastBytes).coerceAtLeast(0L)
            if (rem > 0 && !cb.onBytes(rem)) return false
            if (pm.result == ProgressMonitor.Result.ERROR) {
                pm.exception?.let { throw it }
                return false
            }
            if (pm.result == ProgressMonitor.Result.CANCELLED) return false
        }
        return true
    }

    /** Creates a POSIX `.tar` archive using commons-compress. */
    fun tar(srcs: List<File>, out: File, cb: Cb): Boolean =
        writeTarStream(srcs, BufferedOutputStream(FileOutputStream(out), 1 shl 16), cb)

    /** Creates a gzip-compressed `.tar.gz` archive using commons-compress. */
    fun tarGz(srcs: List<File>, out: File, cb: Cb): Boolean =
        writeTarStream(srcs, GzipCompressorOutputStream(BufferedOutputStream(FileOutputStream(out), 1 shl 16)), cb)

    private fun writeTarStream(srcs: List<File>, baseOut: OutputStream, cb: Cb): Boolean {
        var ok = true
        TarArchiveOutputStream(baseOut).use { tos ->
            tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            tos.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            val buf = ByteArray(1 shl 16)
            fun add(f: File, rel: String): Boolean {
                if (f.isDirectory) {
                    tos.putArchiveEntry(TarArchiveEntry(f, "$rel/"))
                    tos.closeArchiveEntry()
                    for (c in f.listFiles() ?: emptyArray()) if (!add(c, "$rel/${c.name}")) return false
                    return true
                }
                tos.putArchiveEntry(TarArchiveEntry(f, rel))
                FileInputStream(f).use { i ->
                    while (true) {
                        val n = i.read(buf); if (n < 0) break
                        tos.write(buf, 0, n)
                        if (!cb.onBytes(n.toLong())) return false
                    }
                }
                tos.closeArchiveEntry()
                return true
            }
            for (s in srcs) if (!add(s, s.name)) { ok = false; break }
            if (ok) tos.finish()
        }
        return ok
    }

    /** Creates a `.7z` archive using commons-compress. */
    fun sevenZ(srcs: List<File>, out: File, cb: Cb): Boolean {
        if (out.exists()) out.delete()
        var ok = true
        SevenZOutputFile(out).use { sz ->
            val buf = ByteArray(1 shl 16)
            fun add(f: File, rel: String): Boolean {
                sz.putArchiveEntry(sz.createArchiveEntry(f, if (f.isDirectory) "$rel/" else rel))
                if (f.isFile) {
                    FileInputStream(f).use { i ->
                        while (true) {
                            val n = i.read(buf); if (n < 0) break
                            sz.write(buf, 0, n)
                            if (!cb.onBytes(n.toLong())) return false
                        }
                    }
                }
                sz.closeArchiveEntry()
                if (f.isDirectory) {
                    for (c in f.listFiles() ?: emptyArray()) if (!add(c, "$rel/${c.name}")) return false
                }
                return true
            }
            for (s in srcs) if (!add(s, s.name)) { ok = false; break }
            if (ok) sz.finish()
        }
        return ok
    }
}
