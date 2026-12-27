package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : BaseActivity() {
    private lateinit var content: LinearLayout
    private var receiver: BroadcastReceiver? = null
    private val handler = Handler(Looper.getMainLooper())
    private val subs = HashMap<Int, TextView>()
    private var lastExtKey: String? = null
    private var lastAccess: Boolean? = null
    private lateinit var miniBar: LinearLayout
    private lateinit var miniTitle: TextView
    private lateinit var miniPlay: Icons.IconView
    private lateinit var miniArt: ImageView
    private lateinit var miniBars: BarsView
    private var miniId: String? = null
    private var mc: MediaController? = null
    private var mcFut: ListenableFuture<MediaController>? = null
    private var headerView: View? = null
    private var heroView: View? = null
    private var entered = false

    private companion object {
        var statsAt = 0L
        var counts = LongArray(6)
        val C_IMG = 0xFFFF7043.toInt(); val C_MUSIC = 0xFFFFCA28.toInt(); val C_VIDEO = 0xFF26A69A.toInt()
        val C_DOC = 0xFF5C6BC0.toInt(); val C_DL = 0xFFEC407A.toInt(); val C_ARC = 0xFF66BB6A.toInt()
        val C_APP = 0xFF42A5F5.toInt(); val C_FILES = 0xFFFFA726.toInt(); val C_TXT = 0xFF8D6E63.toInt()
        val C_ABOUT = 0xFF26C6DA.toInt(); val C_VAULT = 0xFFFF7FB6.toInt(); val C_INFO = 0xFF29B6F6.toInt(); val C_DUP = 0xFFEF5350.toInt(); val C_BIN = 0xFF78909C.toInt(); val C_EQ = 0xFFAB47BC.toInt(); val C_SET = 0xFF90A4AE.toInt()
    }

    private fun hasAccess() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        window.statusBarColor = t.bg
        if (!t.dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(t.bg) }
        headerView = header()
        root.addView(headerView, LinearLayout.LayoutParams(-1, -2))
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 12), U.dp(context, 2), U.dp(context, 12), U.dp(context, 8)) }
        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(content)
            setOnScrollChangeListener { _, _, y, _, _ ->
                heroView?.let { h -> h.translationY = y * 0.35f; h.alpha = (1f - y / (h.height * 1.3f)).coerceIn(0.15f, 1f); val s = (1f - y / (h.height * 6f)).coerceIn(0.9f, 1f); h.scaleX = s; h.scaleY = s }
                headerView?.elevation = if (y > 6) U.dp(context, 6).toFloat() else 0f
            }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        miniBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; background = U.cardBg(context, t.surface, 14)
            setPadding(U.dp(context, 10), U.dp(context, 4), U.dp(context, 6), U.dp(context, 4))
            setOnClickListener { startActivity(Intent(this@MainActivity, MusicActivity::class.java)) }
        }
        miniTitle = U.text(this, "", 12.5f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; typeface = Fonts.face(Typeface.BOLD) }
        miniArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; background = U.round(context, (t.accent and 0xFFFFFF) or 0x33000000, 12); clipToOutline = true
        }
        miniBars = BarsView(this, t.accent)
        fun ctl(icon: String, size: Int, fn: () -> Unit): Pair<View, Icons.IconView> {
            val iv = Icons.IconView(this, icon, t.text)
            val f = FrameLayout(this).apply {
                background = U.ripple(context, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0) }, (t.accent and 0xFFFFFF) or 0x44000000)
                addView(iv, FrameLayout.LayoutParams(U.dp(context, size), U.dp(context, size), Gravity.CENTER)); setOnClickListener { fn() }; Anim.press(this, 0.86f)
            }
            return f to iv
        }
        val (playCell, playIcon) = ctl("play", 20) { mc?.let { if (it.isPlaying) it.pause() else it.play() } }
        val (nextCell, _) = ctl("next", 18) { mc?.seekToNext() }
        miniPlay = playIcon
        miniBar.addView(miniArt, LinearLayout.LayoutParams(U.dp(this, 32), U.dp(this, 32)).apply { rightMargin = U.dp(this@MainActivity, 8) })
        miniBar.addView(miniBars, LinearLayout.LayoutParams(U.dp(this, 14), U.dp(this, 12)).apply { rightMargin = U.dp(this@MainActivity, 6) })
        miniBar.addView(miniTitle, LinearLayout.LayoutParams(0, -2, 1f))
        miniBar.addView(playCell, LinearLayout.LayoutParams(U.dp(this, 36), U.dp(this, 36)))
        miniBar.addView(nextCell, LinearLayout.LayoutParams(U.dp(this, 36), U.dp(this, 36)))
        root.addView(miniBar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(U.dp(this@MainActivity, 10), U.dp(this@MainActivity, 3), U.dp(this@MainActivity, 10), U.dp(this@MainActivity, 6)) })
        AppLockService.sync(this)
        Ads.start(this)
        addBanner(root)
        setContentView(root)

        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { handler.postDelayed({ statsAt = 0; Scan.statsAt = 0; build() }, 450) }
        }
        val f1 = IntentFilter().apply {
            listOf(Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_EJECT,
                Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL).forEach { addAction(it) }
            addDataScheme("file")
        }
        val f2 = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(this, receiver, f1, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(this, receiver, f2, ContextCompat.RECEIVER_EXPORTED)
        handleExternalIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        if (mcFut != null) return
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        mcFut = f
        f.addListener({
            runCatching {
                val c = f.get(); mc = c
                c.addListener(object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) { syncMini() } })
                syncMini()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() { mcFut?.let { MediaController.releaseFuture(it) }; mcFut = null; mc = null; super.onStop() }

    private fun syncMini() {
        val c = mc ?: return
        val show = c.mediaItemCount > 0
        if (show && miniBar.visibility != View.VISIBLE) { miniBar.visibility = View.VISIBLE; Anim.rise(miniBar, 0, 40, 380) }
        else if (!show) miniBar.visibility = View.GONE
        miniTitle.text = (c.mediaMetadata.title ?: "").toString()
        miniPlay.set(if (c.isPlaying) "pause" else "play"); miniBars.active = c.isPlaying
        val id = c.currentMediaItem?.mediaId
        if (id != miniId) {
            miniId = id; miniArt.setImageBitmap(null)
            if (id != null) Thread { val bm = Art.get(id, 160); runOnUiThread { if (miniId == id) miniArt.setImageBitmap(bm) } }.start()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handleExternalIntent(intent)
    }

    private fun copyIncomingUriToCache(uri: Uri): File? = runCatching {
        var name = "shared_file"
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
        }
        val clean = name.replace(Regex("[^A-Za-z0-9._() -]"), "_")
        val dir = File(cacheDir, "incoming").apply { mkdirs() }
        val dst = FileOps.unique(dir, clean)
        contentResolver.openInputStream(uri)?.use { inp -> dst.outputStream().use { out -> inp.copyTo(out) } } ?: return null
        dst
    }.getOrNull()

    private fun handleExternalIntent(i: Intent) {
        val action = i.action ?: return
        when (action) {
            Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT -> {
                startActivityForResult(
                    Intent(this, FileListActivity::class.java)
                        .putExtra("content_pick", true)
                        .putExtra("title", "Choose a file"),
                    901
                )
            }
            Intent.ACTION_VIEW -> {
                val uri = i.data ?: return
                Thread {
                    val f = copyIncomingUriToCache(uri)
                    runOnUiThread {
                        if (f != null) Opener.open(this, f.path)
                        else toast("Could not open shared file")
                    }
                }.start()
            }
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri != null) handleSharedUris(listOf(uri))
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (!uris.isNullOrEmpty()) handleSharedUris(uris)
            }
        }
    }

    private fun handleSharedUris(uris: List<Uri>) {
        Thread {
            val files = uris.mapNotNull { copyIncomingUriToCache(it) }
            runOnUiThread {
                if (files.isEmpty()) return@runOnUiThread toast("Could not read shared files")
                val opts = mutableListOf("Save to Downloads", "Send via MWC Share")
                if (files.size == 1) opts.add("Open in Built-in Viewer")
                AlertDialog.Builder(this).setTitle("Received ${files.size} file(s)")
                    .setItems(opts.toTypedArray()) { _, w ->
                        when (w) {
                            0 -> {
                                val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
                                FileOps.transfer(this, files, dl, false) { statsAt = 0; build() }
                            }
                            1 -> startActivity(Intent(this, ShareActivity::class.java).putExtra("paths", files.map { it.path }.toTypedArray()))
                            2 -> Opener.open(this, files[0].path)
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 901) {
            setResult(res, data)
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        val extNow = externalStateKey()
        val accNow = hasAccess()
        if (lastExtKey != extNow || lastAccess != accNow || content.childCount == 0) {
            build()
        } else {
            applyStats()
            if (System.currentTimeMillis() - Scan.statsAt > 120_000L) loadStats()
        }
    }

    private fun hasExternalOrOtg(): Boolean {
        val removableMounted = runCatching { Volumes.list(this).any { it.removable && it.mounted } }.getOrDefault(false)
        val usbAttached = runCatching {
            val usb = getSystemService(Context.USB_SERVICE) as UsbManager
            usb.deviceList.isNotEmpty()
        }.getOrDefault(false)
        return removableMounted || usbAttached
    }

    private fun externalStateKey(): String {
        val vols = runCatching { Volumes.list(this).filter { it.removable && it.mounted }.joinToString(",") { "${it.name}:${it.path}" } }.getOrDefault("")
        val usb = runCatching { (getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.keys.sorted().joinToString(",") }.getOrDefault("")
        return "$vols|$usb"
    }
    override fun onDestroy() { receiver?.let { unregisterReceiver(it) }; super.onDestroy() }
    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) = build()

    // ---------- header ----------
    private fun header(): View {
        val t = Th.cur
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, 14), U.dp(context, 6), U.dp(context, 12), U.dp(context, 5))
            setBackgroundColor(t.bg)
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val title = android.text.SpannableString("Hallan Hot Manager")
            title.setSpan(android.text.style.ForegroundColorSpan(t.accent), 7, 10, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            col.addView(U.text(context, "", 18f).apply {
                text = title
                typeface = Fonts.face(Typeface.BOLD)
                letterSpacing = -0.025f
                includeFontPadding = false
            })
            col.addView(U.eyebrow(context, "Wayncypher  \u00b7  Storage, Media & Studio", t.sub).apply {
                textSize = 9f
                letterSpacing = 0.05f
                setPadding(0, U.dp(context, 1), 0, 0)
            })
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            fun round(icon: String, desc: String, fn: () -> Unit) = addView(
                U.iconButton(context, icon, desc, t.text, (t.text and 0xFFFFFF) or 0x16000000, (t.accent and 0xFFFFFF) or 0x55000000, fn),
                LinearLayout.LayoutParams(U.dp(context, 34), U.dp(context, 34)).apply { leftMargin = U.dp(context, 6) })
            round("info", "OTG Diagnostics") { otgInfo() }
            round("settings", "Settings") { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
    }

    private fun openList(cat: Int, title: String, path: String? = null) =
        startActivity(Intent(this, FileListActivity::class.java).putExtra("cat", cat).putExtra("title", title).apply { path?.let { putExtra("path", it) } })

    private fun section(title: String, action: String? = null, fn: () -> Unit = {}): View {
        val t = Th.cur
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, 2), U.fDp(context, 9, 5), U.dp(context, 2), U.fDp(context, 4, 2))
            addView(U.eyebrow(context, title, t.sub).apply { textSize = 10.5f; letterSpacing = 0.08f }, LinearLayout.LayoutParams(0, -2, 1f))
            if (action != null) addView(U.text(context, action, 11f, t.accent).apply {
                typeface = Fonts.face(Typeface.BOLD); setOnClickListener { fn() }
            })
        }
    }

    // ---------- build ----------
    private fun build() {
        content.removeAllViews(); subs.clear(); lastExtKey = externalStateKey(); lastAccess = hasAccess()
        val t = Th.cur
        if (!hasAccess()) {
            content.addView(U.text(this, "Grant all-files permission so Hallan Hot Manager can manage internal storage, external USB/OTG drives, and media libraries.", 15f))
            content.addView(U.button(this, "Grant Storage Access") {
                if (Build.VERSION.SDK_INT >= 30)
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                else requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@MainActivity, 14) })
            return
        }

        val searchBox = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
            background = U.ripple(context, U.cardBg(context, t.surface, 12), (t.accent and 0xFFFFFF) or 0x33000000)
            addView(Icons.view(context, "search", 16, t.sub), LinearLayout.LayoutParams(U.dp(context, 16), U.dp(context, 16)).apply { rightMargin = U.dp(context, 9) })
            addView(U.text(context, "Search files, folders, or documents\u2026", 12.5f, t.sub))
            setOnClickListener { startActivity(Intent(this@MainActivity, SearchActivity::class.java)) }
            Anim.press(this, 0.98f)
        }
        content.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MainActivity, 7) })

        val sd = Environment.getExternalStorageDirectory()
        val vols = Volumes.list(this)
        val primary = vols.firstOrNull { !it.removable } ?: vols.firstOrNull()
        heroView = null
        primary?.let { heroView = hero(it); content.addView(heroView) }
        vols.filter { it != primary }.forEach { content.addView(volCard(it)) }

        // Featured MWeditor Creative Studio Showcase Banner
        content.addView(studioBanner(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@MainActivity, 7) })

        // Quick Drive Actions — shown only when an OTG or external storage device is connected
        if (hasExternalOrOtg()) {
            val row = LinearLayout(this)
            fun action(icon: String, label: String, fn: () -> Unit) = row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = U.ripple(context, U.cardBg(context, t.surface, 12), (t.accent and 0xFFFFFF) or 0x33000000)
                setPadding(0, U.dp(context, 7), 0, U.dp(context, 7)); setOnClickListener { fn() }; Anim.press(this, 0.93f)
                addView(Icons.view(context, icon, 17, t.accent), LinearLayout.LayoutParams(U.dp(context, 17), U.dp(context, 17)).apply { bottomMargin = U.dp(context, 2) })
                addView(U.text(context, label, 10.5f, t.text).apply {
                    typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER; maxLines = 1
                })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(U.dp(this@MainActivity, 3), U.dp(this@MainActivity, 7), U.dp(this@MainActivity, 3), 0) })
            action("save", "Backup") { pickRemovable { backup(it) } }
            action("download", "Restore") { pickRemovable { restore(it) } }
            action("trash", "Format") { pickRemovable { erase(it) } }
            action("eject", "Eject") { pickRemovable { eject(it) } }
            content.addView(row)
        }

        // Favorites
        val favs = Favorites.all(this)
        if (favs.isNotEmpty()) {
            content.addView(section("Pinned Folders"))
            val fbox = LinearLayout(this)
            favs.forEach { p ->
                fbox.addView(TextView(this).apply {
                    text = File(p).name; textSize = 11.5f; setTextColor(t.text); typeface = Fonts.face(Typeface.BOLD)
                    setPadding(U.fDp(context, 10, 6), U.fDp(context, 6, 3), U.fDp(context, 10, 6), U.fDp(context, 6, 3))
                    background = U.ripple(context, U.cardBg(context, t.surface, U.fRaw(11, 7)), (t.accent and 0xFFFFFF) or 0x33000000)
                    setOnClickListener { openList(0, File(p).name, p) }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@MainActivity).setMessage("Remove ${File(p).name} from pinned folders?")
                            .setPositiveButton("Remove") { _, _ -> Favorites.remove(this@MainActivity, p); build() }.setNegativeButton("Cancel", null).show(); true
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@MainActivity, 8) })
            }
            content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(fbox) })
        }

        // Categories Grid (crisp vector icons, clean Title Case)
        content.addView(section("Workspace & Libraries"))
        val wdp = resources.configuration.screenWidthDp
        val cols = if (wdp < 340) 2 else if (wdp < 720) 3 else 4
        val grid = GridLayout(this).apply { columnCount = cols }
        val tiles = listOf(
            Triple("image", "Images", C_IMG) to { openList(1, "Images") },
            Triple("music", "Music", C_MUSIC) to { openList(2, "Music") },
            Triple("film", "Videos", C_VIDEO) to { openList(3, "Videos") },
            Triple("doc", "Documents", C_DOC) to { openList(4, "Documents") },
            Triple("download", "Downloads", C_DL) to { openList(0, "Downloads", File(sd, "Download").path) },
            Triple("archive", "Archives", C_ARC) to { openList(5, "Archives") },
            Triple("cloud", "Cloud Drive", 0xFF4285F4.toInt()) to { startActivity(Intent(this, CloudActivity::class.java)) },
            Triple("wand", "MWeditor", 0xFF7C4DFF.toInt()) to { startActivity(Intent(this, MwEditorActivity::class.java)) },
            Triple("wifi", "MWC Share", 0xFF00ACC1.toInt()) to { startActivity(Intent(this, ShareActivity::class.java)) },
            Triple("globe", "MWCbroWser", 0xFFE91E63.toInt()) to { startActivity(Intent(this, MwcBrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) },
            Triple("shield", "MWCvpn", 0xFF00D4FF.toInt()) to { startActivity(Intent(this, MwcVpnActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) },
            Triple("lock", "APPLock", 0xFF7E57C2.toInt()) to { startActivity(Intent(this, AppLockActivity::class.java)) },
            Triple("baby", "Baby Box", C_VAULT) to { startActivity(Intent(this, VaultActivity::class.java)) },
            Triple("box", "Applications", C_APP) to { startActivity(Intent(this, AppsActivity::class.java)) },
            Triple("wand", "APK Studio", 0xFFEF5350.toInt()) to { startActivity(Intent(this, ApkStudioActivity::class.java)) },
            Triple("folder", "All Files", C_FILES) to { openList(0, "Files", sd.path) },
            Triple("edit", "Text Editor", C_TXT) to { startActivity(Intent(this, TextEditorActivity::class.java)) },
            Triple("trash", "Recycle Bin", C_BIN) to { startActivity(Intent(this, BinActivity::class.java)) },
            Triple("eq", "Equalizer", C_EQ) to { startActivity(Intent(this, EqualizerActivity::class.java)) },
            Triple("settings", "Settings", C_SET) to { startActivity(Intent(this, SettingsActivity::class.java)) },
            Triple("user", "Developer", C_ABOUT) to { startActivity(Intent(this, AboutActivity::class.java)) },
            Triple("phone", "Device Info", C_INFO) to { startActivity(Intent(this, DeviceInfoActivity::class.java)) },
            Triple("chart", "Storage", 0xFF26A69A.toInt()) to { startActivity(Intent(this, StorageActivity::class.java)) },
            Triple("copy", "Duplicates", C_DUP) to { startActivity(Intent(this, DuplicatesActivity::class.java)) },
            Triple("download", "GitHub Builder", 0xFF607D8B.toInt()) to { startActivity(Intent(this, GithubBuildActivity::class.java)) },
            Triple("shield", "Root Explorer", 0xFFD84315.toInt()) to { startActivity(Intent(this, RootExplorerActivity::class.java)) },
            Triple("terminal", "Terminal", 0xFF263238.toInt()) to { startActivity(Intent(this, TerminalActivity::class.java)) },
            Triple("eye_off", "EXIF Cleaner", 0xFF00897B.toInt()) to { startActivity(Intent(this, ExifCleanerActivity::class.java)) },
        )
        tiles.forEachIndexed { i, (meta, fn) ->
            val (card, sub) = tile(meta.first, meta.second, meta.third, fn)
            mapOf("Images" to 1, "Music" to 2, "Videos" to 3, "Documents" to 4)[meta.second]?.let { subs[it] = sub }
            grid.addView(card, GridLayout.LayoutParams(GridLayout.spec(i / cols), GridLayout.spec(i % cols, 1f)).apply {
                width = 0; setMargins(U.dp(this@MainActivity, 3), U.dp(this@MainActivity, 3), U.dp(this@MainActivity, 3), U.dp(this@MainActivity, 3))
            })
        }
        content.addView(grid)
        loadStats()
        if (!entered) {
            entered = true
            for (i in 0 until content.childCount) {
                val v = content.getChildAt(i)
                if (v !== grid) Anim.rise(v, 60L + i * 55L)
            }
            for (i in 0 until grid.childCount) Anim.pop(grid.getChildAt(i), 260L + i * 40L)
        }
    }

    private fun studioBanner(): View {
        val studioStart = 0xFF5B3CE8.toInt()
        val studioEnd = 0xFF1D134A.toInt()
        val card = FrameLayout(this).apply {
            background = U.ripple(context, GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(studioStart, studioEnd)).apply {
                cornerRadius = U.dp(context, 16).toFloat()
            }, 0x33FFFFFF)
            clipToOutline = true
            setOnClickListener { startActivity(Intent(this@MainActivity, MwEditorActivity::class.java)) }
            Anim.press(this, 0.98f)
        }
        card.addView(ShimmerSweepView(this), FrameLayout.LayoutParams(-1, -1))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 10))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(U.eyebrow(context, "CREATIVE MEDIA SUITE", 0xFFD8CCFF.toInt()).apply { textSize = 9f })
        textCol.addView(U.text(context, "MWeditor Studio", 14.5f, Color.WHITE).apply {
            typeface = Fonts.face(Typeface.BOLD); letterSpacing = -0.02f; setPadding(0, U.dp(context, 1), 0, 0)
        })
        textCol.addView(U.text(context, "Video Editor, Pro Photo Retouch, Collage & PDF Scan", 11f, 0xCCEDE9FE.toInt()).apply {
            setPadding(0, U.dp(context, 1), 0, 0)
        })
        top.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
        val wandTile = U.iconTile(context, "wand", 0xFF7C4DFF.toInt(), 32, 10)
        Anim.floatY(wandTile, 2.5f, 2400)
        top.addView(wandTile, LinearLayout.LayoutParams(U.dp(context, 32), U.dp(context, 32)).apply {
            leftMargin = U.dp(this@MainActivity, 8)
        })
        body.addView(top)

        val pills = LinearLayout(this).apply { setPadding(0, U.dp(context, 7), 0, 0) }
        fun quickPill(icon: String, text: String) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = U.dp(context, 9).toFloat(); setColor(0x28FFFFFF) }
            setPadding(U.dp(context, 8), U.dp(context, 4), U.dp(context, 8), U.dp(context, 4))
            addView(Icons.view(context, icon, 11, Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 11), U.dp(context, 11)).apply { rightMargin = U.dp(context, 4) })
            addView(U.text(context, text, 10.5f, Color.WHITE).apply { typeface = Fonts.face(Typeface.BOLD) })
            setOnClickListener { startActivity(Intent(this@MainActivity, MwEditorActivity::class.java)) }
        }
        pills.addView(quickPill("film", "Video Studio"), LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@MainActivity, 6) })
        pills.addView(quickPill("image", "Photo Studio"), LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@MainActivity, 6) })
        pills.addView(quickPill("sliders", "Batch & PDF"), LinearLayout.LayoutParams(-2, -2))
        body.addView(pills)
        card.addView(body, FrameLayout.LayoutParams(-1, -2))
        return card
    }

    private fun tile(icon: String, label: String, color: Int, fn: () -> Unit): Pair<View, TextView> {
        val t = Th.cur
        val padDp = U.fRaw(7, 4)
        val iconDp = U.fRaw(28, 18)
        val radiusDp = U.fRaw(8, 5)
        val sub = U.text(this, " ", 9.5f, t.sub).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        val card = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = U.ripple(context, U.cardBg(context, t.surface, U.fRaw(12, 8)), (color and 0xFFFFFF) or 0x44000000)
            setPadding(U.dp(context, padDp), U.dp(context, padDp), U.dp(context, padDp), U.dp(context, padDp)); setOnClickListener { fn() }; Anim.press(this, 0.95f)
            if (label == "MWCvpn") {
                val mwcIcon = ImageView(context).apply {
                    setImageResource(R.drawable.mwcvpn_bg)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply {
                        cornerRadius = U.dp(context, radiusDp).toFloat()
                        setColor(Color.parseColor("#060913"))
                    }
                    clipToOutline = true
                    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                }
                addView(mwcIcon, LinearLayout.LayoutParams(U.dp(context, iconDp), U.dp(context, iconDp)).apply { rightMargin = U.dp(context, padDp) })
            } else {
                addView(U.iconTile(context, icon, color, iconDp, radiusDp), LinearLayout.LayoutParams(U.dp(context, iconDp), U.dp(context, iconDp)).apply { rightMargin = U.dp(context, padDp) })
            }
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(U.text(context, label, 11.5f).apply { typeface = Fonts.face(Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            col.addView(sub)
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return card to sub
    }

    private fun hero(v: Vol): View {
        val t = Th.cur
        val st = runCatching { StatFs(v.path) }.getOrNull()
        val total = st?.totalBytes ?: 0L; val free = st?.availableBytes ?: 0L; val used = total - free
        val dark = ColorUtils.blendARGB(t.accent, Color.BLACK, 0.45f)
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(context, 14), U.fDp(context, 10, 6), U.dp(context, 14), U.fDp(context, 10, 6))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(t.accent, dark)).apply { cornerRadius = U.dp(context, 16).toFloat() }
            setOnClickListener { openList(0, v.name, v.path) }; Anim.press(this, 0.98f)
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(U.eyebrow(context, v.name, 0xDDFFFFFF.toInt()).apply { textSize = 9.5f })
            col.addView(U.text(context, U.size(used), 19.5f, Color.WHITE).apply {
                typeface = Fonts.face(Typeface.BOLD); letterSpacing = -0.025f; setPadding(0, U.dp(context, 1), 0, 0)
                if (!entered) Anim.countUp(this, used, 900) { U.size(it) }
            })
            col.addView(U.text(context, "Used of ${U.size(total)}  \u00b7  ${U.size(free)} Available", 11f, 0xDDFFFFFF.toInt()).apply {
                setPadding(0, U.dp(context, 2), 0, 0)
            })
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            addView(RingView(context).apply {
                val target = if (total > 0) used.toFloat() / total else 0f
                if (entered) pct = target else animateTo(target)
            }, LinearLayout.LayoutParams(U.dp(context, 54), U.dp(context, 54)))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
    }

    private fun volCard(v: Vol): View {
        val t = Th.cur
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = U.cardBg(context, t.surface, 13)
            setPadding(U.dp(context, 12), U.dp(context, 9), U.dp(context, 12), U.dp(context, 9))
        }
        card.addView(U.text(this, v.name, 13.5f).apply { typeface = Fonts.face(Typeface.BOLD) })
        card.addView(U.text(this, "External / USB OTG" + if (!v.mounted) " \u00b7 Unmounted" else "", 11f, t.sub))
        val st = runCatching { StatFs(v.path) }.getOrNull()
        if (st != null && v.mounted && st.totalBytes > 0) {
            val used = st.totalBytes - st.availableBytes
            card.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000; progress = (used * 1000 / st.totalBytes).toInt(); progressTintList = ColorStateList.valueOf(t.accent)
            })
            card.addView(U.text(this, "${U.size(used)} / ${U.size(st.totalBytes)}", 12f, t.sub))
        }
        val direct = Volumes.readable(v)
        if (v.removable && v.mounted && !direct) card.addView(U.text(this, "Tap to authorize drive access", 12f, t.accent).apply { setPadding(0, U.dp(context, 4), 0, 0) })
        card.setOnClickListener {
            when {
                !v.mounted -> toast("Drive is not mounted")
                direct || !v.removable -> openList(0, v.name, v.path)
                else -> openDrive(v)
            }
        }
        card.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@MainActivity, 6) }
        return card
    }

    // ---------- stats ----------
    private fun loadStats() {
        val root = Environment.getExternalStorageDirectory().path
        // Instantly display pre-warmed counts populated by SplashActivity
        if (Scan.statsAt > 0L) {
            counts = Scan.statsCounts
            statsAt = Scan.statsAt
            applyStats()
        }
        if (System.currentTimeMillis() - statsAt < 120_000L && Scan.statsAt > 0L) {
            Scan.warm(root)
            return
        }
        Thread {
            counts = Scan.loadStats(root, force = false)
            statsAt = Scan.statsAt
            runOnUiThread { applyStats() }
            Scan.warm(root)
        }.start()
    }

    private fun applyStats() {
        val names = mapOf(1 to "Photos", 2 to "Tracks", 3 to "Videos", 4 to "Files", 5 to "Archives")
        subs[1]?.text = fmt(counts[1], names[1]!!); subs[2]?.text = fmt(counts[2], names[2]!!)
        subs[3]?.text = fmt(counts[3], names[3]!!); subs[4]?.text = fmt(counts[4], names[4]!!)
    }

    private fun fmt(n: Long, what: String) = String.format(Locale.US, "%,d %s", n, what)

    // ---------- drives ----------
    private fun openDrive(v: Vol) = startActivity(Intent(this, SafBrowserActivity::class.java).putExtra("name", v.name).putExtra("uuid", v.uuid))

    private fun pickRemovable(action: (Vol) -> Unit) {
        val all = Volumes.list(this).filter { it.removable && it.mounted }
        val r = all.filter { Volumes.readable(it) }
        if (r.isEmpty() && all.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("${all[0].name} Connected")
                .setMessage("System Storage Access Framework restricts direct volume formatting or backup on this drive. Open the Drive Browser to transfer files.")
                .setPositiveButton("Open Browser") { _, _ -> openDrive(all[0]) }.setNegativeButton("Cancel", null).show()
            return
        }
        when {
            r.isEmpty() -> AlertDialog.Builder(this).setTitle("No USB / OTG Volume Detected")
                .setMessage("Connect a FAT32 or exFAT USB drive via an OTG adapter to manage external storage.")
                .setPositiveButton("Dismiss", null).show()
            r.size == 1 -> action(r[0])
            else -> AlertDialog.Builder(this).setTitle("Select External Volume")
                .setItems(r.map { it.name }.toTypedArray()) { _, i -> action(r[i]) }.show()
        }
    }

    private fun backup(v: Vol) {
        val sd = Environment.getExternalStorageDirectory()
        val dirs = (sd.listFiles() ?: emptyArray()).filter { it.isDirectory && !it.name.startsWith(".") && it.name != "Android" }.sortedBy { it.name.lowercase() }
        if (dirs.isEmpty()) return toast("No directories available to back up")
        val checked = BooleanArray(dirs.size) { dirs[it].name in setOf("DCIM", "Pictures", "Documents", "Download") }
        AlertDialog.Builder(this).setTitle("Backup to ${v.name}")
            .setMultiChoiceItems(dirs.map { it.name }.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Start Backup") { _, _ ->
                val sel = dirs.filterIndexed { i, _ -> checked[i] }
                if (sel.isEmpty()) return@setPositiveButton
                val dest = File(v.path, "HallanBackup/" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())).apply { mkdirs() }
                FileOps.transfer(this, sel, dest, false) { toast("Backup completed") }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun restore(v: Vol) {
        val backups = (File(v.path, "HallanBackup").listFiles() ?: emptyArray()).filter { it.isDirectory }.sortedByDescending { it.name }
        if (backups.isEmpty()) return toast("No backups found on ${v.name}")
        AlertDialog.Builder(this).setTitle("Restore Backup").setItems(backups.map { it.name }.toTypedArray()) { _, i ->
            val items = backups[i].listFiles()?.toList().orEmpty()
            if (items.isEmpty()) toast("Selected backup archive is empty")
            else FileOps.transfer(this, items, Environment.getExternalStorageDirectory(), false) { toast("Restore completed") }
        }.show()
    }

    private fun erase(v: Vol) {
        val et = EditText(this).apply { hint = "Type ERASE to confirm" }
        AlertDialog.Builder(this).setTitle("Format ${v.name}")
            .setMessage("All directories and files on this removable volume will be permanently erased. This action cannot be undone.")
            .setView(et)
            .setPositiveButton("Format Volume") { _, _ ->
                if (et.text.toString().trim() != "ERASE") return@setPositiveButton toast("Confirmation text did not match")
                Thread {
                    File(v.path).listFiles()?.forEach { it.deleteRecursively() }
                    runOnUiThread { toast("Volume formatted"); statsAt = 0; build() }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun eject(v: Vol) {
        AlertDialog.Builder(this).setTitle("Safely Eject ${v.name}")
            .setMessage("Open Android Storage settings and tap the Eject control beside ${v.name} before disconnecting.")
            .setPositiveButton("Open Settings") { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }
                    .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun otgInfo() {
        val usb = getSystemService(Context.USB_SERVICE) as UsbManager
        val host = packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val devs = usb.deviceList.values.joinToString("\n") {
            "\u2022 " + (runCatching { it.productName }.getOrNull() ?: it.deviceName) + String.format(" (%04x:%04x)", it.vendorId, it.productId)
        }
        val removable = Volumes.list(this).filter { it.removable }
        AlertDialog.Builder(this).setTitle("OTG Hardware Diagnostics")
            .setMessage("USB Host Support: ${if (host) "Supported" else "Unavailable"}\n\n" +
                "Connected USB Devices:\n" + (if (devs.isEmpty()) "\u2022 None detected" else devs) + "\n\n" +
                "External Volumes:\n" + (if (removable.isEmpty()) "\u2022 None mounted" else removable.joinToString("\n") { "\u2022 ${it.name} (${if (it.mounted) "Mounted" else "Unmounted"} \u00b7 ${if (File(it.path).canRead()) "Readable" else "Restricted"})" }))
            .setPositiveButton("Close", null).show()
    }
}
