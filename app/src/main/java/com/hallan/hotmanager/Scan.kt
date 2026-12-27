package com.hallan.hotmanager

import android.content.Context
import android.os.Environment
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object Scan {
    private class E(val at: Long, val files: List<File>)
    private val cache = ConcurrentHashMap<Int, E>()
    private const val TTL = 180_000L
    private val warming = AtomicBoolean(false)
    @Volatile var statsAt: Long = 0L
    @Volatile var statsCounts: LongArray = LongArray(6)
    @Volatile var warmedAt: Long = 0L

    fun isWarmed(maxAgeMs: Long = TTL): Boolean =
        warmedAt > 0L && (System.currentTimeMillis() - warmedAt) < maxAgeMs &&
            (1..5).all { cache.containsKey(it) }

    fun get(root: String, cat: Int, force: Boolean = false): List<File> {
        val e = cache[cat]
        if (!force && e != null && System.currentTimeMillis() - e.at < TTL) return e.files
        val list = NativeBridge.scanCategory(root, cat, 5000).map { File(it) }
        cache[cat] = E(System.currentTimeMillis(), list)
        return list
    }

    fun getCached(cat: Int): List<File>? = cache[cat]?.files

    fun media(c: Context, cat: Int): List<File> {
        val root = Environment.getExternalStorageDirectory().path
        return get(root, cat)
    }

    fun loadStats(root: String, force: Boolean = false): LongArray {
        val counts = LongArray(6)
        for (cat in 1..5) {
            counts[cat] = get(root, cat, force).size.toLong()
        }
        statsCounts = counts
        statsAt = System.currentTimeMillis()
        return counts
    }

    fun warm(root: String) {
        if (!warming.compareAndSet(false, true)) return
        Thread {
            try {
                for (cat in 1..5) {
                    get(root, cat, false)
                }
                warmedAt = System.currentTimeMillis()
            } catch (_: Exception) {
            } finally {
                warming.set(false)
            }
        }.start()
    }

    fun warmAsync(c: Context, onDone: () -> Unit = {}) {
        val root = Environment.getExternalStorageDirectory().path
        loadStats(root, false)
        warm(root)
        runCatching { onDone() }
    }

    fun invalidate() {
        cache.clear()
        warmedAt = 0L
        statsAt = 0L
    }
}
