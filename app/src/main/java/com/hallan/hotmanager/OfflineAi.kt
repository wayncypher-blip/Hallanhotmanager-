package com.hallan.hotmanager

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 100% On-Device Offline AI Utilities powered by Google ML Kit bundled models
 * plus pure-Kotlin image quality, healing, HSL mixer, tone curve, and upscale algorithms.
 * Zero network requests, zero API keys, full user privacy.
 */
object OfflineAi {

    class PersonSegmenter : AutoCloseable {
        private val segmenter = Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .enableRawSizeMask()
                .build()
        )

        fun segmentMask(src: Bitmap): Bitmap? {
            val result = AtomicReference<Bitmap?>()
            val abandoned = AtomicBoolean(false)
            val done = CountDownLatch(1)
            try {
                segmenter.process(InputImage.fromBitmap(src, 0))
                    .addOnSuccessListener { mask ->
                        val out = runCatching {
                            val mw = mask.width
                            val mh = mask.height
                            val buf = mask.buffer
                            buf.rewind()
                            val conf = FloatArray(mw * mh)
                            for (i in conf.indices) conf[i] = buf.float

                            Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ALPHA_8).also { bitmap ->
                                val row = IntArray(src.width)
                                for (y in 0 until src.height) {
                                    val fy = y.toFloat() / max(1, src.height - 1) * (mh - 1)
                                    val y0 = fy.toInt().coerceIn(0, mh - 1)
                                    val y1 = min(y0 + 1, mh - 1)
                                    val wy = fy - y0
                                    for (x in 0 until src.width) {
                                        val fx = x.toFloat() / max(1, src.width - 1) * (mw - 1)
                                        val x0 = fx.toInt().coerceIn(0, mw - 1)
                                        val x1 = min(x0 + 1, mw - 1)
                                        val wx = fx - x0
                                        val top = conf[y0 * mw + x0] * (1f - wx) + conf[y0 * mw + x1] * wx
                                        val bottom = conf[y1 * mw + x0] * (1f - wx) + conf[y1 * mw + x1] * wx
                                        val c = top * (1f - wy) + bottom * wy
                                        val a = ((c - 0.30f) / 0.42f).coerceIn(0f, 1f)
                                        val smooth = a * a * (3f - 2f * a)
                                        row[x] = (smooth * 255f).toInt().coerceIn(0, 255) shl 24
                                    }
                                    bitmap.setPixels(row, 0, src.width, 0, y, src.width, 1)
                                }
                            }
                        }.getOrNull()
                        if (abandoned.get()) out?.recycle() else result.set(out)
                        done.countDown()
                    }
                    .addOnFailureListener {
                        done.countDown()
                    }
                if (!done.await(30, TimeUnit.SECONDS)) {
                    abandoned.set(true)
                    result.getAndSet(null)?.recycle()
                    return null
                }
                return result.getAndSet(null)
            } catch (_: Exception) {
                abandoned.set(true)
                return null
            }
        }

        override fun close() = segmenter.close()
    }

    fun newPersonSegmenter(): PersonSegmenter = PersonSegmenter()

    fun segmentPersonMask(src: Bitmap, onDone: (Bitmap?) -> Unit) {
        Thread {
            val mask = runCatching { newPersonSegmenter().use { it.segmentMask(src) } }.getOrNull()
            onDone(mask)
        }.start()
    }

    /**
     * Generates a soft-feathered foreground cutout Bitmap (transparent background) using
     * ML Kit Selfie / Person Segmentation running completely offline on-device.
     */
    fun segmentPersonCutout(src: Bitmap, onDone: (Bitmap?) -> Unit) {
        segmentPersonMask(src) { mask ->
            if (mask == null) {
                onDone(null)
                return@segmentPersonMask
            }
            val out = runCatching {
                src.copy(Bitmap.Config.ARGB_8888, true).also { cutout ->
                    val sourceRow = IntArray(src.width)
                    val maskRow = IntArray(src.width)
                    val outputRow = IntArray(src.width)
                    for (y in 0 until src.height) {
                        src.getPixels(sourceRow, 0, src.width, 0, y, src.width, 1)
                        mask.getPixels(maskRow, 0, src.width, 0, y, src.width, 1)
                        for (x in sourceRow.indices) {
                            val px = sourceRow[x]
                            val alpha = (maskRow[x] ushr 24) * ((px ushr 24) and 0xff) / 255
                            outputRow[x] = (alpha shl 24) or (px and 0x00ffffff)
                        }
                        cutout.setPixels(outputRow, 0, src.width, 0, y, src.width, 1)
                    }
                }
            }.getOrNull()
            mask.recycle()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** Runs offline OCR (Latin script) on any Bitmap and returns extracted text. */
    fun recognizeText(src: Bitmap, onDone: (String) -> Unit) {
        runCatching {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val input = InputImage.fromBitmap(src, 0)
            recognizer.process(input)
                .addOnSuccessListener { result ->
                    recognizer.close()
                    onDone(result.text.orEmpty())
                }
                .addOnFailureListener {
                    recognizer.close()
                    onDone("")
                }
        }.onFailure { onDone("") }
    }

    /** Labels objects, scenes, and concepts in a photo offline using ML Kit Image Labeling. */
    fun labelImage(src: Bitmap, onDone: (List<Pair<String, Float>>) -> Unit) {
        runCatching {
            val opts = ImageLabelerOptions.Builder().setConfidenceThreshold(0.50f).build()
            val labeler = ImageLabeling.getClient(opts)
            val input = InputImage.fromBitmap(src, 0)
            labeler.process(input)
                .addOnSuccessListener { labels ->
                    labeler.close()
                    onDone(labels.sortedByDescending { it.confidence }.map { it.text to it.confidence })
                }
                .addOnFailureListener {
                    labeler.close()
                    onDone(emptyList())
                }
        }.onFailure { onDone(emptyList()) }
    }

    /**
     * Computes Laplacian variance sharpness score completely offline.
     * Higher = sharper; below ~80 usually looks soft/blurry.
     */
    fun sharpnessScore(src: Bitmap): Float {
        val w = min(256, src.width)
        val h = max(1, (src.height * (w.toFloat() / max(1, src.width))).toInt())
        val small = if (src.width > 256) Bitmap.createScaledBitmap(src, w, h, true) else src
        val sw = small.width
        val sh = small.height
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        val gray = FloatArray(sw * sh) { i ->
            val p = px[i]
            0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
        }
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in 1 until sh - 1) {
            for (x in 1 until sw - 1) {
                val c = gray[y * sw + x]
                val lap = 4f * c - gray[(y - 1) * sw + x] - gray[(y + 1) * sw + x] - gray[y * sw + x - 1] - gray[y * sw + x + 1]
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        if (count == 0) return 0f
        val mean = sum / count
        return (sumSq / count - mean * mean).toFloat().coerceAtLeast(0f)
    }

    fun sharpnessLabel(score: Float): String = when {
        score >= 380f -> "Tack Sharp"
        score >= 160f -> "Sharp"
        score >= 80f -> "Acceptable"
        score >= 35f -> "Slightly Soft"
        else -> "Blurry"
    }

    /**
     * Applies a 3-point Tone Curve (shadows, midtones, highlights in -100..+100)
     * using a smooth 256-entry lookup table.
     */
    fun applyToneCurve(src: Bitmap, shadows: Float, midtones: Float, highlights: Float): Bitmap {
        val lut = IntArray(256)
        val sAdj = shadows * 0.45f
        val mAdj = midtones * 0.55f
        val hAdj = highlights * 0.45f
        for (i in 0..255) {
            val t = i / 255f
            val wS = (1f - t) * (1f - t)
            val wM = 2f * t * (1f - t)
            val wH = t * t
            val v = i + wS * sAdj + wM * mAdj + wH * hAdj
            lut[i] = v.toInt().coerceIn(0, 255)
        }
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(src.width * src.height)
        src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        for (k in px.indices) {
            val p = px[k]
            val a = p ushr 24
            val r = lut[(p shr 16) and 0xFF]
            val g = lut[(p shr 8) and 0xFF]
            val b = lut[p and 0xFF]
            px[k] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        out.setPixels(px, 0, src.width, 0, 0, src.width, src.height)
        return out
    }

    /**
     * Applies targeted HSL adjustment for one of 8 color bands (0=Red, 1=Orange, 2=Yellow,
     * 3=Green, 4=Cyan, 5=Blue, 6=Purple, 7=Magenta).
     */
    fun applyHslBand(src: Bitmap, bandIdx: Int, hueShiftDeg: Float, satDelta: Float, lumDelta: Float): Bitmap {
        val centers = floatArrayOf(0f, 30f, 60f, 120f, 180f, 225f, 275f, 320f)
        val center = centers[bandIdx.coerceIn(0, 7)]
        val halfWidth = 34f
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(src.width * src.height)
        src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        val hsv = FloatArray(3)
        for (k in px.indices) {
            val p = px[k]
            val a = p ushr 24
            if (a == 0) continue
            Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.08f) continue
            var d = abs(hsv[0] - center)
            if (d > 180f) d = 360f - d
            if (d >= halfWidth) continue
            val w = 1f - (d / halfWidth)
            val smooth = w * w * (3f - 2f * w)
            hsv[0] = (hsv[0] + hueShiftDeg * smooth + 360f) % 360f
            hsv[1] = (hsv[1] + (satDelta / 100f) * 0.7f * smooth).coerceIn(0f, 1f)
            hsv[2] = (hsv[2] + (lumDelta / 100f) * 0.45f * smooth).coerceIn(0f, 1f)
            val nc = Color.HSVToColor(a, hsv)
            px[k] = nc
        }
        out.setPixels(px, 0, src.width, 0, 0, src.width, src.height)
        return out
    }

    /**
     * Spot-healing patch inpainting: fills a circular region (cx, cy, radius) by blending
     * sampled pixels from the surrounding ring for clean blemish/spot removal.
     */
    fun healSpot(target: Bitmap, cx: Float, cy: Float, radius: Float) {
        val w = target.width
        val h = target.height
        val r = radius.coerceIn(4f, 90f)
        val x0 = max(0, (cx - r).toInt())
        val y0 = max(0, (cy - r).toInt())
        val x1 = min(w - 1, (cx + r).toInt())
        val y1 = min(h - 1, (cy + r).toInt())

        // Sample average RGB from outer ring [r, r * 1.45]
        var sr = 0L; var sg = 0L; var sb = 0L; var sc = 0L
        val ox0 = max(0, (cx - r * 1.45f).toInt())
        val oy0 = max(0, (cy - r * 1.45f).toInt())
        val ox1 = min(w - 1, (cx + r * 1.45f).toInt())
        val oy1 = min(h - 1, (cy + r * 1.45f).toInt())
        val r2 = r * r
        val outerR2 = (r * 1.45f) * (r * 1.45f)
        for (y in oy0..oy1 step 2) {
            val dy = y - cy
            for (x in ox0..ox1 step 2) {
                val dx = x - cx
                val d2 = dx * dx + dy * dy
                if (d2 in r2..outerR2) {
                    val p = target.getPixel(x, y)
                    sr += (p shr 16) and 0xFF
                    sg += (p shr 8) and 0xFF
                    sb += p and 0xFF
                    sc++
                }
            }
        }
        if (sc == 0L) return
        val avgR = (sr / sc).toFloat()
        val avgG = (sg / sc).toFloat()
        val avgB = (sb / sc).toFloat()

        for (y in y0..y1) {
            val dy = y - cy
            for (x in x0..x1) {
                val dx = x - cx
                val d2 = dx * dx + dy * dy
                if (d2 <= r2) {
                    val distRatio = kotlin.math.sqrt(d2) / r
                    val blend = ((1f - distRatio) * 1.35f).coerceIn(0f, 0.92f)
                    val p = target.getPixel(x, y)
                    val a = p ushr 24
                    val pr = ((p shr 16) and 0xFF).toFloat()
                    val pg = ((p shr 8) and 0xFF).toFloat()
                    val pb = (p and 0xFF).toFloat()
                    val nr = (pr + (avgR - pr) * blend).toInt().coerceIn(0, 255)
                    val ng = (pg + (avgG - pg) * blend).toInt().coerceIn(0, 255)
                    val nb = (pb + (avgB - pb) * blend).toInt().coerceIn(0, 255)
                    target.setPixel(x, y, (a shl 24) or (nr shl 16) or (ng shl 8) or nb)
                }
            }
        }
    }

    /** 2x crisp offline upscale using bilinear scaling followed by subtle unsharp mask sharpening. */
    fun upscale2x(src: Bitmap, maxDim: Int = 3200): Bitmap {
        val nw = min(maxDim, src.width * 2)
        val nh = min(maxDim, (src.height * (nw.toFloat() / max(1, src.width))).toInt())
        val up = Bitmap.createScaledBitmap(src, max(1, nw), max(1, nh), true)
        val w = up.width
        val h = up.height
        val px = IntArray(w * h)
        up.getPixels(px, 0, w, 0, 0, w, h)
        val out = px.copyOf()
        val amount = 0.42f
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                val c = px[idx]
                val l = px[idx - 1]; val r = px[idx + 1]
                val u = px[idx - w]; val d = px[idx + w]
                val a = c ushr 24
                val cr = (c shr 16) and 0xFF; val cg = (c shr 8) and 0xFF; val cb = c and 0xFF
                val br = (((l shr 16) and 0xFF) + ((r shr 16) and 0xFF) + ((u shr 16) and 0xFF) + ((d shr 16) and 0xFF)) / 4f
                val bg = (((l shr 8) and 0xFF) + ((r shr 8) and 0xFF) + ((u shr 8) and 0xFF) + ((d shr 8) and 0xFF)) / 4f
                val bb = ((l and 0xFF) + (r and 0xFF) + (u and 0xFF) + (d and 0xFF)) / 4f
                val nr = (cr + (cr - br) * amount).toInt().coerceIn(0, 255)
                val ng = (cg + (cg - bg) * amount).toInt().coerceIn(0, 255)
                val nb = (cb + (cb - bb) * amount).toInt().coerceIn(0, 255)
                out[idx] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        res.setPixels(out, 0, w, 0, 0, w, h)
        return res
    }

    /** Offline plain-English explanations for APK Studio security audit findings. */
    fun explainSecurityFlag(name: String): String = when {
        name.contains("debuggable") -> "Allows attaching a debugger to inspect live memory, variables, and app behavior."
        name.contains("allowBackup") -> "Lets users or attackers extract private app data using adb backup or cloud backups."
        name.contains("usesCleartextTraffic") -> "Permits unencrypted HTTP connections that can be intercepted on public Wi-Fi."
        name.contains("testOnly") -> "Test build flag; Play Store rejects it and it installs only with adb install -t."
        name.contains("READ_SMS") || name.contains("RECEIVE_SMS") -> "Can read incoming text messages including one-time login codes (OTPs)."
        name.contains("READ_CALL_LOG") -> "Grants access to incoming, outgoing, and missed phone call history."
        name.contains("SYSTEM_ALERT_WINDOW") -> "Lets the app draw floating overlays on top of other apps."
        name.contains("REQUEST_INSTALL_PACKAGES") -> "Can prompt to install other APK packages from outside the app store."
        name.contains("MANAGE_EXTERNAL_STORAGE") -> "Grants broad read/write access to files across shared storage."
        name.contains("ACCESS_BACKGROUND_LOCATION") -> "Tracks device GPS location even while the app is closed."
        name.contains("RECORD_AUDIO") -> "Allows recording sound from the device microphone."
        name.contains("CAMERA") -> "Allows capturing photos and video from device cameras."
        name.contains("READ_CONTACTS") -> "Allows reading names, phone numbers, and emails from the address book."
        else -> "Review whether this component or permission is required for the app's core features."
    }
}
