package com.hallan.hotmanager

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

open class BaseActivity : Activity() {
    protected val context: Context get() = this
    private var themeIdx = -1
    private var fontIdx = -1
    private var uiScaleSig = ""
    protected var barTitle: TextView? = null

    override fun onCreate(b: Bundle?) {
        CrashHandler.install(this)
        Th.load(this); themeIdx = Th.idx
        Fonts.load(this); fontIdx = Fonts.idx
        UiScale.load(this); uiScaleSig = UiScale.sig()
        super.onCreate(b)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = if (android.os.Build.VERSION.SDK_INT < 26 && !Th.cur.dark) 0x44000000 else android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !Th.cur.dark
            isAppearanceLightNavigationBars = !Th.cur.dark
        }
    }

    override fun onResume() {
        super.onResume()
        banner?.resume()
        if (Th.idx != themeIdx) { Th.load(this); recreate() }
        else if (Fonts.idx != fontIdx) { Fonts.load(this); recreate() }
        else if (UiScale.sig() != uiScaleSig) { UiScale.load(this); recreate() }
    }

    private var mini: MiniPlayer? = null

    /** Adds the "now playing" bar (cover, prev / play / next) to the bottom of a screen. */
    protected fun addMini(root: LinearLayout) {
        val m = MiniPlayer(this); mini = m
        root.addView(m.view, LinearLayout.LayoutParams(-1, -2).apply { setMargins(U.dp(this@BaseActivity, 10), U.dp(this@BaseActivity, 4), U.dp(this@BaseActivity, 10), U.dp(this@BaseActivity, 8)) })
    }

    private var banner: Ads.Banner? = null

    /** Adds a Google AdMob banner at the bottom of a screen. It stays hidden until an ad has loaded. */
    protected fun addBanner(root: LinearLayout) {
        val bn = Ads.Banner(this); banner = bn
        root.addView(bn.view, LinearLayout.LayoutParams(-1, -2))
    }

    override fun onPause() { banner?.pause(); super.onPause() }
    override fun onDestroy() { banner?.destroy(); super.onDestroy() }

    override fun onStart() { super.onStart(); mini?.start() }
    override fun onStop() { mini?.stop(); super.onStop() }

    override fun setContentView(view: View?) {
        super.setContentView(view)
        view?.let { v ->
            Fonts.apply(v)
            ViewCompat.setOnApplyWindowInsetsListener(v) { target, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                target.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            v.setBackgroundColor(Th.cur.bg)
        }
    }

    // Every screen slides in from the right and slides back out, like a native app.
    override fun startActivity(intent: Intent?, options: Bundle?) {
        super.startActivity(intent, options)
        if (options == null) overridePendingTransition(R.anim.slide_in_right, R.anim.fade_out_slight)
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.fade_in_slight, R.anim.slide_out_right)
    }

    protected fun newRoot(title: String, actions: List<Pair<String, () -> Unit>> = emptyList()): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Th.cur.bg) }
        val b = U.bar(this, title, actions)
        barTitle = b.getChildAt(0) as TextView
        root.addView(b)
        return root
    }

    protected fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
