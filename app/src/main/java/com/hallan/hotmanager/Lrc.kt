package com.hallan.hotmanager

import java.io.File

/** Lyrics from a sidecar .lrc file (synced) or .txt (plain). */
class Lrc(val lines: List<Pair<Long, String>>, val synced: Boolean) {
    fun at(ms: Long): Int = lines.indexOfLast { it.first <= ms }
    fun plain() = lines.joinToString("\n") { it.second }

    companion object {
        private val tag = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")
        fun load(audio: File): Lrc? {
            val dir = audio.parentFile ?: return null
            val lrc = File(dir, audio.nameWithoutExtension + ".lrc")
            if (lrc.exists()) {
                val out = mutableListOf<Pair<Long, String>>()
                lrc.readLines().forEach { l ->
                    val tags = tag.findAll(l).toList()
                    val text = tag.replace(l, "").trim()
                    tags.forEach { m -> out.add(((m.groupValues[1].toLong() * 60 + m.groupValues[2].toDouble()) * 1000).toLong() to text) }
                }
                if (out.isNotEmpty()) return Lrc(out.sortedBy { it.first }, true)
            }
            val txt = File(dir, audio.nameWithoutExtension + ".txt")
            if (txt.exists()) return Lrc(txt.readLines().map { 0L to it }, false)
            return null
        }
    }
}
