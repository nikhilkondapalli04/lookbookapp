package com.lookbook.app.ai

import android.graphics.Bitmap
import android.util.LruCache
import com.lookbook.app.data.ImageDecoder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Original on-device studio cutout & alpha-matting processor for flat-lay outfit boards.
 *
 * Converts rectangular studio/garment photos (including bundled drawable JPEGs) into
 * transparent RGBA cutouts with edge-barrier protection, border flood-fill, soft alpha
 * feathering, and tight bounding-box trimming.
 *
 * Heavy pixel work is designed to run asynchronously on Dispatchers.Default and results
 * are memoized in a bounded LRU cache so UI draws never block.
 */
object FlatLayBitmapProcessor {

    private val cacheBudget = minOf(16L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 12).toInt()
    private val cutoutCache = object : LruCache<String, Bitmap>(cacheBudget) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    fun clearCache() = cutoutCache.evictAll()

    data class CutoutResult(
        val pixels: IntArray,
        val width: Int,
        val height: Int
    )

    @Synchronized
    fun getCached(key: String): Bitmap? = cutoutCache.get(key)

    @Synchronized
    fun putCached(key: String, bitmap: Bitmap) {
        cutoutCache.put(key, bitmap)
    }

    /**
     * Returns a cached transparent cutout for [key], or extracts and caches it.
     * Call from a background coroutine (e.g. Dispatchers.Default).
     */
    fun extractCutoutCached(key: String, bitmap: Bitmap, maxDim: Int = 512): Bitmap {
        getCached(key)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val processed = extractCutout(bitmap, maxDim = maxDim)
        putCached(key, processed)
        return processed
    }

    /**
     * Extracts a background-removed ARGB_8888 cutout bitmap from [bitmap].
     * If [bitmap] already carries a transparent border (e.g. backend-isolated RGBA PNG),
     * preserves its alpha channel and trims excess transparent padding.
     */
    fun extractCutout(bitmap: Bitmap, maxDim: Int = 512): Bitmap {
        val safeBmp = ImageDecoder.normalizeBitmap(bitmap, maxDim = maxDim)
        val w = safeBmp.width.coerceAtLeast(1)
        val h = safeBmp.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        safeBmp.getPixels(pixels, 0, w, 0, 0, w, h)
        if (safeBmp !== bitmap && !safeBmp.isRecycled) {
            safeBmp.recycle()
        }

        val result = extractCutoutPixels(pixels, w, h)
        return Bitmap.createBitmap(
            result.pixels,
            result.width,
            result.height,
            Bitmap.Config.ARGB_8888
        )
    }

    /**
     * Pure-JVM background removal & tight alpha-crop over ARGB [pixels] ([w] x [h]).
     */
    fun extractCutoutPixels(pixels: IntArray, w: Int, h: Int): CutoutResult {
        if (w <= 2 || h <= 2 || pixels.size < w * h) {
            return CutoutResult(pixels.copyOf(), max(1, w), max(1, h))
        }

        // Fast path: already RGBA with transparent outer border (e.g. server-isolated PNG).
        if (hasTransparentBorder(pixels, w, h)) {
            return trimTransparentBounds(pixels, w, h, marginRatio = 0.04f)
        }

        val n = w * h
        val lum = FloatArray(n)
        for (i in 0 until n) {
            val p = pixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            lum[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        // 1. Estimate up to 2 dominant border background colors from outer 5% strip.
        val borderSamples = ArrayList<Int>(2 * (w + h))
        val strip = max(2, (min(w, h) * 0.05f).roundToInt())
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < strip || x >= w - strip || y < strip || y >= h - strip) {
                    borderSamples.add(pixels[y * w + x])
                }
            }
        }
        val (bg1, bg2) = estimateTwoBorderColors(borderSamples)

        // Compute distance to nearest border cluster and gradient edge energy.
        val bgDist = FloatArray(n)
        val edge = FloatArray(n)
        var edgeSum = 0f
        for (y in 0 until h) {
            val y0 = max(0, y - 1)
            val y1 = min(h - 1, y + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - 1)
                val x1 = min(w - 1, x + 1)
                val idx = y * w + x
                val p = pixels[idx]
                val d1 = rgbDistance(p, bg1)
                val d2 = rgbDistance(p, bg2)
                bgDist[idx] = min(d1, d2)

                val gx = abs(lum[y * w + x1] - lum[y * w + x0]) * 0.5f
                val gy = abs(lum[y1 * w + x] - lum[y0 * w + x]) * 0.5f
                val e = gx + gy
                edge[idx] = e
                edgeSum += e
            }
        }

        // Adaptive threshold based on border spread.
        val borderDists = FloatArray(borderSamples.size) { i ->
            val p = borderSamples[i]
            min(rgbDistance(p, bg1), rgbDistance(p, bg2))
        }.apply { sort() }
        val borderP85 = if (borderDists.isNotEmpty()) borderDists[(borderDists.size * 0.85f).toInt().coerceIn(0, borderDists.lastIndex)] else 14f
        val bgThresh = (borderP85 + 14f).coerceIn(22f, 56f)
        val bgThreshLoose = (bgThresh * 1.25f).coerceIn(28f, 68f)

        val meanEdge = edgeSum / n.toFloat()
        val edgeBarrierThresh = max(18f, meanEdge * 2.1f).coerceAtMost(58f)

        // 2. Build dilated edge barrier (protects light-on-light garment seams).
        val rawBarrier = BooleanArray(n) { idx -> edge[idx] >= edgeBarrierThresh }
        val barrier = dilateMask(rawBarrier, w, h, radius = 1)

        // 3. Exterior 4-connected BFS flood fill seeded on border pixels.
        val exteriorBg = BooleanArray(n)
        val queue = IntArray(n)
        var head = 0
        var tail = 0

        fun tryEnqueue(idx: Int) {
            if (!exteriorBg[idx] && bgDist[idx] <= bgThresh && !barrier[idx]) {
                exteriorBg[idx] = true
                queue[tail++] = idx
            }
        }

        for (x in 0 until w) {
            tryEnqueue(x)
            tryEnqueue((h - 1) * w + x)
        }
        for (y in 0 until h) {
            tryEnqueue(y * w)
            tryEnqueue(y * w + (w - 1))
        }

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % w
            val cy = cur / w

            if (cx > 0) {
                val nxt = cur - 1
                if (!exteriorBg[nxt] && !barrier[nxt] && bgDist[nxt] <= bgThreshLoose) {
                    exteriorBg[nxt] = true
                    queue[tail++] = nxt
                }
            }
            if (cx + 1 < w) {
                val nxt = cur + 1
                if (!exteriorBg[nxt] && !barrier[nxt] && bgDist[nxt] <= bgThreshLoose) {
                    exteriorBg[nxt] = true
                    queue[tail++] = nxt
                }
            }
            if (cy > 0) {
                val nxt = cur - w
                if (!exteriorBg[nxt] && !barrier[nxt] && bgDist[nxt] <= bgThreshLoose) {
                    exteriorBg[nxt] = true
                    queue[tail++] = nxt
                }
            }
            if (cy + 1 < h) {
                val nxt = cur + w
                if (!exteriorBg[nxt] && !barrier[nxt] && bgDist[nxt] <= bgThreshLoose) {
                    exteriorBg[nxt] = true
                    queue[tail++] = nxt
                }
            }
        }

        var fgMask = BooleanArray(n) { idx -> !exteriorBg[idx] }
        var fgCount = fgMask.count { it }

        // 4. Minimum foreground-retention fallback (handles white-on-white bleed).
        if (fgCount < (n * 0.12f).toInt()) {
            fgMask = BooleanArray(n) { idx ->
                val x = idx % w
                val y = idx / w
                val dx = (x - w * 0.5f) / (w * 0.5f)
                val dy = (y - h * 0.5f) / (h * 0.5f)
                val centerPrior = (dx * dx + dy * dy) <= 0.72f
                (bgDist[idx] > bgThresh * 0.65f) || (centerPrior && edge[idx] > meanEdge * 0.8f)
            }
            fgCount = fgMask.count { it }
            if (fgCount == 0) {
                return CutoutResult(pixels.copyOf(), w, h)
            }
        }

        // 5. Soft 3x3 alpha feathering along cutout boundary for anti-aliased edges.
        val outPixels = IntArray(n)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val p = pixels[idx]
                val rgb = p and 0x00FFFFFF
                if (!fgMask[idx]) {
                    // Check if adjacent to foreground for soft edge feather.
                    var neighbors = 0
                    for (dy in -1..1) {
                        val ny = y + dy
                        if (ny !in 0 until h) continue
                        for (dx in -1..1) {
                            val nx = x + dx
                            if (nx in 0 until w && fgMask[ny * w + nx]) neighbors++
                        }
                    }
                    val alpha = if (neighbors >= 4) ((neighbors - 3) * 28).coerceAtMost(96) else 0
                    outPixels[idx] = (alpha shl 24) or rgb
                } else {
                    var fgNeighbors = 0
                    var totalNeighbors = 0
                    for (dy in -1..1) {
                        val ny = y + dy
                        if (ny !in 0 until h) continue
                        for (dx in -1..1) {
                            val nx = x + dx
                            if (nx in 0 until w) {
                                totalNeighbors++
                                if (fgMask[ny * w + nx]) fgNeighbors++
                            }
                        }
                    }
                    val alpha = if (fgNeighbors == totalNeighbors) {
                        255
                    } else {
                        (140 + (fgNeighbors * 115) / totalNeighbors.coerceAtLeast(1)).coerceIn(140, 255)
                    }
                    outPixels[idx] = (alpha shl 24) or rgb
                }
            }
        }

        return trimTransparentBounds(outPixels, w, h, marginRatio = 0.04f)
    }

    private fun hasTransparentBorder(pixels: IntArray, w: Int, h: Int): Boolean {
        val corners = listOf(
            pixels[0],
            pixels[w - 1],
            pixels[(h - 1) * w],
            pixels[(h - 1) * w + (w - 1)]
        )
        val transparentCorners = corners.count { ((it ushr 24) and 0xFF) < 32 }
        if (transparentCorners < 3) return false
        var transparentCount = 0
        val step = max(1, (w * h) / 256)
        var sampled = 0
        var i = 0
        while (i < w * h) {
            sampled++
            if (((pixels[i] ushr 24) and 0xFF) < 32) transparentCount++
            i += step
        }
        return sampled > 0 && transparentCount.toFloat() / sampled >= 0.08f
    }

    private fun trimTransparentBounds(
        pixels: IntArray,
        w: Int,
        h: Int,
        marginRatio: Float
    ): CutoutResult {
        var minX = w
        var maxX = -1
        var minY = h
        var maxY = -1
        for (y in 0 until h) {
            for (x in 0 until w) {
                val alpha = (pixels[y * w + x] ushr 24) and 0xFF
                if (alpha > 20) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX <= minX || maxY <= minY) {
            return CutoutResult(pixels, w, h)
        }
        val boxW = maxX - minX + 1
        val boxH = maxY - minY + 1
        val pad = max(2, (max(boxW, boxH) * marginRatio).roundToInt())
        val cropX1 = max(0, minX - pad)
        val cropY1 = max(0, minY - pad)
        val cropX2 = min(w - 1, maxX + pad)
        val cropY2 = min(h - 1, maxY + pad)
        val outW = cropX2 - cropX1 + 1
        val outH = cropY2 - cropY1 + 1
        if (outW == w && outH == h) {
            return CutoutResult(pixels, w, h)
        }
        val trimmed = IntArray(outW * outH)
        for (y in 0 until outH) {
            System.arraycopy(pixels, (cropY1 + y) * w + cropX1, trimmed, y * outW, outW)
        }
        return CutoutResult(trimmed, outW, outH)
    }

    private fun estimateTwoBorderColors(samples: List<Int>): Pair<Int, Int> {
        if (samples.isEmpty()) return 0xFFFFFFFF.toInt() to 0xFFFFFFFF.toInt()
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        for (p in samples) {
            rSum += (p ushr 16) and 0xFF
            gSum += (p ushr 8) and 0xFF
            bSum += p and 0xFF
        }
        val meanColor = packRgb(
            (rSum / samples.size).toInt(),
            (gSum / samples.size).toInt(),
            (bSum / samples.size).toInt()
        )
        // Find sample farthest from mean to initialize second cluster (captures shaded walls).
        var farthest = meanColor
        var maxDist = -1f
        for (p in samples) {
            val d = rgbDistance(p, meanColor)
            if (d > maxDist) {
                maxDist = d
                farthest = p
            }
        }
        if (maxDist < 16f) return meanColor to meanColor

        var c1 = meanColor
        var c2 = farthest
        repeat(2) {
            var r1 = 0L; var g1 = 0L; var b1 = 0L; var n1 = 0
            var r2 = 0L; var g2 = 0L; var b2 = 0L; var n2 = 0
            for (p in samples) {
                if (rgbDistance(p, c1) <= rgbDistance(p, c2)) {
                    r1 += (p ushr 16) and 0xFF; g1 += (p ushr 8) and 0xFF; b1 += p and 0xFF; n1++
                } else {
                    r2 += (p ushr 16) and 0xFF; g2 += (p ushr 8) and 0xFF; b2 += p and 0xFF; n2++
                }
            }
            if (n1 > 0) c1 = packRgb((r1 / n1).toInt(), (g1 / n1).toInt(), (b1 / n1).toInt())
            if (n2 > 0) c2 = packRgb((r2 / n2).toInt(), (g2 / n2).toInt(), (b2 / n2).toInt())
        }
        return c1 to c2
    }

    private fun dilateMask(mask: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        val out = BooleanArray(mask.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var hit = false
                for (dy in -radius..radius) {
                    val ny = y + dy
                    if (ny !in 0 until h) continue
                    for (dx in -radius..radius) {
                        val nx = x + dx
                        if (nx in 0 until w && mask[ny * w + nx]) {
                            hit = true
                            break
                        }
                    }
                    if (hit) break
                }
                out[y * w + x] = hit
            }
        }
        return out
    }

    private fun rgbDistance(p1: Int, p2: Int): Float {
        val dr = ((p1 ushr 16) and 0xFF) - ((p2 ushr 16) and 0xFF)
        val dg = ((p1 ushr 8) and 0xFF) - ((p2 ushr 8) and 0xFF)
        val db = (p1 and 0xFF) - (p2 and 0xFF)
        return sqrt((dr * dr + dg * dg + db * db).toFloat())
    }

    private fun packRgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}
