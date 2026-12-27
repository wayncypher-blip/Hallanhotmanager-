package com.hallan.hotmanager

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.net.http.SslError
import android.os.Message
import android.text.InputType
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MWCbroWser — Private multi-tab browser with Dark / Red / Pink themes, ad/tracker blocking,
 * smart paste-link detection, and a resumable download manager supporting all file types
 * (apk, mp3, mp4, bin, exe, zip, pdf, iso, html, etc.) with live %, Pause, Resume, and Stop.
 */
class MwcBrowserActivity : Activity() {

    private data class BrowserTheme(
        val key: String,
        val label: String,
        val bg: Int,
        val surface: Int,
        val card: Int,
        val text: Int,
        val sub: Int,
        val accent: Int,
        val accentSoft: Int
    )

    private val THEMES = listOf(
        BrowserTheme(
            "dark", "Dark",
            Color.parseColor("#0D0E12"), Color.parseColor("#161821"), Color.parseColor("#202330"),
            Color.parseColor("#F1F5F9"), Color.parseColor("#94A3B8"),
            Color.parseColor("#38BDF8"), Color.parseColor("#1E3A4C")
        ),
        BrowserTheme(
            "red", "Red",
            Color.parseColor("#140709"), Color.parseColor("#230D11"), Color.parseColor("#33141A"),
            Color.parseColor("#FFF1F2"), Color.parseColor("#FDA4AF"),
            Color.parseColor("#EF4444"), Color.parseColor("#4C151B")
        ),
        BrowserTheme(
            "pink", "Pink",
            Color.parseColor("#160A13"), Color.parseColor("#261120"), Color.parseColor("#37182E"),
            Color.parseColor("#FDF2F8"), Color.parseColor("#F9A8D4"),
            Color.parseColor("#EC4899"), Color.parseColor("#4A193A")
        )
    )

    private val SEARCH_ENGINES = listOf(
        "DuckDuckGo" to "https://duckduckgo.com/?q=",
        "Brave Search" to "https://search.brave.com/search?q=",
        "Google" to "https://www.google.com/search?q=",
        "Bing" to "https://www.bing.com/search?q="
    )

    private val AD_HOSTS = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "googletagmanager.com", "google-analytics.com", "pagead2.googlesyndication.com",
        "connect.facebook.net", "pixel.facebook.com", "ads.yahoo.com", "taboola.com", "outbrain.com",
        "popads.net", "propellerads.com", "exoclick.com", "juicyads.com", "adsterra.com"
    )

    private enum class MediaKind(val label: String, val icon: String, val badgeColor: Int) {
        VIDEO("Video", "film", Color.parseColor("#8B5CF6")),
        AUDIO("Audio", "music", Color.parseColor("#10B981")),
        IMAGE("Image", "image", Color.parseColor("#F59E0B"))
    }

    private data class DetectedMedia(
        val url: String,
        val kind: MediaKind,
        val title: String,
        val ext: String,
        val mimeType: String = "",
        val sizeHint: String = "",
        val referer: String = "",
        val discoveredAt: Long = System.currentTimeMillis()
    )

    private class TabSession(
        val id: Long,
        var webView: WebView? = null,
        var url: String = "",
        var title: String = "New Private Tab",
        var lastPageKey: String = "",
        val detectedMedia: LinkedHashMap<String, DetectedMedia> = linkedMapOf()
    )

    private lateinit var root: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var urlEt: EditText
    private lateinit var progressTrack: FrameLayout
    private lateinit var progressFill: View
    private lateinit var webHost: FrameLayout
    private lateinit var clipBanner: LinearLayout
    private lateinit var clipBannerText: TextView
    private lateinit var bottomBar: LinearLayout
    private lateinit var tabCountBadge: TextView
    private lateinit var dlBadge: TextView
    private lateinit var mediaFab: LinearLayout
    private lateinit var mediaFabText: TextView
    private lateinit var dlOverlay: FrameLayout
    private lateinit var dlListBox: LinearLayout
    private lateinit var homeView: ScrollView
    private val mediaFabDirty = AtomicBoolean(false)
    private var mediaDialogRef: AlertDialog? = null

    private val ui = Handler(Looper.getMainLooper())
    private val tabs = mutableListOf<TabSession>()
    private var activeTabIdx = 0
    private var tabIdSeq = 1L
    private var dlPanelOpen = false
    private var pendingClipUrl: String? = null
    private var desktopMode = false
    private var blockAds = false
    private var jsEnabled = true
    private var autoWipeOnExit = false
    private var incognitoMode = false
    private var searchIdx = 0
    private var fileUploadCb: ValueCallback<Array<Uri>>? = null
    private var customVideoView: View? = null
    private var customVideoCb: WebChromeClient.CustomViewCallback? = null
    private val REQ_FILE_CHOOSER = 771
    private val MOBILE_CHROME_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"
    private val DESKTOP_CHROME_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private var themeKey = "dark"
    private lateinit var bt: BrowserTheme

    private val dlListener: () -> Unit = {
        updateDlBadge()
        if (dlPanelOpen) renderDownloadsList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashHandler.install(this)
        super.onCreate(savedInstanceState)
        loadPrefs()
        bt = resolveTheme(themeKey)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        MwcDownloadEngine.ensureLoaded(this)
        MwcDownloadEngine.addListener(dlListener)

        buildUi()
        addNewTab(initialUrl = intent?.getStringExtra("url").orEmpty())
        checkClipboardPrompt()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val u = intent?.getStringExtra("url").orEmpty().trim()
        if (u.isNotEmpty()) {
            addNewTab(initialUrl = u)
        }
        updateMediaFab()
    }

    private fun loadPrefs() {
        val p = U.prefs(this)
        themeKey = p.getString("mwcb_theme", "dark") ?: "dark"
        blockAds = p.getBoolean("mwcb_adblock", false)
        jsEnabled = p.getBoolean("mwcb_js", true)
        autoWipeOnExit = p.getBoolean("mwcb_autowipe", false)
        incognitoMode = p.getBoolean("mwcb_incognito", false)
        desktopMode = p.getBoolean("mwcb_desktop", false)
        searchIdx = p.getInt("mwcb_search", 0).coerceIn(0, SEARCH_ENGINES.lastIndex)
    }

    private fun savePrefs() {
        U.prefs(this).edit()
            .putString("mwcb_theme", themeKey)
            .putBoolean("mwcb_adblock", blockAds)
            .putBoolean("mwcb_js", jsEnabled)
            .putBoolean("mwcb_autowipe", autoWipeOnExit)
            .putBoolean("mwcb_incognito", incognitoMode)
            .putBoolean("mwcb_desktop", desktopMode)
            .putInt("mwcb_search", searchIdx)
            .apply()
    }

    private fun resolveTheme(k: String) = THEMES.firstOrNull { it.key == k } ?: THEMES[0]

    private fun dp(v: Int) = U.dp(this, v)

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int = 0, strokePx: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bt.bg)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { target, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            target.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Top Bar: Back, Private URL/Search Bar, Paste button, Download URL button
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bt.surface)
            setPadding(dp(8), dp(8), dp(8), dp(6))
        }

        val closeBtn = FrameLayout(this).apply {
            contentDescription = "Close MWCbroWser"
            addView(Icons.IconView(context, "back", bt.text), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            setOnClickListener { finish() }
        }
        topBar.addView(closeBtn, LinearLayout.LayoutParams(dp(32), dp(38)))

        val hallanBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Hallan Hot Manager Home"
            background = roundedBg(bt.card, 12, bt.accentSoft, 1)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            addView(Icons.IconView(context, "home", bt.accent), LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(4) })
            addView(TextView(context).apply {
                text = "Hallan"
                textSize = 10.5f
                setTextColor(bt.text)
                typeface = Fonts.face(Typeface.BOLD)
                maxLines = 1
            })
            setOnClickListener { openHallanHome() }
        }
        topBar.addView(hallanBtn, LinearLayout.LayoutParams(-2, dp(32)).apply { leftMargin = dp(2); rightMargin = dp(2) })

        val urlWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(bt.card, 20, bt.accentSoft, 1)
            setPadding(dp(10), 0, dp(6), 0)
        }
        urlWrap.addView(Icons.IconView(this, "lock", bt.accent), LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(6) })

        urlEt = EditText(this).apply {
            hint = "Search or paste link to download…"
            setHintTextColor(bt.sub)
            setTextColor(bt.text)
            textSize = 13f
            setSingleLine(true)
            background = null
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(0, dp(8), dp(4), dp(8))
            setOnEditorActionListener { _, actionId, ev ->
                if (actionId == EditorInfo.IME_ACTION_GO || (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    submitAddress(text.toString())
                    true
                } else false
            }
        }
        urlWrap.addView(urlEt, LinearLayout.LayoutParams(0, -2, 1f))

        val pasteBtn = FrameLayout(this).apply {
            contentDescription = "Paste link"
            addView(Icons.IconView(context, "paste", bt.accent), FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER))
            setOnClickListener { handlePasteClick() }
        }
        urlWrap.addView(pasteBtn, LinearLayout.LayoutParams(dp(32), dp(34)))

        val goBtn = FrameLayout(this).apply {
            contentDescription = "Go or download"
            addView(Icons.IconView(context, "refresh", bt.sub), FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER))
            setOnClickListener {
                val cur = tabs.getOrNull(activeTabIdx)
                val typed = urlEt.text.toString().trim()
                if (typed.isNotEmpty() && typed != cur?.url) submitAddress(typed)
                else cur?.webView?.reload()
            }
        }
        urlWrap.addView(goBtn, LinearLayout.LayoutParams(dp(30), dp(34)))
        topBar.addView(urlWrap, LinearLayout.LayoutParams(0, dp(40), 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })

        val menuBtn = FrameLayout(this).apply {
            contentDescription = "Browser menu"
            addView(Icons.IconView(context, "more", bt.text), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            setOnClickListener { showMenu() }
        }
        topBar.addView(menuBtn, LinearLayout.LayoutParams(dp(34), dp(38)))
        root.addView(topBar)

        // Page loading progress bar
        progressTrack = FrameLayout(this).apply {
            setBackgroundColor(bt.surface)
            visibility = View.INVISIBLE
        }
        progressFill = View(this).apply { setBackgroundColor(bt.accent) }
        progressTrack.addView(progressFill, FrameLayout.LayoutParams(0, -1))
        root.addView(progressTrack, LinearLayout.LayoutParams(-1, dp(3)))

        // Smart clipboard link banner (shown automatically when a URL is copied)
        clipBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(bt.accentSoft, 10)
            setPadding(dp(12), dp(8), dp(8), dp(8))
            visibility = View.GONE
        }
        clipBannerText = TextView(this).apply {
            setTextColor(bt.text)
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        clipBanner.addView(clipBannerText, LinearLayout.LayoutParams(0, -2, 1f))
        val clipDlBtn = TextView(this).apply {
            text = "Download"
            textSize = 11f
            setTextColor(Color.WHITE)
            typeface = Fonts.face(Typeface.BOLD)
            background = roundedBg(bt.accent, 8)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                val u = pendingClipUrl ?: return@setOnClickListener
                clipBanner.visibility = View.GONE
                confirmOrStartDownload(u, null, null)
            }
        }
        clipBanner.addView(clipDlBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
        val clipOpenBtn = TextView(this).apply {
            text = "Open"
            textSize = 11f
            setTextColor(bt.text)
            typeface = Fonts.face(Typeface.BOLD)
            background = roundedBg(bt.card, 8)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                val u = pendingClipUrl ?: return@setOnClickListener
                clipBanner.visibility = View.GONE
                loadInActiveTab(u)
            }
        }
        clipBanner.addView(clipOpenBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(5) })
        val clipX = TextView(this).apply {
            text = "✕"
            textSize = 12f
            setTextColor(bt.sub)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener { clipBanner.visibility = View.GONE }
        }
        clipBanner.addView(clipX)
        root.addView(clipBanner, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), dp(4), dp(8), dp(4)) })

        // Content area (Home / WebView / Downloads Overlay)
        val stage = FrameLayout(this)
        webHost = FrameLayout(this)
        homeView = buildPrivateHome()
        stage.addView(webHost, FrameLayout.LayoutParams(-1, -1))
        stage.addView(homeView, FrameLayout.LayoutParams(-1, -1))

        mediaFab = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = dp(8).toFloat()
            background = roundedBg(bt.accent, 22)
            setPadding(dp(13), dp(10), dp(14), dp(10))
            visibility = View.GONE
            addView(Icons.IconView(context, "download", Color.WHITE), LinearLayout.LayoutParams(dp(17), dp(17)).apply { rightMargin = dp(7) })
            mediaFabText = TextView(context).apply {
                text = "Scan Media"
                textSize = 12f
                setTextColor(Color.WHITE)
                typeface = Fonts.face(Typeface.BOLD)
                maxLines = 1
            }
            addView(mediaFabText)
            setOnClickListener { scanActivePageMedia(openSheetAfter = true) }
        }
        stage.addView(
            mediaFab,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = dp(14)
                rightMargin = dp(14)
            }
        )

        dlOverlay = buildDownloadsOverlay()
        dlOverlay.visibility = View.GONE
        stage.addView(dlOverlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom Navigation Bar
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bt.surface)
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        fun navIcon(icon: String, desc: String, fn: () -> Unit): View = FrameLayout(this).apply {
            contentDescription = desc
            addView(Icons.IconView(context, icon, bt.text), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            setOnClickListener { fn() }
        }
        bottomBar.addView(navIcon("back", "Back") {
            val wv = tabs.getOrNull(activeTabIdx)?.webView
            if (dlPanelOpen) toggleDownloads(false)
            else if (wv != null && wv.canGoBack()) wv.goBack()
            else showHome(true)
        }, LinearLayout.LayoutParams(0, dp(42), 1f))

        bottomBar.addView(navIcon("next", "Forward") {
            tabs.getOrNull(activeTabIdx)?.webView?.let { if (it.canGoForward()) it.goForward() }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))

        bottomBar.addView(navIcon("home", "Private Home") {
            toggleDownloads(false)
            showHome(true)
        }, LinearLayout.LayoutParams(0, dp(42), 1f))

        // Downloads button with live badge
        val dlBtn = FrameLayout(this).apply {
            contentDescription = "Downloads"
            addView(Icons.IconView(context, "download", bt.accent), FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER))
            dlBadge = TextView(context).apply {
                textSize = 9.5f; setTextColor(Color.WHITE); typeface = Fonts.face(Typeface.BOLD)
                gravity = Gravity.CENTER
                background = roundedBg(bt.accent, 10)
                visibility = View.GONE
            }
            addView(dlBadge, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END).apply { topMargin = dp(3); rightMargin = dp(8) })
            setOnClickListener { toggleDownloads(!dlPanelOpen) }
        }
        bottomBar.addView(dlBtn, LinearLayout.LayoutParams(0, dp(42), 1f))

        // Tabs button
        val tabsBtn = FrameLayout(this).apply {
            contentDescription = "Tabs"
            tabCountBadge = TextView(context).apply {
                text = "1"; textSize = 11.5f; setTextColor(bt.text); typeface = Fonts.face(Typeface.BOLD)
                gravity = Gravity.CENTER
                background = roundedBg(Color.TRANSPARENT, 6, bt.text, 2)
            }
            addView(tabCountBadge, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            setOnClickListener { showTabsDialog() }
        }
        bottomBar.addView(tabsBtn, LinearLayout.LayoutParams(0, dp(42), 1f))

        bottomBar.addView(navIcon("settings", "Settings & Themes") { showSettingsDialog() }, LinearLayout.LayoutParams(0, dp(42), 1f))

        root.addView(bottomBar)
        setContentView(root)
        updateDlBadge()
        updateMediaFab()
    }

    private fun buildPrivateHome(): ScrollView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(24))
        }
        // Hero Private Header
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBg(bt.surface, 18, bt.accentSoft, 1)
            setPadding(dp(20), dp(22), dp(20), dp(20))
            addView(FrameLayout(context).apply {
                background = roundedBg(bt.accent, 18)
                addView(Icons.IconView(context, "globe", Color.WHITE), FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(58), dp(58)).apply { bottomMargin = dp(10) })
            addView(TextView(context).apply {
                text = "MWCbroWser"
                textSize = 22f; setTextColor(bt.text); typeface = Fonts.face(Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "${if (incognitoMode) "Incognito Mode · History paused" else "All Websites · Accounts & History Saved"}\nUniversal downloader: APK · MP3 · MP4 · BIN · EXE · ZIP · PDF · ISO"
                textSize = 11.5f; setTextColor(bt.sub); gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(14))
            })
            val pasteDlBtn = TextView(context).apply {
                text = "Paste Link & Download File"
                textSize = 13f; setTextColor(Color.WHITE); typeface = Fonts.face(Typeface.BOLD)
                gravity = Gravity.CENTER
                background = roundedBg(bt.accent, 12)
                setPadding(dp(18), dp(12), dp(18), dp(12))
                setOnClickListener { openPasteDownloadDialog() }
            }
            addView(pasteDlBtn, LinearLayout.LayoutParams(-1, -2))
        }
        col.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        // Theme quick switch pills right on Private Home
        val tRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        THEMES.forEach { th ->
            val on = th.key == bt.key
            val chip = TextView(this).apply {
                text = th.label
                textSize = 12f
                setTextColor(if (on) Color.WHITE else bt.text)
                typeface = Fonts.face(Typeface.BOLD)
                gravity = Gravity.CENTER
                background = roundedBg(if (on) th.accent else bt.surface, 12, th.accent, 1)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { switchTheme(th.key) }
            }
            tRow.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (th != THEMES.last()) rightMargin = dp(8)
            })
        }
        col.addView(tRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // Bookmarks & Quick Shortcuts
        val bms = loadBookmarks()
        col.addView(TextView(this).apply {
            text = "QUICK ACCESS & BOOKMARKS"
            textSize = 10.5f; setTextColor(bt.accent); typeface = Fonts.face(Typeface.BOLD)
            setPadding(dp(2), 0, 0, dp(8))
        })
        bms.forEach { (title, url) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(bt.surface, 12)
                setPadding(dp(12), dp(11), dp(12), dp(11))
                addView(Icons.IconView(context, "star_on", bt.accent), LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(10) })
                val tx = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                tx.addView(TextView(context).apply { text = title; textSize = 13f; setTextColor(bt.text); typeface = Fonts.face(Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                tx.addView(TextView(context).apply { text = url; textSize = 10.5f; setTextColor(bt.sub); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { loadInActiveTab(url) }
            }
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }

        // Quick action row
        val qaRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun qaBtn(label: String, fn: () -> Unit) = TextView(this).apply {
            text = label; textSize = 11.5f; setTextColor(bt.text); typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER; background = roundedBg(bt.card, 11)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { fn() }
        }
        qaRow.addView(qaBtn("Downloads Folder") {
            startActivity(Intent(this, FileListActivity::class.java)
                .putExtra("path", MwcDownloadEngine.downloadDir(this).path)
                .putExtra("title", "MWCbroWser Downloads"))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        qaRow.addView(qaBtn("History") { showHistoryDialog() }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
        qaRow.addView(qaBtn("Accounts") { showAccountsDialog() }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4) })
        col.addView(qaRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val hallanHomeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundedBg(bt.surface, 12, bt.accentSoft, 1)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(Icons.IconView(context, "home", bt.accent), LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(8) })
            addView(TextView(context).apply {
                text = "Return to Hallan Home (Keep Running)"
                textSize = 12.5f
                setTextColor(bt.accent)
                typeface = Fonts.face(Typeface.BOLD)
            })
            setOnClickListener { openHallanHome() }
        }
        col.addView(hallanHomeRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        return ScrollView(this).apply { addView(col) }
    }

    private fun buildDownloadsOverlay(): FrameLayout {
        val wrap = FrameLayout(this).apply { setBackgroundColor(bt.bg) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bt.surface)
            setPadding(dp(14), dp(12), dp(10), dp(12))
            addView(TextView(context).apply {
                text = "Downloads"
                textSize = 17f; setTextColor(bt.text); typeface = Fonts.face(Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(context).apply {
                text = "+ Paste URL"
                textSize = 11.5f; setTextColor(Color.WHITE); typeface = Fonts.face(Typeface.BOLD)
                background = roundedBg(bt.accent, 9)
                setPadding(dp(11), dp(7), dp(11), dp(7))
                setOnClickListener { openPasteDownloadDialog() }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
            addView(TextView(context).apply {
                text = "Clear"
                textSize = 11.5f; setTextColor(bt.sub); typeface = Fonts.face(Typeface.BOLD)
                setPadding(dp(8), dp(7), dp(8), dp(7))
                setOnClickListener { MwcDownloadEngine.clearFinished(this@MwcBrowserActivity) }
            })
            addView(Icons.IconView(context, "close", bt.text).apply {
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { toggleDownloads(false) }
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        }
        col.addView(hdr)

        col.addView(TextView(this).apply {
            text = "Saved to: Download/MWCbroWser/"
            textSize = 10.5f; setTextColor(bt.sub)
            setPadding(dp(14), dp(8), dp(14), dp(4))
        })

        dlListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(24))
        }
        col.addView(ScrollView(this).apply { addView(dlListBox) }, LinearLayout.LayoutParams(-1, 0, 1f))
        wrap.addView(col, FrameLayout.LayoutParams(-1, -1))
        return wrap
    }

    private fun toggleDownloads(open: Boolean) {
        dlPanelOpen = open
        dlOverlay.visibility = if (open) View.VISIBLE else View.GONE
        if (open) renderDownloadsList()
        updateMediaFab()
    }

    private fun updateDlBadge() {
        val active = MwcDownloadEngine.activeCount()
        if (active > 0) {
            dlBadge.text = if (active > 9) "9+" else active.toString()
            dlBadge.visibility = View.VISIBLE
        } else {
            dlBadge.visibility = View.GONE
        }
    }

    private fun renderDownloadsList() {
        dlListBox.removeAllViews()
        val tasks = MwcDownloadEngine.allTasks(this)
        if (tasks.isEmpty()) {
            dlListBox.addView(TextView(this).apply {
                text = "No downloads yet.\nTap '+ Paste URL' or click any APK / MP3 / MP4 / BIN / EXE / ZIP / PDF link on the web."
                textSize = 13f; setTextColor(bt.sub); gravity = Gravity.CENTER
                setPadding(dp(20), dp(48), dp(20), dp(20))
            })
            return
        }

        tasks.forEach { t ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(bt.surface, 14, bt.accentSoft, 1)
                setPadding(dp(12), dp(11), dp(12), dp(10))
            }

            // Filename + Percentage
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(TextView(this).apply {
                text = t.fileName
                textSize = 13f; setTextColor(bt.text); typeface = Fonts.face(Typeface.BOLD)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            }, LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(TextView(this).apply {
                text = when (t.status) {
                    MwcDownloadEngine.Status.COMPLETED -> "100%"
                    MwcDownloadEngine.Status.STOPPED -> "Stopped"
                    MwcDownloadEngine.Status.FAILED -> "Failed"
                    else -> "${t.percent}%"
                }
                textSize = 13f; typeface = Fonts.face(Typeface.BOLD)
                setTextColor(when (t.status) {
                    MwcDownloadEngine.Status.COMPLETED -> Color.parseColor("#22C55E")
                    MwcDownloadEngine.Status.FAILED, MwcDownloadEngine.Status.STOPPED -> Color.parseColor("#F87171")
                    else -> bt.accent
                })
                setPadding(dp(8), 0, 0, 0)
            })
            card.addView(top)

            // Progress bar
            val track = FrameLayout(this).apply {
                background = roundedBg(bt.card, 4)
            }
            val fillColor = when (t.status) {
                MwcDownloadEngine.Status.COMPLETED -> Color.parseColor("#22C55E")
                MwcDownloadEngine.Status.PAUSED -> Color.parseColor("#F59E0B")
                MwcDownloadEngine.Status.FAILED, MwcDownloadEngine.Status.STOPPED -> Color.parseColor("#EF4444")
                else -> bt.accent
            }
            val fill = View(this).apply { background = roundedBg(fillColor, 4) }
            track.addView(fill, FrameLayout.LayoutParams(0, -1))
            card.addView(track, LinearLayout.LayoutParams(-1, dp(7)).apply { topMargin = dp(8); bottomMargin = dp(6) })
            track.post {
                val w = track.width
                if (w > 0) {
                    val pct = if (t.status == MwcDownloadEngine.Status.COMPLETED) 100 else t.percent
                    fill.layoutParams = fill.layoutParams.apply { width = (w * pct / 100f).toInt().coerceAtLeast(if (pct > 0) dp(6) else 0) }
                }
            }

            // Size / Speed / Status text
            val info = buildString {
                append(U.size(t.downloadedBytes))
                if (t.totalBytes > 0L) append(" / ").append(U.size(t.totalBytes))
                when (t.status) {
                    MwcDownloadEngine.Status.DOWNLOADING -> {
                        if (t.speedBytesPerSec > 0L) append(" · ").append(U.size(t.speedBytesPerSec)).append("/s")
                        else append(" · Connecting…")
                    }
                    MwcDownloadEngine.Status.PAUSED -> append(" · Paused")
                    MwcDownloadEngine.Status.COMPLETED -> append(" · Saved")
                    MwcDownloadEngine.Status.STOPPED -> append(" · Cancelled")
                    MwcDownloadEngine.Status.FAILED -> append(" · ").append(t.errorMessage ?: "Error")
                }
            }
            card.addView(TextView(this).apply {
                text = info; textSize = 11f; setTextColor(bt.sub); maxLines = 1
            })

            // Controls row: Pause / Resume / Stop / Open / Delete
            val ctrls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            fun ctrlBtn(label: String, bgCol: Int, fn: () -> Unit) = TextView(this).apply {
                text = label; textSize = 11f; setTextColor(Color.WHITE); typeface = Fonts.face(Typeface.BOLD)
                gravity = Gravity.CENTER; background = roundedBg(bgCol, 8)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { fn() }
            }

            when (t.status) {
                MwcDownloadEngine.Status.DOWNLOADING -> {
                    ctrls.addView(ctrlBtn("Pause", Color.parseColor("#D97706")) {
                        MwcDownloadEngine.pause(this, t.id)
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                    ctrls.addView(ctrlBtn("Stop", Color.parseColor("#DC2626")) {
                        MwcDownloadEngine.stop(this, t.id)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                MwcDownloadEngine.Status.PAUSED, MwcDownloadEngine.Status.FAILED -> {
                    ctrls.addView(ctrlBtn("Resume", bt.accent) {
                        val ua = tabs.getOrNull(activeTabIdx)?.webView?.settings?.userAgentString
                        val cookies = runCatching { CookieManager.getInstance().getCookie(t.url) }.getOrNull()
                        MwcDownloadEngine.resume(this, t.id, ua, cookies)
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                    ctrls.addView(ctrlBtn("Stop", Color.parseColor("#DC2626")) {
                        MwcDownloadEngine.stop(this, t.id)
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                    ctrls.addView(ctrlBtn("Remove", bt.card) {
                        MwcDownloadEngine.removeTask(this, t.id, deleteCompletedFile = false)
                    }, LinearLayout.LayoutParams(-2, -2))
                }
                MwcDownloadEngine.Status.COMPLETED -> {
                    ctrls.addView(ctrlBtn("Open File", Color.parseColor("#16A34A")) {
                        val f = File(t.filePath)
                        if (f.exists()) Opener.open(this, f.path)
                        else toast("File was moved or deleted")
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                    ctrls.addView(ctrlBtn("Delete", Color.parseColor("#7F1D1D")) {
                        MwcDownloadEngine.removeTask(this, t.id, deleteCompletedFile = true)
                    }, LinearLayout.LayoutParams(-2, -2))
                }
                MwcDownloadEngine.Status.STOPPED -> {
                    ctrls.addView(ctrlBtn("Retry", bt.accent) {
                        MwcDownloadEngine.resume(this, t.id)
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                    ctrls.addView(ctrlBtn("Remove", bt.card) {
                        MwcDownloadEngine.removeTask(this, t.id, deleteCompletedFile = false)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
            }
            card.addView(ctrls)
            dlListBox.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
    }

    // ---------- Tabs & WebView Creation ----------

    private fun createConfiguredWebView(tab: TabSession): WebView {
        return WebView(this).apply {
            setBackgroundColor(bt.bg)
            settings.apply {
                javaScriptEnabled = jsEnabled
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                domStorageEnabled = true
                databaseEnabled = !incognitoMode
                saveFormData = !incognitoMode
                mediaPlaybackRequiresUserGesture = false
                setGeolocationEnabled(!incognitoMode)
                allowFileAccess = false
                allowContentAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = if (incognitoMode) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = if (desktopMode) DESKTOP_CHROME_UA else MOBILE_CHROME_UA
            }
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, !incognitoMode)

            webViewClient = object : WebViewClient() {
                private fun interceptAdUrl(rawUrl: String?): WebResourceResponse? {
                    if (blockAds && !rawUrl.isNullOrBlank()) {
                        val host = runCatching { Uri.parse(rawUrl).host?.lowercase().orEmpty() }.getOrDefault("")
                        if (host.isNotEmpty() && AD_HOSTS.any { host == it || host.endsWith(".$it") }) {
                            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                    }
                    return null
                }

                private fun handleOverrideUrl(u: String?): Boolean {
                    if (u.isNullOrBlank()) return false
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        if (MwcDownloadEngine.looksLikeDownloadUrl(u)) {
                            confirmOrStartDownload(u, null, null)
                            return true
                        }
                        return false
                    }
                    return runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))); true }.getOrDefault(true)
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val reqUrl = request?.url?.toString()
                    val blocked = interceptAdUrl(reqUrl)
                    if (blocked != null) return blocked
                    if (!reqUrl.isNullOrBlank()) {
                        val hdrs = request?.requestHeaders
                        val ref = hdrs?.entries?.firstOrNull { it.key.equals("Referer", true) }?.value ?: tab.url
                        val acc = hdrs?.entries?.firstOrNull { it.key.equals("Accept", true) }?.value
                        sniffNetworkMediaUrl(tab, reqUrl, ref, acc)
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
                    val blocked = interceptAdUrl(url)
                    if (blocked != null) return blocked
                    if (!url.isNullOrBlank()) {
                        sniffNetworkMediaUrl(tab, url, tab.url, null)
                    }
                    return super.shouldInterceptRequest(view, url)
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return handleOverrideUrl(request?.url?.toString())
                }

                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    return handleOverrideUrl(url)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    val clean = url.orEmpty()
                    val pageKey = clean.substringBefore('#')
                    if (pageKey.isNotEmpty() && pageKey != tab.lastPageKey) {
                        tab.lastPageKey = pageKey
                        synchronized(tab.detectedMedia) { tab.detectedMedia.clear() }
                        scheduleMediaFabUpdate()
                    }
                    tab.url = clean
                    if (tabs.getOrNull(activeTabIdx) === tab) {
                        urlEt.setText(tab.url)
                        progressTrack.visibility = View.VISIBLE
                        updateMediaFab()
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    tab.url = url.orEmpty()
                    tab.title = view?.title?.takeIf { it.isNotBlank() } ?: tab.url
                    if (tabs.getOrNull(activeTabIdx) === tab) {
                        urlEt.setText(tab.url)
                        progressTrack.visibility = View.INVISIBLE
                        updateMediaFab()
                    }
                    if (!incognitoMode && (tab.url.startsWith("http://") || tab.url.startsWith("https://"))) {
                        BrowserAccountsStore.recordVisit(this@MwcBrowserActivity, tab.url, tab.title)
                        runCatching { CookieManager.getInstance().flush() }
                        // Hook password form submission to offer saving account encrypted on-device
                        val loginHook = "(function(){if(window.__mwcHooked)return;window.__mwcHooked=true;document.addEventListener('submit',function(e){try{var f=e.target;if(!f||!f.querySelector)return;var pw=f.querySelector('input[type=password]');if(!pw||!pw.value)return;var u=f.querySelector('input[type=email],input[name*=user i],input[name*=email i],input[name*=login i],input[type=text]');var un=u?u.value:'';if(un){MwcBridge.onLoginSubmitted(location.hostname,un,pw.value);}}catch(_){}},true);})();"
                        view?.evaluateJavascript(loginHook, null)
                    }
                    if (jsEnabled && view != null) {
                        injectMediaObserverAndScan(tab, view, openSheetAfter = false)
                        ui.postDelayed({
                            if (!isFinishing && !isDestroyed) injectMediaObserverAndScan(tab, view, openSheetAfter = false)
                        }, 1500L)
                    }
                }

                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    val host = error?.url ?: "this site"
                    AlertDialog.Builder(this@MwcBrowserActivity)
                        .setTitle("SSL Certificate Warning")
                        .setMessage("The security certificate for $host could not be verified. Stay safe by going back.")
                        .setPositiveButton("Go Back (Safe)") { _, _ -> handler?.cancel() }
                        .setNegativeButton("Proceed Anyway") { _, _ -> handler?.proceed() }
                        .setOnCancelListener { handler?.cancel() }
                        .show()
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (tabs.getOrNull(activeTabIdx) === tab) {
                        progressTrack.visibility = if (newProgress in 1..99) View.VISIBLE else View.INVISIBLE
                        val tw = progressTrack.width
                        if (tw > 0) progressFill.layoutParams = progressFill.layoutParams.apply { width = (tw * newProgress) / 100 }
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) tab.title = title
                }

                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                    if (incognitoMode) {
                        callback?.invoke(origin, false, false)
                        return
                    }
                    AlertDialog.Builder(this@MwcBrowserActivity)
                        .setTitle("Location Access")
                        .setMessage("${origin ?: "This website"} wants to use your location.")
                        .setPositiveButton("Allow") { _, _ -> callback?.invoke(origin, true, false) }
                        .setNegativeButton("Deny") { _, _ -> callback?.invoke(origin, false, false) }
                        .setOnCancelListener { callback?.invoke(origin, false, false) }
                        .show()
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    runOnUiThread {
                        AlertDialog.Builder(this@MwcBrowserActivity)
                            .setTitle("Site Permission")
                            .setMessage("${request.origin?.host ?: "This website"} requests camera/microphone access.")
                            .setPositiveButton("Allow") { _, _ -> request.grant(request.resources) }
                            .setNegativeButton("Deny") { _, _ -> request.deny() }
                            .setOnCancelListener { request.deny() }
                            .show()
                    }
                }

                override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                    val newTab = TabSession(id = tabIdSeq++)
                    val newWv = createConfiguredWebView(newTab)
                    newTab.webView = newWv
                    tabs.add(newTab)
                    switchToTab(tabs.lastIndex)
                    showHome(false)
                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                    transport?.webView = newWv
                    resultMsg?.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    val idx = tabs.indexOfFirst { it.webView === window }
                    if (idx >= 0 && tabs.size > 1) {
                        val t = tabs.removeAt(idx)
                        runCatching { t.webView?.destroy() }
                        switchToTab(minOf(idx, tabs.lastIndex))
                    }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    fileUploadCb?.onReceiveValue(null)
                    fileUploadCb = filePathCallback
                    val intent = runCatching { fileChooserParams?.createIntent() }.getOrNull()
                        ?: Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    return runCatching {
                        startActivityForResult(Intent.createChooser(intent, "Choose file to upload"), REQ_FILE_CHOOSER)
                        true
                    }.getOrElse {
                        fileUploadCb?.onReceiveValue(null)
                        fileUploadCb = null
                        false
                    }
                }

                override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                    if (view == null) return
                    customVideoView?.let { onHideCustomView() }
                    customVideoView = view
                    customVideoCb = callback
                    val decor = window.decorView as FrameLayout
                    decor.addView(view, FrameLayout.LayoutParams(-1, -1))
                    WindowCompat.getInsetsController(window, decor).hide(WindowInsetsCompat.Type.systemBars())
                }

                override fun onHideCustomView() {
                    val v = customVideoView ?: return
                    val decor = window.decorView as FrameLayout
                    decor.removeView(v)
                    customVideoView = null
                    customVideoCb?.onCustomViewHidden()
                    customVideoCb = null
                    WindowCompat.getInsetsController(window, decor).show(WindowInsetsCompat.Type.systemBars())
                }
            }

            // Intercept ALL downloads (apk, mp3, mp4, bin, exe, zip, pdf, unknown binary streams)
            setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                if (!url.isNullOrBlank()) {
                    val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                    val name = MwcDownloadEngine.guessFileName(url, contentDisposition, mimetype)
                    confirmOrStartDownload(url, name, mimetype, userAgent, cookies)
                }
            }

            // Long-press any link or image to download / open in new tab
            setOnLongClickListener {
                val res = hitTestResult
                val extra = res.extra ?: return@setOnLongClickListener false
                when (res.type) {
                    WebView.HitTestResult.IMAGE_TYPE,
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        AlertDialog.Builder(this@MwcBrowserActivity)
                            .setTitle(extra.take(64))
                            .setItems(arrayOf("Download / Save File", "Open in New Private Tab", "Copy Link")) { _, which ->
                                when (which) {
                                    0 -> confirmOrStartDownload(extra, null, null, referer = tab.url)
                                    1 -> addNewTab(extra)
                                    2 -> {
                                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("url", extra))
                                        toast("Copied link")
                                    }
                                }
                            }.show()
                        true
                    }
                    else -> false
                }
            }

            addJavascriptInterface(object {
                @JavascriptInterface
                fun onLinksFound(json: String) {
                    ui.post { showDetectedLinksDialog(json) }
                }

                @JavascriptInterface
                fun onMediaBatch(tabId: Long, json: String, openSheet: Boolean) {
                    val targetTab = tabs.firstOrNull { it.id == tabId } ?: return
                    ingestJsMediaBatch(targetTab, json)
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        updateMediaFab()
                        if (openSheet && tabs.getOrNull(activeTabIdx) === targetTab) {
                            showDetectedMediaSheet(targetTab)
                        }
                    }
                }

                @JavascriptInterface
                fun onBlobCaptured(tabId: Long, dataUrl: String, suggestedName: String, mimeType: String) {
                    val targetTab = tabs.firstOrNull { it.id == tabId }
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        confirmOrStartDownload(dataUrl, suggestedName, mimeType, referer = targetTab?.url.orEmpty())
                    }
                }

                @JavascriptInterface
                fun onLoginSubmitted(host: String, username: String, password: String) {
                    if (incognitoMode || host.isBlank() || username.isBlank() || password.isBlank()) return
                    ui.post { promptSaveAccount(host, username, password) }
                }
            }, "MwcBridge")
        }
    }

    private fun addNewTab(initialUrl: String = "") {
        val tab = TabSession(id = tabIdSeq++)
        tabs.add(tab)
        switchToTab(tabs.lastIndex)
        if (initialUrl.isNotBlank()) submitAddress(initialUrl)
        else showHome(true)
        tabCountBadge.text = tabs.size.toString()
    }

    private fun switchToTab(idx: Int) {
        if (idx !in tabs.indices) return
        activeTabIdx = idx
        val tab = tabs[idx]
        webHost.removeAllViews()
        tab.webView?.let { webHost.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        urlEt.setText(tab.url)
        showHome(tab.url.isEmpty())
        tabCountBadge.text = tabs.size.toString()
        updateMediaFab()
    }

    private fun showHome(show: Boolean) {
        homeView.visibility = if (show) View.VISIBLE else View.GONE
        webHost.visibility = if (show) View.GONE else View.VISIBLE
        if (show) urlEt.setText("")
        updateMediaFab()
    }

    private fun loadInActiveTab(rawUrl: String) {
        val tab = tabs.getOrNull(activeTabIdx) ?: return
        var url = rawUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        if (tab.webView == null) {
            tab.webView = createConfiguredWebView(tab)
            webHost.removeAllViews()
            webHost.addView(tab.webView, FrameLayout.LayoutParams(-1, -1))
        }
        tab.url = url
        urlEt.setText(url)
        showHome(false)
        toggleDownloads(false)
        tab.webView?.loadUrl(url)
        hideKeyboard()
    }

    private fun submitAddress(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) return
        hideKeyboard()
        val isUrl = q.startsWith("http://") || q.startsWith("https://") ||
            (!q.contains(' ') && q.contains('.') && q.length >= 4)
        if (isUrl) {
            val fullUrl = if (q.startsWith("http://") || q.startsWith("https://")) q else "https://$q"
            if (MwcDownloadEngine.looksLikeDownloadUrl(fullUrl)) {
                confirmOrStartDownload(fullUrl, null, null)
            } else {
                loadInActiveTab(fullUrl)
            }
        } else {
            val engine = SEARCH_ENGINES[searchIdx].second
            loadInActiveTab(engine + Uri.encode(q))
        }
    }

    private fun handlePasteClick() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (txt.isEmpty()) return toast("Clipboard is empty")
        urlEt.setText(txt)
        urlEt.setSelection(txt.length)
        if (txt.startsWith("http://") || txt.startsWith("https://")) {
            val name = MwcDownloadEngine.guessFileName(txt)
            AlertDialog.Builder(this).setTitle("Link Pasted")
                .setMessage("$name\n\n$txt")
                .setPositiveButton("Download File") { _, _ -> confirmOrStartDownload(txt, name, null) }
                .setNeutralButton("Open in Browser") { _, _ -> loadInActiveTab(txt) }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            submitAddress(txt)
        }
    }

    private fun openPasteDownloadDialog() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        val et = EditText(this).apply {
            hint = "Paste http:// or https:// file link…"
            if (clip.startsWith("http://") || clip.startsWith("https://")) setText(clip)
            setSingleLine(false)
            maxLines = 3
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(6))
            addView(TextView(context).apply {
                text = "Supports APK, MP3, MP4, BIN, EXE, ZIP, PDF, ISO and any direct URL."
                textSize = 11.5f; setTextColor(bt.sub)
            })
            addView(et, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        AlertDialog.Builder(this).setTitle("Download File from URL")
            .setView(wrap)
            .setPositiveButton("Download Now") { _, _ ->
                val u = et.text.toString().trim()
                if (!u.startsWith("http://") && !u.startsWith("https://")) return@setPositiveButton toast("Enter a valid http:// or https:// link")
                confirmOrStartDownload(u, null, null)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun checkClipboardPrompt() {
        ui.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (txt.startsWith("http://") || txt.startsWith("https://")) {
                pendingClipUrl = txt
                val name = MwcDownloadEngine.guessFileName(txt)
                clipBannerText.text = "Copied: $name"
                clipBanner.visibility = View.VISIBLE
            }
        }, 350L)
    }

    private fun confirmOrStartDownload(
        url: String,
        suggestedName: String?,
        mimeType: String?,
        userAgent: String? = null,
        cookies: String? = null,
        referer: String? = null
    ) {
        val guessed = suggestedName ?: MwcDownloadEngine.guessFileName(url, null, mimeType)
        val nameEt = EditText(this).apply {
            setText(guessed)
            setSingleLine(true)
            setSelection(guessed.length)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(6))
            addView(TextView(context).apply {
                text = "File name (saved in Download/MWCbroWser/):"
                textSize = 11.5f; setTextColor(bt.sub)
            })
            addView(nameEt)
            addView(TextView(context).apply {
                text = url.take(120)
                textSize = 10.5f; setTextColor(bt.sub); maxLines = 2
                setPadding(0, dp(6), 0, 0)
            })
        }
        AlertDialog.Builder(this).setTitle("Download File")
            .setView(wrap)
            .setPositiveButton("Start Download") { _, _ ->
                val finalName = nameEt.text.toString().trim().ifEmpty { guessed }
                val ua = userAgent ?: tabs.getOrNull(activeTabIdx)?.webView?.settings?.userAgentString
                val ck = cookies ?: runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                val ref = referer ?: tabs.getOrNull(activeTabIdx)?.url
                MwcDownloadEngine.startDownload(this, url, finalName, mimeType, ua, ck, ref)
                toggleDownloads(true)
                toast("Downloading $finalName…")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Menus, Tabs, Bookmarks, Page Sniffer & Theme Settings ----------

    private fun openHallanHome() {
        runCatching { CookieManager.getInstance().flush() }
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
        overridePendingTransition(R.anim.fade_in_slight, R.anim.slide_out_right)
    }

    private fun showMenu() {
        val cur = tabs.getOrNull(activeTabIdx)
        val mediaCount = cur?.let { synchronized(it.detectedMedia) { it.detectedMedia.size } } ?: 0
        val items = arrayOf(
            "Download Page Videos / Audio / Images ($mediaCount)",
            "Back to Hallan Home (Keep Services Running)",
            "Paste Link & Download File",
            "History",
            "Saved Accounts & Autofill",
            "Save Account for Current Site",
            "Grab All Links on Page",
            "Save Current Page Offline (.html)",
            "Add Bookmark",
            "Share Current URL",
            "Desktop Site (${if (desktopMode) "ON" else "OFF"})",
            "Incognito Mode (${if (incognitoMode) "ON" else "OFF"})",
            "Settings & Themes (${bt.label})"
        )
        AlertDialog.Builder(this).setTitle("MWCbroWser")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> scanActivePageMedia(openSheetAfter = true)
                    1 -> openHallanHome()
                    2 -> openPasteDownloadDialog()
                    3 -> showHistoryDialog()
                    4 -> showAccountsDialog()
                    5 -> openAddAccountDialog(BrowserAccountsStore.extractDomain(cur?.url.orEmpty()))
                    6 -> extractPageLinks()
                    7 -> saveCurrentPageOffline()
                    8 -> {
                        if (cur != null && cur.url.isNotEmpty()) {
                            addBookmark(cur.title.ifBlank { cur.url }, cur.url)
                            toast("Bookmark saved")
                        } else toast("Open a page first")
                    }
                    9 -> {
                        if (cur != null && cur.url.isNotEmpty()) {
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, cur.url), "Share URL"))
                        }
                    }
                    10 -> {
                        desktopMode = !desktopMode; savePrefs()
                        tabs.forEach { t ->
                            t.webView?.settings?.userAgentString = if (desktopMode) DESKTOP_CHROME_UA else MOBILE_CHROME_UA
                        }
                        cur?.webView?.reload()
                        toast("Desktop mode ${if (desktopMode) "ON" else "OFF"}")
                    }
                    11 -> {
                        incognitoMode = !incognitoMode; savePrefs()
                        toast("Incognito ${if (incognitoMode) "ON (history & logins paused)" else "OFF (history & accounts saved)"}")
                    }
                    12 -> showSettingsDialog()
                }
            }.show()
    }

    // ---------- Page Media Detector (Video / Audio / Images) & Download Picker ----------

    private fun scheduleMediaFabUpdate() {
        if (mediaFabDirty.compareAndSet(false, true)) {
            ui.postDelayed({
                mediaFabDirty.set(false)
                if (!isFinishing && !isDestroyed) updateMediaFab()
            }, 250L)
        }
    }

    private fun updateMediaFab() {
        if (!::mediaFab.isInitialized) return
        val tab = tabs.getOrNull(activeTabIdx)
        val onPage = tab != null && tab.url.isNotBlank() && homeView.visibility != View.VISIBLE && !dlPanelOpen
        if (!onPage || tab == null) {
            mediaFab.visibility = View.GONE
            return
        }
        val counts = synchronized(tab.detectedMedia) {
            var v = 0; var a = 0; var im = 0
            tab.detectedMedia.values.forEach {
                when (it.kind) {
                    MediaKind.VIDEO -> v++
                    MediaKind.AUDIO -> a++
                    MediaKind.IMAGE -> im++
                }
            }
            Triple(v, a, im)
        }
        val (v, a, im) = counts
        val total = v + a + im
        mediaFab.visibility = View.VISIBLE
        if (total > 0) {
            val parts = mutableListOf<String>()
            if (v > 0) parts.add("$v Vid")
            if (a > 0) parts.add("$a Aud")
            if (im > 0) parts.add("$im Img")
            mediaFabText.text = "Download (${parts.joinToString(" · ")})"
            mediaFab.background = roundedBg(bt.accent, 22)
        } else {
            mediaFabText.text = "Scan Media"
            mediaFab.background = roundedBg(bt.card, 22, bt.accentSoft, 1)
        }
    }

    private fun sniffNetworkMediaUrl(tab: TabSession, rawUrl: String, referer: String, acceptHeader: String?) {
        val clean = rawUrl.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) return
        val lowerFull = clean.lowercase()
        val host = runCatching { Uri.parse(clean).host?.lowercase().orEmpty() }.getOrDefault("")
        if (host.isNotEmpty() && AD_HOSTS.any { host == it || host.endsWith(".$it") }) return
        if (lowerFull.contains("favicon.ico") || lowerFull.contains("/analytics") || lowerFull.contains("1x1.") || lowerFull.contains("pixel.")) return

        val media = classifyUrlToMedia(clean, "", "", referer, acceptHeader.orEmpty()) ?: return
        recordDetectedMedia(tab, media)
    }

    private fun classifyUrlToMedia(
        rawUrl: String,
        titleHint: String,
        sizeHint: String,
        referer: String,
        mimeOrAccept: String
    ): DetectedMedia? {
        val u = rawUrl.trim()
        if (u.isEmpty() || u.startsWith("javascript:") || u.startsWith("about:")) return null
        if (u.startsWith("data:", ignoreCase = true)) {
            if (u.length < 220 || u.startsWith("data:image/svg", ignoreCase = true)) return null
            val mime = u.substringAfter("data:").substringBefore(";").trim().lowercase()
            val kind = when {
                mime.startsWith("video/") -> MediaKind.VIDEO
                mime.startsWith("audio/") -> MediaKind.AUDIO
                mime.startsWith("image/") -> MediaKind.IMAGE
                else -> return null
            }
            val ext = mime.substringAfter('/').ifBlank { "bin" }
            val label = titleHint.ifBlank { "${kind.label} (${ext.uppercase(Locale.US)})" }
            return DetectedMedia(u, kind, label, ext, mime, sizeHint, referer)
        }
        if (!u.startsWith("http://") && !u.startsWith("https://")) return null

        val pathOnly = u.substringBefore('?').substringBefore('#').lowercase()
        val ext = pathOnly.substringAfterLast('/', "").substringAfterLast('.', "")
        val lowerUrl = u.lowercase()
        val lowerMime = mimeOrAccept.lowercase()

        // Skip fragmented tiny streaming chunks if an HLS/DASH manifest or video stream handles them
        val isChunkSegment = (ext == "ts" || ext == "m4s") &&
            (lowerUrl.contains("seg") || lowerUrl.contains("chunk") || lowerUrl.contains("frag") ||
                lowerUrl.contains("sq=") || lowerUrl.contains("range="))
        if (isChunkSegment) return null

        val videoExts = setOf("mp4", "m4v", "webm", "mkv", "mov", "avi", "flv", "3gp", "m3u8", "mpd")
        val audioExts = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "weba")
        val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")

        val kind: MediaKind?
        val resolvedExt: String
        val resolvedMime: String

        when {
            ext in videoExts || lowerMime.startsWith("video/") ||
                lowerUrl.contains("mime=video") || lowerUrl.contains("mime_type=video") ||
                (lowerUrl.contains("/videoplayback") && !lowerUrl.contains("mime=audio")) -> {
                kind = MediaKind.VIDEO
                resolvedExt = if (ext in videoExts) ext else "mp4"
                resolvedMime = when (resolvedExt) {
                    "m3u8" -> "application/vnd.apple.mpegurl"
                    "mpd" -> "application/dash+xml"
                    "webm" -> "video/webm"
                    else -> "video/mp4"
                }
            }
            ext in audioExts || lowerMime.startsWith("audio/") ||
                lowerUrl.contains("mime=audio") || lowerUrl.contains("mime_type=audio") -> {
                kind = MediaKind.AUDIO
                resolvedExt = if (ext in audioExts) ext else "m4a"
                resolvedMime = if (resolvedExt == "mp3") "audio/mpeg" else "audio/$resolvedExt"
            }
            ext in imageExts || lowerMime.startsWith("image/") -> {
                if (lowerUrl.contains("sprite") || lowerUrl.contains("/emoji/") || lowerUrl.contains("1x1")) return null
                kind = MediaKind.IMAGE
                resolvedExt = if (ext in imageExts) ext else "jpg"
                resolvedMime = if (resolvedExt == "jpg") "image/jpeg" else "image/$resolvedExt"
            }
            else -> return null
        }

        val guessed = MwcDownloadEngine.guessFileName(u, null, resolvedMime)
        val cleanTitle = titleHint.trim().takeIf { it.isNotEmpty() } ?: guessed
        return DetectedMedia(
            url = u,
            kind = kind,
            title = cleanTitle.take(80),
            ext = resolvedExt.uppercase(Locale.US),
            mimeType = resolvedMime,
            sizeHint = sizeHint,
            referer = referer
        )
    }

    private fun recordDetectedMedia(tab: TabSession, item: DetectedMedia) {
        var addedOrUpdated = false
        synchronized(tab.detectedMedia) {
            val prev = tab.detectedMedia[item.url]
            if (prev == null) {
                if (tab.detectedMedia.size >= 160) {
                    // Evict oldest IMAGE before ever dropping VIDEO or AUDIO
                    val evictKey = tab.detectedMedia.entries.firstOrNull { it.value.kind == MediaKind.IMAGE }?.key
                        ?: tab.detectedMedia.keys.firstOrNull()
                    if (evictKey != null) tab.detectedMedia.remove(evictKey)
                }
                tab.detectedMedia[item.url] = item
                addedOrUpdated = true
            } else if ((prev.sizeHint.isEmpty() && item.sizeHint.isNotEmpty()) ||
                (prev.title == prev.url && item.title != item.url)) {
                tab.detectedMedia[item.url] = prev.copy(
                    title = item.title.ifBlank { prev.title },
                    sizeHint = item.sizeHint.ifBlank { prev.sizeHint }
                )
                addedOrUpdated = true
            }
        }
        if (addedOrUpdated) scheduleMediaFabUpdate()
    }

    private fun scanActivePageMedia(openSheetAfter: Boolean) {
        val tab = tabs.getOrNull(activeTabIdx)
        val wv = tab?.webView
        if (tab == null || wv == null || tab.url.isBlank()) {
            return toast("Open a webpage first")
        }
        if (!jsEnabled) {
            if (openSheetAfter) showDetectedMediaSheet(tab)
            return
        }
        injectMediaObserverAndScan(tab, wv, openSheetAfter)
    }

    private fun injectMediaObserverAndScan(tab: TabSession, wv: WebView, openSheetAfter: Boolean) {
        val tabId = tab.id
        val openArg = if (openSheetAfter) "true" else "false"
        val js = """
            (function(){
              try {
                var tid = $tabId;
                function scan(openNow){
                  var out = [];
                  var seen = Object.create(null);
                  function add(u, kind, title, hint){
                    if (!u || typeof u !== 'string') return;
                    u = u.trim();
                    if (!u || seen[u]) return;
                    if (u.indexOf('http://') !== 0 && u.indexOf('https://') !== 0 && u.indexOf('data:image/') !== 0) return;
                    seen[u] = true;
                    out.push({u: u, k: kind, t: title || '', h: hint || ''});
                  }
                  var pgTitle = (document.title || '').trim();
                  var videos = document.querySelectorAll('video');
                  for (var i = 0; i < videos.length; i++) {
                    var v = videos[i];
                    var vHint = (v.videoWidth && v.videoHeight) ? (v.videoWidth + 'x' + v.videoHeight) : '';
                    var srcs = [v.currentSrc, v.src, v.getAttribute('data-src'), v.getAttribute('data-video')];
                    var children = v.querySelectorAll('source');
                    for (var j = 0; j < children.length; j++) {
                      srcs.push(children[j].src);
                      srcs.push(children[j].getAttribute('data-src'));
                    }
                    for (var k = 0; k < srcs.length; k++) add(srcs[k], 'VIDEO', v.title || v.getAttribute('aria-label') || pgTitle, vHint);
                    if (v.poster) add(v.poster, 'IMAGE', 'Video Thumbnail', vHint);
                  }
                  var audios = document.querySelectorAll('audio');
                  for (var i = 0; i < audios.length; i++) {
                    var a = audios[i];
                    var asrcs = [a.currentSrc, a.src, a.getAttribute('data-src')];
                    var ac = a.querySelectorAll('source');
                    for (var j = 0; j < ac.length; j++) asrcs.push(ac[j].src);
                    for (var k = 0; k < asrcs.length; k++) add(asrcs[k], 'AUDIO', a.title || pgTitle, '');
                  }
                  var metas = document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"],meta[name="twitter:player:stream"],meta[property="og:audio"],meta[property="og:audio:url"],meta[property="og:image"],meta[property="og:image:secure_url"],meta[name="twitter:image"]');
                  for (var i = 0; i < metas.length; i++) {
                    var m = metas[i];
                    var p = (m.getAttribute('property') || m.getAttribute('name') || '').toLowerCase();
                    var c = m.getAttribute('content');
                    if (p.indexOf('video') >= 0) add(c, 'VIDEO', pgTitle, 'OG Video');
                    else if (p.indexOf('audio') >= 0) add(c, 'AUDIO', pgTitle, 'OG Audio');
                    else add(c, 'IMAGE', pgTitle, 'Page Cover');
                  }
                  var imgs = document.querySelectorAll('img');
                  for (var i = 0; i < imgs.length && out.length < 180; i++) {
                    var im = imgs[i];
                    var w = im.naturalWidth || im.clientWidth || 0;
                    var h = im.naturalHeight || im.clientHeight || 0;
                    if (w > 0 && h > 0 && w < 64 && h < 64) continue;
                    var best = im.currentSrc || im.src || im.getAttribute('data-src') || im.getAttribute('data-lazy-src') || im.getAttribute('data-original') || '';
                    if (!best && im.srcset) {
                      var parts = im.srcset.split(',');
                      if (parts.length) best = parts[parts.length - 1].trim().split(/\s+/)[0];
                    }
                    var imHint = (w > 0 && h > 0) ? (w + 'x' + h) : '';
                    add(best, 'IMAGE', im.alt || im.title || '', imHint);
                  }
                  var bgEls = document.querySelectorAll('[style*="background-image"]');
                  for (var i = 0; i < bgEls.length && out.length < 190; i++) {
                    var b = bgEls[i];
                    var r = b.getBoundingClientRect ? b.getBoundingClientRect() : null;
                    if (r && (r.width < 96 || r.height < 96)) continue;
                    var st = b.style.backgroundImage || '';
                    var m = /url\(["']?([^"')]+)["']?\)/i.exec(st);
                    if (m && m[1]) add(m[1], 'IMAGE', 'Background Image', r ? (Math.round(r.width) + 'x' + Math.round(r.height)) : '');
                  }
                  if (window.performance && performance.getEntriesByType) {
                    var res = performance.getEntriesByType('resource');
                    for (var i = 0; i < res.length; i++) {
                      var ru = res[i].name || '';
                      if (/\.(mp4|m4v|webm|mkv|mov|m3u8|mpd)(\?|#|$)/i.test(ru) || /videoplayback|mime=video/i.test(ru)) add(ru, 'VIDEO', pgTitle, 'Stream');
                      else if (/\.(mp3|m4a|aac|ogg|opus|wav|flac)(\?|#|$)/i.test(ru) || /mime=audio/i.test(ru)) add(ru, 'AUDIO', pgTitle, 'Audio');
                    }
                  }
                  var anchors = document.querySelectorAll('a[href]');
                  for (var i = 0; i < anchors.length && out.length < 210; i++) {
                    var hr = anchors[i].href || '';
                    if (/\.(mp4|m4v|webm|mkv|mov|m3u8|mpd)(\?|#|$)/i.test(hr)) add(hr, 'VIDEO', anchors[i].textContent.trim(), '');
                    else if (/\.(mp3|m4a|aac|ogg|opus|wav|flac)(\?|#|$)/i.test(hr)) add(hr, 'AUDIO', anchors[i].textContent.trim(), '');
                    else if (/\.(jpg|jpeg|png|webp|gif|avif)(\?|#|$)/i.test(hr)) add(hr, 'IMAGE', anchors[i].textContent.trim(), '');
                  }
                  MwcBridge.onMediaBatch(tid, JSON.stringify(out), !!openNow);
                }
                if (!window.__mwcMediaHooked) {
                  window.__mwcMediaHooked = true;
                  var timer = null;
                  var sched = function(){
                    if (timer) return;
                    timer = setTimeout(function(){ timer = null; scan(false); }, 900);
                  };
                  document.addEventListener('play', function(){ scan(false); }, true);
                  document.addEventListener('loadedmetadata', function(){ scan(false); }, true);
                  if (window.MutationObserver && document.body) {
                    new MutationObserver(sched).observe(document.body, {childList:true, subtree:true});
                  }
                }
                scan($openArg);
              } catch(_) {
                if ($openArg) MwcBridge.onMediaBatch($tabId, '[]', true);
              }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun ingestJsMediaBatch(tab: TabSession, json: String) {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return
        val referer = tab.url
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("u").trim()
            if (u.isEmpty()) continue
            val kindHint = o.optString("k").uppercase(Locale.US)
            val titleHint = o.optString("t").trim()
            val sizeHint = o.optString("h").trim()
            val mimeGuess = when (kindHint) {
                "VIDEO" -> "video/mp4"
                "AUDIO" -> "audio/mpeg"
                "IMAGE" -> "image/jpeg"
                else -> ""
            }
            val item = classifyUrlToMedia(u, titleHint, sizeHint, referer, mimeGuess) ?: continue
            recordDetectedMedia(tab, item)
        }
    }

    private fun showDetectedMediaSheet(tab: TabSession) {
        mediaDialogRef?.dismiss()
        var filterKind: MediaKind? = null

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bt.bg)
            setPadding(dp(14), dp(14), dp(14), dp(10))
        }

        // Header
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Icons.IconView(context, "download", bt.accent), LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
            addView(TextView(context).apply {
                text = "Detected Page Media"
                textSize = 16f
                setTextColor(bt.text)
                typeface = Fonts.face(Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(context).apply {
                text = "Rescan"
                textSize = 11.5f
                setTextColor(bt.accent)
                typeface = Fonts.face(Typeface.BOLD)
                background = roundedBg(bt.card, 8, bt.accentSoft, 1)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener {
                    mediaDialogRef?.dismiss()
                    scanActivePageMedia(openSheetAfter = true)
                }
            })
        }
        wrap.addView(hdr, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        val filterBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(filterBar)
        }
        wrap.addView(filterScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val listScroll = ScrollView(this).apply { addView(listCol) }
        wrap.addView(listScroll, LinearLayout.LayoutParams(-1, dp(340)))

        val batchBtn = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER
            background = roundedBg(bt.accent, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        wrap.addView(batchBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        fun snapshotItems(): List<DetectedMedia> = synchronized(tab.detectedMedia) {
            tab.detectedMedia.values.sortedWith(
                compareBy<DetectedMedia> { it.kind.ordinal }.thenByDescending { it.discoveredAt }
            )
        }

        fun renderSheet() {
            val all = snapshotItems()
            val vCnt = all.count { it.kind == MediaKind.VIDEO }
            val aCnt = all.count { it.kind == MediaKind.AUDIO }
            val iCnt = all.count { it.kind == MediaKind.IMAGE }

            filterBar.removeAllViews()
            val tabsMeta = listOf<Pair<MediaKind?, String>>(
                null to "All (${all.size})",
                MediaKind.VIDEO to "Videos ($vCnt)",
                MediaKind.AUDIO to "Audio ($aCnt)",
                MediaKind.IMAGE to "Images ($iCnt)"
            )
            tabsMeta.forEach { (kind, label) ->
                val active = filterKind == kind
                filterBar.addView(TextView(this).apply {
                    text = label
                    textSize = 11.5f
                    setTextColor(if (active) Color.WHITE else bt.sub)
                    typeface = Fonts.face(Typeface.BOLD)
                    background = roundedBg(if (active) bt.accent else bt.card, 14, if (active) 0 else bt.accentSoft, if (active) 0 else 1)
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    setOnClickListener {
                        filterKind = kind
                        renderSheet()
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
            }

            val shown = if (filterKind == null) all else all.filter { it.kind == filterKind }
            listCol.removeAllViews()
            if (shown.isEmpty()) {
                listCol.addView(TextView(this).apply {
                    text = if (all.isEmpty()) {
                        "No videos, audios, or images detected yet.\n\nTip: Play the video or scroll down on the page, then tap Rescan."
                    } else {
                        "No ${filterKind?.label?.lowercase().orEmpty()} files found on this page."
                    }
                    textSize = 13f
                    setTextColor(bt.sub)
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(36), dp(16), dp(36))
                })
            } else {
                shown.forEach { item ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = roundedBg(bt.surface, 12)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                    }
                    val iconWrap = FrameLayout(this).apply {
                        background = roundedBg((item.kind.badgeColor and 0xFFFFFF) or 0x26000000, 10)
                        addView(Icons.IconView(context, item.kind.icon, item.kind.badgeColor), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
                    }
                    card.addView(iconWrap, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(10) })

                    val infoCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    infoCol.addView(TextView(this).apply {
                        text = item.title
                        textSize = 12.5f
                        setTextColor(bt.text)
                        typeface = Fonts.face(Typeface.BOLD)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    })
                    val host = runCatching { Uri.parse(item.url).host.orEmpty() }.getOrDefault("")
                    val sub = buildString {
                        append(item.kind.label.uppercase(Locale.US))
                        append(" · ").append(if (item.ext == "M3U8") "HLS -> TS" else item.ext)
                        if (item.sizeHint.isNotBlank()) append(" · ").append(item.sizeHint)
                        if (host.isNotBlank()) append(" · ").append(host)
                    }
                    infoCol.addView(TextView(this).apply {
                        text = sub
                        textSize = 10.5f
                        setTextColor(bt.sub)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    card.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })

                    val dlChip = TextView(this).apply {
                        text = "Download"
                        textSize = 11f
                        setTextColor(Color.WHITE)
                        typeface = Fonts.face(Typeface.BOLD)
                        background = roundedBg(bt.accent, 9)
                        setPadding(dp(11), dp(7), dp(11), dp(7))
                        setOnClickListener {
                            mediaDialogRef?.dismiss()
                            val suggested = MwcDownloadEngine.guessFileName(item.url, null, item.mimeType).let { raw ->
                                if (item.ext == "M3U8" && raw.endsWith(".m3u8", ignoreCase = true)) {
                                    raw.replace(Regex("\\.m3u8$", RegexOption.IGNORE_CASE), ".ts")
                                } else raw
                            }
                            confirmOrStartDownload(item.url, suggested, item.mimeType.ifBlank { null }, referer = item.referer.ifBlank { tab.url })
                        }
                    }
                    card.addView(dlChip)
                    listCol.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                }
            }

            val imgItems = all.filter { it.kind == MediaKind.IMAGE }
            if (imgItems.size > 1) {
                batchBtn.visibility = View.VISIBLE
                batchBtn.text = "Download All Images (${imgItems.size})"
                batchBtn.setOnClickListener {
                    mediaDialogRef?.dismiss()
                    val ua = tab.webView?.settings?.userAgentString
                    imgItems.take(40).forEach { im ->
                        val ck = runCatching { CookieManager.getInstance().getCookie(im.url) }.getOrNull()
                        val name = MwcDownloadEngine.guessFileName(im.url, null, im.mimeType)
                        MwcDownloadEngine.startDownload(this, im.url, name, im.mimeType, ua, ck, im.referer.ifBlank { tab.url })
                    }
                    toggleDownloads(true)
                    toast("Downloading ${imgItems.take(40).size} image(s)…")
                }
            } else {
                batchBtn.visibility = View.GONE
            }
        }

        renderSheet()
        mediaDialogRef = AlertDialog.Builder(this)
            .setView(wrap)
            .setNegativeButton("Close", null)
            .show()
    }

    private fun extractPageLinks() {
        val wv = tabs.getOrNull(activeTabIdx)?.webView ?: return toast("Open a webpage first")
        val js = "(function(){var out=[];var els=document.querySelectorAll('a[href],video[src],audio[src],source[src],img[src]');for(var i=0;i<els.length&&out.length<80;i++){var u=els[i].href||els[i].src;if(u&&u.indexOf('http')===0&&out.indexOf(u)<0)out.push(u);}MwcBridge.onLinksFound(JSON.stringify(out));})();"
        wv.evaluateJavascript(js, null)
    }

    private fun showDetectedLinksDialog(json: String) {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return toast("No links found")
        val urls = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.startsWith("http") } }
        if (urls.isEmpty()) return toast("No downloadable links detected on this page")
        val labels = urls.map { MwcDownloadEngine.guessFileName(it) + "\n" + it.take(65) }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Detected Links & Media (${urls.size})")
            .setItems(labels) { _, i -> confirmOrStartDownload(urls[i], null, null) }
            .setNegativeButton("Close", null).show()
    }

    private fun saveCurrentPageOffline() {
        val wv = tabs.getOrNull(activeTabIdx)?.webView ?: return toast("Open a webpage first")
        val title = (tabs.getOrNull(activeTabIdx)?.title ?: "page").replace(Regex("[^A-Za-z0-9._-]+"), "_").take(50)
        wv.evaluateJavascript("(function(){return document.documentElement.outerHTML;})();") { htmlJson ->
            val html = runCatching { JSONArray("[$htmlJson]").getString(0) }.getOrDefault("")
            if (html.isBlank()) return@evaluateJavascript toast("Could not capture page HTML")
            Thread {
                val out = File(MwcDownloadEngine.downloadDir(this), "${title}_${System.currentTimeMillis()}.html")
                FileOutputStream(out).use { it.write(html.toByteArray(Charsets.UTF_8)) }
                runOnUiThread { toast("Saved offline: ${out.name}") }
            }.start()
        }
    }

    private fun showTabsDialog() {
        val names = tabs.mapIndexed { i, t -> "${if (i == activeTabIdx) "● " else ""}${t.title.take(40)}" }.toMutableList()
        names.add("+ New Private Tab")
        names.add("Close All & Wipe Session")
        AlertDialog.Builder(this).setTitle("Private Tabs (${tabs.size})")
            .setItems(names.toTypedArray()) { _, i ->
                when {
                    i < tabs.size -> switchToTab(i)
                    i == tabs.size -> addNewTab()
                    else -> {
                        tabs.forEach { runCatching { it.webView?.destroy() } }
                        tabs.clear()
                        wipePrivateData(silent = true)
                        addNewTab()
                        toast("All tabs closed & wiped")
                    }
                }
            }.show()
    }

    private fun showSettingsDialog() {
        val items = arrayOf(
            "Theme: ${bt.label}  (Dark / Red / Pink)",
            "Search Engine: ${SEARCH_ENGINES[searchIdx].first}",
            "Browsing History (${BrowserAccountsStore.listHistory(this).size} saved)",
            "Saved Accounts (${BrowserAccountsStore.listAccounts(this).size} encrypted)",
            "Incognito Mode: ${if (incognitoMode) "ON" else "OFF"}",
            "Block Ads & Trackers: ${if (blockAds) "ON" else "OFF"}",
            "JavaScript: ${if (jsEnabled) "ON" else "OFF"}",
            "Auto-Wipe Cookies & Cache on Exit: ${if (autoWipeOnExit) "ON" else "OFF"}",
            "Open Downloads Folder",
            "Clear History / Cookies / Cache"
        )
        AlertDialog.Builder(this).setTitle("MWCbroWser Settings")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> AlertDialog.Builder(this).setTitle("Choose Browser Theme")
                        .setSingleChoiceItems(THEMES.map { it.label }.toTypedArray(), THEMES.indexOfFirst { it.key == themeKey }.coerceAtLeast(0)) { d, i ->
                            d.dismiss()
                            switchTheme(THEMES[i].key)
                        }.show()
                    1 -> AlertDialog.Builder(this).setTitle("Search Engine")
                        .setSingleChoiceItems(SEARCH_ENGINES.map { it.first }.toTypedArray(), searchIdx) { d, i ->
                            searchIdx = i; savePrefs(); d.dismiss(); toast("Search: ${SEARCH_ENGINES[i].first}")
                        }.show()
                    2 -> showHistoryDialog()
                    3 -> showAccountsDialog()
                    4 -> { incognitoMode = !incognitoMode; savePrefs(); toast("Incognito ${if (incognitoMode) "ON" else "OFF"}") }
                    5 -> { blockAds = !blockAds; savePrefs(); toast("Ad/Tracker Blocker ${if (blockAds) "ON" else "OFF"}") }
                    6 -> {
                        jsEnabled = !jsEnabled; savePrefs()
                        tabs.forEach { it.webView?.settings?.javaScriptEnabled = jsEnabled }
                        toast("JavaScript ${if (jsEnabled) "ON" else "OFF"}")
                    }
                    7 -> { autoWipeOnExit = !autoWipeOnExit; savePrefs(); toast("Auto-Wipe ${if (autoWipeOnExit) "ON" else "OFF"}") }
                    8 -> startActivity(Intent(this, FileListActivity::class.java)
                        .putExtra("path", MwcDownloadEngine.downloadDir(this).path)
                        .putExtra("title", "MWCbroWser Downloads"))
                    9 -> AlertDialog.Builder(this).setTitle("Clear Browser Data")
                        .setItems(arrayOf("Clear Browsing History Only", "Clear Cookies & Cache Only", "Clear All (History + Cookies + Saved Accounts)")) { _, cw ->
                            when (cw) {
                                0 -> { BrowserAccountsStore.clearHistory(this); toast("History cleared") }
                                1 -> wipePrivateData(silent = false)
                                2 -> { BrowserAccountsStore.clearHistory(this); BrowserAccountsStore.clearAccounts(this); wipePrivateData(silent = true); toast("All browser data cleared") }
                            }
                        }.show()
                }
            }.setNegativeButton("Close", null).show()
    }

    private fun switchTheme(newKey: String) {
        if (newKey == themeKey) return
        themeKey = newKey
        savePrefs()
        bt = resolveTheme(themeKey)
        val savedTab = tabs.getOrNull(activeTabIdx)
        val curUrl = savedTab?.url.orEmpty()
        buildUi()
        if (savedTab != null) {
            savedTab.webView?.let { wv ->
                (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                webHost.removeAllViews()
                webHost.addView(wv, FrameLayout.LayoutParams(-1, -1))
            }
            urlEt.setText(curUrl)
            showHome(curUrl.isEmpty())
            tabCountBadge.text = tabs.size.toString()
            updateMediaFab()
        }
        toast("Theme: ${bt.label}")
    }

    // ---------- History & Encrypted Accounts Manager ----------

    private fun showHistoryDialog() {
        val list = BrowserAccountsStore.listHistory(this)
        if (list.isEmpty()) return toast("No browsing history saved yet")
        val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.US)
        val rows = list.map { "${it.title}\n${fmt.format(Date(it.visitedAt))} · ${it.url.take(65)}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Browsing History (${list.size})")
            .setItems(rows) { _, i ->
                val item = list[i]
                loadInActiveTab(item.url)
            }
            .setNeutralButton("Clear All") { _, _ ->
                BrowserAccountsStore.clearHistory(this)
                toast("Browsing history cleared")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun promptSaveAccount(host: String, username: String, password: String) {
        val domain = BrowserAccountsStore.extractDomain(host)
        if (domain.isEmpty()) return
        val existing = BrowserAccountsStore.accountsForDomain(this, domain).firstOrNull { it.username.equals(username, ignoreCase = true) }
        if (existing != null && existing.password == password) return
        AlertDialog.Builder(this)
            .setTitle("Save Account?")
            .setMessage("Save login for $domain?\nUser: $username\n\nEncrypted on-device using Android Keystore (AES-256).")
            .setPositiveButton("Save") { _, _ ->
                BrowserAccountsStore.saveAccount(this, domain, username, password)
                toast("Saved account for $domain")
            }
            .setNegativeButton("Not Now", null)
            .show()
    }

    private fun showAccountsDialog() {
        val curUrl = tabs.getOrNull(activeTabIdx)?.url.orEmpty()
        val curDomain = BrowserAccountsStore.extractDomain(curUrl)
        val accounts = BrowserAccountsStore.listAccounts(this)
        val labels = accounts.map { a ->
            val mark = if (curDomain.isNotEmpty() && (curDomain == a.domain || curDomain.endsWith(".${a.domain}"))) "★ " else ""
            "$mark${a.domain}\n${a.username}"
        }.toMutableList()
        labels.add("+ Add New Saved Account")
        AlertDialog.Builder(this).setTitle("Saved Accounts (${accounts.size})")
            .setItems(labels.toTypedArray()) { _, i ->
                if (i == accounts.size) {
                    openAddAccountDialog(curDomain)
                    return@setItems
                }
                val acc = accounts[i]
                AlertDialog.Builder(this).setTitle("${acc.domain} (${acc.username})")
                    .setItems(arrayOf("Autofill on Current Page", "Open Website", "Copy Username", "Copy Password", "Delete Account")) { _, act ->
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        when (act) {
                            0 -> autofillAccount(acc)
                            1 -> loadInActiveTab("https://${acc.domain}")
                            2 -> { cm.setPrimaryClip(ClipData.newPlainText("user", acc.username)); toast("Copied username") }
                            3 -> { cm.setPrimaryClip(ClipData.newPlainText("pass", acc.password)); toast("Copied password") }
                            4 -> { BrowserAccountsStore.deleteAccount(this, acc.id); toast("Deleted account") }
                        }
                    }.show()
            }
            .setNegativeButton("Close", null).show()
    }

    private fun openAddAccountDialog(prefillDomain: String) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(6))
        }
        val dEt = EditText(this).apply { hint = "Website (e.g. google.com)"; setText(prefillDomain); setSingleLine(true) }
        val uEt = EditText(this).apply { hint = "Email or username"; setSingleLine(true) }
        val pEt = EditText(this).apply { hint = "Password"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; setSingleLine(true) }
        wrap.addView(dEt); wrap.addView(uEt); wrap.addView(pEt)
        AlertDialog.Builder(this).setTitle("Save Account (Encrypted)")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                val d = BrowserAccountsStore.extractDomain(dEt.text.toString())
                val u = uEt.text.toString().trim()
                val pw = pEt.text.toString()
                if (d.isEmpty() || u.isEmpty() || pw.isEmpty()) return@setPositiveButton toast("Fill in site, username and password")
                BrowserAccountsStore.saveAccount(this, d, u, pw)
                toast("Saved login for $d")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun autofillAccount(acc: BrowserAccountsStore.SavedAccount) {
        val wv = tabs.getOrNull(activeTabIdx)?.webView ?: return toast("Open the website first")
        val uEsc = JSONObject.quote(acc.username)
        val pEsc = JSONObject.quote(acc.password)
        val js = "(function(){var pw=document.querySelector('input[type=password]');var u=document.querySelector('input[type=email],input[name*=user i],input[name*=email i],input[name*=login i],input[type=text]');var set=function(el,v){if(!el)return false;el.focus();el.value=v;el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));return true;};var a=set(u,$uEsc);var b=set(pw,$pEsc);return (a||b)?'OK':'NO';})();"
        wv.evaluateJavascript(js) { res ->
            toast(if (res?.contains("OK") == true) "Autofilled ${acc.username}" else "No login fields detected on this page")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == REQ_FILE_CHOOSER) {
            val uris: Array<Uri>? = if (res == RESULT_OK && data != null) {
                WebChromeClient.FileChooserParams.parseResult(res, data)
                    ?: data.data?.let { arrayOf(it) }
            } else null
            fileUploadCb?.onReceiveValue(uris)
            fileUploadCb = null
        }
    }

    override fun onPause() {
        runCatching { CookieManager.getInstance().flush() }
        super.onPause()
    }

    private fun loadBookmarks(): List<Pair<String, String>> {
        val raw = U.prefs(this).getString("mwcb_bookmarks", null)
        if (raw.isNullOrBlank()) {
            return listOf(
                "DuckDuckGo Private Search" to "https://duckduckgo.com",
                "Internet Archive" to "https://archive.org",
                "APKMirror" to "https://www.apkmirror.com",
                "GitHub Releases" to "https://github.com",
                "Wikimedia Commons" to "https://commons.wikimedia.org"
            )
        }
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                o.getString("t") to o.getString("u")
            }
        }.getOrDefault(emptyList())
    }

    private fun addBookmark(title: String, url: String) {
        val list = loadBookmarks().toMutableList()
        if (list.none { it.second == url }) {
            list.add(0, title to url)
            val arr = JSONArray()
            list.take(30).forEach { (t, u) -> arr.put(JSONObject().put("t", t).put("u", u)) }
            U.prefs(this).edit().putString("mwcb_bookmarks", arr.toString()).apply()
        }
    }

    private fun wipePrivateData(silent: Boolean) {
        tabs.forEach { t ->
            t.webView?.clearCache(true)
            t.webView?.clearHistory()
            t.webView?.clearFormData()
        }
        runCatching { CookieManager.getInstance().removeAllCookies(null) }
        runCatching { CookieManager.getInstance().flush() }
        runCatching { WebStorage.getInstance().deleteAllData() }
        if (!silent) toast("Private cookies, cache & history wiped")
    }

    private fun hideKeyboard() {
        runCatching {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(urlEt.windowToken, 0)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            customVideoView != null -> tabs.getOrNull(activeTabIdx)?.webView?.webChromeClient?.onHideCustomView()
            dlPanelOpen -> toggleDownloads(false)
            tabs.getOrNull(activeTabIdx)?.webView?.canGoBack() == true -> tabs[activeTabIdx].webView?.goBack()
            homeView.visibility != View.VISIBLE -> showHome(true)
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        runCatching { mediaDialogRef?.dismiss() }
        mediaDialogRef = null
        MwcDownloadEngine.removeListener(dlListener)
        if (autoWipeOnExit || incognitoMode) wipePrivateData(silent = true) else runCatching { CookieManager.getInstance().flush() }
        tabs.forEach { runCatching { it.webView?.destroy() } }
        tabs.clear()
        super.onDestroy()
    }
}
