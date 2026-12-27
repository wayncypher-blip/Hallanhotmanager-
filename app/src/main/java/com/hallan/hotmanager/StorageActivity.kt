package com.hallan.hotmanager

import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Scans the whole storage and shows where the space went: categories, apps, large files, junk and duplicates. */
class StorageActivity : BaseActivity() {
    private class AppSz(val label: String, val pkg: String, val bytes: Long, val cache: Long)

    private companion object {
        val DOCS = U.TEXT + setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "rtf", "epub")
        val ARCH = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")
        val JUNK = setOf("tmp", "temp", "bak", "old", "chk", "dmp", "cache", "thumb")
        const val LARGE = 10L shl 20
        val CATS = listOf(
            Triple("Images", "image", 0xFF8E24AA.toInt()), Triple("Videos", "film", 0xFFE53935.toInt()), Triple("Audio", "music", 0xFF00897B.toInt()),
            Triple("Documents", "doc", 0xFF1E88E5.toInt()), Triple("Archives", "archive", 0xFF6D4C41.toInt()), Triple("Others", "more", 0xFF757575.toInt()))
    }

    private lateinit var holder: FrameLayout
    private val internal: String get() = Environment.getExternalStorageDirectory().path
    @Volatile private var scanning = false
    private var detail = false
    private var done = false
    private var lastAccess = false

    private val catBytes = LongArray(6)
    private var totalB = 0L
    private var freeB = 0L
    private var large = listOf<File>()
    private var junk = listOf<File>()
    private var ownCache = 0L
    private var dupGroups = listOf<List<File>>()
    private var dlExtras = listOf<File>()
    private var apps = listOf<AppSz>()
    private var fullStats = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Thumbs.appCtx = applicationContext
        val root = newRoot("Storage Analysis", listOf("\ud83d\udd04" to { scan() }))
        holder = FrameLayout(this)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        scan()
    }

    override fun onResume() {
        super.onResume()
        // Came back from the usage-access screen: reload so app sizes and caches show.
        if (done && !scanning && hasUsage() != lastAccess) scan()
    }

    override fun onBackPressed() { if (detail) { detail = false; render() } else super.onBackPressed() }

    private fun hasUsage(): Boolean = runCatching {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    private fun catIndex(name: String): Int {
        val e = U.ext(name)
        return when { e in U.IMAGE -> 0; e in U.VIDEO -> 1; e in U.AUDIO -> 2; e in DOCS -> 3; e in ARCH -> 4; else -> 5 }
    }

    // ---------- scanning ----------
    private fun progress(msg: String) {
        if (!scanning) return
        holder.removeAllViews()
        val t = Th.cur
        holder.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            val ic = Icons.IconView(context, "chart", t.accent)
            addView(ic, LinearLayout.LayoutParams(U.dp(context, 64), U.dp(context, 64)))
            Anim.pulse(ic)
            addView(U.text(context, msg, 15f, t.sub).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 16), 0, 0) })
        }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun hash(f: File, partial: Boolean): String {
        val md = MessageDigest.getInstance("MD5"); val buf = ByteArray(1 shl 16)
        FileInputStream(f).use { i ->
            var left = if (partial) 1L shl 16 else Long.MAX_VALUE
            while (left > 0) {
                val n = i.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break
                md.update(buf, 0, n); left -= n
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun scan() {
        if (scanning) return
        scanning = true; detail = false; done = false
        progress("Scanning storage\u2026")
        Thread {
            val sd = Environment.getExternalStorageDirectory()
            val st = StatFs(sd.path)
            val cat = LongArray(6); val bigs = ArrayList<File>(); val junkL = ArrayList<File>()
            val bySize = HashMap<Long, MutableList<File>>()
            var n = 0
            sd.walkTopDown().onEnter { d -> d == sd || (!(d.parentFile == sd && d.name == "Android") && (!d.name.startsWith(".") || d.name == ".thumbnails")) }
                .filter { it.isFile }.forEach { f ->
                    val len = f.length()
                    cat[catIndex(f.name)] += len
                    if (len >= LARGE) bigs.add(f)
                    if (U.ext(f.name) in JUNK || f.parentFile?.name == ".thumbnails") junkL.add(f)
                    if (len >= 10_240) bySize.getOrPut(len) { mutableListOf() }.add(f)
                    if (++n % 800 == 0) runOnUiThread { progress("Scanning\u2026 $n files") }
                }
            runOnUiThread { progress("Looking for duplicates\u2026") }
            val found = mutableListOf<List<File>>()
            for ((_, fs) in bySize) {
                if (fs.size < 2) continue
                for ((_, cand) in fs.groupBy { runCatching { hash(it, true) }.getOrDefault(it.path) }) {
                    if (cand.size < 2) continue
                    cand.groupBy { runCatching { hash(it, false) }.getOrDefault(it.path) }.values.filter { it.size > 1 }
                        .forEach { found.add(it.sortedBy { f -> f.lastModified() }) }
                }
            }
            found.sortByDescending { it[0].length() * (it.size - 1) }
            val dl = File(sd, "Download").path + "/"
            val dlExtra = found.flatMap { g -> g.filter { it.path.startsWith(dl) }.let { if (it.size >= 2) it.drop(1) else emptyList() } }
            runOnUiThread { progress("Measuring apps\u2026") }
            val full = hasUsage()
            val appList = measureApps(full)
            val own = (cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }) +
                (externalCacheDir?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L)
            runOnUiThread {
                for (i in 0..5) catBytes[i] = cat[i]
                totalB = st.totalBytes; freeB = st.availableBytes
                large = bigs.sortedByDescending { it.length() }.take(300)
                junk = junkL; ownCache = own; dupGroups = found; dlExtras = dlExtra
                apps = appList; fullStats = full; lastAccess = full
                scanning = false; done = true; render()
            }
        }.start()
    }

    private fun measureApps(full: Boolean): List<AppSz> {
        val pm = packageManager
        val ssm = if (Build.VERSION.SDK_INT >= 26) getSystemService(StorageStatsManager::class.java) else null
        val out = ArrayList<AppSz>()
        for (ai in runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())) {
            if (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) continue
            var bytes = 0L; var cache = 0L; var ok = false
            if (full && ssm != null) runCatching {
                val s = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, Process.myUserHandle())
                bytes = s.appBytes + s.dataBytes; cache = s.cacheBytes; ok = true
            }
            if (!ok) bytes = File(ai.sourceDir).length() + (ai.splitSourceDirs?.sumOf { File(it).length() } ?: 0L)
            out.add(AppSz(runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName), ai.packageName, bytes, cache))
        }
        return out.sortedByDescending { it.bytes }
    }

    // ---------- cards ----------
    private fun page(vararg cards: View): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 16)) }
        cards.forEach { col.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@StorageActivity, 10) }) }
        return ScrollView(this).apply { addView(col) }
    }

    /** A white card: big title, accent coloured total, optional note, rows, and a row of text buttons. */
    private fun card(title: String, total: String?, note: String?, rows: List<View>, buttons: List<Triple<String, Boolean, () -> Unit>>): LinearLayout {
        val t = Th.cur
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = U.round(context, t.surface, 14); elevation = U.dp(context, 2).toFloat()
            setPadding(U.dp(context, 16), U.dp(context, 14), U.dp(context, 16), 0)
            addView(LinearLayout(context).apply {
                gravity = Gravity.BOTTOM
                addView(U.text(context, title, 22f))
                if (total != null) addView(U.text(context, total, 17f, t.accent).apply { setPadding(U.dp(context, 10), 0, 0, U.dp(context, 2)) })
            })
            if (note != null) addView(U.text(context, note, 13f, t.sub).apply { setPadding(0, U.dp(context, 6), 0, U.dp(context, 4)) })
            rows.forEach { addView(it) }
            if (buttons.isNotEmpty()) {
                addView(View(context).apply { setBackgroundColor((t.sub and 0xFFFFFF) or 0x33000000) }, LinearLayout.LayoutParams(-1, U.dp(context, 1)).apply { topMargin = U.dp(context, 8) })
                addView(LinearLayout(context).apply {
                    buttons.forEach { (label, primary, fn) ->
                        addView(U.text(context, label.uppercase(), 14f, if (primary) t.accent else t.text).apply {
                            gravity = Gravity.CENTER; letterSpacing = 0.1f; setTypeface(typeface, Typeface.BOLD)
                            setPadding(0, U.dp(context, 14), 0, U.dp(context, 14)); background = U.ripple(context, null, 0x22000000); setOnClickListener { fn() }
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                })
            } else setPadding(U.dp(context, 16), U.dp(context, 14), U.dp(context, 16), U.dp(context, 12))
        }
    }

    private fun row(left: View, title: String, sub: String?, right: String, tap: (() -> Unit)? = null, hold: (() -> Unit)? = null): View {
        val t = Th.cur
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, U.dp(context, 7), 0, U.dp(context, 7))
            if (tap != null || hold != null) background = U.ripple(context, null, 0x22000000)
            addView(left, LinearLayout.LayoutParams(U.dp(context, 32), U.dp(context, 32)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 12), 0, U.dp(context, 8), 0)
                addView(U.text(context, title, 15f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                if (sub != null) addView(U.text(context, sub, 12f, t.sub).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(U.text(context, right, 14f, t.accent))
            if (tap != null) setOnClickListener { tap() }
            if (hold != null) setOnLongClickListener { hold(); true }
        }
    }

    private fun appIcon(pkg: String): View = ImageView(this).apply { runCatching { setImageDrawable(packageManager.getApplicationIcon(pkg)) } }

    private fun rel(f: File) = (f.parent ?: "").removePrefix(internal).ifEmpty { "/" }

    private fun fileRow(f: File, hold: Boolean = true): View =
        row(Tiles.thumb(this, f, 32), f.name, rel(f), U.size(f.length()), { Opener.open(this, f.path, listOf(f.path)) {} }, if (hold) ({ confirmDelete(listOf(f), false) }) else null)

    private fun usageButton(): Triple<String, Boolean, () -> Unit> = Triple("Allow access", true) {
        AlertDialog.Builder(this).setTitle("Usage access")
            .setMessage("To show every app's real size and cache, Android needs \u201cUsage access\u201d. On the next screen find Hallan Hot Manager and switch it on. This only reads sizes, nothing is sent anywhere.")
            .setPositiveButton("Open settings") { _, _ -> runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------- the main page ----------
    private fun render() {
        detail = false
        holder.removeAllViews()
        val t = Th.cur
        val used = (totalB - freeB).coerceAtLeast(0); val pct = if (totalB > 0) (used * 100 / totalB).toInt() else 0

        // Main storage
        val cats = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(U.text(context, "$pct%", 30f).apply { gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD); setPadding(0, U.dp(context, 4), 0, U.dp(context, 4)) })
            addView(LinearLayout(context).apply {
                background = U.round(context, (t.sub and 0xFFFFFF) or 0x33000000, 2)
                addView(View(context).apply { setBackgroundColor(t.accent) }, LinearLayout.LayoutParams(0, U.dp(context, 4), pct.coerceIn(1, 100).toFloat()))
                addView(View(context), LinearLayout.LayoutParams(0, U.dp(context, 4), (100 - pct).coerceIn(0, 99).toFloat()))
            }, LinearLayout.LayoutParams(-1, U.dp(context, 4)).apply { bottomMargin = U.dp(context, 10) })
        }
        for (r in 0 until 3) {
            val line = LinearLayout(this)
            for (c in 0..1) {
                val i = r + c * 3; val (name, icon, color) = CATS[i]
                line.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, if (c == 0) 0 else 14), U.dp(context, 7), 0, U.dp(context, 7))
                    addView(Icons.IconView(context, icon, color), LinearLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20)))
                    addView(U.text(context, name, 15f).apply { setPadding(U.dp(context, 10), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(U.text(context, U.size(catBytes[i]), 13f, t.sub))
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            cats.addView(line)
        }
        val main = card("Main storage", "${U.size(freeB)} free", null, listOf(head, cats),
            listOf(Triple("More", false) { startActivity(Intent(this, FileListActivity::class.java).putExtra("path", internal).putExtra("title", "Files")) }))

        // Apps
        val appTotal = apps.sumOf { it.bytes }
        val appCard = card("Apps", U.size(appTotal), if (fullStats) null else "Showing install sizes only. Allow usage access to include app data and cache.",
            apps.take(2).map { a -> row(appIcon(a.pkg), a.label, null, U.size(a.bytes)) },
            (if (fullStats) emptyList() else listOf(usageButton())) + Triple("More", false) { startActivity(Intent(this, AppsActivity::class.java)) })

        // Large files
        val largeTotal = large.sumOf { it.length() }
        val largeCard = card("Large files", U.size(largeTotal), "Files larger than 10 MB", large.take(2).map { fileRow(it, false) },
            if (large.isEmpty()) emptyList() else listOf(Triple("More", false) { showFiles("Large files", large, "Tap to open. Long-press a file to delete it.") }))

        // Cache and junk
        val appCache = if (fullStats) apps.sumOf { it.cache } else 0L
        val junkBytes = junk.sumOf { it.length() }
        val cacheTotal = junkBytes + ownCache + appCache
        val cacheRows = mutableListOf<View>()
        if (fullStats) apps.filter { it.cache > 0 }.sortedByDescending { it.cache }.take(2).forEach { a ->
            cacheRows.add(row(appIcon(a.pkg), a.label, null, U.size(a.cache), { openAppInfo(a.pkg) }))
        }
        cacheRows.add(row(U.iconTile(this, "clean", 0xFF26A69A.toInt(), 32, 10), "Junk & temporary files", "${junk.size} files", U.size(junkBytes)))
        if (ownCache > 0) cacheRows.add(row(U.iconTile(this, "box", 0xFF42A5F5.toInt(), 32, 10), "This app's cache", null, U.size(ownCache)))
        val cacheCard = card("Cache files", U.size(cacheTotal),
            if (fullStats) "Cache files are temporary files stored by apps. Tap an app to clear its cache in Android settings." else "Junk files and this app's cache. Allow usage access to also see other apps' cache.",
            cacheRows, (if (fullStats) emptyList() else listOf(usageButton())) + listOf(Triple("Clear", true) { clearJunk() }, Triple("More", false) { showCacheDetail() }))

        // Duplicate downloads
        val dlBytes = dlExtras.sumOf { it.length() }
        val dlCard = card("Duplicate downloads", U.size(dlBytes), null, dlExtras.take(2).map { fileRow(it, false) }.ifEmpty { listOf(U.text(this, "No duplicate downloads \ud83c\udf89", 14f, t.sub).apply { setPadding(0, U.dp(context, 6), 0, U.dp(context, 4)) }) },
            if (dlExtras.isEmpty()) emptyList() else listOf(Triple("Clear", true) { confirmDelete(dlExtras, true) },
                Triple("More", false) { showFiles("Duplicate downloads", dlExtras, "These are extra copies. The oldest copy of each is kept. Tap to open, long-press to delete.") }))

        // Duplicate files
        val wasted = dupGroups.sumOf { it[0].length() * (it.size - 1) }
        val dupCard = card("Duplicate files", U.size(wasted), null,
            dupGroups.take(2).map { g -> row(Tiles.thumb(this, g[0], 32), g[0].name, "${g.size} identical copies", U.size(g[0].length() * (g.size - 1))) }
                .ifEmpty { listOf(U.text(this, "No duplicate files \ud83c\udf89", 14f, t.sub).apply { setPadding(0, U.dp(context, 6), 0, U.dp(context, 4)) }) },
            if (dupGroups.isEmpty()) emptyList() else listOf(Triple("More", false) { startActivity(Intent(this, DuplicatesActivity::class.java)) }))

        holder.addView(page(main, appCard, largeCard, cacheCard, dlCard, dupCard), FrameLayout.LayoutParams(-1, -1))
    }

    // ---------- detail pages ----------
    private fun showFiles(title: String, files: List<File>, note: String) {
        detail = true; holder.removeAllViews()
        holder.addView(page(card(title, U.size(files.sumOf { it.length() }), note, files.map { fileRow(it) }, emptyList())), FrameLayout.LayoutParams(-1, -1))
    }

    private fun showCacheDetail() {
        detail = true; holder.removeAllViews()
        val rows = mutableListOf<View>()
        if (fullStats) apps.filter { it.cache > 0 }.sortedByDescending { it.cache }.forEach { a -> rows.add(row(appIcon(a.pkg), a.label, null, U.size(a.cache), { openAppInfo(a.pkg) })) }
        junk.sortedByDescending { it.length() }.take(300).forEach { rows.add(fileRow(it)) }
        if (rows.isEmpty()) rows.add(U.text(this, "Nothing to clean \ud83c\udf89", 14f, Th.cur.sub))
        holder.addView(page(card("Cache & junk", null, "Tap an app to open its Android storage page and clear the cache there. Long-press a junk file to delete it.", rows, emptyList())), FrameLayout.LayoutParams(-1, -1))
    }

    private fun openAppInfo(pkg: String) =
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) }.let { }

    // ---------- cleaning ----------
    private fun clearJunk() {
        val bytes = junk.sumOf { it.length() } + ownCache
        if (bytes == 0L) return toast("Nothing to clear \ud83c\udf89")
        AlertDialog.Builder(this).setTitle("Clear cache & junk?")
            .setMessage("Deletes ${junk.size} junk/temporary file(s) and this app's cache (${U.size(bytes)}). Other apps' cache has to be cleared from Android settings.")
            .setPositiveButton("Clear") { _, _ ->
                Thread {
                    val files = junk
                    files.forEach { it.delete() }
                    cacheDir.deleteRecursively(); externalCacheDir?.deleteRecursively()
                    runOnUiThread { toast("Cleared ${U.size(bytes)}"); after(files, bytes) }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmDelete(files: List<File>, many: Boolean) {
        if (files.isEmpty()) return
        val allInternal = files.all { it.path.startsWith(internal) }
        fun run(toBin: Boolean) = Thread {
            files.forEach { if (toBin && it.path.startsWith(internal)) RecycleBin.trash(it) else it.deleteRecursively() }
            runOnUiThread { toast(if (toBin) "Moved to Recycle Bin" else "Deleted permanently"); after(files, 0) }
        }.start()
        val b = AlertDialog.Builder(this).setTitle("Delete ${files.size} file(s)?")
        if (allInternal) b.setMessage("Move to the Recycle Bin (you can restore them) or delete permanently?").setPositiveButton("Recycle Bin") { _, _ -> run(true) }
        else b.setMessage("These are on a USB drive or SD card, which have no Recycle Bin. They can only be deleted permanently.")
        b.setNegativeButton("Delete permanently") { _, _ -> run(false) }.setNeutralButton("Cancel", null).show()
    }

    /** Updates the numbers in memory after files were removed (no need to scan the whole phone again). */
    private fun after(gone: List<File>, @Suppress("UNUSED_PARAMETER") extra: Long) {
        Scan.invalidate()
        val g = gone.toSet()
        gone.forEach { f -> val i = catIndex(f.name); catBytes[i] = (catBytes[i] - f.length().coerceAtLeast(0)).coerceAtLeast(0) }
        val st = StatFs(internal); freeB = st.availableBytes
        large = large.filter { it !in g && it.exists() }; junk = junk.filter { it !in g && it.exists() }
        dlExtras = dlExtras.filter { it !in g && it.exists() }; ownCache = 0
        dupGroups = dupGroups.map { grp -> grp.filter { it.exists() } }.filter { it.size > 1 }
        render()
    }
}
