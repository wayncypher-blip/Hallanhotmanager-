package com.hallan.hotmanager

import android.app.AlertDialog
import android.os.Bundle
import android.widget.*

class EqualizerActivity : BaseActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot("Equalizer")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 16), U.dp(context, 12), U.dp(context, 16), U.dp(context, 24)) }
        root.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val caps = Eq.caps(this)
        if (caps == null) { col.addView(U.text(this, "Equalizer isn't supported on this device.", 16f)); return }
        val p = U.prefs(this)
        fun apply() = Eq.applyAll(this)

        col.addView(Switch(this).apply {
            text = "Enable equalizer"; setTextColor(t.text); textSize = 17f; isChecked = p.getBoolean("eq_on", false)
            setOnCheckedChangeListener { _, c -> p.edit().putBoolean("eq_on", c).apply(); apply() }
        })
        col.addView(U.text(this, "Applies to music (including background playback) and video.", 12f, t.sub))

        val bandBars = mutableListOf<SeekBar>()
        val presetBtn = U.button(this, "") {}
        fun presetLabel() { val i = p.getInt("eq_preset", -1); presetBtn.text = "Preset: " + (if (i in caps.presets.indices) caps.presets[i] else "Custom") + "  \u25be" }
        presetLabel()
        presetBtn.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Preset").setItems(caps.presets.toTypedArray()) { _, i ->
                val lv = Eq.presetLevels(this, i)
                val ed = p.edit().putInt("eq_preset", i)
                lv.forEachIndexed { b2, v -> ed.putInt("eq_b$b2", v); bandBars.getOrNull(b2)?.progress = v - caps.min }
                ed.apply(); presetLabel(); apply()
            }.show()
        }
        col.addView(presetBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@EqualizerActivity, 12); bottomMargin = U.dp(this@EqualizerActivity, 8) })

        for (i in 0 until caps.bands) {
            val hz = caps.freqsHz[i]
            col.addView(U.text(this, if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz", 13f, t.sub))
            val sb = SeekBar(this).apply {
                max = caps.max - caps.min; progress = p.getInt("eq_b$i", 0) - caps.min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) {
                        if (!user) return
                        p.edit().putInt("eq_b$i", v + caps.min).putInt("eq_preset", -1).apply(); presetLabel(); apply()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            bandBars.add(sb); col.addView(sb)
        }

        fun slider(label: String, key: String) {
            col.addView(U.text(this, label, 14f).apply { setPadding(0, U.dp(context, 16), 0, 0) })
            col.addView(SeekBar(this).apply {
                max = 1000; progress = p.getInt(key, 0)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) { if (user) { p.edit().putInt(key, v).apply(); apply() } }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
        }
        slider("Bass boost", "eq_bass")
        slider("Virtualizer (surround)", "eq_virt")
        col.addView(U.button(this, "Reset") {
            val ed = p.edit().putInt("eq_preset", -1).putInt("eq_bass", 0).putInt("eq_virt", 0)
            for (i in 0 until caps.bands) ed.putInt("eq_b$i", 0)
            ed.apply(); apply(); recreate()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@EqualizerActivity, 20) })
    }
}
