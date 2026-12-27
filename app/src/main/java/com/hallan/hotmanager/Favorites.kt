package com.hallan.hotmanager

import android.content.Context
import java.io.File

object Favorites {
    fun all(c: Context): List<String> =
        U.prefs(c).getString("favs", "").orEmpty().split('\n').filter { it.isNotEmpty() && File(it).isDirectory }
    fun has(c: Context, p: String) = p in all(c)
    fun add(c: Context, p: String) { if (!has(c, p)) save(c, all(c) + p) }
    fun remove(c: Context, p: String) = save(c, all(c) - p)
    private fun save(c: Context, l: List<String>) { U.prefs(c).edit().putString("favs", l.joinToString("\n")).apply() }
}
