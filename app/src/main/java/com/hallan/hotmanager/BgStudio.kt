package com.hallan.hotmanager

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * On-device AI/Algorithmic Background Cutout & Photographic Backdrop Studio.
 * Zero external assets or cloud calls — produces normalized ALPHA_8 foreground mattes,
 * supports interactive Keep+/Erase-/Invert/Edge-Trim refinement, and renders 37 optical,
 * atmospheric, depth-of-field studio & real-world scenes.
 */
object BgCutoutEngine {
    const val MODE_SMART = 0
    const val MODE_PORTRAIT = 1
    const val MODE_VIVID = 2
    const val MODE_SKY_BACKDROP = 3
    const val MODE_HIGH_CONTRAST = 4

    val MODE_NAMES = listOf("Auto AI", "Portrait", "Object", "Sky Cut", "Contrast")

    /** Normalizes any ARGB or ALPHA_8 cutout bitmap into a clean ALPHA_8 matte. */
    fun toAlphaMask(src: Bitmap): Bitmap {
        if (src.config == Bitmap.Config.ALPHA_8) return src.copy(Bitmap.Config.ALPHA_8, true)
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val packed = IntArray(w * h) { i -> (px[i] and 0xFF000000.toInt()) }
        out.setPixels(packed, 0, w, 0, 0, w, h)
        return out
    }

    /** Estimates fraction of non-transparent foreground pixels in [0..1]. */
    fun maskCoverage(mask: Bitmap): Float {
        val w = mask.width; val h = mask.height
        if (w <= 0 || h <= 0) return 0f
        val step = max(1, min(w, h) / 64)
        val px = IntArray(w * h)
        mask.getPixels(px, 0, w, 0, 0, w, h)
        var fg = 0; var tot = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                if (((px[y * w + x] ushr 24) and 0xFF) > 96) fg++
                tot++
                x += step
            }
            y += step
        }
        return if (tot == 0) 0f else fg.toFloat() / tot.toFloat()
    }

    /** Swaps foreground and background cleanly on an ALPHA_8 matte. */
    fun invertMask(mask: Bitmap): Bitmap {
        val w = mask.width; val h = mask.height
        val px = IntArray(w * h)
        mask.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val a = 255 - ((px[i] ushr 24) and 0xFF)
            px[i] = (a shl 24)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8).apply {
            setPixels(px, 0, w, 0, 0, w, h)
        }
    }

    /**
     * Non-destructive matte cleanup: positive [trimPx] trims outer edge halo (erosion),
     * negative [trimPx] expands slightly (dilation), and [featherPx] smooths alpha border.
     */
    fun adjustMaskEdge(mask: Bitmap, trimPx: Int, featherPx: Int): Bitmap {
        val sw = mask.width; val sh = mask.height
        val maxDim = 320f
        val scale = min(1f, maxDim / max(1, max(sw, sh)))
        val gw = max(16, (sw * scale).toInt())
        val gh = max(16, (sh * scale).toInt())
        val small = if (gw == sw && gh == sh) mask else Bitmap.createScaledBitmap(mask, gw, gh, true)
        val px = IntArray(gw * gh)
        small.getPixels(px, 0, gw, 0, 0, gw, gh)
        if (small !== mask) small.recycle()

        var a = IntArray(gw * gh) { i -> (px[i] ushr 24) and 0xFF }
        val trimSteps = abs(trimPx).coerceIn(0, 6)
        if (trimSteps > 0) {
            val erode = trimPx > 0
            repeat(trimSteps) {
                val next = IntArray(gw * gh)
                for (y in 0 until gh) {
                    val y0 = max(0, y - 1); val y1 = min(gh - 1, y + 1)
                    for (x in 0 until gw) {
                        val x0 = max(0, x - 1); val x1 = min(gw - 1, x + 1)
                        var best = if (erode) 255 else 0
                        for (yy in y0..y1) {
                            val row = yy * gw
                            for (xx in x0..x1) {
                                val v = a[row + xx]
                                best = if (erode) min(best, v) else max(best, v)
                            }
                        }
                        next[y * gw + x] = best
                    }
                }
                a = next
            }
        }

        val rad = (featherPx / 5).coerceIn(0, 4)
        val outA = if (rad > 0) {
            val tmp = IntArray(gw * gh)
            for (y in 0 until gh) {
                for (x in 0 until gw) {
                    var sum = 0; var cnt = 0
                    for (ox in -rad..rad) {
                        val xx = (x + ox).coerceIn(0, gw - 1)
                        sum += a[y * gw + xx]; cnt++
                    }
                    tmp[y * gw + x] = sum / cnt
                }
            }
            val fin = IntArray(gw * gh)
            for (y in 0 until gh) {
                for (x in 0 until gw) {
                    var sum = 0; var cnt = 0
                    for (oy in -rad..rad) {
                        val yy = (y + oy).coerceIn(0, gh - 1)
                        sum += tmp[yy * gw + x]; cnt++
                    }
                    val v = sum / cnt
                    fin[y * gw + x] = if (a[y * gw + x] > 235 && v > 175) 255 else v
                }
            }
            fin
        } else a

        val outSmall = Bitmap.createBitmap(gw, gh, Bitmap.Config.ALPHA_8)
        outSmall.setPixels(IntArray(gw * gh) { i -> (outA[i] shl 24) }, 0, gw, 0, 0, gw, gh)
        if (gw == sw && gh == sh) return outSmall
        val full = Bitmap.createScaledBitmap(outSmall, sw, sh, true)
        outSmall.recycle()
        return full
    }

    /**
     * Extracts an ALPHA_8 foreground mask from [src].
     * Uses multi-zone perimeter palette clustering, Sobel edge barrier,
     * center saliency prior, and edge-guided BFS flood fill.
     */
    fun extractMask(src: Bitmap, mode: Int = MODE_SMART, sensitivity: Int = 52, featherPx: Int = 6): Bitmap {
        val sw = src.width
        val sh = src.height
        val maxWork = 300f
        val scale = min(1f, maxWork / max(1, max(sw, sh)))
        val gw = max(24, (sw * scale).toInt())
        val gh = max(24, (sh * scale).toInt())

        val small = Bitmap.createScaledBitmap(src, gw, gh, true)
        val px = IntArray(gw * gh)
        small.getPixels(px, 0, gw, 0, 0, gw, gh)
        if (small !== src) small.recycle()

        // 1. Sample quantized border colors (weighted perimeter + upper sky band)
        val borderSamples = ArrayList<Int>(gw * 4)
        for (x in 0 until gw) {
            borderSamples.add(px[x])
            borderSamples.add(px[min(gh - 1, 3) * gw + x])
            if (mode != MODE_SKY_BACKDROP) {
                borderSamples.add(px[(gh - 1) * gw + x])
                borderSamples.add(px[max(0, gh - 4) * gw + x])
            }
        }
        for (y in 0 until gh) {
            val row = y * gw
            borderSamples.add(px[row])
            borderSamples.add(px[row + min(gw - 1, 2)])
            borderSamples.add(px[row + gw - 1])
            borderSamples.add(px[row + max(0, gw - 3)])
        }

        val step = max(1, borderSamples.size / 72)
        val palette = ArrayList<IntArray>(72)
        var i = 0
        while (i < borderSamples.size) {
            val c = borderSamples[i]
            palette.add(intArrayOf(Color.red(c), Color.green(c), Color.blue(c)))
            i += step
        }

        // 2. Grayscale + Sobel edge magnitude
        val lum = FloatArray(gw * gh)
        for (idx in px.indices) {
            val c = px[idx]
            lum[idx] = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }
        val edge = FloatArray(gw * gh)
        for (y in 1 until gh - 1) {
            for (x in 1 until gw - 1) {
                val idx = y * gw + x
                val gx = -lum[idx - gw - 1] + lum[idx - gw + 1] - 2f * lum[idx - 1] + 2f * lum[idx + 1] - lum[idx + gw - 1] + lum[idx + gw + 1]
                val gy = -lum[idx - gw - 1] - 2f * lum[idx - gw] - lum[idx - gw + 1] + lum[idx + gw - 1] + 2f * lum[idx + gw] + lum[idx + gw + 1]
                edge[idx] = min(255f, hypot(gx, gy) * 0.35f)
            }
        }

        // 3. Foreground score per pixel
        val sensNorm = (sensitivity.coerceIn(5, 95) / 100f)
        val distThresh = 26f + (1f - sensNorm) * 56f
        val fgScore = FloatArray(gw * gh)
        val isBg = BooleanArray(gw * gh)

        for (y in 0 until gh) {
            val ny = (y / gh.toFloat()) - 0.50f
            for (x in 0 until gw) {
                val idx = y * gw + x
                val c = px[idx]
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)

                var minD = 999999f
                for (p in palette) {
                    val dr = r - p[0]
                    val dg = g - p[1]
                    val db = b - p[2]
                    val d = sqrt((dr * dr + dg * dg + db * db).toFloat())
                    if (d < minD) minD = d
                }

                val nx = (x / gw.toFloat()) - 0.5f
                val radial = hypot(nx * 1.12f, ny * 0.94f)
                val centerPrior = (1f - (radial * 1.42f)).coerceIn(-0.45f, 0.58f)

                var modeBias = 0f
                if (mode == MODE_PORTRAIT) {
                    val isSkin = r > 75 && g > 42 && b > 24 && r > g && (r - b) > 16 && abs(r - g) < 95
                    if (isSkin) modeBias += 0.48f
                    if (y > gh * 0.12f && abs(nx) < 0.36f) modeBias += 0.18f
                } else if (mode == MODE_VIVID) {
                    // Object / Product mode: higher contrast barrier + tighter color separation
                    val maxC = max(r, max(g, b)); val minC = min(r, min(g, b))
                    if (maxC - minC > 32) modeBias += 0.22f
                } else if (mode == MODE_SKY_BACKDROP) {
                    val skyLike = (b >= g - 12 && b >= r - 6) || (r > 180 && g > 180 && b > 180)
                    if (skyLike && y < gh * 0.62f && edge[idx] < 24f) modeBias -= 0.45f
                    if (y > gh * 0.55f) modeBias += 0.28f
                } else if (mode == MODE_HIGH_CONTRAST) {
                    if (edge[idx] > 28f) modeBias += 0.36f
                }

                val colorFactor = ((minD - distThresh) / 44f).coerceIn(-1.2f, 1.85f)
                val edgeBoost = (edge[idx] / 110f).coerceIn(0f, 0.62f)
                fgScore[idx] = colorFactor + centerPrior * 0.58f + edgeBoost + modeBias
            }
        }

        // 4. Edge-guided BFS flood-fill from image border
        val queue = IntArray(gw * gh)
        var qh = 0
        var qt = 0
        fun trySeed(idx: Int) {
            if (!isBg[idx] && fgScore[idx] < 0.36f) {
                isBg[idx] = true
                queue[qt++] = idx
            }
        }
        for (x in 0 until gw) {
            trySeed(x)
            if (mode != MODE_SKY_BACKDROP) trySeed((gh - 1) * gw + x)
        }
        for (y in 0 until gh) {
            trySeed(y * gw)
            trySeed(y * gw + gw - 1)
        }

        val dx = intArrayOf(-1, 1, 0, 0)
        val dy = intArrayOf(0, 0, -1, 1)
        while (qh < qt) {
            val cur = queue[qh++]
            val cx = cur % gw
            val cy = cur / gw
            val cc = px[cur]
            val cr = Color.red(cc); val cg = Color.green(cc); val cb = Color.blue(cc)
            for (k in 0..3) {
                val nx = cx + dx[k]
                val ny = cy + dy[k]
                if (nx in 0 until gw && ny in 0 until gh) {
                    val nIdx = ny * gw + nx
                    if (!isBg[nIdx]) {
                        val nc = px[nIdx]
                        val colDiff = abs(Color.red(nc) - cr) + abs(Color.green(nc) - cg) + abs(Color.blue(nc) - cb)
                        val passBarrier = edge[nIdx] < 44f || fgScore[nIdx] < -0.28f
                        if (passBarrier && (fgScore[nIdx] < 0.24f || (fgScore[nIdx] < 0.52f && colDiff < 38))) {
                            isBg[nIdx] = true
                            queue[qt++] = nIdx
                        }
                    }
                }
            }
        }

        // Clear enclosed background holes on smooth low-edge pockets
        for (idx in px.indices) {
            if (!isBg[idx] && fgScore[idx] < -0.54f && edge[idx] < 16f) {
                isBg[idx] = true
            }
        }

        // 5. Majority smooth + feather
        val alpha = FloatArray(gw * gh) { idx -> if (isBg[idx]) 0f else 255f }
        val clean = FloatArray(gw * gh)
        for (y in 1 until gh - 1) {
            for (x in 1 until gw - 1) {
                val idx = y * gw + x
                var sum = 0f
                for (oy in -1..1) for (ox in -1..1) sum += alpha[(y + oy) * gw + (x + ox)]
                clean[idx] = when {
                    sum <= 255f * 2f -> 0f
                    sum >= 255f * 7f -> 255f
                    else -> sum / 9f
                }
            }
        }

        val rad = ((featherPx / 5f).toInt()).coerceIn(0, 3)
        val outAlpha = if (rad > 0) {
            val blurred = FloatArray(gw * gh)
            for (y in 0 until gh) {
                for (x in 0 until gw) {
                    var acc = 0f; var cnt = 0
                    for (oy in -rad..rad) {
                        val yy = (y + oy).coerceIn(0, gh - 1)
                        for (ox in -rad..rad) {
                            val xx = (x + ox).coerceIn(0, gw - 1)
                            acc += clean[yy * gw + xx]; cnt++
                        }
                    }
                    val v = acc / cnt
                    blurred[y * gw + x] = if (clean[y * gw + x] > 235f && v > 180f) 255f else v
                }
            }
            blurred
        } else clean

        val smallMask = Bitmap.createBitmap(gw, gh, Bitmap.Config.ALPHA_8)
        smallMask.setPixels(IntArray(gw * gh) { idx -> Color.argb(outAlpha[idx].toInt().coerceIn(0, 255), 0, 0, 0) }, 0, gw, 0, 0, gw, gh)

        if (gw == sw && gh == sh) return smallMask
        val fullMask = Bitmap.createScaledBitmap(smallMask, sw, sh, true)
        smallMask.recycle()
        return fullMask
    }

    /** Paints or erases foreground matte in normalized [0..1] mask coordinates. */
    fun paintMask(mask: Bitmap, nx: Float, ny: Float, radiusNorm: Float, keep: Boolean) {
        val cv = Canvas(mask)
        val cx = nx * mask.width
        val cy = ny * mask.height
        val r = max(4f, radiusNorm * max(mask.width, mask.height))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (keep) {
            p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
            p.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(Color.argb(255, 0, 0, 0), Color.argb(215, 0, 0, 0), Color.argb(0, 0, 0, 0)),
                floatArrayOf(0f, 0.70f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            p.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            p.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(Color.argb(255, 0, 0, 0), Color.argb(215, 0, 0, 0), Color.argb(0, 0, 0, 0)),
                floatArrayOf(0f, 0.70f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        cv.drawCircle(cx, cy, r, p)
    }

    /** Creates an extracted RGBA bitmap of the foreground with [mask] alpha applied and subtle ambient lighting match. */
    fun cutForeground(src: Bitmap, mask: Bitmap, ambientTint: Int = Color.TRANSPARENT, ambientStrength: Float = 0f): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (ambientStrength > 0.01f && ambientTint != Color.TRANSPARENT) {
            val s = ambientStrength.coerceIn(0f, 0.55f)
            val r = Color.red(ambientTint) / 255f
            val g = Color.green(ambientTint) / 255f
            val b = Color.blue(ambientTint) / 255f
            val m = ColorMatrix(floatArrayOf(
                1f - s * 0.14f + r * s * 0.12f, 0f, 0f, 0f, (r - 0.35f) * s * 42f,
                0f, 1f - s * 0.14f + g * s * 0.12f, 0f, 0f, (g - 0.35f) * s * 42f,
                0f, 0f, 1f - s * 0.14f + b * s * 0.12f, 0f, (b - 0.35f) * s * 42f,
                0f, 0f, 0f, 1f, 0f
            ))
            p.colorFilter = ColorMatrixColorFilter(m)
        }
        cv.drawBitmap(src, 0f, 0f, p)
        val maskP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        if (mask.width == src.width && mask.height == src.height) {
            cv.drawBitmap(mask, 0f, 0f, maskP)
        } else {
            cv.drawBitmap(mask, null, RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()), maskP)
        }
        return out
    }
}

/**
 * Photographic Atmospheric & Optical Depth-of-Field Backdrop Engine (37 Scenes).
 * Uses multi-octave fBm noise fields, aerial perspective mist, Fresnel water ripples,
 * realistic out-of-focus lens bokeh discs, and optical film grain instead of flat cartoon shapes.
 */
object LocationSceneRenderer {
    data class LocationSpec(val name: String, val tag: String, val accent: Int, val cat: String)

    val CATEGORIES = listOf("All", "Travel", "Nature", "Studio", "Night", "Custom")

    val LOCATIONS = listOf(
        LocationSpec("Original", "None", 0xFF78909C.toInt(), "Studio"),
        LocationSpec("PNG Cutout", "Alpha", 0xFF90A4AE.toInt(), "Studio"),
        LocationSpec("London Dusk", "City", 0xFFE68A5C.toInt(), "Travel"),
        LocationSpec("Tropical Coast", "Ocean", 0xFF22B8CF.toInt(), "Nature"),
        LocationSpec("Pro Cyclorama", "Studio", 0xFFB0A89F.toInt(), "Studio"),
        LocationSpec("Manhattan Night", "Skyline", 0xFF3F51B5.toInt(), "Night"),
        LocationSpec("Swiss Alps", "Peaks", 0xFF4DABF7.toInt(), "Nature"),
        LocationSpec("Cyber Rain", "Neon", 0xFFE040FB.toInt(), "Night"),
        LocationSpec("Misty Woods", "Forest", 0xFF43A047.toInt(), "Nature"),
        LocationSpec("Paris Bistro", "Warm", 0xFFD99B52.toInt(), "Travel"),
        LocationSpec("Sahara Dunes", "Desert", 0xFFF59F00.toInt(), "Nature"),
        LocationSpec("Amalfi Coast", "Sea", 0xFF0CA678.toInt(), "Travel"),
        LocationSpec("Concert Arena", "Stage", 0xFFAB47BC.toInt(), "Night"),
        LocationSpec("Nordic Aurora", "Arctic", 0xFF00E676.toInt(), "Night"),
        LocationSpec("DSLR f/1.4", "Bokeh", 0xFF5C6BC0.toInt(), "Custom"),
        LocationSpec("Paris Sunset", "Rose", 0xFFFF7A6B.toInt(), "Travel"),
        LocationSpec("Tokyo Rain", "Shinjuku", 0xFF00E5FF.toInt(), "Night"),
        LocationSpec("Dubai Marina", "Gold", 0xFFFFB300.toInt(), "Travel"),
        LocationSpec("Santorini", "Aegean", 0xFF29B6F6.toInt(), "Travel"),
        LocationSpec("Maldives", "Lagoon", 0xFF00D4B8.toInt(), "Nature"),
        LocationSpec("Alpine Snow", "Glacier", 0xFF90CAF9.toInt(), "Nature"),
        LocationSpec("Sakura Mist", "Kyoto", 0xFFF48FB1.toInt(), "Nature"),
        LocationSpec("NYC Sunset", "Rooftop", 0xFFFF9800.toInt(), "Travel"),
        LocationSpec("Penthouse", "Lounge", 0xFFA1887F.toInt(), "Studio"),
        LocationSpec("White Seamless", "High-Key", 0xFFECEFF1.toInt(), "Studio"),
        LocationSpec("Marble Hall", "Gallery", 0xFFCFD8DC.toInt(), "Studio"),
        LocationSpec("Golden Meadow", "Backlit", 0xFFFFCA28.toInt(), "Nature"),
        LocationSpec("Venice Canal", "Twilight", 0xFF26A69A.toInt(), "Travel"),
        LocationSpec("Rainy Window", "Glass", 0xFF546E7A.toInt(), "Night"),
        LocationSpec("Desert Canyon", "Sandstone", 0xFFD84315.toInt(), "Nature"),
        LocationSpec("Autumn Park", "Foliage", 0xFFE65100.toInt(), "Nature"),
        LocationSpec("Dark Editorial", "Low-Key", 0xFF37474F.toInt(), "Studio"),
        LocationSpec("Concrete Loft", "Modern", 0xFF78909C.toInt(), "Studio"),
        LocationSpec("Ocean Cliff", "Atlantic", 0xFF455A64.toInt(), "Nature"),
        LocationSpec("Milky Way", "Cosmos", 0xFF3949AB.toInt(), "Night"),
        LocationSpec("Velvet Wine", "Fashion", 0xFF880E4F.toInt(), "Studio"),
        LocationSpec("Photo BG", "Gallery", 0xFFEF5350.toInt(), "Custom")
    )

    fun sampleAmbientColor(locIdx: Int, seed: Int): Int {
        val v = abs(seed) % 3
        return when (locIdx) {
            2 -> intArrayOf(0xFFFFB74D.toInt(), 0xFF90CAF9.toInt(), 0xFFFFCC80.toInt())[v]
            3, 19 -> intArrayOf(0xFF4DD0E1.toInt(), 0xFFFFE082.toInt(), 0xFF80DEEA.toInt())[v]
            4, 24, 25, 32 -> intArrayOf(0xFFF5F5F5.toInt(), 0xFFD7CCC8.toInt(), 0xFFECEFF1.toInt())[v]
            5, 17, 22 -> intArrayOf(0xFFFFCA28.toInt(), 0xFF5C6BC0.toInt(), 0xFFFFAB40.toInt())[v]
            6, 20, 33 -> intArrayOf(0xFF90CAF9.toInt(), 0xFFB0BEC5.toInt(), 0xFFE1F5FE.toInt())[v]
            7, 12, 16 -> intArrayOf(0xFFFF4081.toInt(), 0xFF00E5FF.toInt(), 0xFFAA00FF.toInt())[v]
            8, 26, 30 -> intArrayOf(0xFFFFCC80.toInt(), 0xFFA5D6A7.toInt(), 0xFFFFAB40.toInt())[v]
            9, 15, 23, 27 -> intArrayOf(0xFFFFCC80.toInt(), 0xFFFFAB91.toInt(), 0xFFFFE0B2.toInt())[v]
            10, 29 -> intArrayOf(0xFFFFB74D.toInt(), 0xFFFF8A65.toInt(), 0xFFFFD54F.toInt())[v]
            11, 18 -> intArrayOf(0xFF81D4FA.toInt(), 0xFFFFF8E1.toInt(), 0xFF4FC3F7.toInt())[v]
            13, 34 -> intArrayOf(0xFF69F0AE.toInt(), 0xFF40C4FF.toInt(), 0xFFB388FF.toInt())[v]
            21 -> intArrayOf(0xFFF8BBD0.toInt(), 0xFFF48FB1.toInt(), 0xFFFFE0B2.toInt())[v]
            28, 31 -> intArrayOf(0xFF90A4AE.toInt(), 0xFFFFD54F.toInt(), 0xFF78909C.toInt())[v]
            35 -> intArrayOf(0xFFF48FB1.toInt(), 0xFFFFCC80.toInt(), 0xFFCE93D8.toInt())[v]
            else -> Color.TRANSPARENT
        }
    }

    /** Renders a photographic atmospheric backdrop at exact [w]x[h], with optional optical DSLR [blurAmount] (0..1). */
    fun renderScene(
        w: Int,
        h: Int,
        locIdx: Int,
        seed: Int,
        customBg: Bitmap? = null,
        originalSrc: Bitmap? = null,
        blurAmount: Float = 0f
    ): Bitmap {
        val outW = max(1, w); val outH = max(1, h)
        if (locIdx == 1) {
            return Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also {
                drawCheckerboard(Canvas(it), outW.toFloat(), outH.toFloat())
            }
        }

        val rnd = Random((seed * 7919L) + (locIdx * 104729L) + 31L)
        val out = if (locIdx == 14) {
            renderDslrBokeh(outW, outH, originalSrc, 0.45f + blurAmount * 0.55f)
        } else if (locIdx == 36) {
            Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also { bmp ->
                val cv = Canvas(bmp)
                if (customBg != null && !customBg.isRecycled) drawCenterCrop(cv, customBg, outW.toFloat(), outH.toFloat())
                else drawStudioPaper(cv, outW.toFloat(), outH.toFloat(), rnd, 0xFF334155.toInt(), 0xFF1E293B.toInt(), 0xFF0F172A.toInt())
            }
        } else {
            renderPhotographicScene(outW, outH, locIdx, seed, rnd)
        }

        if (blurAmount > 0.03f && locIdx != 14) {
            val blurred = blurBitmap(out, 2f + blurAmount * 22f)
            out.recycle()
            return blurred
        }
        return out
    }

    private fun renderDslrBokeh(w: Int, h: Int, src: Bitmap?, strength: Float): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        if (src != null && !src.isRecycled) {
            val blurred = blurBitmap(src, (6f + strength * 24f).coerceIn(4f, 28f))
            drawCenterCrop(cv, blurred, w.toFloat(), h.toFloat())
            blurred.recycle()
            // Subtle optical highlight bloom
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
                shader = RadialGradient(w * 0.5f, h * 0.35f, max(w, h) * 0.65f, 0x18FFFFFF, 0x38000000, Shader.TileMode.CLAMP)
            })
        } else {
            cv.drawColor(0xFF151922.toInt())
        }
        return out
    }

    private fun renderPhotographicScene(w: Int, h: Int, locIdx: Int, seed: Int, rnd: Random): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        val fw = w.toFloat(); val fh = h.toFloat()

        // Step 1: Atmospheric fBm sky/surface shader buffer (fast 180px field smoothly upscaled)
        val sw = min(180, max(48, w / 3))
        val sh = max(48, (sw * (fh / max(1f, fw))).toInt())
        val baseField = buildAtmosphericField(sw, sh, locIdx, seed, rnd)
        cv.drawBitmap(baseField, null, RectF(0f, 0f, fw, fh), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        baseField.recycle()

        // Step 2: Scene-specific optical lighting, bokeh orbs, volumetric beams & Fresnel reflections
        when (locIdx) {
            2 -> { // London Dusk
                drawAtmosphereHaze(cv, fw, fh, 0.58f, 0x77D48C68.toInt())
                drawBokehField(cv, fw, fh, rnd, 28, intArrayOf(0xFFFFD180.toInt(), 0xFFFFAB40.toInt(), 0xFF90CAF9.toInt()), 0.35f, 0.85f)
                drawWetStreetShimmer(cv, fw, fh, 0.66f, rnd, intArrayOf(0x55FFD180, 0x44FF8A65, 0x4481D4FA))
            }
            3 -> { // Tropical Coast
                drawSunBloom(cv, fw * (0.25f + rnd.nextFloat() * 0.5f), fh * 0.34f, max(fw, fh) * 0.45f, 0x88FFF3C4.toInt())
                drawWaterRipples(cv, fw, fh, 0.48f, 0.78f, rnd, 0x38E0F7FA, 0x26FFFFFF)
                drawAtmosphereHaze(cv, fw, fh, 0.48f, 0x55E0F7FA)
            }
            4 -> { // Pro Cyclorama
                val pal = arrayOf(
                    intArrayOf(0xFFE7DFD5.toInt(), 0xFFACA090.toInt(), 0xFF5D5348.toInt()),
                    intArrayOf(0xFF3E4C5E.toInt(), 0xFF1E293B.toInt(), 0xFF0B1120.toInt()),
                    intArrayOf(0xFF1D4ED8.toInt(), 0xFF172554.toInt(), 0xFF090D1F.toInt()),
                    intArrayOf(0xFF0F766E.toInt(), 0xFF134E4A.toInt(), 0xFF042F2E.toInt())
                )[abs(seed) % 4]
                drawStudioPaper(cv, fw, fh, rnd, pal[0], pal[1], pal[2])
            }
            5 -> { // Manhattan Night
                drawDepthSilhouetteLayer(cv, fw, fh, 0.62f, rnd, 0xCC0B1120.toInt(), true)
                drawBokehField(cv, fw, fh, rnd, 44, intArrayOf(0xFFFFE082.toInt(), 0xFF64B5F6.toInt(), 0xFFFF8A65.toInt(), 0xFFFFFFFF.toInt()), 0.30f, 0.68f)
                drawWaterRipples(cv, fw, fh, 0.64f, 1.0f, rnd, 0x44FFE082, 0x3338BDF8)
            }
            6 -> { // Swiss Alps
                drawMistyMountainRange(cv, fw, fh, 0.64f, rnd, intArrayOf(0xFF64748B.toInt(), 0xFF475569.toInt(), 0xFF1E293B.toInt()), 0x88DBEAFE.toInt())
                drawWaterRipples(cv, fw, fh, 0.66f, 1.0f, rnd, 0x44E0F2FE, 0x2693C5FD)
            }
            7 -> { // Cyber Rain
                drawLightShafts(cv, fw, fh, rnd, intArrayOf(0x44E040FB, 0x4400E5FF))
                drawBokehField(cv, fw, fh, rnd, 38, intArrayOf(0xFFFF4081.toInt(), 0xFF00E5FF.toInt(), 0xFFB388FF.toInt()), 0.12f, 0.82f)
                drawWetStreetShimmer(cv, fw, fh, 0.68f, rnd, intArrayOf(0x66FF4081, 0x6600E5FF, 0x44AA00FF))
            }
            8 -> { // Misty Woods
                drawLightShafts(cv, fw, fh, rnd, intArrayOf(0x48FFE082, 0x30C5E1A5))
                drawBokehField(cv, fw, fh, rnd, 36, intArrayOf(0xFFA5D6A7.toInt(), 0xFFFFE082.toInt(), 0xFF66BB6A.toInt()), 0.10f, 0.78f)
                drawAtmosphereHaze(cv, fw, fh, 0.62f, 0x55DCE775)
            }
            9 -> { // Paris Bistro
                drawBokehField(cv, fw, fh, rnd, 34, intArrayOf(0xFFFFD54F.toInt(), 0xFFFFAB40.toInt(), 0xFFFF8A65.toInt()), 0.10f, 0.72f)
                drawSunBloom(cv, fw * 0.25f, fh * 0.25f, max(fw, fh) * 0.55f, 0x44FFE0B2)
            }
            10 -> { // Sahara Dunes
                drawSunBloom(cv, fw * (0.28f + rnd.nextFloat() * 0.44f), fh * 0.30f, max(fw, fh) * 0.52f, 0x77FFE082)
                drawSandDuneWaves(cv, fw, fh, 0.56f, rnd, intArrayOf(0xFFD97706.toInt(), 0xFFB45309.toInt(), 0xFF78350F.toInt()))
                drawAtmosphereHaze(cv, fw, fh, 0.58f, 0x55FDE68A)
            }
            11 -> { // Amalfi Coast
                drawSunBloom(cv, fw * 0.72f, fh * 0.24f, max(fw, fh) * 0.48f, 0x66FFF8E1)
                drawMistyMountainRange(cv, fw, fh, 0.55f, rnd, intArrayOf(0xFF4B6B7C.toInt(), 0xFF355160.toInt()), 0x77BAE6FD.toInt())
                drawWaterRipples(cv, fw, fh, 0.56f, 1.0f, rnd, 0x44E0F7FA, 0x337DD3FC)
            }
            12 -> { // Concert Arena
                drawLightShafts(cv, fw, fh, rnd, intArrayOf(0x55E040FB, 0x5540C4FF, 0x44FFD740))
                drawBokehField(cv, fw, fh, rnd, 46, intArrayOf(0xFFFFFFFF.toInt(), 0xFFE040FB.toInt(), 0xFF40C4FF.toInt(), 0xFFFFD740.toInt()), 0.25f, 0.88f)
            }
            13 -> { // Nordic Aurora
                drawAuroraCurtains(cv, fw, fh, rnd)
                drawWaterRipples(cv, fw, fh, 0.72f, 1.0f, rnd, 0x4400E676, 0x3318FFFF)
            }
            15 -> { // Paris Sunset
                drawSunBloom(cv, fw * 0.52f, fh * 0.48f, max(fw, fh) * 0.6f, 0x77FFAB91)
                drawBokehField(cv, fw, fh, rnd, 30, intArrayOf(0xFFFFD180.toInt(), 0xFFFF8A65.toInt(), 0xFFF48FB1.toInt()), 0.35f, 0.82f)
                drawAtmosphereHaze(cv, fw, fh, 0.56f, 0x55FFCCBC)
            }
            16 -> { // Tokyo Rain
                drawBokehField(cv, fw, fh, rnd, 48, intArrayOf(0xFFFF1744.toInt(), 0xFF00E5FF.toInt(), 0xFFFFEA00.toInt(), 0xFF7C4DFF.toInt()), 0.14f, 0.78f)
                drawWetStreetShimmer(cv, fw, fh, 0.65f, rnd, intArrayOf(0x6600E5FF, 0x66FF1744, 0x44FFEA00))
            }
            17 -> { // Dubai Marina
                drawSunBloom(cv, fw * 0.35f, fh * 0.42f, max(fw, fh) * 0.55f, 0x66FFD54F)
                drawDepthSilhouetteLayer(cv, fw, fh, 0.64f, rnd, 0x88241C24.toInt(), true)
                drawBokehField(cv, fw, fh, rnd, 34, intArrayOf(0xFFFFD54F.toInt(), 0xFF80DEEA.toInt(), 0xFFFFAB40.toInt()), 0.40f, 0.70f)
                drawWaterRipples(cv, fw, fh, 0.66f, 1.0f, rnd, 0x44FFD54F, 0x334DD0E1)
            }
            18 -> { // Santorini
                drawSunBloom(cv, fw * 0.75f, fh * 0.25f, max(fw, fh) * 0.48f, 0x66FFFFFF)
                drawWaterRipples(cv, fw, fh, 0.52f, 0.85f, rnd, 0x44FFFFFF, 0x3381D4FA)
                drawAtmosphereHaze(cv, fw, fh, 0.54f, 0x66E1F5FE)
            }
            19 -> { // Maldives
                drawSunBloom(cv, fw * 0.5f, fh * 0.30f, max(fw, fh) * 0.46f, 0x66FFF8E1)
                drawWaterRipples(cv, fw, fh, 0.46f, 0.82f, rnd, 0x44A7F3D0, 0x33FFFFFF)
            }
            20 -> { // Alpine Snow
                drawMistyMountainRange(cv, fw, fh, 0.62f, rnd, intArrayOf(0xFF94A3B8.toInt(), 0xFF64748B.toInt()), 0xAAFFFFFF.toInt())
                drawAtmosphereHaze(cv, fw, fh, 0.66f, 0x88F8FAFC.toInt())
            }
            21 -> { // Sakura Mist
                drawSunBloom(cv, fw * 0.32f, fh * 0.28f, max(fw, fh) * 0.55f, 0x66FFF0F5)
                drawBokehField(cv, fw, fh, rnd, 44, intArrayOf(0xFFF8BBD0.toInt(), 0xFFF48FB1.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFE0B2.toInt()), 0.08f, 0.72f)
            }
            22 -> { // NYC Sunset
                drawSunBloom(cv, fw * 0.58f, fh * 0.44f, max(fw, fh) * 0.62f, 0x88FFB74D.toInt())
                drawDepthSilhouetteLayer(cv, fw, fh, 0.68f, rnd, 0x992D1E2F.toInt(), true)
                drawBokehField(cv, fw, fh, rnd, 26, intArrayOf(0xFFFFCA28.toInt(), 0xFFFF8A65.toInt(), 0xFF90CAF9.toInt()), 0.48f, 0.80f)
            }
            23 -> { // Penthouse
                drawBokehField(cv, fw, fh, rnd, 24, intArrayOf(0xFFFFCC80.toInt(), 0xFFFFAB40.toInt(), 0xFF81D4FA.toInt()), 0.22f, 0.66f)
                drawStudioPaper(cv, fw, fh, rnd, 0x554E342E, 0x66271C19, 0xAA140F0E.toInt(), overlayOnly = true)
            }
            24 -> drawStudioPaper(cv, fw, fh, rnd, 0xFFFFFFFF.toInt(), 0xFFF1F5F9.toInt(), 0xFFCBD5E1.toInt())
            25 -> drawStudioPaper(cv, fw, fh, rnd, 0xFFF8FAFC.toInt(), 0xFFE2E8F0.toInt(), 0xFF94A3B8.toInt())
            26 -> { // Golden Meadow
                drawSunBloom(cv, fw * 0.55f, fh * 0.40f, max(fw, fh) * 0.65f, 0x88FFE082.toInt())
                drawLightShafts(cv, fw, fh, rnd, intArrayOf(0x44FFD54F, 0x33FFAB40))
                drawBokehField(cv, fw, fh, rnd, 34, intArrayOf(0xFFFFE082.toInt(), 0xFFFFCA28.toInt(), 0xFFFFAB91.toInt()), 0.28f, 0.86f)
            }
            27 -> { // Venice Canal
                drawAtmosphereHaze(cv, fw, fh, 0.56f, 0x55FFCCBC)
                drawBokehField(cv, fw, fh, rnd, 26, intArrayOf(0xFFFFD54F.toInt(), 0xFFFF8A65.toInt(), 0xFF80CBC4.toInt()), 0.30f, 0.62f)
                drawWaterRipples(cv, fw, fh, 0.58f, 1.0f, rnd, 0x55FFCC80, 0x4426A69A)
            }
            28 -> { // Rainy Window
                drawBokehField(cv, fw, fh, rnd, 52, intArrayOf(0xFFFFD54F.toInt(), 0xFFFF5252.toInt(), 0xFF40C4FF.toInt(), 0xFFFFFFFF.toInt()), 0.08f, 0.92f)
                drawRainStreaks(cv, fw, fh, rnd)
            }
            29 -> { // Desert Canyon
                drawSunBloom(cv, fw * 0.72f, fh * 0.25f, max(fw, fh) * 0.52f, 0x77FFD54F)
                drawSandDuneWaves(cv, fw, fh, 0.48f, rnd, intArrayOf(0xFFC2410C.toInt(), 0xFF9A3412.toInt(), 0xFF431407.toInt()))
            }
            30 -> { // Autumn Park
                drawLightShafts(cv, fw, fh, rnd, intArrayOf(0x44FFB74D, 0x33FF7043))
                drawBokehField(cv, fw, fh, rnd, 42, intArrayOf(0xFFFF8A65.toInt(), 0xFFFFB74D.toInt(), 0xFFE53935.toInt(), 0xFFFFD54F.toInt()), 0.08f, 0.80f)
            }
            31 -> drawStudioPaper(cv, fw, fh, rnd, 0xFF475569.toInt(), 0xFF1E293B.toInt(), 0xFF090D16.toInt())
            32 -> drawStudioPaper(cv, fw, fh, rnd, 0xFF94A3B8.toInt(), 0xFF64748B.toInt(), 0xFF334155.toInt())
            33 -> { // Ocean Cliff
                drawAtmosphereHaze(cv, fw, fh, 0.50f, 0x88CBD5E1.toInt())
                drawWaterRipples(cv, fw, fh, 0.52f, 1.0f, rnd, 0x38F1F5F9, 0x2664748B)
            }
            34 -> { // Milky Way
                drawStarField(cv, fw, fh, rnd)
                drawMistyMountainRange(cv, fw, fh, 0.76f, rnd, intArrayOf(0xFF0F172A.toInt(), 0xFF060913.toInt()), 0x4438BDF8)
            }
            35 -> drawStudioPaper(cv, fw, fh, rnd, 0xFF881337.toInt(), 0xFF4C0519.toInt(), 0xFF19030A.toInt())
        }

        // Step 3: Subtle optical lens vignette & micro grain
        applyOpticalFinish(cv, fw, fh, locIdx == 24)
        return out
    }

    /** Multi-octave 2D value-noise sky/terrain atmospheric texture generator. */
    private fun buildAtmosphericField(sw: Int, sh: Int, locIdx: Int, seed: Int, rnd: Random): Bitmap {
        val (topCol, midCol, botCol, warmMist) = scenePalette(locIdx, abs(seed))
        val px = IntArray(sw * sh)
        val sxOff = (abs(seed) % 97) * 0.37f
        val syOff = (locIdx * 13 % 89) * 0.41f
        val grainRnd = Random(seed.toLong() * 31L + locIdx)

        for (y in 0 until sh) {
            val v = y / max(1f, (sh - 1).toFloat())
            val baseCol = if (v < 0.52f) {
                lerpColor(topCol, midCol, v / 0.52f)
            } else {
                lerpColor(midCol, botCol, (v - 0.52f) / 0.48f)
            }
            val br = Color.red(baseCol); val bg = Color.green(baseCol); val bb = Color.blue(baseCol)
            val wr = Color.red(warmMist); val wg = Color.green(warmMist); val wb = Color.blue(warmMist)

            for (x in 0 until sw) {
                val u = x / max(1f, (sw - 1).toFloat())
                // 3-octave fBm noise for realistic organic cloud wisps, plaster, or light falloff
                val n1 = valueNoise(u * 3.4f + sxOff, v * 2.8f + syOff)
                val n2 = valueNoise(u * 7.2f - syOff, v * 6.5f + sxOff) * 0.5f
                val n3 = valueNoise(u * 14.5f + sxOff, v * 13.0f - syOff) * 0.25f
                val fbm = ((n1 + n2 + n3) / 1.75f).coerceIn(0f, 1f)
                val cloudWeight = ((fbm - 0.42f) * 0.55f).coerceIn(0f, 0.45f)
                val micro = (grainRnd.nextInt(7) - 3)
                val r = (br + (wr - br) * cloudWeight + micro).toInt().coerceIn(0, 255)
                val g = (bg + (wg - bg) * cloudWeight + micro).toInt().coerceIn(0, 255)
                val b = (bb + (wb - bb) * cloudWeight + micro).toInt().coerceIn(0, 255)
                px[y * sw + x] = Color.rgb(r, g, b)
            }
        }
        return Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).apply {
            setPixels(px, 0, sw, 0, 0, sw, sh)
        }
    }

    private fun scenePalette(locIdx: Int, seed: Int): IntArray {
        val mood = seed % 3
        return when (locIdx) {
            2 -> intArrayOf(0xFF1A2639.toInt(), 0xFF6B4E57.toInt(), 0xFF181920.toInt(), 0xFFE6A87C.toInt()) // London Dusk
            3 -> if (mood == 1) intArrayOf(0xFF311042.toInt(), 0xFFE67E45.toInt(), 0xFF0E4D5E.toInt(), 0xFFFFE082.toInt())
                 else intArrayOf(0xFF0369A1.toInt(), 0xFF7DD3FC.toInt(), 0xFF0E7490.toInt(), 0xFFE0F7FA.toInt())
            4 -> intArrayOf(0xFF2B3442.toInt(), 0xFF1A222E.toInt(), 0xFF0C1018.toInt(), 0xFF64748B.toInt())
            5 -> intArrayOf(0xFF070B19.toInt(), 0xFF1D2D50.toInt(), 0xFF080D1B.toInt(), 0xFF5C6BC0.toInt())
            6 -> intArrayOf(0xFF1E3A5F.toInt(), 0xFF8AB4D8.toInt(), 0xFF1B3554.toInt(), 0xFFE0F2FE.toInt())
            7 -> intArrayOf(0xFF090414.toInt(), 0xFF220E38.toInt(), 0xFF080710.toInt(), 0xFFAA00FF.toInt())
            8 -> intArrayOf(0xFF0E2417.toInt(), 0xFF2E5238.toInt(), 0xFF14281B.toInt(), 0xFFA5D6A7.toInt())
            9 -> intArrayOf(0xFF22140D.toInt(), 0xFF5A3722.toInt(), 0xFF1E120C.toInt(), 0xFFFFCC80.toInt())
            10 -> intArrayOf(0xFF3F2312.toInt(), 0xFFE09F5A.toInt(), 0xFF92400E.toInt(), 0xFFFDE68A.toInt())
            11 -> intArrayOf(0xFF0284C7.toInt(), 0xFF7DD3FC.toInt(), 0xFF0369A1.toInt(), 0xFFE0F2FE.toInt())
            12 -> intArrayOf(0xFF0A0618.toInt(), 0xFF281242.toInt(), 0xFF05040A.toInt(), 0xFFCE93D8.toInt())
            13 -> intArrayOf(0xFF040B14.toInt(), 0xFF0B2A38.toInt(), 0xFF061622.toInt(), 0xFF4ADE80.toInt())
            15 -> intArrayOf(0xFF2D1E3E.toInt(), 0xFFD97762.toInt(), 0xFF38232E.toInt(), 0xFFFFD180.toInt())
            16 -> intArrayOf(0xFF0A0816.toInt(), 0xFF161E38.toInt(), 0xFF090B14.toInt(), 0xFF00E5FF.toInt())
            17 -> intArrayOf(0xFF1D1E33.toInt(), 0xFFC27C5B.toInt(), 0xFF162436.toInt(), 0xFFFFD54F.toInt())
            18 -> intArrayOf(0xFF0284C7.toInt(), 0xFFBAE6FD.toInt(), 0xFF075985.toInt(), 0xFFFFFFFF.toInt())
            19 -> intArrayOf(0xFF0891B2.toInt(), 0xFF67E8F9.toInt(), 0xFF0F766E.toInt(), 0xFFE0F7FA.toInt())
            20 -> intArrayOf(0xFF475569.toInt(), 0xFFCBD5E1.toInt(), 0xFF64748B.toInt(), 0xFFFFFFFF.toInt())
            21 -> intArrayOf(0xFF5D3A4F.toInt(), 0xFFF2B5C8.toInt(), 0xFF473342.toInt(), 0xFFFFF0F5.toInt())
            22 -> intArrayOf(0xFF2C2338.toInt(), 0xFFE58D54.toInt(), 0xFF1F1D2B.toInt(), 0xFFFFD180.toInt())
            23 -> intArrayOf(0xFF241A16.toInt(), 0xFF46342D.toInt(), 0xFF14100E.toInt(), 0xFFD7CCC8.toInt())
            24 -> intArrayOf(0xFFFFFFFF.toInt(), 0xFFF1F5F9.toInt(), 0xFFE2E8F0.toInt(), 0xFFFFFFFF.toInt())
            25 -> intArrayOf(0xFFE2E8F0.toInt(), 0xFFF8FAFC.toInt(), 0xFFCBD5E1.toInt(), 0xFFFFFFFF.toInt())
            26 -> intArrayOf(0xFF4B371C.toInt(), 0xFFE5A93C.toInt(), 0xFF6B5324.toInt(), 0xFFFFF3B0.toInt())
            27 -> intArrayOf(0xFF1D2B3A.toInt(), 0xFF966353.toInt(), 0xFF0F3538.toInt(), 0xFFFFCC80.toInt())
            28 -> intArrayOf(0xFF101824.toInt(), 0xFF243447.toInt(), 0xFF0B1018.toInt(), 0xFF64748B.toInt())
            29 -> intArrayOf(0xFF1E3A5F.toInt(), 0xFFD97745.toInt(), 0xFF7C2D12.toInt(), 0xFFFFCC80.toInt())
            30 -> intArrayOf(0xFF3E2214.toInt(), 0xFFB85C28.toInt(), 0xFF332014.toInt(), 0xFFFFCC80.toInt())
            31 -> intArrayOf(0xFF111827.toInt(), 0xFF1F2937.toInt(), 0xFF090D16.toInt(), 0xFF475569.toInt())
            32 -> intArrayOf(0xFF64748B.toInt(), 0xFF94A3B8.toInt(), 0xFF475569.toInt(), 0xFFE2E8F0.toInt())
            33 -> intArrayOf(0xFF334155.toInt(), 0xFF94A3B8.toInt(), 0xFF1E293B.toInt(), 0xFFE2E8F0.toInt())
            34 -> intArrayOf(0xFF03050C.toInt(), 0xFF0E1B3A.toInt(), 0xFF050812.toInt(), 0xFF6366F1.toInt())
            35 -> intArrayOf(0xFF3B081B.toInt(), 0xFF6D1132.toInt(), 0xFF17030A.toInt(), 0xFFF48FB1.toInt())
            else -> intArrayOf(0xFF1E293B.toInt(), 0xFF334155.toInt(), 0xFF0F172A.toInt(), 0xFF94A3B8.toInt())
        }
    }

    private fun hash2(ix: Int, iy: Int): Float {
        var n = ix * 374761393 + iy * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        n = n xor (n ushr 16)
        return (n and 0x7FFFFFFF).toFloat() / 2147483647f
    }

    private fun valueNoise(x: Float, y: Float): Float {
        val ix = floor(x).toInt(); val iy = floor(y).toInt()
        val fx = x - ix; val fy = y - iy
        val ux = fx * fx * (3f - 2f * fx)
        val uy = fy * fy * (3f - 2f * fy)
        val a = hash2(ix, iy); val b = hash2(ix + 1, iy)
        val c = hash2(ix, iy + 1); val d = hash2(ix + 1, iy + 1)
        return a + (b - a) * ux + (c - a) * uy + (a - b - c + d) * ux * uy
    }

    private fun lerpColor(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f).toInt(),
            (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f).toInt(),
            (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f).toInt()
        )
    }

    private fun drawStudioPaper(cv: Canvas, fw: Float, fh: Float, rnd: Random, cKey: Int, cMid: Int, cEdge: Int, overlayOnly: Boolean = false) {
        if (!overlayOnly) {
            cv.drawRect(0f, 0f, fw, fh, Paint().apply {
                shader = LinearGradient(0f, 0f, 0f, fh, cMid, cEdge, Shader.TileMode.CLAMP)
            })
        }
        val kx = fw * (0.38f + rnd.nextFloat() * 0.24f)
        val ky = fh * (0.30f + rnd.nextFloat() * 0.14f)
        cv.drawCircle(kx, ky, max(fw, fh) * 0.72f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(kx, ky, max(fw, fh) * 0.72f, cKey, 0x00000000, Shader.TileMode.CLAMP)
        })
        // Seamless studio cyclorama floor horizon curve
        val floorY = fh * 0.73f
        cv.drawRect(0f, floorY, fw, fh, Paint().apply {
            shader = LinearGradient(0f, floorY, 0f, fh, 0x00000000, 0x44000000, Shader.TileMode.CLAMP)
        })
        cv.drawOval(RectF(fw * 0.08f, fh * 0.71f, fw * 0.92f, fh * 0.95f), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(fw * 0.5f, fh * 0.83f, fw * 0.42f, 0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        })
    }

    private fun drawAtmosphereHaze(cv: Canvas, fw: Float, fh: Float, horizonRatio: Float, hazeColor: Int) {
        val hy = fh * horizonRatio
        val band = fh * 0.26f
        cv.drawRect(0f, hy - band, fw, hy + band, Paint().apply {
            shader = LinearGradient(
                0f, hy - band, 0f, hy + band,
                intArrayOf(0x00000000, hazeColor, 0x00000000),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        })
    }

    private fun drawSunBloom(cv: Canvas, sx: Float, sy: Float, rad: Float, color: Int) {
        cv.drawCircle(sx, sy, rad, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(sx, sy, rad, intArrayOf(color, (color and 0xFFFFFF) or 0x33000000, 0x00000000), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        })
        // Soft anamorphic horizontal optical flare
        cv.drawOval(RectF(sx - rad * 1.15f, sy - rad * 0.08f, sx + rad * 1.15f, sy + rad * 0.08f), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(sx, sy, rad * 1.15f, 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        })
    }

    /** Realistic out-of-focus DSLR optical bokeh circles with bright edge rings and depth variance. */
    private fun drawBokehField(cv: Canvas, fw: Float, fh: Float, rnd: Random, count: Int, colors: IntArray, minY: Float, maxY: Float) {
        val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
        val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val minDim = min(fw, fh)
        repeat(count) {
            val col = colors[rnd.nextInt(colors.size)]
            val x = rnd.nextFloat() * fw
            val y = fh * (minY + rnd.nextFloat() * (maxY - minY))
            val r = minDim * (0.014f + rnd.nextFloat() * 0.068f)
            val alpha = 26 + rnd.nextInt(78)
            fillP.shader = RadialGradient(
                x, y, r,
                intArrayOf((col and 0xFFFFFF) or ((alpha * 0.65f).toInt() shl 24), (col and 0xFFFFFF) or (alpha shl 24), 0x00000000),
                floatArrayOf(0f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            cv.drawCircle(x, y, r, fillP)
            rimP.color = (col and 0xFFFFFF) or (((alpha * 0.85f).toInt().coerceIn(10, 120)) shl 24)
            rimP.strokeWidth = max(1f, r * 0.08f)
            cv.drawCircle(x, y, r * 0.86f, rimP)
        }
    }

    private fun drawLightShafts(cv: Canvas, fw: Float, fh: Float, rnd: Random, colors: IntArray) {
        val count = 4 + rnd.nextInt(3)
        repeat(count) { i ->
            val topX = fw * (0.10f + rnd.nextFloat() * 0.80f)
            val botX = topX + fw * ((rnd.nextFloat() - 0.5f) * 0.38f)
            val wTop = fw * (0.03f + rnd.nextFloat() * 0.05f)
            val wBot = fw * (0.12f + rnd.nextFloat() * 0.14f)
            val p = Path().apply {
                moveTo(topX - wTop, 0f); lineTo(topX + wTop, 0f)
                lineTo(botX + wBot, fh * 0.92f); lineTo(botX - wBot, fh * 0.92f); close()
            }
            val col = colors[i % colors.size]
            cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(topX, 0f, botX, fh * 0.92f, col, 0x00000000, Shader.TileMode.CLAMP)
            })
        }
    }

    private fun drawDepthSilhouetteLayer(cv: Canvas, fw: Float, fh: Float, horizonRatio: Float, rnd: Random, col: Int, soft: Boolean) {
        val horizon = fh * horizonRatio
        val p = Path().apply { moveTo(0f, horizon) }
        var x = 0f
        while (x < fw) {
            val step = fw * (0.04f + rnd.nextFloat() * 0.07f)
            val h = fh * (0.05f + rnd.nextFloat() * 0.22f)
            p.lineTo(x, horizon - h)
            p.lineTo(min(fw, x + step), horizon - h)
            x += step
        }
        p.lineTo(fw, horizon); p.close()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, horizon - fh * 0.25f, 0f, horizon, col, (col and 0xFFFFFF) or 0x22000000, Shader.TileMode.CLAMP)
            if (soft) alpha = 195
        }
        cv.drawPath(p, paint)
    }

    private fun drawMistyMountainRange(cv: Canvas, fw: Float, fh: Float, horizonRatio: Float, rnd: Random, layerCols: IntArray, mistCol: Int) {
        val baseY = fh * horizonRatio
        layerCols.forEachIndexed { layer, col ->
            val p = Path().apply { moveTo(0f, baseY) }
            val segs = 28
            val maxH = fh * (0.28f - layer * 0.055f)
            val phase = rnd.nextFloat() * 10f
            for (i in 0..segs) {
                val u = i / segs.toFloat()
                val n = valueNoise(u * (3.5f + layer * 1.4f) + phase, layer * 2.3f) * 0.7f +
                    valueNoise(u * 9.5f + phase, layer * 4.7f) * 0.3f
                p.lineTo(u * fw, baseY - maxH * n)
            }
            p.lineTo(fw, baseY); p.close()
            cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, baseY - maxH, 0f, baseY, col, lerpColor(col, mistCol, 0.55f), Shader.TileMode.CLAMP)
            })
        }
    }

    private fun drawSandDuneWaves(cv: Canvas, fw: Float, fh: Float, startRatio: Float, rnd: Random, cols: IntArray) {
        val baseStart = fh * startRatio
        cols.forEachIndexed { idx, col ->
            val yOff = baseStart + idx * fh * 0.12f
            val p = Path().apply { moveTo(0f, yOff) }
            val steps = 24
            val ph = rnd.nextFloat() * 8f
            for (i in 0..steps) {
                val u = i / steps.toFloat()
                val crest = sin(u * PI * (1.2 + idx * 0.4) + ph).toFloat() * fh * 0.045f
                p.lineTo(u * fw, yOff + crest)
            }
            p.lineTo(fw, fh); p.lineTo(0f, fh); p.close()
            cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, yOff - fh * 0.04f, fw * 0.3f, fh, col, darken(col, 0.72f), Shader.TileMode.CLAMP)
            })
        }
    }

    private fun drawWaterRipples(cv: Canvas, fw: Float, fh: Float, topRatio: Float, botRatio: Float, rnd: Random, c1: Int, c2: Int) {
        val y0 = fh * topRatio; val y1 = fh * botRatio
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(42) { i ->
            val t = i / 42f
            val y = y0 + (y1 - y0) * (t * t * 0.35f + t * 0.65f)
            val rw = fw * (0.05f + t * 0.22f) * (0.5f + rnd.nextFloat() * 0.8f)
            val rx = rnd.nextFloat() * (fw - rw * 0.3f)
            val rh = max(1.5f, fh * (0.002f + t * 0.004f))
            p.color = if (i % 2 == 0) c1 else c2
            cv.drawRoundRect(RectF(rx, y, rx + rw, y + rh), rh, rh, p)
        }
    }

    private fun drawWetStreetShimmer(cv: Canvas, fw: Float, fh: Float, topRatio: Float, rnd: Random, cols: IntArray) {
        val y0 = fh * topRatio
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(36) { i ->
            val t = rnd.nextFloat()
            val y = y0 + (fh - y0) * t
            val w = fw * (0.03f + t * 0.16f)
            val h = max(2f, fh * (0.003f + t * 0.008f))
            val x = rnd.nextFloat() * fw
            val c = cols[i % cols.size]
            p.shader = LinearGradient(x - w / 2f, y, x + w / 2f, y, 0x00000000, c, Shader.TileMode.MIRROR)
            cv.drawRoundRect(RectF(x - w / 2f, y, x + w / 2f, y + h), h, h, p)
        }
    }

    private fun drawAuroraCurtains(cv: Canvas, fw: Float, fh: Float, rnd: Random) {
        val colors = intArrayOf(0x8800E676.toInt(), 0x7718FFFF.toInt(), 0x66B388FF.toInt())
        colors.forEachIndexed { idx, col ->
            val baseY = fh * (0.24f + idx * 0.10f)
            val p = Path().apply { moveTo(0f, baseY) }
            val steps = 20
            val ph = rnd.nextFloat() * 6f
            for (i in 0..steps) {
                val u = i / steps.toFloat()
                p.lineTo(u * fw, baseY + sin(u * PI * 2.5 + ph).toFloat() * fh * 0.08f)
            }
            p.lineTo(fw, baseY + fh * 0.24f); p.lineTo(0f, baseY + fh * 0.24f); p.close()
            cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, baseY - fh * 0.08f, 0f, baseY + fh * 0.24f, col, 0x00000000, Shader.TileMode.CLAMP)
            })
        }
    }

    private fun drawRainStreaks(cv: Canvas, fw: Float, fh: Float, rnd: Random) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x32FFFFFF; strokeCap = Paint.Cap.ROUND }
        repeat(48) {
            val x = rnd.nextFloat() * fw
            val y = rnd.nextFloat() * fh
            val len = fh * (0.04f + rnd.nextFloat() * 0.09f)
            p.strokeWidth = max(1f, fw * 0.0022f)
            cv.drawLine(x, y, x - len * 0.08f, y + len, p)
        }
    }

    private fun drawStarField(cv: Canvas, fw: Float, fh: Float, rnd: Random) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(120) {
            p.color = Color.argb(90 + rnd.nextInt(165), 220 + rnd.nextInt(35), 230 + rnd.nextInt(25), 255)
            val r = max(0.8f, min(fw, fh) * (0.001f + rnd.nextFloat() * 0.0026f))
            cv.drawCircle(rnd.nextFloat() * fw, rnd.nextFloat() * fh * 0.78f, r, p)
        }
    }

    private fun applyOpticalFinish(cv: Canvas, fw: Float, fh: Float, isHighKey: Boolean) {
        val vigAlpha = if (isHighKey) 0x1E000000 else 0x5A000000
        cv.drawRect(0f, 0f, fw, fh, Paint().apply {
            shader = RadialGradient(fw / 2f, fh * 0.45f, max(fw, fh) * 0.74f, 0x00000000, vigAlpha, Shader.TileMode.CLAMP)
        })
    }

    private fun drawCenterCrop(cv: Canvas, src: Bitmap, fw: Float, fh: Float) {
        val s = max(fw / src.width, fh / src.height)
        val dw = src.width * s; val dh = src.height * s
        val dx = (fw - dw) / 2f; val dy = (fh - dh) / 2f
        cv.drawBitmap(src, null, RectF(dx, dy, dx + dw, dy + dh), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    private fun drawCheckerboard(cv: Canvas, fw: Float, fh: Float) {
        val step = max(12f, min(fw, fh) / 14f)
        val p1 = Paint().apply { color = 0xFFCBD5E1.toInt() }
        val p2 = Paint().apply { color = 0xFF94A3B8.toInt() }
        var r = 0; var y = 0f
        while (y < fh) {
            var c = 0; var x = 0f
            while (x < fw) {
                cv.drawRect(x, y, min(fw, x + step), min(fh, y + step), if ((r + c) % 2 == 0) p1 else p2)
                x += step; c++
            }
            y += step; r++
        }
    }

    fun blurBitmap(src: Bitmap, radius: Float): Bitmap {
        val factor = (1f / max(1.5f, radius * 0.65f)).coerceIn(0.05f, 0.5f)
        val dw = max(16, (src.width * factor).toInt())
        val dh = max(16, (src.height * factor).toInt())
        val small = Bitmap.createScaledBitmap(src, dw, dh, true)
        val out = Bitmap.createScaledBitmap(small, src.width, src.height, true)
        small.recycle()
        return out
    }

    private fun darken(col: Int, factor: Float): Int {
        return Color.rgb(
            (Color.red(col) * factor).toInt().coerceIn(0, 255),
            (Color.green(col) * factor).toInt().coerceIn(0, 255),
            (Color.blue(col) * factor).toInt().coerceIn(0, 255)
        )
    }
}
