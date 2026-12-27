package com.hallan.hotmanager

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

/**
 * Google AdMob settings. While TEST_MODE is true the app shows Google's official sample ads,
 * which are always safe to click. To go live: create your app and two ad units in AdMob,
 * paste the ids below, put your app id in res/values/strings.xml (admob_app_id), set TEST_MODE = false.
 */
object AdConfig {
    const val TEST_MODE = true

    // Your real ids (from admob.google.com). Format: ca-app-pub-XXXXXXXXXXXXXXXX/YYYYYYYYYY
    const val BANNER_ID = "ca-app-pub-0000000000000000/0000000000"
    const val INTERSTITIAL_ID = "ca-app-pub-0000000000000000/0000000000"

    // Google's public test units.
    private const val TEST_BANNER = "ca-app-pub-3940256099942544/6300978111"
    private const val TEST_INTERSTITIAL = "ca-app-pub-3940256099942544/1033173712"

    val banner: String get() = if (TEST_MODE) TEST_BANNER else BANNER_ID
    val interstitial: String get() = if (TEST_MODE) TEST_INTERSTITIAL else INTERSTITIAL_ID
}

object Ads {
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var initializing = false
    @Volatile private var ready = false
    private val waiting = mutableListOf<() -> Unit>()

    private var interstitial: InterstitialAd? = null
    private var loading = false
    private var lastShown = 0L
    private var triggers = 0

    /**
     * Call once at launch. Shows Google's consent form where the law requires it (EU/UK),
     * and only starts the ads SDK once the user's choice allows requesting ads.
     */
    fun start(a: Activity) {
        if (started) return
        started = true
        val ci = UserMessagingPlatform.getConsentInformation(a)
        ci.requestConsentInfoUpdate(a, ConsentRequestParameters.Builder().build(), {
            UserMessagingPlatform.loadAndShowConsentFormIfRequired(a) { _ -> if (ci.canRequestAds()) init(a) }
        }, { _ -> if (ci.canRequestAds()) init(a) })
        // A choice saved on an earlier launch may already allow ads.
        if (ci.canRequestAds()) init(a)
    }

    private fun init(a: Activity) {
        if (ready || initializing) return
        initializing = true
        val app = a.applicationContext
        Thread {
            MobileAds.initialize(app) {
                main.post {
                    ready = true
                    waiting.toList().forEach { it() }; waiting.clear()
                    preload(app)
                }
            }
        }.start()
    }

    private fun whenReady(cb: () -> Unit) { if (ready) cb() else waiting.add(cb) }

    /** Adaptive banner that stays hidden (takes no space) until an ad has really loaded. */
    class Banner(private val a: Activity) {
        val view = FrameLayout(a).apply { visibility = View.GONE }
        private var ad: AdView? = null
        private var dead = false

        init {
            whenReady {
                if (dead || a.isFinishing || a.isDestroyed) return@whenReady
                val dm = a.resources.displayMetrics
                val width = (dm.widthPixels / dm.density).toInt()
                val v = AdView(a).apply {
                    adUnitId = AdConfig.banner
                    setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(a, width))
                    adListener = object : AdListener() {
                        override fun onAdLoaded() { view.visibility = View.VISIBLE; Anim.rise(view, 0, 16, 300) }
                        override fun onAdFailedToLoad(e: LoadAdError) { view.visibility = View.GONE }
                    }
                }
                ad = v; view.addView(v); v.loadAd(AdRequest.Builder().build())
            }
        }

        fun resume() { ad?.resume() }
        fun pause() { ad?.pause() }
        fun destroy() { dead = true; ad?.destroy(); ad = null }
    }

    private fun preload(c: Context) {
        if (!ready || interstitial != null || loading) return
        loading = true
        InterstitialAd.load(c, AdConfig.interstitial, AdRequest.Builder().build(), object : InterstitialAdLoadCallback() {
            override fun onAdLoaded(ad: InterstitialAd) { interstitial = ad; loading = false }
            override fun onAdFailedToLoad(e: LoadAdError) { interstitial = null; loading = false }
        })
    }

    /**
     * Call after a natural pause in the user's work (for example a finished copy). A full-screen ad is
     * shown at most every third call and never more than once per five minutes.
     */
    fun maybeInterstitial(a: Activity) { main.post { showIfDue(a) } }

    private fun showIfDue(a: Activity) {
        triggers++
        val ad = interstitial
        if (ad == null) { preload(a.applicationContext); return }
        if (triggers % 3 != 0 || System.currentTimeMillis() - lastShown < 5 * 60_000L) return
        if (a.isFinishing || a.isDestroyed || !a.hasWindowFocus()) return
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() { interstitial = null; lastShown = System.currentTimeMillis(); preload(a.applicationContext) }
            override fun onAdFailedToShowFullScreenContent(e: AdError) { interstitial = null; preload(a.applicationContext) }
        }
        ad.show(a)
    }

    /** True when the user is in a region where Google requires a way to change the ad choice. */
    fun privacyOptionsRequired(c: Context): Boolean =
        UserMessagingPlatform.getConsentInformation(c).privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

    fun showPrivacyOptions(a: Activity) { UserMessagingPlatform.showPrivacyOptionsForm(a) { } }
}
