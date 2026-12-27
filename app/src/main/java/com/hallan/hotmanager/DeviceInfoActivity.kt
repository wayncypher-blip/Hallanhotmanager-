package com.hallan.hotmanager

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.widget.LinearLayout
import android.widget.ListView

class DeviceInfoActivity : BaseActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = newRoot("Device Info")
        val rows = mutableListOf<Pair<String, String>>()
        fun add(label: String, value: String) { rows.add(value to label) }

        add("Device", "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}")
        add("Android", "${Build.VERSION.RELEASE}  (API ${Build.VERSION.SDK_INT})")
        if (Build.VERSION.SDK_INT >= 23) add("Security patch", Build.VERSION.SECURITY_PATCH)
        add("Build", Build.DISPLAY)
        add("Processor", "${Build.SUPPORTED_ABIS.joinToString()} \u00b7 ${Runtime.getRuntime().availableProcessors()} cores")

        val mi = ActivityManager.MemoryInfo()
        (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        add("RAM", "${U.size(mi.totalMem - mi.availMem)} used of ${U.size(mi.totalMem)}")

        runCatching {
            val st = StatFs(Environment.getExternalStorageDirectory().path)
            add("Storage", "${U.size(st.totalBytes - st.availableBytes)} used of ${U.size(st.totalBytes)}")
        }

        val dm = resources.displayMetrics
        val hz = runCatching { @Suppress("DEPRECATION") windowManager.defaultDisplay.refreshRate }.getOrDefault(0f)
        add("Display", "${dm.widthPixels} \u00d7 ${dm.heightPixels} \u00b7 ${dm.densityDpi} dpi \u00b7 ${String.format("%.0f", hz)} Hz")

        val bat = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (bat != null) {
            val lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100), 1)
            val temp = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
            val charging = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            add("Battery", "$lvl% \u00b7 ${String.format("%.1f", temp)} \u00b0C \u00b7 ${if (charging) "charging" else "on battery"}")
        }
        add("OTG / USB host", if (packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)) "Supported" else "Not supported")
        add("Fingerprint / biometrics", if (packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) "Available" else "Not available")
        add("Uptime", "${SystemClock.elapsedRealtime() / 3_600_000} h ${SystemClock.elapsedRealtime() / 60_000 % 60} min")

        val ad = Rows(this, rows)
        root.addView(ListView(this).apply { divider = null; adapter = ad }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }
}
