package com.lookbook.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.lookbook.app.data.AutoTags
import com.lookbook.app.data.Category
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.ImageDecoder
import com.lookbook.app.data.Pattern
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// ─── Objective 1: automated wardrobe digitization ───────────────────────────
// On-device tagger & garment-vs-object classifier:
//  • wearable gate → 32x32 128-feature 2-layer ReLU MLP (garment_classifier_lite.json)
//                    with deterministic blank/wall/skin sanity guards + heuristic fallback
//  • colour        → dominant-colour extraction from a downscaled bitmap + HSV bucketing
//  • pattern       → texture analysis on a 48px grid (edge density H/V + hue diversity)
//  • category      → heuristic from pattern + aspect ratio

object ImageTagger {

    private const val LITE_ASSET_FILE = "garment_classifier_lite.json"
    private const val LITE_INPUT_SIZE = 32
    private const val LITE_FEATURE_DIM = 128

    private val gson = Gson()

    @Volatile
    private var cachedAssetWeightsJson: String? = null

    @Volatile
    private var assetLoadAttempted: Boolean = false

    @Volatile
    private var cachedParsedWeightsKey: String? = null

    @Volatile
    private var cachedParsedWeights: GarmentLiteWeights? = null

    internal data class GarmentLiteWeights(
        val version: Int = 1,
        @SerializedName("input_size") val inputSize: Int = LITE_INPUT_SIZE,
        @SerializedName("feature_dim") val featureDim: Int = LITE_FEATURE_DIM,
        @SerializedName("hidden_dim") val hiddenDim: Int = 0,
        val mean: FloatArray = FloatArray(0),
        val std: FloatArray = FloatArray(0),
        val w1: Array<FloatArray> = emptyArray(),
        val b1: FloatArray = FloatArray(0),
        val w2: FloatArray = FloatArray(0),
        val b2: Float = 0f,
        val threshold: Float = 0.5f
    ) {
        fun isValid(): Boolean {
            if (inputSize != LITE_INPUT_SIZE || featureDim != LITE_FEATURE_DIM || hiddenDim <= 0) {
                return false
            }
            if (mean.size != LITE_FEATURE_DIM || std.size != LITE_FEATURE_DIM) return false
            if (w1.size != hiddenDim || b1.size != hiddenDim || w2.size != hiddenDim) return false
            for (row in w1) {
                if (row.size != LITE_FEATURE_DIM) return false
            }
            return true
        }
    }

    /**
     * Loads `assets/garment_classifier_lite.json` (caching safely across calls) and runs
     * both the on-device wearable gate and colour/pattern/category tagging.
     */
    fun analyzeWithAssets(context: Context, bitmap: Bitmap?): AutoTags {
        val weightsJson = loadAssetWeightsJson(context)
        return analyzeInternal(bitmap, weightsJson)
    }

    fun analyze(bitmap: Bitmap?): AutoTags = analyzeInternal(bitmap, cachedAssetWeightsJson)

    private fun loadAssetWeightsJson(context: Context): String? {
        if (assetLoadAttempted) {
            return cachedAssetWeightsJson
        }
        val loaded = try {
            context.applicationContext.assets.open(LITE_ASSET_FILE).bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
        cachedAssetWeightsJson = loaded
        assetLoadAttempted = true
        return loaded
    }

    private fun analyzeInternal(bitmap: Bitmap?, assetWeightsJson: String?): AutoTags {
        if (bitmap == null) {
            return AutoTags(
                category = Category.UNKNOWN,
                categoryConfidence = 0f,
                colour = ColourFamily.UNKNOWN,
                colourConfidence = 0f,
                pattern = Pattern.UNKNOWN,
                patternConfidence = 0f,
                explanation = "No image data — please pick a photo and confirm tags manually.",
                isWearable = false,
                rejectionReason = "No image data could be decoded."
            )
        }

        val safeBmp = ImageDecoder.normalizeBitmap(bitmap, maxDim = 512)
        val w = safeBmp.width.coerceAtLeast(1)
        val h = safeBmp.height.coerceAtLeast(1)
        val aspect = h.toFloat() / w.toFloat() // >1 = tall garment photo

        val small = Bitmap.createScaledBitmap(safeBmp, LITE_INPUT_SIZE, LITE_INPUT_SIZE, true)
        val pixels32 = IntArray(LITE_INPUT_SIZE * LITE_INPUT_SIZE)
        small.getPixels(pixels32, 0, LITE_INPUT_SIZE, 0, 0, LITE_INPUT_SIZE, LITE_INPUT_SIZE)
        if (small !== safeBmp && !small.isRecycled) small.recycle()

        val (wearableRaw, gateReasonRaw) = classifyWearableLite(
            pixels = pixels32,
            w = LITE_INPUT_SIZE,
            h = LITE_INPUT_SIZE,
            assetWeightsJson = assetWeightsJson
        )

        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var n = 0
        for (y in 8 until 24) {
            for (x in 8 until 24) {
                val p = pixels32[y * LITE_INPUT_SIZE + x]
                rSum += AndroidColor.red(p)
                gSum += AndroidColor.green(p)
                bSum += AndroidColor.blue(p)
                n++
            }
        }
        val r = (rSum / n).toInt()
        val g = (gSum / n).toInt()
        val b = (bSum / n).toInt()
        val (colour, colourConf) = bucketColour(r, g, b)

        // Pattern grid (48px) — pure pixel logic, unit-testable via detectPattern().
        val grid = Bitmap.createScaledBitmap(safeBmp, 48, 48, true)
        val gridPixels = IntArray(48 * 48)
        grid.getPixels(gridPixels, 0, 48, 0, 0, 48, 48)
        if (grid !== safeBmp && !grid.isRecycled) grid.recycle()
        if (safeBmp !== bitmap && !safeBmp.isRecycled) safeBmp.recycle()

        val (pattern, patternConf) = detectPattern(gridPixels, 48, 48)
        val (accessoryMatch, accessoryConf) = classifyAccessoryHeuristic(gridPixels, 48, 48)
        val sanityFailure = checkSanityGuards(
            pixels32,
            extractLiteFeatures(pixels32, LITE_INPUT_SIZE, LITE_INPUT_SIZE)
        )
        val wearable = if (sanityFailure != null) {
            false
        } else {
            wearableRaw || (accessoryMatch && accessoryConf >= 0.65f)
        }
        val gateReason = when {
            sanityFailure != null -> sanityFailure
            wearableRaw -> gateReasonRaw
            wearable -> "Studio accessory detected (${(accessoryConf * 100).toInt()}% confidence)."
            else -> gateReasonRaw
        }
        val (baseCategory, baseCatConf) = suggestCategory(colour, pattern, aspect)
        val (category, catConf) = if (wearable && accessoryMatch && accessoryConf >= 0.65f) {
            Category.ACCESSORIES to accessoryConf
        } else {
            baseCategory to baseCatConf
        }

        val explanation = buildString {
            if (!wearable) {
                append("Rejected on-device: $gateReason")
            } else {
                append("On-device scan: ${colour.label} (${(colourConf * 100).toInt()}%), ")
                append("${pattern.label.lowercase()} pattern (${(patternConf * 100).toInt()}%). ")
                if (category == Category.UNKNOWN) {
                    append("Category needs your confirmation.")
                } else {
                    append("Guessed ${category.label} (${(catConf * 100).toInt()}%) — confirm below.")
                }
            }
        }
        return AutoTags(
            category = category,
            categoryConfidence = catConf,
            colour = colour,
            colourConfidence = colourConf,
            pattern = pattern,
            patternConfidence = patternConf,
            explanation = explanation,
            isWearable = wearable,
            rejectionReason = if (wearable) null else gateReason
        )
    }

    // ── Pure JVM logic (no android.graphics) — covered by ImageTaggerTest & GarmentGatingTest ──

    /**
     * Extracts the frozen 128-element feature vector over a 32x32 RGB grid (SPEC Section 4).
     * If [w] != 32 or [h] != 32, bilinearly resamples [pixels] in pure JVM first.
     */
    fun extractLiteFeatures(pixels: IntArray, w: Int, h: Int): FloatArray {
        val features = FloatArray(LITE_FEATURE_DIM)
        if (w <= 0 || h <= 0 || pixels.size < w * h) return features

        val grid = resampleTo32(pixels, w, h)
        val n = LITE_INPUT_SIZE * LITE_INPUT_SIZE // 1024
        val rArr = FloatArray(n)
        val gArr = FloatArray(n)
        val bArr = FloatArray(n)
        val lumArr = FloatArray(n)
        val hArr = FloatArray(n)
        val sArr = FloatArray(n)
        val vArr = FloatArray(n)

        for (i in 0 until n) {
            val p = grid[i]
            val ri = (p shr 16) and 0xFF
            val gi = (p shr 8) and 0xFF
            val bi = p and 0xFF
            val rf = ri / 255f
            val gf = gi / 255f
            val bf = bi / 255f
            rArr[i] = rf
            gArr[i] = gf
            bArr[i] = bf
            lumArr[i] = 0.299f * rf + 0.587f * gf + 0.114f * bf
            val (hh, ss, vv) = rgbToHsv(ri, gi, bi)
            hArr[i] = if (hh >= 360f) 0f else hh
            sArr[i] = ss
            vArr[i] = vv
        }

        val edgeArr = FloatArray(n)
        for (y in 0 until LITE_INPUT_SIZE) {
            val yNext = min(y + 1, LITE_INPUT_SIZE - 1)
            for (x in 0 until LITE_INPUT_SIZE) {
                val xNext = min(x + 1, LITE_INPUT_SIZE - 1)
                val idx = y * LITE_INPUT_SIZE + x
                val dx = abs(lumArr[idx] - lumArr[y * LITE_INPUT_SIZE + xNext])
                val dy = abs(lumArr[idx] - lumArr[yNext * LITE_INPUT_SIZE + x])
                edgeArr[idx] = 0.5f * (dx + dy)
            }
        }

        // [0..47] 4x4 grid (8x8 cells) mean (R, G, B)
        // [48..63] 4x4 grid mean E
        // [64..95] 4x4 grid mean (S, V)
        for (gy in 0 until 4) {
            for (gx in 0 until 4) {
                val cell = gy * 4 + gx
                var rSum = 0f
                var gSum = 0f
                var bSum = 0f
                var eSum = 0f
                var sSum = 0f
                var vSum = 0f
                for (dy in 0 until 8) {
                    val y = gy * 8 + dy
                    for (dx in 0 until 8) {
                        val x = gx * 8 + dx
                        val idx = y * LITE_INPUT_SIZE + x
                        rSum += rArr[idx]
                        gSum += gArr[idx]
                        bSum += bArr[idx]
                        eSum += edgeArr[idx]
                        sSum += sArr[idx]
                        vSum += vArr[idx]
                    }
                }
                val cellCount = 64f
                features[cell * 3] = rSum / cellCount
                features[cell * 3 + 1] = gSum / cellCount
                features[cell * 3 + 2] = bSum / cellCount
                features[48 + cell] = eSum / cellCount
                features[64 + cell * 2] = sSum / cellCount
                features[64 + cell * 2 + 1] = vSum / cellCount
            }
        }

        // [96..107] Global 12-bin H histogram / 1024
        // [108..111] Global 4-bin S histogram / 1024
        // [112..115] Global 4-bin V histogram / 1024
        // [116..119] Global 4-bin E histogram / 1024
        val invN = 1f / n.toFloat()
        for (i in 0 until n) {
            val hBin = min(11, floor(hArr[i] / 30f).toInt()).coerceIn(0, 11)
            val sBin = min(3, floor(sArr[i] * 4f).toInt()).coerceIn(0, 3)
            val vBin = min(3, floor(vArr[i] * 4f).toInt()).coerceIn(0, 3)
            val eVal = edgeArr[i]
            val eBin = when {
                eVal < 0.05f -> 0
                eVal < 0.15f -> 1
                eVal < 0.30f -> 2
                else -> 3
            }
            features[96 + hBin] += invN
            features[108 + sBin] += invN
            features[112 + vBin] += invN
            features[116 + eBin] += invN
        }

        // [120..127] Center 16x16 (x,y in 8..23, 256 px) vs Border (768 px) means
        var cR = 0f
        var cG = 0f
        var cB = 0f
        var cE = 0f
        var bR = 0f
        var bG = 0f
        var bB = 0f
        var bE = 0f
        for (y in 0 until LITE_INPUT_SIZE) {
            for (x in 0 until LITE_INPUT_SIZE) {
                val idx = y * LITE_INPUT_SIZE + x
                val isCenter = x in 8..23 && y in 8..23
                if (isCenter) {
                    cR += rArr[idx]
                    cG += gArr[idx]
                    cB += bArr[idx]
                    cE += edgeArr[idx]
                } else {
                    bR += rArr[idx]
                    bG += gArr[idx]
                    bB += bArr[idx]
                    bE += edgeArr[idx]
                }
            }
        }
        features[120] = cR / 256f
        features[121] = cG / 256f
        features[122] = cB / 256f
        features[123] = bR / 768f
        features[124] = bG / 768f
        features[125] = bB / 768f
        features[126] = cE / 256f
        features[127] = bE / 768f

        return features
    }

    /**
     * Pure-JVM garment-vs-object classifier over ARGB pixels [w x h].
     * Uses the frozen 128-feature vector + 2-layer ReLU MLP parsed via Gson when [assetWeightsJson]
     * is provided and valid, with deterministic flat-wall/blank-frame/skin-only sanity guards
     * and an offline heuristic fallback when weights are absent.
     */
    fun classifyWearableLite(
        pixels: IntArray,
        w: Int,
        h: Int,
        assetWeightsJson: String?
    ): Pair<Boolean, String> {
        if (w <= 0 || h <= 0 || pixels.size < w * h) {
            return false to "Invalid or empty image frame."
        }

        val grid = resampleTo32(pixels, w, h)
        val features = extractLiteFeatures(grid, LITE_INPUT_SIZE, LITE_INPUT_SIZE)

        // Deterministic sanity guard: reject blank/flat walls and uniform skin-only close-ups.
        val guardFailure = checkSanityGuards(grid, features)
        if (guardFailure != null) {
            return false to guardFailure
        }

        val weights = parseLiteWeights(assetWeightsJson)
        if (weights != null) {
            val prob = inferMlpProbability(features, weights)
            return if (prob >= weights.threshold) {
                true to "Wearable garment detected (${(prob * 100).toInt()}% confidence)."
            } else {
                false to "Non-clothing object detected (${((1f - prob) * 100).toInt()}% non-garment score) — please photograph clothing, outerwear, or shoes."
            }
        }

        // Graceful heuristic fallback when asset weights JSON is unavailable (e.g., pure JVM tests).
        val cR = features[120]
        val cG = features[121]
        val cB = features[122]
        val bR = features[123]
        val bG = features[124]
        val bB = features[125]
        val centerEdge = features[126]
        val borderEdge = features[127]

        val centerBorderDiff = sqrt(
            (cR - bR) * (cR - bR) +
                (cG - bG) * (cG - bG) +
                (cB - bB) * (cB - bB)
        )
        val avgLum = 0.299f * (0.25f * cR + 0.75f * bR) +
            0.587f * (0.25f * cG + 0.75f * bG) +
            0.114f * (0.25f * cB + 0.75f * bB)

        if (avgLum < 0.05f) {
            return false to "Frame is too dark to identify a wearable garment."
        }
        if (centerBorderDiff < 0.05f && centerEdge < 0.025f && borderEdge < 0.025f) {
            return false to "No clear garment silhouette or fabric texture detected."
        }
        return true to "On-device garment check passed (offline fallback)."
    }

    private fun checkSanityGuards(grid32: IntArray, features: FloatArray): String? {
        val n = grid32.size
        var lumSum = 0f
        var lumSqSum = 0f
        var skinCount = 0

        for (p in grid32) {
            val ri = (p shr 16) and 0xFF
            val gi = (p shr 8) and 0xFF
            val bi = p and 0xFF
            val rf = ri / 255f
            val gf = gi / 255f
            val bf = bi / 255f
            val lum = 0.299f * rf + 0.587f * gf + 0.114f * bf
            lumSum += lum
            lumSqSum += lum * lum

            val (hh, ss, vv) = rgbToHsv(ri, gi, bi)
            val isSkinHue = (hh <= 45f || hh >= 340f) && ss in 0.14f..0.68f && vv in 0.25f..0.95f
            if (isSkinHue && ri > gi && gi >= bi && (ri - bi) > 15) {
                skinCount++
            }
        }

        val lumMean = lumSum / n.toFloat()
        val lumVar = (lumSqSum / n.toFloat() - lumMean * lumMean).coerceAtLeast(0f)
        val lumStd = sqrt(lumVar)
        val meanEdge = 0.25f * features[126] + 0.75f * features[127]

        if (lumStd < 0.022f && meanEdge < 0.014f) {
            return "Image is blank or too uniform (such as a wall or empty frame) — please photograph a garment."
        }

        val skinFraction = skinCount.toFloat() / n.toFloat()
        val centerBorderDiff = sqrt(
            (features[120] - features[123]) * (features[120] - features[123]) +
                (features[121] - features[124]) * (features[121] - features[124]) +
                (features[122] - features[125]) * (features[122] - features[125])
        )
        if (skinFraction > 0.80f && centerBorderDiff < 0.06f && meanEdge < 0.045f) {
            return "Close-up skin or face frame detected rather than a garment."
        }
        return null
    }

    private fun parseLiteWeights(json: String?): GarmentLiteWeights? {
        if (json.isNullOrBlank()) return null
        if (json == cachedParsedWeightsKey) {
            return cachedParsedWeights
        }
        val parsed = try {
            gson.fromJson(json, GarmentLiteWeights::class.java)?.takeIf { it.isValid() }
        } catch (_: Exception) {
            null
        }
        cachedParsedWeightsKey = json
        cachedParsedWeights = parsed
        return parsed
    }

    private fun inferMlpProbability(features: FloatArray, weights: GarmentLiteWeights): Float {
        val z = FloatArray(LITE_FEATURE_DIM)
        for (i in 0 until LITE_FEATURE_DIM) {
            val denom = max(weights.std[i], 1e-6f)
            z[i] = (features[i] - weights.mean[i]) / denom
        }
        var logit = weights.b2
        for (j in 0 until weights.hiddenDim) {
            val row = weights.w1[j]
            var acc = weights.b1[j]
            for (i in 0 until LITE_FEATURE_DIM) {
                acc += row[i] * z[i]
            }
            val hidden = max(0f, acc)
            logit += weights.w2[j] * hidden
        }
        val clampedLogit = logit.coerceIn(-40f, 40f)
        return 1f / (1f + exp(-clampedLogit))
    }

    private fun resampleTo32(pixels: IntArray, w: Int, h: Int): IntArray {
        if (w == LITE_INPUT_SIZE && h == LITE_INPUT_SIZE && pixels.size == LITE_INPUT_SIZE * LITE_INPUT_SIZE) {
            return pixels
        }
        val out = IntArray(LITE_INPUT_SIZE * LITE_INPUT_SIZE)
        for (ty in 0 until LITE_INPUT_SIZE) {
            val sy = if (LITE_INPUT_SIZE > 1) ty * (h - 1).toFloat() / (LITE_INPUT_SIZE - 1).toFloat() else 0f
            val y0 = sy.toInt().coerceIn(0, h - 1)
            val y1 = min(y0 + 1, h - 1)
            val fy = sy - y0
            for (tx in 0 until LITE_INPUT_SIZE) {
                val sx = if (LITE_INPUT_SIZE > 1) tx * (w - 1).toFloat() / (LITE_INPUT_SIZE - 1).toFloat() else 0f
                val x0 = sx.toInt().coerceIn(0, w - 1)
                val x1 = min(x0 + 1, w - 1)
                val fx = sx - x0

                val p00 = pixels[y0 * w + x0]
                val p10 = pixels[y0 * w + x1]
                val p01 = pixels[y1 * w + x0]
                val p11 = pixels[y1 * w + x1]

                val r = bilerpChannel(p00, p10, p01, p11, 16, fx, fy)
                val g = bilerpChannel(p00, p10, p01, p11, 8, fx, fy)
                val b = bilerpChannel(p00, p10, p01, p11, 0, fx, fy)
                out[ty * LITE_INPUT_SIZE + tx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    private fun bilerpChannel(
        p00: Int,
        p10: Int,
        p01: Int,
        p11: Int,
        shift: Int,
        fx: Float,
        fy: Float
    ): Int {
        val c00 = (p00 shr shift) and 0xFF
        val c10 = (p10 shr shift) and 0xFF
        val c01 = (p01 shr shift) and 0xFF
        val c11 = (p11 shr shift) and 0xFF
        val top = c00 + (c10 - c00) * fx
        val bot = c01 + (c11 - c01) * fx
        return (top + (bot - top) * fy).toInt().coerceIn(0, 255)
    }

    /** RGB 0..255 → HSV (h 0..360, s 0..1, v 0..1). */
    fun rgbToHsv(r: Int, g: Int, b: Int): Triple<Float, Float, Float> {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val max = maxOf(rf, gf, bf)
        val min = minOf(rf, gf, bf)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == rf -> 60f * (((gf - bf) / d) % 6f)
            max == gf -> 60f * (((bf - rf) / d) + 2f)
            else -> 60f * (((rf - gf) / d) + 4f)
        }
        val hh = if (h < 0) h + 360f else h
        val s = if (max == 0f) 0f else d / max
        return Triple(hh, s, max)
    }

    /** Bucket an average RGB into wardrobe colour families. */
    fun bucketColour(r: Int, g: Int, b: Int): Pair<ColourFamily, Float> {
        val (h, s, v) = rgbToHsv(r, g, b)
        val conf = (0.55f + 0.45f * s).coerceIn(0f, 0.95f)
        val family = when {
            v < 0.18f -> ColourFamily.BLACK
            s < 0.12f && v > 0.85f -> ColourFamily.WHITE
            s < 0.18f && v > 0.6f -> ColourFamily.GREY
            s < 0.35f && h in 30f..60f && v > 0.6f -> ColourFamily.BEIGE
            h in 200f..250f && v < 0.45f -> ColourFamily.NAVY
            h in 70f..160f -> ColourFamily.GREEN
            h in 160f..200f -> ColourFamily.BLUE
            h in 15f..40f -> ColourFamily.BROWN
            h < 15f || h > 340f -> if (s > 0.4f) ColourFamily.RED else ColourFamily.BROWN
            h in 300f..340f -> ColourFamily.PINK
            h in 45f..70f -> ColourFamily.YELLOW
            else -> ColourFamily.MULTI
        }
        val chromatic = family == ColourFamily.GREEN || family == ColourFamily.BLUE ||
            family == ColourFamily.RED || family == ColourFamily.PINK ||
            family == ColourFamily.YELLOW || family == ColourFamily.MULTI
        if (abs(r - g) < 18 && abs(g - b) < 18 && chromatic) {
            return ColourFamily.GREY to conf
        }
        return family to conf
    }

    /**
     * Texture classifier over ARGB pixels row-major [w x h].
     * Uses horizontal vs vertical edge rates + hue diversity:
     * solid = both low, striped = one axis high, checked = both high + few hues,
     * floral/graphic = both high + many hues, denim = blue-mid-satellite texture.
     */
    fun detectPattern(pixels: IntArray, w: Int, h: Int): Pair<Pattern, Float> {
        if (pixels.size < w * h || w < 8 || h < 8) return Pattern.SOLID to 0.4f
        val n = w * h
        var hEdges = 0
        var hCount = 0
        var vEdges = 0
        var vCount = 0
        val hueBuckets = BooleanArray(12)
        var sSum = 0f
        var vSum = 0f
        val brightness = FloatArray(n)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = pixels[y * w + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val (hh, ss, vv) = rgbToHsv(r, g, b)
                brightness[y * w + x] = 0.299f * r + 0.587f * g + 0.114f * b
                hueBuckets[((hh / 30f).toInt()).coerceIn(0, 11)] = true
                sSum += ss
                vSum += vv
                if (x + 1 < w) {
                    val q = pixels[y * w + x + 1]
                    val qr = (q shr 16) and 0xFF
                    val qg = (q shr 8) and 0xFF
                    val qb = q and 0xFF
                    val qb2 = 0.299f * qr + 0.587f * qg + 0.114f * qb
                    if (abs(brightness[y * w + x] - qb2) > 30f) hEdges++
                    hCount++
                }
                if (y + 1 < h) {
                    val q = pixels[(y + 1) * w + x]
                    val qr = (q shr 16) and 0xFF
                    val qg = (q shr 8) and 0xFF
                    val qb = q and 0xFF
                    val qb2 = 0.299f * qr + 0.587f * qg + 0.114f * qb
                    if (abs(brightness[y * w + x] - qb2) > 30f) vEdges++
                    vCount++
                }
            }
        }
        val hRate = hEdges.toFloat() / hCount.coerceAtLeast(1)
        val vRate = vEdges.toFloat() / vCount.coerceAtLeast(1)
        val hues = hueBuckets.count { it }
        val avgS = sSum / n
        val avgV = vSum / n
        var hueSum = 0f
        var hueN = 0
        for (y in h / 4 until 3 * h / 4 step 2) {
            for (x in w / 4 until 3 * w / 4 step 2) {
                val p = pixels[y * w + x]
                hueSum += rgbToHsv((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF).first
                hueN++
            }
        }
        val avgH = if (hueN == 0) 0f else hueSum / hueN

        // Denim: classic blue, mid saturation/value, some texture.
        if (avgH in 190f..235f && avgS in 0.15f..0.6f && avgV in 0.25f..0.75f &&
            (hRate > 0.04f || vRate > 0.04f)
        ) {
            return Pattern.DENIM to 0.62f
        }
        if (hRate < 0.05f && vRate < 0.05f) {
            return if (hues <= 3) Pattern.SOLID to 0.82f else Pattern.SOLID to 0.6f
        }
        if (hRate > 0.12f && vRate < 0.06f) return Pattern.STRIPED to 0.68f // vertical bars
        if (vRate > 0.12f && hRate < 0.06f) return Pattern.STRIPED to 0.68f // horizontal bars
        if (hRate > 0.12f && vRate > 0.12f) {
            return if (hues <= 3) Pattern.CHECKED to 0.65f else {
                val hasGreen = run {
                    var g = 0
                    for (i in pixels.indices step 7) {
                        val p = pixels[i]
                        val hh = rgbToHsv((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF).first
                        if (hh in 70f..160f) g++
                    }
                    g > pixels.size / 28
                }
                if (hasGreen) Pattern.FLORAL to 0.55f else Pattern.GRAPHIC to 0.55f
            }
        }
        if (hRate > 0.08f || vRate > 0.08f) {
            return if (hues >= 6) Pattern.GRAPHIC to 0.5f else Pattern.SOLID to 0.5f
        }
        return Pattern.SOLID to 0.55f
    }

    fun toHex(r: Int, g: Int, b: Int): String =
        "#%02X%02X%02X".format(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))

    /**
     * Baseline skin-tone label from an average face RGB (pure JVM, tested).
     * Six buckets by brightness/saturation — confirm on the profile screen in
     * daylight; swap-in point for ML Kit face-mesh sampling later.
     */
    fun skinToneLabel(r: Int, g: Int, b: Int): String {
        val (_, s, v) = rgbToHsv(r, g, b)
        return when {
            v > 0.88f && s < 0.30f -> "Fair"
            v > 0.75f -> "Light"
            v > 0.62f -> "Medium"
            v > 0.48f -> "Olive"
            v > 0.32f -> "Brown"
            else -> "Deep"
        }
    }

    /** Centre-average face colour from a selfie bitmap → (label, hex). */
    fun estimateFaceColour(bitmap: Bitmap?): Pair<String, String> {
        if (bitmap == null) return "Not scanned" to ""
        val small = Bitmap.createScaledBitmap(bitmap, 32, 32, true)
        val pixels = IntArray(32 * 32)
        small.getPixels(pixels, 0, 32, 0, 0, 32, 32)
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var n = 0
        for (y in 8 until 24) {
            for (x in 8 until 24) {
                val p = pixels[y * 32 + x]
                rSum += AndroidColor.red(p)
                gSum += AndroidColor.green(p)
                bSum += AndroidColor.blue(p)
                n++
            }
        }
        val r = (rSum / n).toInt()
        val g = (gSum / n).toInt()
        val b = (bSum / n).toInt()
        return skinToneLabel(r, g, b) to toHex(r, g, b)
    }

    /**
     * Baseline category guess. Honest by design: strong signal only for denim
     * and extreme aspect ratios, otherwise UNKNOWN so the review screen forces
     * an explicit user confirmation.
     */
    fun suggestCategory(
        colour: ColourFamily,
        pattern: Pattern,
        aspectRatio: Float // h / w
    ): Pair<Category, Float> {
        if (pattern == Pattern.DENIM) return Category.BOTTOMS to 0.62f
        if (aspectRatio > 1.45f) return Category.DRESSES to 0.42f
        if (aspectRatio < 0.75f) return Category.OUTERWEAR to 0.38f
        if (pattern == Pattern.FLORAL && aspectRatio > 1.2f) return Category.DRESSES to 0.5f
        if (colour == ColourFamily.BLUE && pattern == Pattern.SOLID) {
            return Category.UNKNOWN to 0.3f
        }
        return Category.UNKNOWN to 0.3f
    }

    /**
     * Pure-JVM original structural + studio-background heuristic for compact accessories
     * (watches, sunglasses, belts, handbags) isolated against a clean studio border.
     */
    fun classifyAccessoryHeuristic(pixels: IntArray, w: Int, h: Int): Pair<Boolean, Float> {
        if (w < 12 || h < 12 || pixels.size < w * h) return false to 0f

        var borderR = 0L
        var borderG = 0L
        var borderB = 0L
        var borderCount = 0
        val margin = max(1, min(w, h) / 24)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < margin || x >= w - margin || y < margin || y >= h - margin) {
                    val p = pixels[y * w + x]
                    borderR += (p shr 16) and 0xFF
                    borderG += (p shr 8) and 0xFF
                    borderB += p and 0xFF
                    borderCount++
                }
            }
        }
        if (borderCount == 0) return false to 0f
        val bgR = (borderR / borderCount).toFloat()
        val bgG = (borderG / borderCount).toFloat()
        val bgB = (borderB / borderCount).toFloat()

        var cleanBorderCount = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < margin || x >= w - margin || y < margin || y >= h - margin) {
                    val p = pixels[y * w + x]
                    val dr = ((p shr 16) and 0xFF) - bgR
                    val dg = ((p shr 8) and 0xFF) - bgG
                    val db = (p and 0xFF) - bgB
                    if (sqrt(dr * dr + dg * dg + db * db) < 26f) {
                        cleanBorderCount++
                    }
                }
            }
        }
        val cleanBorderFraction = cleanBorderCount.toFloat() / borderCount.toFloat()
        if (cleanBorderFraction < 0.60f) return false to 0f

        var fgCount = 0
        var minX = w
        var maxX = -1
        var minY = h
        var maxY = -1
        var fgContrastSum = 0f
        var edgeSum = 0f
        val fgMask = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val p = pixels[idx]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val dr = r - bgR
                val dg = g - bgG
                val db = b - bgB
                val dist = sqrt(dr * dr + dg * dg + db * db)
                if (dist >= 28f) {
                    fgMask[idx] = true
                    fgCount++
                    fgContrastSum += dist
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                if (x + 1 < w && y + 1 < h) {
                    val px = pixels[idx + 1]
                    val py = pixels[idx + w]
                    val lum = 0.299f * r + 0.587f * g + 0.114f * b
                    val lumX = 0.299f * ((px shr 16) and 0xFF) + 0.587f * ((px shr 8) and 0xFF) + 0.114f * (px and 0xFF)
                    val lumY = 0.299f * ((py shr 16) and 0xFF) + 0.587f * ((py shr 8) and 0xFF) + 0.114f * (py and 0xFF)
                    edgeSum += abs(lum - lumX) + abs(lum - lumY)
                }
            }
        }

        val coverage = fgCount.toFloat() / (w * h).toFloat()
        if (fgCount == 0 || coverage !in 0.06f..0.78f || maxX <= minX || maxY <= minY) {
            return false to 0f
        }
        val avgContrast = fgContrastSum / fgCount.toFloat()
        if (avgContrast < 32f) return false to 0f

        val boxW = (maxX - minX + 1).toFloat()
        val boxH = (maxY - minY + 1).toFloat()
        val boxAspect = boxH / boxW
        val boxFill = fgCount.toFloat() / (boxW * boxH)
        val centerX = (minX + maxX) * 0.5f
        val centerY = (minY + maxY) * 0.5f

        // Check horizontal symmetry around bounding-box center (watch, sunglasses, bag).
        var symMatches = 0
        var symSamples = 0
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val mirrorX = (2f * centerX - x).toInt().coerceIn(0, w - 1)
                if (fgMask[y * w + x] == fgMask[y * w + mirrorX]) {
                    symMatches++
                }
                symSamples++
            }
        }
        val symmetry = if (symSamples > 0) symMatches.toFloat() / symSamples.toFloat() else 0f
        val normEdge = edgeSum / (w * h * 255f)

        // The 48x48 grid stretches portrait photos. Check strap widths relative
        // to the dial instead of treating any tall, symmetric dress as a watch.
        val widths = IntArray(boxH.toInt()) { row ->
            (minX..maxX).count { x -> fgMask[(minY + row) * w + x] }
        }
        val quarter = max(1, widths.size / 4)
        val dial = widths.slice(quarter until widths.size - quarter).average()
        val upperStrap = widths.take(quarter).average()
        val lowerStrap = widths.takeLast(quarter).average()
        val isWatchLike = boxAspect in 0.75f..3.6f && boxFill in 0.30f..0.86f &&
            boxH >= h * 0.42f && symmetry >= 0.72f &&
            min(upperStrap, lowerStrap) >= 0.8 * max(upperStrap, lowerStrap) &&
            abs(centerX - w * 0.5f) < w * 0.22f && abs(centerY - h * 0.5f) < h * 0.22f &&
            widths.take(quarter).sorted()[quarter / 2] <= dial * 0.76 &&
            widths.takeLast(quarter).sorted()[quarter / 2] <= dial * 0.76

        val isWideAccessory = boxAspect in 0.22f..0.58f && boxFill in 0.25f..0.78f &&
            boxW >= w * 0.40f && (symmetry >= 0.70f ||
            (symmetry >= 0.60f && cleanBorderFraction >= 0.97f && boxAspect <= 0.45f))

        fun bandFill(top: Float, bottom: Float, inset: Float): Float {
            val rows = (minY + (boxH * top).toInt()) until (minY + (boxH * bottom).toInt())
            val pad = (boxW * inset).toInt()
            val cols = (minX + pad)..(maxX - pad)
            val count = rows.sumOf { y -> cols.count { x -> fgMask[y * w + x] } }
            return count.toFloat() / max(1, rows.count() * cols.count())
        }
        val isCompactHandbag = boxAspect in 0.65f..1.55f && boxH >= h * 0.35f &&
            symmetry >= 0.74f && normEdge > 0.025f &&
            widths.take(widths.size / 3).average() < boxW * 0.28 &&
            bandFill(0f, 0.32f, 0.28f) <= 0.72f && bandFill(0.42f, 1f, 0.12f) >= 0.75f
        return if (isWatchLike || isWideAccessory || isCompactHandbag) {
            val score = (0.55f + 0.25f * symmetry + 0.20f * cleanBorderFraction).coerceIn(0.65f, 0.90f)
            true to score
        } else {
            false to 0f
        }
    }
}
