package com.hallan.hotmanager

import android.app.AlertDialog
import android.os.Bundle
import android.os.Environment
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Finds identical files (same size, then same content hash). Each set is shown with real thumbnails; open a set to see
 * every copy (where it lives, when it was made), tick the ones to remove and delete them to the Recycle Bin or for good.
 */
class DuplicatesActivity : BaseActivity() {
    private val groups = mutableListOf<List<File>>()
    private val shown = mutableListOf<List<File>>()
    private var filter = 0   // 0 all, 1 photos, 2 videos, 3 audio, 4 other
    private lateinit var status: TextView
    private lateinit var holder: FrameLayout
    private lateinit var chips: LinearLayout
    private lateinit var setAdapter: BaseAdapter
    private var detail: List<File>? = null
    private val ticked = linkedSetOf<String>()
    @Volatile private var scanning = false
    private val internal: String get() = Environment.getExternalStorageDirectory().path

    private fun kind(f: File): Int { val e = U.ext(f.name); return if (e in U.IMAGE) 1 else if (e in U.VIDEO) 2 else if (e in U.AUDIO) 3 else 4 }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Thumbs.appCtx = applicationContext
        val root = newRoot("Duplicate Finder", listOf("\ud83d\udd04" to { scan() }, "\ud83e\uddf9" to { autoClean() }))
        status = U.text(this, "", 13f, Th.cur.sub).apply { setPadding(U.dp(context, 18), U.dp(context, 10), U.dp(context, 18), U.dp(context, 6)) }
        root.addView(status)
        chips = LinearLayout(this).apply { setPadding(U.dp(context, 12), 0, U.dp(context, 12), U.dp(context, 6)) }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        holder = FrameLayout(this)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        scan()
    }

    // ---------- scanning ----------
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
        scanning = true; detail = null; ticked.clear()
        status.text = "Scanning\u2026"; groups.clear(); shown.clear(); showSets()
        Thread {
            val root = Environment.getExternalStorageDirectory()
            val bySize = HashMap<Long, MutableList<File>>()
            var n = 0
            root.walkTopDown().onEnter { d -> d == root || (!d.name.startsWith(".") && !(d.parentFile == root && d.name == "Android")) }
                .filter { it.isFile && it.length() >= 10_240 }.forEach {
                    bySize.getOrPut(it.length()) { mutableListOf() }.add(it)
                    if (++n % 500 == 0) runOnUiThread { status.text = "Scanning\u2026 $n files" }
                }
            val found = mutableListOf<List<File>>()
            for ((_, fs) in bySize) {
                if (fs.size < 2) continue
                val byPartial = fs.groupBy { runCatching { hash(it, true) }.getOrDefault(it.path) }
                for ((_, cand) in byPartial) {
                    if (cand.size < 2) continue
                    cand.groupBy { runCatching { hash(it, false) }.getOrDefault(it.path) }.values.filter { it.size > 1 }
                        .forEach { found.add(it.sortedBy { f -> f.lastModified() }) }
                }
            }
            found.sortByDescending { it[0].length() * (it.size - 1) }
            runOnUiThread { groups.addAll(found); scanning = false; applyFilter() }
        }.start()
    }

    private fun applyFilter() {
        shown.clear(); shown.addAll(groups.filter { filter == 0 || kind(it[0]) == filter })
        buildChips(); showSets()
        val wasted = groups.sumOf { it[0].length() * (it.size - 1) }
        status.text = if (groups.isEmpty()) "No duplicates found \ud83c\udf89"
        else "${groups.size} sets of duplicates \u00b7 ${U.size(wasted)} can be freed. Tap a set to choose which copies to remove, or tap \ud83e\uddf9 to keep only the oldest of each."
    }

    private fun buildChips() {
        chips.removeAllViews()
        if (groups.isEmpty()) return
        val t = Th.cur
        listOf("All" to 0, "Photos" to 1, "Videos" to 2, "Audio" to 3, "Other" to 4).forEach { (n, k) ->
            val c = groups.count { k == 0 || kind(it[0]) == k }
            if (k != 0 && c == 0) return@forEach
            chips.addView(U.text(this, "$n  $c", 13f, if (filter == k) Color.WHITE else t.text).apply {
                setPadding(U.dp(context, 14), U.dp(context, 7), U.dp(context, 14), U.dp(context, 7))
                background = U.round(context, if (filter == k) t.accent else t.surface, 20)
                setOnClickListener { filter = k; applyFilter() }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@DuplicatesActivity, 6) })
        }
    }

    // ---------- list of duplicate sets ----------
    private fun thumb(f: File, size: Int): View {
        val t = Th.cur
        val box = FrameLayout(this).apply { background = U.tileBg(context, tintOf(f), 12) }
        val icon = Icons.IconView(this, U.fileIcon(f.name, false), Color.WHITE)
        box.addView(icon, FrameLayout.LayoutParams(U.dp(this, size * 5 / 10), U.dp(this, size * 5 / 10), Gravity.CENTER))
        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, U.dp(context, 12).toFloat()) }
            }
            tag = f.path
        }
        box.addView(iv, FrameLayout.LayoutParams(-1, -1))
        val e = U.ext(f.name)
        if (e in U.IMAGE || e in U.VIDEO || e in U.AUDIO || e == "apk")
            Thumbs.load(f.path, size * 3, { iv.tag == f.path }) { b -> if (iv.tag == f.path) iv.setImageBitmap(b) }
        if (e in U.VIDEO) box.addView(Icons.IconView(this, "play", Color.WHITE).apply { alpha = 0.9f }, FrameLayout.LayoutParams(U.dp(this, 22), U.dp(this, 22), Gravity.CENTER))
        return box
    }

    private fun tintOf(f: File): Int { val e = U.ext(f.name)
        return when { e in U.IMAGE -> 0xFFFF7043.toInt(); e in U.AUDIO -> 0xFFFFCA28.toInt(); e in U.VIDEO -> 0xFF26A69A.toInt(); e == "apk" -> 0xFF42A5F5.toInt()
            e == "pdf" -> 0xFFEF5350.toInt(); else -> 0xFF90A4AE.toInt() } }

    private fun showSets() {
        detail = null; holder.removeAllViews()
        chips.visibility = View.VISIBLE
        val t = Th.cur
        setAdapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(p: Int): Any = shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                val g = shown[p]; val f = g[0]
                return LinearLayout(this@DuplicatesActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = U.ripple(context, U.round(context, t.surface, 16), 0x22000000)
                    setPadding(U.dp(context, 12), U.dp(context, 12), U.dp(context, 12), U.dp(context, 12))
                    layoutParams = AbsListView.LayoutParams(-1, -2)
                    // up to three overlapping previews of the copies
                    val strip = LinearLayout(context)
                    g.take(3).forEachIndexed { i, c -> strip.addView(thumb(c, 56), LinearLayout.LayoutParams(U.dp(context, 56), U.dp(context, 56)).apply { if (i > 0) leftMargin = U.dp(context, -18) }) }
                    addView(strip)
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 14), 0, U.dp(context, 6), 0)
                        addView(U.text(context, f.name, 15f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                        addView(U.text(context, "${g.size} identical copies \u00b7 ${U.size(f.length())} each", 12f, t.sub))
                        addView(U.text(context, "${U.size(f.length() * (g.size - 1))} can be freed", 12f, t.accent).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(Icons.IconView(context, "back", t.sub).apply { rotation = 180f }, LinearLayout.LayoutParams(U.dp(context, 18), U.dp(context, 18)))
                }
            }
        }
        holder.addView(ListView(this).apply {
            divider = null; clipToPadding = false; setPadding(U.dp(context, 10), U.dp(context, 4), U.dp(context, 10), U.dp(context, 10)); dividerHeight = U.dp(context, 8)
            adapter = setAdapter
            setOnItemClickListener { _, _, i, _ -> openSet(shown[i]) }
        }, FrameLayout.LayoutParams(-1, -1))
    }

    // ---------- one set: every copy with a select circle ----------
    private fun openSet(g: List<File>) {
        detail = g; ticked.clear(); ticked.addAll(g.drop(1).map { it.path })   // keep the oldest by default
        showDetail()
    }

    private fun showDetail() {
        val g = detail ?: return
        holder.removeAllViews(); chips.visibility = View.GONE
        val t = Th.cur
        status.text = "${g.size} identical copies \u00b7 ${U.size(g[0].length())} each. Tick the copies you want to delete."
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val fmt = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 10), U.dp(context, 4), U.dp(context, 10), U.dp(context, 10)) }
        lateinit var bar: LinearLayout
        fun refreshBar() {
            bar.removeAllViews()
            val n = ticked.size
            bar.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, 14), U.dp(context, 10), U.dp(context, 10), U.dp(context, 10))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(U.text(context, "$n of ${g.size} selected", 14f))
                    addView(U.text(context, if (n > 0) "${U.size(g[0].length() * n)} to free" else "Nothing selected", 12f, t.sub))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(U.text(context, "Keep oldest", 13f, t.accent).apply {
                    setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 10)); setOnClickListener {
                        ticked.clear(); ticked.addAll(g.drop(1).map { it.path }); showDetail()
                    }
                })
                addView(U.text(context, "Delete", 14f, Color.WHITE).apply {
                    setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER; alpha = if (n > 0) 1f else 0.45f
                    setPadding(U.dp(context, 20), U.dp(context, 11), U.dp(context, 20), U.dp(context, 11))
                    background = U.round(context, 0xFFE53935.toInt(), 22)
                    setOnClickListener { deleteTicked(g) }
                })
            })
        }
        g.forEachIndexed { i, f ->
            val on = f.path in ticked
            list.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(U.dp(context, 10), U.dp(context, 10), U.dp(context, 10), U.dp(context, 10))
                background = U.ripple(context, if (on) GradientDrawable().apply {
                    cornerRadius = U.dp(context, 16).toFloat(); setColor((0xFFE53935.toInt() and 0xFFFFFF) or 0x22000000); setStroke(U.dp(context, 2), 0xFFE53935.toInt())
                } else U.round(context, t.surface, 16), 0x22000000)
                // tap the picture to look at the file
                addView(thumb(f, 68).apply { setOnClickListener { Opener.open(this@DuplicatesActivity, f.path, listOf(f.path)) {} } }, LinearLayout.LayoutParams(U.dp(context, 68), U.dp(context, 68)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 12), 0, U.dp(context, 8), 0)
                    addView(U.text(context, f.name, 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                    addView(U.text(context, (f.parent ?: "").removePrefix(internal).ifEmpty { "/" }, 12f, t.sub).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.START })
                    addView(U.text(context, (if (i == 0) "Oldest \u00b7 " else "") + fmt.format(java.util.Date(f.lastModified())), 11f, if (i == 0) 0xFF43A047.toInt() else t.sub))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(FrameLayout(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (on) setColor(0xFFE53935.toInt()) else { setColor(Color.TRANSPARENT); setStroke(U.dp(context, 2), t.sub) }
                    }
                    if (on) addView(Icons.IconView(context, "check", Color.WHITE), FrameLayout.LayoutParams(U.dp(context, 16), U.dp(context, 16), Gravity.CENTER))
                }, LinearLayout.LayoutParams(U.dp(context, 26), U.dp(context, 26)))
                setOnClickListener { if (!ticked.add(f.path)) ticked.remove(f.path); showDetail() }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@DuplicatesActivity, 8) })
        }
        col.addView(android.widget.ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        bar = LinearLayout(this).apply { setBackgroundColor(t.surface); elevation = U.dp(context, 10).toFloat() }
        col.addView(bar)
        refreshBar()
        holder.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun deleteTicked(g: List<File>) {
        val del = g.filter { it.path in ticked }
        if (del.isEmpty()) return toast("Tick the copies to delete")
        if (del.size == g.size) return toast("Keep at least one copy")
        val allInternal = del.all { it.path.startsWith(internal) }
        val b = AlertDialog.Builder(this).setTitle("Delete ${del.size} cop${if (del.size == 1) "y" else "ies"}?")
        if (allInternal) b.setMessage("Move to the Recycle Bin (you can restore them) or delete permanently?")
            .setPositiveButton("Recycle Bin") { _, _ -> remove(del, true) }
        else b.setMessage("Some are on a USB drive or SD card, which have no Recycle Bin. They can only be deleted permanently.")
        b.setNegativeButton("Delete permanently") { _, _ -> remove(del, false) }.setNeutralButton("Cancel", null).show()
    }

    private fun remove(files: List<File>, toBin: Boolean) {
        Thread {
            files.forEach { if (toBin && it.path.startsWith(internal)) RecycleBin.trash(it) else it.delete() }
            Scan.invalidate()
            runOnUiThread {
                toast(if (toBin) "Moved to Recycle Bin" else "Deleted permanently")
                val gone = files.map { it.path }.toSet()
                // update the sets without rescanning the whole phone
                val rest = groups.map { s -> s.filter { it.path !in gone } }.filter { it.size > 1 }
                groups.clear(); groups.addAll(rest); detail = null; ticked.clear(); applyFilter()
            }
        }.start()
    }

    private fun autoClean() {
        if (groups.isEmpty()) return toast("Nothing to clean")
        val extras = groups.flatMap { it.drop(1) }
        val allInternal = extras.all { it.path.startsWith(internal) }
        val b = AlertDialog.Builder(this).setTitle("Clean all duplicates?")
            .setMessage("Keeps the oldest copy of every file and removes ${extras.size} extra file(s) (${U.size(extras.sumOf { it.length() })}).")
        if (allInternal) b.setPositiveButton("Recycle Bin") { _, _ -> remove(extras, true) }
        b.setNegativeButton("Delete permanently") { _, _ -> remove(extras, false) }.setNeutralButton("Cancel", null).show()
    }

    override fun onBackPressed() { if (detail != null) { detail = null; ticked.clear(); applyFilter() } else super.onBackPressed() }
}
