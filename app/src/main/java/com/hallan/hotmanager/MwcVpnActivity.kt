package com.hallan.hotmanager

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * MWCvpn Home Screen:
 *  - Built-in V2Ray/Xray Core bridge (`app/libs/libv2ray.aar` or Android 10+ HTTP Proxy fallback)
 *  - Mapped & wired DNS Shield, DNSTT (DNS Tunnel), SNI Tunnel, UDP Tunnel, and App Firewall
 *  - Built-in Check IP (Public IP, Country, ISP/ASN, Latency, DNS Test)
 *  - Built-in APN Settings Manager (Carrier/MCC-MNC reader, Presets, Custom APN vault & System APN link)
 *  - Camera QR Scan, Gallery QR Image Import, QR Save/Share PNG, Saved Configs on Home, Live Speed Meter, Time Connected & Logs Page
 */
class MwcVpnActivity : BaseActivity() {

    companion object {
        private const val REQ_VPN = 812
        private const val REQ_NOTIF = 813
        private const val REQ_QR_IMAGE = 814
    }

    private lateinit var body: LinearLayout
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var timeConnectedVal: TextView
    private lateinit var downSpeedVal: TextView
    private lateinit var upSpeedVal: TextView
    private lateinit var totalDataVal: TextView
    private lateinit var connectBtn: TextView
    private lateinit var stopBtn: TextView

    private val main = Handler(Looper.getMainLooper())
    private var selectedMode = MwcVpnEngine.Mode.V2RAY_CORE
    private var appSearch = ""
    private var pendingModeToStart: MwcVpnEngine.Mode? = null

    private data class AppRow(val pkg: String, val label: String, val system: Boolean)
    private var cachedApps: List<AppRow>? = null
    private var loadingApps = false

    // MWC Cyber Neon palette matching R.drawable.mwcvpn_bg
    private val cyberSurface = Color.parseColor("#CC0A1020")
    private val cyberInner = Color.parseColor("#D9060913")
    private val cyberText = Color.parseColor("#F0F7FF")
    private val cyberSub = Color.parseColor("#9FB8D6")
    private val cyberCyan = Color.parseColor("#00D4FF")
    private val cyberPurple = Color.parseColor("#9333EA")

    private fun cyberCardBg(radiusDp: Int = 14, strokeColor: Int = 0x4400D4FF, fill: Int = cyberSurface) = GradientDrawable().apply {
        cornerRadius = U.dp(this@MwcVpnActivity, radiusDp).toFloat()
        setColor(fill)
        setStroke(U.dp(this@MwcVpnActivity, 1), strokeColor)
    }

    private val tick = object : Runnable {
        override fun run() {
            updateLiveHero()
            if (MwcVpnEngine.connected || MwcVpnEngine.connecting) {
                main.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        selectedMode = if (MwcVpnEngine.connected) MwcVpnEngine.activeMode else MwcVpnEngine.getMode(this)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        MwcVpnEngine.onChange = {
            if (!isFinishing && !isDestroyed) updateLiveHero()
        }
        updateLiveHero()
        main.removeCallbacks(tick)
        if (MwcVpnEngine.connected || MwcVpnEngine.connecting) {
            main.postDelayed(tick, 1000L)
        }
    }

    override fun onPause() {
        MwcVpnEngine.onChange = null
        main.removeCallbacks(tick)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        when (req) {
            REQ_VPN -> {
                val mode = pendingModeToStart ?: selectedMode
                pendingModeToStart = null
                if (res == RESULT_OK) startServiceNow(mode)
                else toast("VPN permission denied")
            }
            REQ_QR_IMAGE -> {
                val uri = data?.data
                if (res == RESULT_OK && uri != null) decodeQrImageUri(uri)
            }
        }
    }

    private fun buildUi() {
        val frame = FrameLayout(this)

        // Layer 1: Full-bleed MWC Cyber Wallpaper (IMG-20261224-WA0011 -> mwcvpn_bg)
        frame.addView(ImageView(this).apply {
            setImageResource(R.drawable.mwcvpn_bg)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, FrameLayout.LayoutParams(-1, -1))

        // Layer 2: Translucent cyan/purple dark vignette for crisp readability
        frame.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#BA050814"),
                    Color.parseColor("#8C090C1C"),
                    Color.parseColor("#DB040711")
                )
            )
        }, FrameLayout.LayoutParams(-1, -1))

        // Layer 3: Foreground Header + Scroll Content (transparent over artwork)
        val root = newRoot(
            "MWCvpn",
            listOf(
                "home" to { openHallanHome() },
                "doc" to { startActivity(Intent(this, MwcVpnLogsActivity::class.java)) },
                "info" to { showGuideDialog() },
                "globe" to { startActivity(Intent(this, MwcBrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
            )
        ).apply {
            setBackgroundColor(Color.TRANSPARENT)
            getChildAt(0)?.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#E6040A18"), Color.parseColor("#E6220B44"))
            )
        }

        val scroll = ScrollView(this).apply { isFillViewport = true }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 28))
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        frame.addView(root, FrameLayout.LayoutParams(-1, -1))

        setContentView(frame)
        frame.setBackgroundColor(Color.parseColor("#050814"))
        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false }
        renderContent()
    }

    private fun renderContent() {
        val t = Th.cur
        body.removeAllViews()

        // Status Banner
        val corePresent = MwcV2RayCoreBridge.isCorePresent()
        val bannerColor = if (corePresent) "#10B981" else "#F59E0B"
        body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 8))
            background = GradientDrawable().apply {
                cornerRadius = U.dp(this@MwcVpnActivity, 12).toFloat()
                setColor(if (t.dark) Color.parseColor(if (corePresent) "#102820" else "#2B2110") else Color.parseColor(if (corePresent) "#E6F7EF" else "#FEF3C7"))
                setStroke(U.dp(this@MwcVpnActivity, 1), Color.parseColor(bannerColor))
            }
            setOnClickListener { showGuideDialog() }
            addView(Icons.view(this@MwcVpnActivity, "shield", 18, Color.parseColor(bannerColor)))
            addView(TextView(this@MwcVpnActivity).apply {
                text = if (corePresent) {
                    "V2Ray Core (${MwcV2RayCoreBridge.coreVersion()}) + DNS/SNI/UDP Ready"
                } else {
                    "DNS Shield, SNI, UDP & Firewall active (No VPS) · Drop libv2ray.aar for V2Ray"
                }
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(if (t.dark) (if (corePresent) "#6EE7B7" else "#FCD34D") else (if (corePresent) "#047857" else "#92400E")))
                setPadding(U.dp(this@MwcVpnActivity, 8), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 10) })

        // Hero Card: MWC Badge + Status + Time Connected + Speed Meter + Connect/Stop Buttons
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 16), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 16), U.dp(this@MwcVpnActivity, 14))
            background = cyberCardBg(18, 0x7700D4FF)
        }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val mwcBadge = ImageView(this).apply {
            setImageResource(R.drawable.mwcvpn_bg)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = U.dp(this@MwcVpnActivity, 11).toFloat()
                setColor(cyberInner)
                setStroke(U.dp(this@MwcVpnActivity, 1), cyberCyan)
            }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        statusRow.addView(mwcBadge, LinearLayout.LayoutParams(U.dp(this, 42), U.dp(this, 42)).apply { rightMargin = U.dp(this@MwcVpnActivity, 10) })

        statusDot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#64748B")) }
        }
        statusRow.addView(statusDot, LinearLayout.LayoutParams(U.dp(this, 9), U.dp(this, 9)).apply { rightMargin = U.dp(this@MwcVpnActivity, 7) })

        val statusTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusTitle = TextView(this).apply { textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText) }
        statusSub = TextView(this).apply { textSize = 11.5f; setTextColor(cyberSub); maxLines = 2 }
        statusTextCol.addView(statusTitle)
        statusTextCol.addView(statusSub)
        statusRow.addView(statusTextCol, LinearLayout.LayoutParams(0, -2, 1f))

        timeConnectedVal = TextView(this).apply {
            text = "00:00:00"
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(cyberText)
            setPadding(U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 5), U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 5))
            background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 10).toFloat(); setColor(cyberInner) }
        }
        statusRow.addView(timeConnectedVal)
        heroCard.addView(statusRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 12) })

        // Speed Meter Row
        val meterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dBox = makeMetricBox("DOWNLOAD ↓", "0 B/s", Color.parseColor("#10B981"))
        val uBox = makeMetricBox("UPLOAD ↑", "0 B/s", Color.parseColor("#3B82F6"))
        val tBox = makeMetricBox("TOTAL DATA", "0 B", cyberCyan)
        downSpeedVal = dBox.second
        upSpeedVal = uBox.second
        totalDataVal = tBox.second
        meterRow.addView(dBox.first, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 6) })
        meterRow.addView(uBox.first, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 6) })
        meterRow.addView(tBox.first, LinearLayout.LayoutParams(0, -2, 1f))
        heroCard.addView(meterRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 12) })

        // Explicit Connect & Stop Buttons
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        connectBtn = TextView(this).apply {
            text = "CONNECT"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, U.dp(this@MwcVpnActivity, 12), 0, U.dp(this@MwcVpnActivity, 12))
            background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 12).toFloat(); setColor(Color.parseColor("#10B981")) }
            setOnClickListener { onConnectTap() }
        }
        stopBtn = TextView(this).apply {
            text = "STOP"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, U.dp(this@MwcVpnActivity, 12), 0, U.dp(this@MwcVpnActivity, 12))
            background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 12).toFloat(); setColor(Color.parseColor("#EF4444")) }
            setOnClickListener { onStopTap() }
        }
        btnRow.addView(connectBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 8) })
        btnRow.addView(stopBtn, LinearLayout.LayoutParams(0, -2, 1f))
        heroCard.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

        // Return to Hallan Hot Manager Home while keeping VPN service active
        val homePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 9), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 9))
            background = GradientDrawable().apply {
                cornerRadius = U.dp(this@MwcVpnActivity, 11).toFloat()
                setColor(cyberInner)
                setStroke(U.dp(this@MwcVpnActivity, 1), 0x6600D4FF)
            }
            setOnClickListener { openHallanHome() }
            addView(Icons.view(this@MwcVpnActivity, "home", 16, cyberCyan))
            addView(TextView(this@MwcVpnActivity).apply {
                text = "Hallan Home (Keep VPN Running)"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(cyberCyan)
                setPadding(U.dp(this@MwcVpnActivity, 7), 0, 0, 0)
            })
        }
        heroCard.addView(homePill, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@MwcVpnActivity, 8) })

        body.addView(heroCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 10) })

        // Quick Tools Grid (2 rows x 3 cols): Scan QR · QR Image · Paste · Check IP · APN Settings · Logs
        val quickGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val quickItems = listOf(
            Triple("search", "Scan QR") { scanQrCamera() },
            Triple("image", "QR Image") { pickQrImage() },
            Triple("paste", "Paste Config") { showPasteConfigDialog() },
            Triple("globe", "Check IP") { runCheckIpDialog() },
            Triple("sliders", "APN Settings") { showBuiltInApnDialog() },
            Triple("doc", "VPN Logs") { startActivity(Intent(this, MwcVpnLogsActivity::class.java)) }
        )
        for (r in 0 until 2) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 3) {
                val (icon, label, action) = quickItems[r * 3 + c]
                val chip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(U.dp(this@MwcVpnActivity, 6), U.dp(this@MwcVpnActivity, 9), U.dp(this@MwcVpnActivity, 6), U.dp(this@MwcVpnActivity, 9))
                    background = cyberCardBg(11, 0x4D9333EA)
                    setOnClickListener { action() }
                    addView(Icons.view(this@MwcVpnActivity, icon, 16, cyberCyan))
                    addView(TextView(this@MwcVpnActivity).apply {
                        text = label
                        textSize = 11f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(cyberText)
                        setPadding(U.dp(this@MwcVpnActivity, 5), 0, 0, 0)
                        maxLines = 1
                    })
                }
                row.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (c < 2) rightMargin = U.dp(this@MwcVpnActivity, 6)
                })
            }
            quickGrid.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (r == 0) bottomMargin = U.dp(this@MwcVpnActivity, 6)
            })
        }
        body.addView(quickGrid, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 12) })

        // Horizontal Scrollable Tunnel Modes: V2Ray Core · DNS Shield · DNSTT · SNI Tunnel · UDP Tunnel · App Firewall
        val modeScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        MwcVpnEngine.Mode.values().forEachIndexed { idx, mode ->
            val active = selectedMode == mode
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(U.dp(this@MwcVpnActivity, 13), U.dp(this@MwcVpnActivity, 9), U.dp(this@MwcVpnActivity, 13), U.dp(this@MwcVpnActivity, 9))
                background = GradientDrawable().apply {
                    cornerRadius = U.dp(this@MwcVpnActivity, 12).toFloat()
                    setColor(if (active) 0x4400D4FF else cyberSurface)
                    setStroke(U.dp(this@MwcVpnActivity, if (active) 2 else 1), if (active) cyberCyan else 0x449333EA)
                }
                setOnClickListener {
                    selectedMode = mode
                    MwcVpnEngine.setMode(this@MwcVpnActivity, mode)
                    if (mode == MwcVpnEngine.Mode.APP_FIREWALL && cachedApps == null) loadInstalledApps()
                    renderContent()
                }
                addView(TextView(this@MwcVpnActivity).apply {
                    text = mode.label
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(if (active) t.text else t.sub)
                })
            }
            modeRow.addView(tab, LinearLayout.LayoutParams(-2, -2).apply {
                if (idx < MwcVpnEngine.Mode.values().lastIndex) rightMargin = U.dp(this@MwcVpnActivity, 6)
            })
        }
        modeScroll.addView(modeRow)
        body.addView(modeScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 12) })

        // Mode-Specific Section
        when (selectedMode) {
            MwcVpnEngine.Mode.V2RAY_CORE -> {
                buildRoutingMapCard()
                buildSavedConfigsSection(showExternalTools = true)
            }
            MwcVpnEngine.Mode.DNS_SHIELD -> {
                buildDnsShieldSection()
                buildSavedConfigsSection(showExternalTools = false)
            }
            MwcVpnEngine.Mode.DNSTT -> buildDnsttSection()
            MwcVpnEngine.Mode.SNI_TUNNEL -> buildSniSection()
            MwcVpnEngine.Mode.UDP_TUNNEL -> buildUdpSection()
            MwcVpnEngine.Mode.APP_FIREWALL -> buildFirewallSection()
        }

        updateLiveHero()
    }

    /**
     * Global DNS, MTU, SNI Override, UDP Relay, Check IP & APN Settings Routing Map Card.
     */
    private fun buildRoutingMapCard() {
        val t = Th.cur
        val (dns1, dnsName) = MwcVpnEngine.resolveDns(this)
        val (_, dns2) = MwcVpnEngine.resolveDnsPair(this)
        val mtu = MwcVpnEngine.getMtu(this)
        val sniOvr = MwcVpnEngine.getSniOverride(this)
        val udpOn = MwcVpnEngine.isUdpEnabled(this)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 10))
            background = cyberCardBg(14)
        }
        card.addView(actionRow("DNS & MTU", "$dnsName ($dns1 / $dns2) · MTU $mtu", "Edit") { showDnsPickerDialog() })
        card.addView(divider())
        card.addView(actionRow("Global SNI Override", if (sniOvr.isBlank()) "Auto from node config" else sniOvr, "Set") { showSniOverrideDialog() })
        card.addView(divider())

        val udpRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@MwcVpnActivity, 7), 0, U.dp(this@MwcVpnActivity, 7))
        }
        udpRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MwcVpnActivity).apply {
                text = "UDP Forwarding"; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText)
            })
            addView(TextView(this@MwcVpnActivity).apply {
                text = "Enable UDP over SOCKS5/V2Ray for calls & games"; textSize = 11f; setTextColor(cyberSub)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        udpRow.addView(Switch(this).apply {
            isChecked = udpOn
            setOnCheckedChangeListener { _, checked ->
                MwcVpnEngine.setUdpEnabled(this@MwcVpnActivity, checked)
                toast(if (checked) "UDP forwarding enabled" else "UDP forwarding disabled")
            }
        })
        card.addView(udpRow)
        card.addView(divider())
        card.addView(actionRow("Check Public IP & Geo", "Inspect IP, Country, ISP, Latency & DNS", "Check") { runCheckIpDialog() })
        card.addView(divider())
        card.addView(actionRow("Built-in APN Settings", "Carrier info, IPv4/Proxy APN presets & System APN", "Open") { showBuiltInApnDialog() })

        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 12) })
    }

    private fun buildDnsttSection() {
        val t = Th.cur
        val cfg = MwcVpnEngine.getDnsttConfig(this)
        val hasBin = MwcDnsttTunnel(this).hasBinary()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12))
            background = cyberCardBg(14)
        }
        card.addView(TextView(this).apply {
            text = "DNSTT (DNS Tunnel) · ${if (hasBin) "libdnstt.so Ready" else "Add libdnstt.so for live tunnel"}"
            textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(if (hasBin) Color.parseColor("#10B981") else t.text)
            setPadding(0, 0, 0, U.dp(this@MwcVpnActivity, 8))
        })

        val resEt = styledInput("Resolver (e.g. 1.1.1.1:53 or https://dns.google/dns-query)", cfg.resolver)
        val domEt = styledInput("Tunnel Domain (e.g. t.example.com)", cfg.domain)
        val keyEt = styledInput("Server Public Key (64-char hex)", cfg.pubkeyHex)
        val dohCb = CheckBox(this).apply {
            text = "Use DNS-over-HTTPS (-doh) instead of UDP (-udp)"
            isChecked = cfg.useDoh
            setTextColor(cyberText)
        }

        card.addView(resEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(domEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(keyEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 6) })
        card.addView(dohCb, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 10) })

        val saveConnect = fun(startNow: Boolean) {
            val newCfg = MwcVpnEngine.DnsttConfig(
                resolver = resEt.text.toString().trim().ifEmpty { "1.1.1.1:53" },
                domain = domEt.text.toString().trim(),
                pubkeyHex = keyEt.text.toString().trim(),
                useDoh = dohCb.isChecked
            )
            MwcVpnEngine.setDnsttConfig(this, newCfg)
            if (newCfg.domain.isNotBlank()) {
                val uri = "dnstt://${Uri.encode(newCfg.domain)}?resolver=${Uri.encode(newCfg.resolver)}&domain=${Uri.encode(newCfg.domain)}&pubkey=${Uri.encode(newCfg.pubkeyHex)}#DNSTT-${Uri.encode(newCfg.domain)}"
                MwcV2RayConfig.parseUri(uri)?.let { MwcV2RayConfig.saveNode(this, it, selectNow = true) }
            }
            if (startNow) startVpnFlow(MwcVpnEngine.Mode.DNSTT)
            else { renderContent(); toast("Saved DNSTT config to Home") }
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(pillActionBtn("Save to Home", cyberCyan) { saveConnect(false) }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 8) })
        btnRow.addView(pillActionBtn("Connect DNSTT", Color.parseColor("#10B981")) { saveConnect(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(btnRow)
        body.addView(card)
    }

    private fun buildSniSection() {
        val t = Th.cur
        val cfg = MwcVpnEngine.getSniConfig(this)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12))
            background = cyberCardBg(14)
        }
        card.addView(TextView(this).apply {
            text = "Built-in TLS SNI Tunnel (Pure Kotlin · No extra .so needed)"
            textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#10B981"))
            setPadding(0, 0, 0, U.dp(this@MwcVpnActivity, 8))
        })

        val hostEt = styledInput("Server IP / Host (e.g. your.server.com)", cfg.remoteHost)
        val portEt = styledInput("Port (e.g. 443)", cfg.remotePort.toString(), numeric = true)
        val sniEt = styledInput("SNI Bug Host (e.g. m.youtube.com / cdn.host.com)", cfg.sniHost)
        val alpnEt = styledInput("ALPN (e.g. http/1.1 or h2,http/1.1)", cfg.alpn)
        val payEt = styledInput("HTTP Payload (optional: GET / HTTP/1.1[crlf]Host: [sni][crlf][crlf])", cfg.payload, multi = true)
        val insecCb = CheckBox(this).apply { text = "Allow insecure / self-signed TLS certs"; isChecked = cfg.allowInsecure; setTextColor(cyberText) }

        card.addView(hostEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(portEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(sniEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(alpnEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(payEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 6) })
        card.addView(insecCb, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 10) })

        val saveConnect = fun(startNow: Boolean) {
            val h = hostEt.text.toString().trim()
            val p = portEt.text.toString().trim().toIntOrNull()?.coerceIn(1, 65535) ?: 443
            val s = sniEt.text.toString().trim()
            val newCfg = MwcVpnEngine.SniConfig(h, p, s, alpnEt.text.toString().trim(), payEt.text.toString(), insecCb.isChecked)
            MwcVpnEngine.setSniConfig(this, newCfg)
            if (h.isNotEmpty()) {
                val uri = "sni://$h:$p?sni=${Uri.encode(s)}&alpn=${Uri.encode(newCfg.alpn)}&payload=${Uri.encode(newCfg.payload)}#SNI-${Uri.encode(s.ifEmpty { h })}"
                MwcV2RayConfig.parseUri(uri)?.let { MwcV2RayConfig.saveNode(this, it, selectNow = true) }
            }
            if (startNow) startVpnFlow(MwcVpnEngine.Mode.SNI_TUNNEL)
            else { renderContent(); toast("Saved SNI config to Home") }
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(pillActionBtn("Save to Home", cyberCyan) { saveConnect(false) }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 8) })
        btnRow.addView(pillActionBtn("Connect SNI", Color.parseColor("#10B981")) { saveConnect(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(btnRow)
        body.addView(card)
    }

    private fun buildUdpSection() {
        val t = Th.cur
        val cfg = MwcVpnEngine.getUdpConfig(this)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12))
            background = cyberCardBg(14)
        }
        card.addView(TextView(this).apply {
            text = "Built-in UDP Tunnel & Relay (127.0.0.1:${MwcUdpTunnel.LOCAL_UDP_PORT})"
            textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#10B981"))
            setPadding(0, 0, 0, U.dp(this@MwcVpnActivity, 8))
        })

        val hostEt = styledInput("UDP Server IP / Host (e.g. udp.server.com)", cfg.remoteHost)
        val portEt = styledInput("UDP Port (e.g. 36712 or 53)", cfg.remotePort.toString(), numeric = true)
        val userEt = styledInput("Username / Auth (optional)", cfg.username)
        val passEt = styledInput("Password / Key (optional)", cfg.password)
        val obfsEt = styledInput("Obfs / Secret (optional)", cfg.obfs)

        card.addView(hostEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(portEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(userEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(passEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        card.addView(obfsEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 10) })

        val saveConnect = fun(startNow: Boolean) {
            val h = hostEt.text.toString().trim()
            val p = portEt.text.toString().trim().toIntOrNull()?.coerceIn(1, 65535) ?: 36712
            val newCfg = MwcVpnEngine.UdpConfig(h, p, userEt.text.toString().trim(), passEt.text.toString(), obfsEt.text.toString().trim(), true)
            MwcVpnEngine.setUdpConfig(this, newCfg)
            if (h.isNotEmpty()) {
                val uri = "udp://${Uri.encode(newCfg.username)}:${Uri.encode(newCfg.password)}@$h:$p?obfs=${Uri.encode(newCfg.obfs)}#UDP-$h:$p"
                MwcV2RayConfig.parseUri(uri)?.let { MwcV2RayConfig.saveNode(this, it, selectNow = true) }
            }
            if (startNow) startVpnFlow(MwcVpnEngine.Mode.UDP_TUNNEL)
            else { renderContent(); toast("Saved UDP config to Home") }
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(pillActionBtn("Save to Home", cyberCyan) { saveConnect(false) }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 6) })
        btnRow.addView(pillActionBtn("Ping UDP", Color.parseColor("#3B82F6")) {
            val h = hostEt.text.toString().trim()
            val p = portEt.text.toString().trim().toIntOrNull() ?: 36712
            if (h.isEmpty()) toast("Enter UDP server host")
            else {
                toast("Probing UDP $h:$p...")
                Thread {
                    val ms = MwcV2RayConfig.tcpPing(h, p, 2500)
                    runOnUiThread {
                        toast(if (ms > 0) "Server reachable in $ms ms" else "UDP/TCP probe sent (stateless UDP servers often stay silent)")
                    }
                }.start()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 6) })
        btnRow.addView(pillActionBtn("Connect UDP", Color.parseColor("#10B981")) { saveConnect(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(btnRow)
        body.addView(card)
    }

    /**
     * Shows saved/added configs directly on the MWCvpn home screen!
     */
    private fun buildSavedConfigsSection(showExternalTools: Boolean) {
        val t = Th.cur
        val nodes = MwcV2RayConfig.listNodes(this)
        val activeId = MwcV2RayConfig.getActiveNodeId(this) ?: nodes.firstOrNull()?.id

        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@MwcVpnActivity, 2), 0, U.dp(this@MwcVpnActivity, 6))
        }
        hdr.addView(TextView(this).apply {
            text = "Saved Configs (${nodes.size})"
            textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (nodes.isNotEmpty()) {
            hdr.addView(TextView(this).apply {
                text = "Ping All"
                textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberCyan)
                setPadding(U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 3), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 3))
                setOnClickListener { pingAllNodes(nodes) }
            })
        }
        body.addView(hdr)

        if (nodes.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(U.dp(this@MwcVpnActivity, 16), U.dp(this@MwcVpnActivity, 18), U.dp(this@MwcVpnActivity, 16), U.dp(this@MwcVpnActivity, 18))
                background = cyberCardBg(14)
                addView(Icons.view(this@MwcVpnActivity, "shield", 28, t.sub))
                addView(TextView(this@MwcVpnActivity).apply {
                    text = "No configs added yet"
                    textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText)
                    setPadding(0, U.dp(this@MwcVpnActivity, 6), 0, U.dp(this@MwcVpnActivity, 3))
                })
                addView(TextView(this@MwcVpnActivity).apply {
                    text = "Import vmess://, vless://, trojan://, ss://, dnstt://, sni://, or udp:// via Scan QR, QR Image, or Paste."
                    textSize = 12f; setTextColor(cyberSub); gravity = Gravity.CENTER
                })
            }
            body.addView(emptyCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 12) })
        } else {
            nodes.forEach { node ->
                val isSelected = node.id == activeId
                val protoColor = when (node.protocol) {
                    "VLESS" -> Color.parseColor("#8B5CF6")
                    "VMESS" -> Color.parseColor("#3B82F6")
                    "TROJAN" -> Color.parseColor("#EC4899")
                    "DNSTT" -> Color.parseColor("#14B8A6")
                    "SNI" -> Color.parseColor("#10B981")
                    "UDP" -> Color.parseColor("#06B6D4")
                    else -> Color.parseColor("#F59E0B")
                }
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 10))
                    background = GradientDrawable().apply {
                        cornerRadius = U.dp(this@MwcVpnActivity, 13).toFloat()
                        setColor(if (isSelected) (Color.parseColor("#10B981") and 0xFFFFFF) or 0x1A000000 else cyberSurface)
                        setStroke(
                            U.dp(this@MwcVpnActivity, if (isSelected) 2 else 1),
                            if (isSelected) cyberCyan else 0x449333EA
                        )
                    }
                    setOnClickListener {
                        MwcV2RayConfig.setActiveNodeId(this@MwcVpnActivity, node.id)
                        selectedMode = when (node.protocol) {
                            "DNSTT" -> MwcVpnEngine.Mode.DNSTT
                            "SNI" -> MwcVpnEngine.Mode.SNI_TUNNEL
                            "UDP" -> MwcVpnEngine.Mode.UDP_TUNNEL
                            else -> MwcVpnEngine.Mode.V2RAY_CORE
                        }
                        MwcVpnEngine.setMode(this@MwcVpnActivity, selectedMode)
                        renderContent()
                        toast("Selected: ${node.remark}")
                    }
                }

                val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                topRow.addView(TextView(this).apply {
                    text = node.protocol
                    textSize = 9.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(protoColor)
                    setPadding(U.dp(this@MwcVpnActivity, 7), U.dp(this@MwcVpnActivity, 2), U.dp(this@MwcVpnActivity, 7), U.dp(this@MwcVpnActivity, 2))
                    background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 6).toFloat(); setColor((protoColor and 0xFFFFFF) or 0x24000000) }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@MwcVpnActivity, 8) })

                topRow.addView(TextView(this).apply {
                    text = node.remark; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText); maxLines = 1
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (isSelected) topRow.addView(Icons.view(this, "check", 16, Color.parseColor("#10B981")))
                card.addView(topRow)

                val subRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, U.dp(this@MwcVpnActivity, 4), 0, U.dp(this@MwcVpnActivity, 6))
                }
                subRow.addView(TextView(this).apply {
                    text = "${node.host}:${node.port} · ${node.network}/${node.security}"; textSize = 11f; setTextColor(cyberSub); maxLines = 1
                }, LinearLayout.LayoutParams(0, -2, 1f))
                val pingText = if (node.pingMs > 0) "${node.pingMs} ms" else "—"
                val pingColor = when {
                    node.pingMs in 1..180 -> Color.parseColor("#10B981")
                    node.pingMs in 181..450 -> Color.parseColor("#F59E0B")
                    node.pingMs > 450 -> Color.parseColor("#EF4444")
                    else -> t.sub
                }
                subRow.addView(TextView(this).apply {
                    text = pingText; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(pingColor)
                })
                card.addView(subRow)

                val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actionRow.addView(miniBtn("QR Save") { showNodeQrDialog(node) })
                actionRow.addView(miniBtn("Ping") { pingSingleNode(node) })
                actionRow.addView(miniBtn("JSON") { showXrayJsonDialog(node) })
                actionRow.addView(miniBtn("More") { showNodeMenu(node) })
                card.addView(actionRow)

                body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
            }
        }

        if (showExternalTools) {
            body.addView(sectionTitle("Subscriptions & Companion Apps"))
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 6), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 6))
                background = cyberCardBg(14)
            }
            val subs = MwcV2RayConfig.listSubscriptions(this)
            card.addView(actionRow("Subscriptions (${subs.size})", "Add or refresh V2Ray subscription URLs", "Manage") { showSubscriptionDialog() })
            card.addView(divider())
            card.addView(actionRow("Open in v2rayNG / Hiddify", "Launch external Xray client with saved link", "Launch") { showExternalClientsDialog() })
            body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 12) })
        }
    }

    private fun buildDnsShieldSection() {
        val t = Th.cur
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 10))
            background = cyberCardBg(14)
        }
        val (dns1, dnsName) = MwcVpnEngine.resolveDns(this)
        val (_, dns2) = MwcVpnEngine.resolveDnsPair(this)
        card.addView(actionRow("DNS & MTU", "$dnsName ($dns1 / $dns2) · MTU ${MwcVpnEngine.getMtu(this)}", "Change") { showDnsPickerDialog() })
        card.addView(divider())

        val adRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@MwcVpnActivity, 8), 0, U.dp(this@MwcVpnActivity, 8))
        }
        adRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MwcVpnActivity).apply { text = "Ad & Tracker Blocker"; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText) })
            addView(TextView(this@MwcVpnActivity).apply { text = "Blocks ${MwcVpnEngine.BUILTIN_BLOCK_DOMAINS.size}+ ad & tracker domains"; textSize = 11f; setTextColor(cyberSub) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        adRow.addView(Switch(this).apply {
            isChecked = MwcVpnEngine.isAdBlockEnabled(this@MwcVpnActivity)
            setOnCheckedChangeListener { _, checked -> MwcVpnEngine.setAdBlockEnabled(this@MwcVpnActivity, checked) }
        })
        card.addView(adRow)
        card.addView(divider())
        card.addView(actionRow("Custom Blocklist", "${MwcVpnEngine.getCustomBlocklist(this).size} blocked domain(s)", "Edit") { showDomainListDialog(true) })
        card.addView(divider())
        card.addView(actionRow("Allowlist", "${MwcVpnEngine.getAllowlist(this).size} allowed domain(s)", "Edit") { showDomainListDialog(false) })
        card.addView(divider())
        card.addView(actionRow("Blocked / Allowed Stats", "Blocked: ${MwcVpnEngine.dnsBlocked.get()} · Allowed: ${MwcVpnEngine.dnsAllowed.get()}", "Logs") {
            startActivity(Intent(this, MwcVpnLogsActivity::class.java))
        })
        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 14) })
    }

    private fun buildFirewallSection() {
        val t = Th.cur
        val selected = MwcVpnEngine.getFirewallApps(this).toMutableSet()

        val infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 14), U.dp(this@MwcVpnActivity, 12))
            background = cyberCardBg(14)
        }
        infoCard.addView(TextView(this).apply { text = "No-Root App Firewall (${selected.size} blocked)"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText) })
        infoCard.addView(TextView(this).apply {
            text = "Checked apps have Wi-Fi & mobile data blocked locally (no VPS, no root)."; textSize = 12f; setTextColor(cyberSub)
            setPadding(0, U.dp(this@MwcVpnActivity, 4), 0, U.dp(this@MwcVpnActivity, 8))
        })
        val searchEt = styledInput("Search installed apps...", appSearch)
        infoCard.addView(searchEt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 8) })
        infoCard.addView(pillActionBtn("Save Rules & Start Firewall", cyberCyan) {
            MwcVpnEngine.setFirewallApps(this, selected)
            if (selected.isEmpty()) toast("Select at least 1 app") else startVpnFlow(MwcVpnEngine.Mode.APP_FIREWALL)
        }, LinearLayout.LayoutParams(-1, -2))
        body.addView(infoCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@MwcVpnActivity, 10) })

        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 8))
            background = cyberCardBg(14)
        }
        body.addView(listBox, LinearLayout.LayoutParams(-1, -2))

        fun fill(filter: String) {
            listBox.removeAllViews()
            val apps = cachedApps ?: run {
                listBox.addView(TextView(this).apply { text = "Loading apps..."; textSize = 12.5f; setTextColor(cyberSub) })
                return
            }
            val q = filter.trim().lowercase(Locale.US)
            val filtered = apps.filter {
                q.isEmpty() || it.label.lowercase(Locale.US).contains(q) || it.pkg.lowercase(Locale.US).contains(q)
            }.sortedWith(compareByDescending<AppRow> { it.pkg in selected }.thenBy { it.system }.thenBy { it.label.lowercase(Locale.US) }).take(80)

            filtered.forEachIndexed { idx, app ->
                val cb = CheckBox(this).apply {
                    isChecked = app.pkg in selected
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(app.pkg) else selected.remove(app.pkg)
                        MwcVpnEngine.setFirewallApps(this@MwcVpnActivity, selected)
                    }
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, U.dp(this@MwcVpnActivity, 4), 0, U.dp(this@MwcVpnActivity, 4))
                    setOnClickListener { cb.isChecked = !cb.isChecked }
                }
                row.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MwcVpnActivity).apply { text = app.label + if (app.system) " (System)" else ""; textSize = 13f; setTextColor(cyberText); maxLines = 1 })
                    addView(TextView(this@MwcVpnActivity).apply { text = app.pkg; textSize = 10.5f; setTextColor(cyberSub); maxLines = 1 })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(cb)
                listBox.addView(row)
                if (idx < filtered.lastIndex) listBox.addView(divider())
            }
        }
        if (cachedApps == null) loadInstalledApps { fill(appSearch) }
        fill(appSearch)
        searchEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { appSearch = s?.toString().orEmpty(); fill(appSearch) }
        })
    }

    // ---- Built-in Check IP & APN Settings Dialogs ----

    private fun runCheckIpDialog() {
        val dlg = AlertDialog.Builder(this)
            .setTitle("Check IP & DNS")
            .setMessage("Checking public IP, country, ISP, latency, and DNS resolution...")
            .setNegativeButton("Close", null)
            .show()

        Thread {
            val res = MwcIpChecker.check(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val bodyMsg = if (res.isSuccess) {
                    val r = res.getOrThrow()
                    """
                    Public IP: ${r.publicIp}
                    Country: ${r.country}
                    City: ${r.city}
                    ISP: ${r.isp}
                    ASN: ${r.asn}
                    Latency: ${r.latencyMs} ms
                    DNS Test: ${r.dnsTest}
                    Network: ${r.networkType}
                    """.trimIndent()
                } else {
                    "Check failed:\n${res.exceptionOrNull()?.message ?: "No response"}"
                }
                dlg.setMessage(bodyMsg)
                if (res.isSuccess) {
                    val ip = res.getOrThrow().publicIp
                    dlg.setButton(AlertDialog.BUTTON_POSITIVE, "Copy IP") { _, _ -> copyText("Public IP", ip) }
                }
            }
        }.start()
    }

    private fun showBuiltInApnDialog() {
        val status = MwcApnManager.readCarrierStatus(this)
        val saved = MwcApnManager.listSavedProfiles(this)
        val all = saved + MwcApnManager.BUILTIN_PRESETS
        val rootAvail = MwcApnManager.hasRootBinary()

        val labels = all.map { p ->
            "${p.name} (${p.apn} · ${p.protocol})" + if (p.proxy.isNotBlank()) " [${p.proxy}:${p.port}]" else ""
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("APN Settings · ${if (rootAvail) "Root Detected" else "No Root"}")
            .setItems(labels) { _, which ->
                val p = all[which]
                AlertDialog.Builder(this)
                    .setTitle(p.name)
                    .setMessage("${p.note}\n\n${p.toCopyText()}")
                    .setPositiveButton("One-Tap Root Apply") { _, _ ->
                        toast("Applying APN via su...")
                        Thread {
                            val res = MwcApnManager.applyApnWithRoot(this, p)
                            runOnUiThread {
                                if (res.isSuccess) {
                                    toast(res.getOrThrow())
                                } else {
                                    AlertDialog.Builder(this)
                                        .setTitle("Root Required for Silent APN")
                                        .setMessage(res.exceptionOrNull()?.message ?: "Not rooted")
                                        .setPositiveButton("Copy APN") { _, _ -> copyText(p.name, p.toCopyText()) }
                                        .setNeutralButton("Open System APN") { _, _ ->
                                            if (!MwcApnManager.openSystemApnSettings(this)) toast("Open Settings -> Mobile Network -> APN")
                                        }
                                        .setNegativeButton("Close", null)
                                        .show()
                                }
                            }
                        }.start()
                    }
                    .setNeutralButton("Copy APN") { _, _ -> copyText(p.name, p.toCopyText()) }
                    .setNegativeButton("System APN") { _, _ ->
                        if (!MwcApnManager.openSystemApnSettings(this)) toast("Open Settings -> Mobile Network -> APN")
                    }
                    .show()
            }
            .setPositiveButton("Open System APN") { _, _ ->
                if (!MwcApnManager.openSystemApnSettings(this)) toast("Open Settings -> Mobile Network -> APN")
            }
            .setNeutralButton("+ New APN Profile") { _, _ -> showAddApnProfileDialog() }
            .setNegativeButton("Close", null)
            .show()
            .also { toast("${status.operatorName} · ${status.networkTransport} · ${if (rootAvail) "su ready" else "tap profile for Root/Copy"}") }
    }

    private fun showAddApnProfileDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 18), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 18), 0)
        }
        val nameEt = EditText(this).apply { hint = "Profile Name (e.g. MWC 4G VPN)"; setSingleLine(true) }
        val apnEt = EditText(this).apply { hint = "APN (e.g. internet)"; setSingleLine(true) }
        val proxyEt = EditText(this).apply { hint = "Proxy (optional, e.g. 127.0.0.1)"; setSingleLine(true) }
        val portEt = EditText(this).apply { hint = "Port (optional, e.g. 10809)"; setSingleLine(true) }
        val protoEt = EditText(this).apply { hint = "Protocol (IP, IPV6, or IPV4V6)"; setText("IP"); setSingleLine(true) }
        listOf(nameEt, apnEt, proxyEt, portEt, protoEt).forEach { box.addView(it) }

        AlertDialog.Builder(this)
            .setTitle("Create APN Profile")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val apn = apnEt.text.toString().trim().ifEmpty { "internet" }
                val prof = MwcApnManager.ApnProfile(
                    id = "apn_${System.currentTimeMillis()}",
                    name = nameEt.text.toString().trim().ifEmpty { "Custom APN ($apn)" },
                    apn = apn,
                    proxy = proxyEt.text.toString().trim(),
                    port = portEt.text.toString().trim(),
                    protocol = protoEt.text.toString().trim().uppercase(Locale.US).ifEmpty { "IP" },
                    note = "Custom saved APN profile"
                )
                MwcApnManager.saveProfile(this, prof)
                toast("Saved APN profile: ${prof.name}")
                showBuiltInApnDialog()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- Connect / Stop & Live Telemetry ----

    private fun onConnectTap() {
        when (selectedMode) {
            MwcVpnEngine.Mode.V2RAY_CORE -> if (MwcV2RayConfig.getActiveNode(this) == null) {
                toast("Import a config first"); showPasteConfigDialog(); return
            }
            MwcVpnEngine.Mode.DNSTT -> {
                val c = MwcVpnEngine.getDnsttConfig(this)
                if (c.domain.isBlank() || c.pubkeyHex.isBlank()) {
                    toast("Enter DNSTT Domain & Public Key"); return
                }
            }
            MwcVpnEngine.Mode.SNI_TUNNEL -> if (MwcVpnEngine.getSniConfig(this).remoteHost.isBlank()) {
                toast("Enter SNI Server Host"); return
            }
            MwcVpnEngine.Mode.UDP_TUNNEL -> if (MwcVpnEngine.getUdpConfig(this).remoteHost.isBlank()) {
                toast("Enter UDP Server Host"); return
            }
            MwcVpnEngine.Mode.APP_FIREWALL -> if (MwcVpnEngine.getFirewallApps(this).isEmpty()) {
                toast("Select at least 1 app to block"); return
            }
            MwcVpnEngine.Mode.DNS_SHIELD -> {}
        }
        startVpnFlow(selectedMode)
    }

    private fun onStopTap() {
        if (!MwcVpnEngine.connected && !MwcVpnEngine.connecting) {
            toast("MWCvpn is already stopped")
            return
        }
        MwcVpnService.stop(this)
        toast("Stopping MWCvpn...")
    }

    private fun startVpnFlow(mode: MwcVpnEngine.Mode) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
        val prep = VpnService.prepare(this)
        if (prep != null) {
            pendingModeToStart = mode
            @Suppress("DEPRECATION")
            startActivityForResult(prep, REQ_VPN)
        } else {
            startServiceNow(mode)
        }
    }

    private fun startServiceNow(mode: MwcVpnEngine.Mode) {
        MwcVpnEngine.setMode(this, mode)
        selectedMode = mode
        MwcVpnService.start(this, mode)
        main.removeCallbacks(tick)
        main.postDelayed(tick, 400L)
    }

    private fun updateLiveHero() {
        val connected = MwcVpnEngine.connected
        val connecting = MwcVpnEngine.connecting
        val mode = if (connected || connecting) MwcVpnEngine.activeMode else selectedMode

        val dotColor = when {
            connected -> Color.parseColor("#10B981")
            connecting -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#64748B")
        }
        statusDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor) }
        statusTitle.text = when {
            connected -> "Connected · ${mode.label}"
            connecting -> "Connecting ${mode.label}..."
            else -> "Disconnected"
        }
        statusSub.text = when {
            connected && (mode == MwcVpnEngine.Mode.V2RAY_CORE || mode == MwcVpnEngine.Mode.DNSTT || mode == MwcVpnEngine.Mode.SNI_TUNNEL || mode == MwcVpnEngine.Mode.UDP_TUNNEL) ->
                "${MwcVpnEngine.activeNodeName} (${MwcVpnEngine.activeNodeEndpoint}) · Key icon active"
            connected && mode == MwcVpnEngine.Mode.DNS_SHIELD ->
                "${MwcVpnEngine.activeDnsName} · Blocked ${MwcVpnEngine.dnsBlocked.get()} / Allowed ${MwcVpnEngine.dnsAllowed.get()}"
            connected && mode == MwcVpnEngine.Mode.APP_FIREWALL ->
                "Blocking ${MwcVpnEngine.activeBlockedAppCount} app(s) · Dropped ${MwcVpnEngine.firewallDropped.get()} pkts"
            !MwcVpnEngine.lastError.isNullOrBlank() -> MwcVpnEngine.lastError!!
            else -> mode.subtitle
        }

        val elapsed = if (connected && MwcVpnEngine.connectedAtMs > 0L) {
            System.currentTimeMillis() - MwcVpnEngine.connectedAtMs
        } else 0L
        timeConnectedVal.text = MwcVpnEngine.formatDuration(elapsed)
        downSpeedVal.text = MwcVpnEngine.formatSpeed(MwcVpnEngine.downSpeedBps.get())
        upSpeedVal.text = MwcVpnEngine.formatSpeed(MwcVpnEngine.upSpeedBps.get())
        totalDataVal.text = MwcVpnEngine.formatBytes(MwcVpnEngine.sessionRxBytes.get() + MwcVpnEngine.sessionTxBytes.get())

        connectBtn.alpha = if (connected || connecting) 0.55f else 1f
        stopBtn.alpha = if (connected || connecting) 1f else 0.55f
    }

    // ---- QR Scan / Image Import / Save / Share ----

    private fun scanQrCamera() {
        QrScan.scan(this, ok = { raw -> importTextConfigs(raw, "Camera QR") }, fail = { msg -> if (msg.isNotBlank()) toast(msg) })
    }

    private fun pickQrImage() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(intent, "Select QR Code Image"), REQ_QR_IMAGE)
    }

    private fun decodeQrImageUri(uri: Uri) {
        toast("Reading QR image...")
        Thread {
            val res = MwcV2RayConfig.decodeQrFromUri(this, uri)
            runOnUiThread {
                if (res.isSuccess) importTextConfigs(res.getOrThrow(), "QR Image")
                else {
                    val err = res.exceptionOrNull()?.message ?: "Could not decode QR image"
                    MwcVpnEngine.addLog("QR Import", "ERROR", err)
                    toast(err)
                }
            }
        }.start()
    }

    private fun importTextConfigs(raw: String, sourceLabel: String) {
        val nodes = MwcV2RayConfig.parseMultiple(raw)
        if (nodes.isEmpty()) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) fetchAndSaveSubscription(sourceLabel, trimmed)
            else {
                toast("No valid vmess://, vless://, trojan://, ss://, dnstt://, sni://, or udp:// config found")
                MwcVpnEngine.addLog("Import ($sourceLabel)", "ERROR", "Unrecognized config text")
            }
            return
        }
        val count = if (nodes.size == 1) {
            MwcV2RayConfig.saveNode(this, nodes[0], selectNow = true)
            1
        } else {
            MwcV2RayConfig.saveNodesBulk(this, nodes)
        }
        MwcVpnEngine.addLog("Config Imported", "V2RAY", "$count node(s) from $sourceLabel")
        selectedMode = when (nodes[0].protocol) {
            "DNSTT" -> MwcVpnEngine.Mode.DNSTT
            "SNI" -> MwcVpnEngine.Mode.SNI_TUNNEL
            "UDP" -> MwcVpnEngine.Mode.UDP_TUNNEL
            else -> MwcVpnEngine.Mode.V2RAY_CORE
        }
        MwcVpnEngine.setMode(this, selectedMode)
        renderContent()
        toast("Saved $count config(s) to MWCvpn home screen!")
    }

    private fun showNodeQrDialog(node: MwcV2RayConfig.Node) {
        val shareUri = MwcV2RayConfig.toShareUri(node)
        val bmp = MwcV2RayConfig.generateQrBitmap(shareUri, 640) ?: return toast("Could not generate QR")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(U.dp(this@MwcVpnActivity, 18), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 18), U.dp(this@MwcVpnActivity, 6))
            addView(ImageView(this@MwcVpnActivity).apply {
                setImageBitmap(bmp); adjustViewBounds = true; setBackgroundColor(Color.WHITE)
                setPadding(U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 10))
            }, LinearLayout.LayoutParams(U.dp(this@MwcVpnActivity, 250), U.dp(this@MwcVpnActivity, 250)))
            addView(TextView(this@MwcVpnActivity).apply {
                text = "${node.protocol} · ${node.host}:${node.port}"; textSize = 12f
                setPadding(0, U.dp(this@MwcVpnActivity, 10), 0, 0)
            })
        }
        AlertDialog.Builder(this)
            .setTitle(node.remark)
            .setView(box)
            .setPositiveButton("Save QR Image") { _, _ ->
                val res = MwcV2RayConfig.saveQrToGallery(this, bmp, node.remark)
                if (res.isSuccess) toast("Saved QR: ${res.getOrThrow()}")
                else toast("Save failed: ${res.exceptionOrNull()?.message}")
            }
            .setNeutralButton("Share QR") { _, _ -> shareQrBitmap(bmp, node.remark) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun shareQrBitmap(bmp: android.graphics.Bitmap, name: String) {
        runCatching {
            val f = File(cacheDir, "mwcvpn_qr_${System.currentTimeMillis()}.png")
            FileOutputStream(f).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_TEXT, name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Share QR Code"))
        }.onFailure { toast("Could not share QR") }
    }

    // ---- Config / DNS / SNI Override / Sub Dialogs ----

    private fun showPasteConfigDialog() {
        val input = EditText(this).apply {
            hint = "Paste vmess://, vless://, trojan://, ss://, dnstt://, sni://, or udp://"
            minLines = 5; gravity = Gravity.TOP or Gravity.START
        }
        AlertDialog.Builder(this)
            .setTitle("Import Tunnel Config")
            .setView(input)
            .setNeutralButton("Paste Clipboard") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                if (clip.isBlank()) toast("Clipboard is empty") else importTextConfigs(clip, "Clipboard")
            }
            .setPositiveButton("Import") { _, _ -> importTextConfigs(input.text.toString(), "Manual Paste") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSniOverrideDialog() {
        val input = EditText(this).apply {
            hint = "e.g. m.youtube.com (blank = use node SNI)"
            setText(MwcVpnEngine.getSniOverride(this@MwcVpnActivity))
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Global SNI Override")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                MwcVpnEngine.setSniOverride(this, input.text.toString())
                renderContent()
                toast("Saved SNI Override")
            }
            .setNegativeButton("Clear") { _, _ ->
                MwcVpnEngine.setSniOverride(this, "")
                renderContent()
                toast("Cleared SNI Override")
            }
            .show()
    }

    private fun showSubscriptionDialog() {
        val subs = MwcV2RayConfig.listSubscriptions(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 18), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 18), 0)
        }
        val nameEt = EditText(this).apply { hint = "Subscription name"; setSingleLine(true) }
        val urlEt = EditText(this).apply { hint = "https://... subscription URL"; setSingleLine(true) }
        box.addView(nameEt); box.addView(urlEt)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Subscriptions (${subs.size} saved)")
            .setView(box)
            .setPositiveButton("Fetch & Save") { _, _ ->
                val u = urlEt.text.toString().trim()
                val nm = nameEt.text.toString().trim().ifEmpty { "Subscription" }
                if (!u.startsWith("http://") && !u.startsWith("https://")) toast("Invalid URL")
                else fetchAndSaveSubscription(nm, u)
            }
            .setNegativeButton("Close", null)
        if (subs.isNotEmpty()) dlg.setNeutralButton("Refresh Saved") { _, _ -> subs.forEach { fetchAndSaveSubscription(it.name, it.url) } }
        dlg.show()
    }

    private fun fetchAndSaveSubscription(name: String, url: String) {
        toast("Fetching subscription...")
        Thread {
            val res = MwcV2RayConfig.fetchSubscription(url, name)
            runOnUiThread {
                if (res.isSuccess) {
                    val nodes = res.getOrThrow()
                    val added = MwcV2RayConfig.saveNodesBulk(this, nodes, replaceSub = name)
                    MwcV2RayConfig.saveSubscription(this, MwcV2RayConfig.Subscription("sub_${url.hashCode()}", name, url, System.currentTimeMillis(), nodes.size))
                    MwcVpnEngine.addLog("Subscription", "V2RAY", "$name: $added node(s) synced")
                    selectedMode = MwcVpnEngine.Mode.V2RAY_CORE
                    renderContent()
                    toast("Synced $added node(s) from $name")
                } else {
                    val err = res.exceptionOrNull()?.message ?: "Failed to fetch subscription"
                    MwcVpnEngine.addLog("Subscription", "ERROR", "$name: $err")
                    toast(err)
                }
            }
        }.start()
    }

    private fun pingSingleNode(node: MwcV2RayConfig.Node) {
        toast("Pinging ${node.host}...")
        Thread {
            val ms = MwcV2RayConfig.tcpPing(node.host, node.port)
            MwcV2RayConfig.updateNodePing(this, node.id, ms)
            MwcVpnEngine.addLog("Ping: ${node.remark}", "V2RAY", if (ms > 0) "$ms ms" else "Timeout")
            runOnUiThread { renderContent(); toast(if (ms > 0) "${node.remark}: $ms ms" else "${node.remark}: timeout") }
        }.start()
    }

    private fun pingAllNodes(nodes: List<MwcV2RayConfig.Node>) {
        toast("Testing ${nodes.size} server(s)...")
        Thread {
            nodes.forEach { n -> MwcV2RayConfig.updateNodePing(this, n.id, MwcV2RayConfig.tcpPing(n.host, n.port, 2500)) }
            MwcVpnEngine.addLog("Ping All", "V2RAY", "Tested ${nodes.size} node(s)")
            runOnUiThread { renderContent(); toast("Ping test complete") }
        }.start()
    }

    private fun showXrayJsonDialog(node: MwcV2RayConfig.Node) {
        val (dns1, dns2) = MwcVpnEngine.resolveDnsPair(this)
        val json = MwcV2RayConfig.buildXrayJson(
            node = node,
            dnsServerIp = dns1,
            secondaryDnsIp = dns2,
            sniOverride = MwcVpnEngine.getSniOverride(this),
            udpEnabled = MwcVpnEngine.isUdpEnabled(this)
        )
        AlertDialog.Builder(this)
            .setTitle("${node.remark} · Xray JSON")
            .setMessage(json.take(2500))
            .setPositiveButton("Copy JSON") { _, _ -> copyText("Xray JSON", json) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showNodeMenu(node: MwcV2RayConfig.Node) {
        val opts = arrayOf("Connect with this config", "Show & Save QR Image", "Copy Share URI", "View Xray JSON", "Delete Config")
        AlertDialog.Builder(this)
            .setTitle(node.remark)
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> {
                        MwcV2RayConfig.setActiveNodeId(this, node.id)
                        selectedMode = when (node.protocol) {
                            "DNSTT" -> MwcVpnEngine.Mode.DNSTT
                            "SNI" -> MwcVpnEngine.Mode.SNI_TUNNEL
                            "UDP" -> MwcVpnEngine.Mode.UDP_TUNNEL
                            else -> MwcVpnEngine.Mode.V2RAY_CORE
                        }
                        renderContent()
                        startVpnFlow(selectedMode)
                    }
                    1 -> showNodeQrDialog(node)
                    2 -> copyText(node.remark, MwcV2RayConfig.toShareUri(node))
                    3 -> showXrayJsonDialog(node)
                    4 -> { MwcV2RayConfig.deleteNode(this, node.id); renderContent(); toast("Deleted ${node.remark}") }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showExternalClientsDialog() {
        val apps = listOf(
            "v2rayNG (Official Xray Android)" to "com.v2ray.ang",
            "Hiddify (Modern V2Ray/Sing-box)" to "app.hiddify.com",
            "NekoBox (V2Ray/Trojan/SS)" to "moe.nb4a",
            "Cloudflare WARP (Free)" to "com.cloudflare.onedotonedotonedotone",
            "Proton VPN (Free Plan)" to "ch.protonvpn.android"
        )
        val labels = apps.map { (name, pkg) -> "$name ${if (isAppInstalled(pkg)) "· Installed" else "· Get"}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Companion VPN Apps").setItems(labels) { _, i -> launchOrStore(apps[i].second) }.setNegativeButton("Close", null).show()
    }

    private fun showDnsPickerDialog() {
        val curId = MwcVpnEngine.getDnsPresetId(this)
        val labels = MwcVpnEngine.DNS_PRESETS.map { "${it.name} (${it.primaryIp})\n${it.desc}" }.toTypedArray()
        val checked = MwcVpnEngine.DNS_PRESETS.indexOfFirst { it.id == curId }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("DNS & MTU Settings")
            .setSingleChoiceItems(labels, checked) { d, which ->
                val p = MwcVpnEngine.DNS_PRESETS[which]
                d.dismiss()
                if (p.id == "custom") showCustomDnsAndMtuDialog()
                else {
                    MwcVpnEngine.setDnsPresetId(this, p.id)
                    MwcVpnEngine.setSecondaryDns(this, p.secondaryIp)
                    if (MwcVpnEngine.connected && MwcVpnEngine.activeMode == MwcVpnEngine.Mode.DNS_SHIELD) startServiceNow(MwcVpnEngine.Mode.DNS_SHIELD)
                    renderContent()
                    toast("DNS set to ${p.name}")
                }
            }
            .setNeutralButton("Custom DNS & MTU") { _, _ -> showCustomDnsAndMtuDialog() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCustomDnsAndMtuDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(this@MwcVpnActivity, 18), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 18), 0)
        }
        val d1Et = EditText(this).apply { hint = "Primary DNS (e.g. 1.1.1.1)"; setText(MwcVpnEngine.getCustomDns(this@MwcVpnActivity)); setSingleLine(true) }
        val d2Et = EditText(this).apply { hint = "Secondary DNS (e.g. 8.8.8.8)"; setText(MwcVpnEngine.getSecondaryDns(this@MwcVpnActivity)); setSingleLine(true) }
        val mtuEt = EditText(this).apply {
            hint = "MTU (576–1500, default 1500)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(MwcVpnEngine.getMtu(this@MwcVpnActivity).toString())
            setSingleLine(true)
        }
        box.addView(d1Et); box.addView(d2Et); box.addView(mtuEt)
        AlertDialog.Builder(this)
            .setTitle("Custom DNS & MTU")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val ip1 = d1Et.text.toString().trim()
                val ip2 = d2Et.text.toString().trim()
                val mtu = mtuEt.text.toString().trim().toIntOrNull()?.coerceIn(576, 1500) ?: 1500
                if (!MwcVpnEngine.isValidIpv4(ip1)) return@setPositiveButton toast("Invalid Primary IPv4 DNS")
                MwcVpnEngine.setCustomDns(this, ip1)
                if (MwcVpnEngine.isValidIpv4(ip2)) MwcVpnEngine.setSecondaryDns(this, ip2)
                MwcVpnEngine.setMtu(this, mtu)
                MwcVpnEngine.setDnsPresetId(this, "custom")
                renderContent()
                toast("Saved DNS ($ip1) & MTU $mtu")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDomainListDialog(isBlocklist: Boolean) {
        val current = if (isBlocklist) MwcVpnEngine.getCustomBlocklist(this) else MwcVpnEngine.getAllowlist(this)
        val input = EditText(this).apply {
            hint = "One domain per line"; setText(current.sorted().joinToString("\n"))
            minLines = 5; gravity = Gravity.TOP or Gravity.START
        }
        AlertDialog.Builder(this)
            .setTitle(if (isBlocklist) "Custom Blocked Domains" else "Allowed Domains")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val set = input.text.toString().lines().mapNotNull { MwcVpnEngine.normalizeDomain(it) }.toSet()
                if (isBlocklist) MwcVpnEngine.setCustomBlocklist(this, set) else MwcVpnEngine.setAllowlist(this, set)
                renderContent()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showGuideDialog() {
        val msg = """
            MWCvpn Mapped & Wired Modules:
            • V2Ray Core: ${if (MwcV2RayCoreBridge.isCorePresent()) MwcV2RayCoreBridge.coreVersion() else "Drop libv2ray.aar into app/libs/ to enable"}
            • DNS Shield & Custom DNS/MTU: Active with NO VPS
            • DNSTT (DNS Tunnel): Wired on :7000 (place libdnstt.so in jniLibs/<abi>/)
            • SNI Tunnel: Built-in TLS SNI Bug-Host proxy on :10811 (no extra .so needed)
            • UDP Tunnel: Built-in UDP relay on :10813 + Xray UDP forwarding toggle
            • Check IP: Public IP, Country, ISP/ASN, Latency & DNS resolution check
            • Built-in APN Settings: Carrier MCC/MNC info, IPv4/Proxy APN presets & System APN shortcut
        """.trimIndent()
        AlertDialog.Builder(this).setTitle("MWCvpn Architecture").setMessage(msg).setPositiveButton("Got it", null).show()
    }

    // ---- UI Helpers ----

    private fun styledInput(hintText: String, initial: String, numeric: Boolean = false, multi: Boolean = false): EditText {
        val t = Th.cur
        return EditText(this).apply {
            hint = hintText
            setText(initial)
            setTextColor(cyberText)
            setHintTextColor(cyberSub)
            textSize = 12.5f
            if (multi) {
                minLines = 2
                gravity = Gravity.TOP or Gravity.START
            } else {
                setSingleLine(true)
            }
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
            setPadding(U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 9), U.dp(this@MwcVpnActivity, 12), U.dp(this@MwcVpnActivity, 9))
            background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 10).toFloat(); setColor(cyberInner) }
        }
    }

    private fun pillActionBtn(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(0, U.dp(this@MwcVpnActivity, 10), 0, U.dp(this@MwcVpnActivity, 10))
        background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 10).toFloat(); setColor(color) }
        setOnClickListener { onClick() }
    }

    private fun loadInstalledApps(onDone: (() -> Unit)? = null) {
        if (loadingApps) return
        loadingApps = true
        Thread {
            val pm = packageManager
            val list = runCatching {
                pm.getInstalledApplications(0).filter { it.packageName != packageName }.map { info ->
                    AppRow(info.packageName, runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName), (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
                }
            }.getOrDefault(emptyList())
            runOnUiThread { cachedApps = list; loadingApps = false; onDone?.invoke() }
        }.start()
    }

    private fun isAppInstalled(pkg: String): Boolean = try { packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    private fun launchOrStore(pkg: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) runCatching { startActivity(launch) }
        else runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))) }
            .onFailure { toast("Install $pkg from Play Store") }
    }

    private fun openHallanHome() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
        overridePendingTransition(R.anim.fade_in_slight, R.anim.slide_out_right)
    }

    private fun copyText(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast("Copied to clipboard")
    }

    private fun makeMetricBox(label: String, initial: String, accentColor: Int): Pair<LinearLayout, TextView> {
        val t = Th.cur
        val v = TextView(this).apply { text = initial; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(accentColor); gravity = Gravity.CENTER; maxLines = 1 }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(U.dp(this@MwcVpnActivity, 5), U.dp(this@MwcVpnActivity, 8), U.dp(this@MwcVpnActivity, 5), U.dp(this@MwcVpnActivity, 8))
            background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 10).toFloat(); setColor(cyberInner) }
            addView(v)
            addView(TextView(this@MwcVpnActivity).apply { text = label; textSize = 9f; setTextColor(cyberSub); gravity = Gravity.CENTER; setPadding(0, U.dp(this@MwcVpnActivity, 2), 0, 0) })
        }
        return box to v
    }

    private fun miniBtn(label: String, onClick: () -> Unit): TextView {
        val t = Th.cur
        return TextView(this).apply {
            text = label; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberCyan); gravity = Gravity.CENTER
            setPadding(U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 5), U.dp(this@MwcVpnActivity, 10), U.dp(this@MwcVpnActivity, 5))
            background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 8).toFloat(); setColor((cyberCyan and 0xFFFFFF) or 0x1E000000) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 5) }
            setOnClickListener { onClick() }
        }
    }

    private fun actionRow(title: String, subtitle: String, btnText: String, onClick: () -> Unit): LinearLayout {
        val t = Th.cur
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, U.dp(this@MwcVpnActivity, 9), 0, U.dp(this@MwcVpnActivity, 9))
            setOnClickListener { onClick() }
            addView(LinearLayout(this@MwcVpnActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MwcVpnActivity).apply { text = title; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText) })
                addView(TextView(this@MwcVpnActivity).apply { text = subtitle; textSize = 11.5f; setTextColor(cyberSub); maxLines = 2 })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@MwcVpnActivity, 8) })
            addView(TextView(this@MwcVpnActivity).apply {
                text = btnText; textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberCyan)
                setPadding(U.dp(this@MwcVpnActivity, 11), U.dp(this@MwcVpnActivity, 6), U.dp(this@MwcVpnActivity, 11), U.dp(this@MwcVpnActivity, 6))
                background = GradientDrawable().apply { cornerRadius = U.dp(this@MwcVpnActivity, 9).toFloat(); setColor((cyberCyan and 0xFFFFFF) or 0x1E000000) }
            })
        }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cyberText)
        setPadding(0, U.dp(this@MwcVpnActivity, 4), 0, U.dp(this@MwcVpnActivity, 6))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor((Th.cur.sub and 0xFFFFFF) or 0x22000000)
        layoutParams = LinearLayout.LayoutParams(-1, U.dp(this@MwcVpnActivity, 1))
    }
}
