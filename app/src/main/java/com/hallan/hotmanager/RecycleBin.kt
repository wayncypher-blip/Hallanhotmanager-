package com.hallan.hotmanager

import android.os.Environment
import java.io.File

object RecycleBin {
    class Entry(val id: String, val orig: String, val time: Long)
    private val lock = Any()

    fun dir(): File = File(Environment.getExternalStorageDirectory(), ".HallanBin").apply { mkdirs() }
    private fun index() = File(dir(), "index.tsv")

    fun entries(): List<Entry> = synchronized(lock) {
        val f = index()
        if (!f.exists()) emptyList()
        else f.readLines().mapNotNull { l ->
            val p = l.split('\t')
            if (p.size == 3 && File(dir(), p[0]).exists()) Entry(p[0], p[1], p[2].toLongOrNull() ?: 0L) else null
        }.sortedByDescending { it.time }
    }

    fun trash(f: File): Boolean {
        if (!f.exists()) return false
        val id = "${System.currentTimeMillis()}_${(0..9999).random()}"
        val target = File(dir(), id)
        var ok = f.renameTo(target)
        if (!ok) {
            ok = FileOps.copyTree(f, target, FileOps.NOOP)
            if (ok) f.deleteRecursively() else target.deleteRecursively()
        }
        if (ok) synchronized(lock) { index().appendText("$id\t${f.path.replace('\t', ' ')}\t${System.currentTimeMillis()}\n") }
        return ok
    }

    private fun drop(id: String) = synchronized(lock) {
        val f = index()
        if (f.exists()) f.writeText(f.readLines().filter { !it.startsWith("$id\t") }.joinToString("") { it + "\n" })
    }

    fun restore(e: Entry): Boolean {
        val src = File(dir(), e.id); val dest = File(e.orig)
        val parent = dest.parentFile ?: return false
        parent.mkdirs()
        val target = FileOps.unique(parent, dest.name)
        var ok = src.renameTo(target)
        if (!ok) { ok = FileOps.copyTree(src, target, FileOps.NOOP); if (ok) src.deleteRecursively() }
        if (ok) drop(e.id)
        return ok
    }

    fun purge(e: Entry) { File(dir(), e.id).deleteRecursively(); drop(e.id) }

    fun emptyAll() = synchronized(lock) {
        dir().listFiles()?.forEach { it.deleteRecursively() }
    }
}
