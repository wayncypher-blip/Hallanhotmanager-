package com.hallan.hotmanager

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer

/** Shared equalizer settings applied to every active player (music service + video player). */
object Eq {
    class Caps(val bands: Int, val min: Int, val max: Int, val freqsHz: List<Int>, val presets: List<String>)

    class Holder(sessionId: Int) {
        var eq: Equalizer? = runCatching { Equalizer(0, sessionId) }.getOrNull()
        var bb: BassBoost? = runCatching { BassBoost(0, sessionId) }.getOrNull()
        var vz: Virtualizer? = runCatching { Virtualizer(0, sessionId) }.getOrNull()

        fun refresh(c: Context) {
            val p = U.prefs(c); val on = p.getBoolean("eq_on", false)
            runCatching { eq?.let { e ->
                for (i in 0 until e.numberOfBands.toInt()) e.setBandLevel(i.toShort(), p.getInt("eq_b$i", 0).toShort())
                e.setEnabled(on)
            } }
            runCatching { bb?.let { b ->
                val s = p.getInt("eq_bass", 0)
                if (b.strengthSupported) b.setStrength(s.toShort())
                b.setEnabled(on && s > 0)
            } }
            runCatching { vz?.let { v ->
                val s = p.getInt("eq_virt", 0)
                if (v.strengthSupported) v.setStrength(s.toShort())
                v.setEnabled(on && s > 0)
            } }
        }

        fun release() {
            runCatching { eq?.release() }; runCatching { bb?.release() }; runCatching { vz?.release() }
            holders.remove(this)
        }
    }

    private val holders = mutableListOf<Holder>()

    fun attach(c: Context, sessionId: Int): Holder = Holder(sessionId).also { holders.add(it); it.refresh(c) }
    fun applyAll(c: Context) { holders.toList().forEach { it.refresh(c) } }

    private fun dummy(c: Context): Equalizer? {
        val id = (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
        return runCatching { Equalizer(0, id) }.getOrNull()
    }

    fun caps(c: Context): Caps? {
        val e = dummy(c) ?: return null
        return try {
            val r = e.bandLevelRange
            Caps(e.numberOfBands.toInt(), r[0].toInt(), r[1].toInt(),
                (0 until e.numberOfBands.toInt()).map { e.getCenterFreq(it.toShort()) / 1000 },
                (0 until e.numberOfPresets.toInt()).map { e.getPresetName(it.toShort()) })
        } finally { e.release() }
    }

    fun presetLevels(c: Context, idx: Int): List<Int> {
        val e = dummy(c) ?: return emptyList()
        return try {
            e.usePreset(idx.toShort())
            (0 until e.numberOfBands.toInt()).map { e.getBandLevel(it.toShort()).toInt() }
        } finally { e.release() }
    }
}
