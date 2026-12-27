package com.hallan.hotmanager

import android.content.Context
import java.io.File

/** Simple playlists stored in preferences (one path per line). */
object Playlists {
    fun names(c: Context): List<String> = U.prefs(c).getString("pl_names", "").orEmpty().split('\n').filter { it.isNotEmpty() }
    fun get(c: Context, name: String): List<String> =
        U.prefs(c).getString("pl_$name", "").orEmpty().split('\n').filter { it.isNotEmpty() && File(it).exists() }
    fun add(c: Context, name: String, paths: List<String>) {
        val ed = U.prefs(c).edit()
        if (name !in names(c)) ed.putString("pl_names", (names(c) + name).joinToString("\n"))
        ed.putString("pl_$name", (get(c, name) + paths.filter { it !in get(c, name) }).joinToString("\n")).apply()
    }
    fun delete(c: Context, name: String) {
        U.prefs(c).edit().putString("pl_names", (names(c) - name).joinToString("\n")).remove("pl_$name").apply()
    }
}
