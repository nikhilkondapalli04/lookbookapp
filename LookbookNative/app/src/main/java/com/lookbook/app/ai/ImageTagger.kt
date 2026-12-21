package com.lookbook.app.ai

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import com.lookbook.app.data.AutoTags
import com.lookbook.app.data.Category
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Pattern

// ─── Objective 1: automated wardrobe digitization ───────────────────────────
// On-device baseline tagger (no network, no model download):
//  • colour   → dominant-colour extraction from a downscaled bitmap + HSV bucketing
//  • pattern  → texture analysis on a 48px grid (edge density H/V + hue diversity)
//  • category → heuristic from pattern + aspect ratio (DENIM→Bottoms, very
//               tall→Dresses, very wide→Outerwear, else UNKNOWN + user confirms)
// Review screen (Collections) shows every suggestion with its confidence %.
// Swap-in point: replace suggestCategory() with an ML Kit / TFLite classifier
// without changing the WardrobeStore or UI contracts.

object ImageTagger {

    fun analyze(bitmap: Bitmap?): AutoTags {
        if (bitmap == null) {
            return AutoTags(
                category = Category.UNKNOWN, categoryConfidence = 0f,
                colour = ColourFamily.UNKNOWN, colourConfidence = 0f,
                pattern = Pattern.UNKNOWN, patternConfidence = 0f,
                explanation = "No image data — please pick a photo and confirm tags manually."
            )
        }
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val aspect = h.toFloat() / w.toFloat() // >1 = tall garment photo

        // Centre-crop average colour (ignores background borders).
        val small = Bitmap.createScaledBitmap(bitmap, 32, 32, true)
        val pixels32 = IntArray(32 * 32)
        small.getPixels(pixels32, 0, 32, 0, 0, 32, 32)
        var rSum = 0L; var gSum = 0L; var bSum = 0L; var n = 0
        for (y in 8 until 24) for (x in 8 until 24) {
            val p = pixels32[y * 32 + x]
            rSum += AndroidColor.red(p); gSum += AndroidColor.green(p); bSum += AndroidColor.blue(p); n++
        }
        val r = (rSum / n).toInt(); val g = (gSum / n).toInt(); val b = (bSum / n).toInt()
        val (colour, colourConf) = bucketColour(r, g, b)

        // Pattern grid (48px) — pure pixel logic, unit-testable via detectPattern().
        val grid = Bitmap.createScaledBitmap(bitmap, 48, 48, true)
        val gridPixels = IntArray(48 * 48)
        grid.getPixels(gridPixels, 0, 48, 0, 0, 48, 48)
        val (pattern, patternConf) = detectPattern(gridPixels, 48, 48)

        val (category, catConf) = suggestCategory(colour, pattern, aspect)

        val explanation = buildString {
            append("On-device scan: ${colour.label} (${(colourConf * 100).toInt()}%), ")
            append("${pattern.label.lowercase()} pattern (${(patternConf * 100).toInt()}%). ")
            if (category == Category.UNKNOWN) {
                append("Category needs your confirmation — classifier not bundled yet.")
            } else {
                append("Guessed ${category.label} (${(catConf * 100).toInt()}%) — confirm below.")
            }
        }
        return AutoTags(
            category = category, categoryConfidence = catConf,
            colour = colour, colourConfidence = colourConf,
            pattern = pattern, patternConfidence = patternConf,
            explanation = explanation
        )
    }

    // ── Pure JVM logic (no android.graphics) — covered by ImageTaggerTest ──

    /** RGB 0..255 → HSV (h 0..360, s 0..1, v 0..1). */
    fun rgbToHsv(r: Int, g: Int, b: Int): Triple<Float, Float, Float> {
        val rf = r / 255f; val gf = g / 255f; val bf = b / 255f
        val max = maxOf(rf, gf, bf); val min = minOf(rf, gf, bf)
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
        if (kotlin.math.abs(r - g) < 18 && kotlin.math.abs(g - b) < 18 && chromatic) {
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
        var hEdges = 0; var hCount = 0
        var vEdges = 0; var vCount = 0
        val hueBuckets = BooleanArray(12)
        var sSum = 0f; var vSum = 0f
        val brightness = FloatArray(n)

        for (y in 0 until h) for (x in 0 until w) {
            val p = pixels[y * w + x]
            val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
            val (hh, ss, vv) = rgbToHsv(r, g, b)
            brightness[y * w + x] = 0.299f * r + 0.587f * g + 0.114f * b
            hueBuckets[((hh / 30f).toInt()).coerceIn(0, 11)] = true
            sSum += ss; vSum += vv
            if (x + 1 < w) {
                val q = pixels[y * w + x + 1]
                val qr = (q shr 16) and 0xFF; val qg = (q shr 8) and 0xFF; val qb = q and 0xFF
                val qb2 = 0.299f * qr + 0.587f * qg + 0.114f * qb
                if (kotlin.math.abs(brightness[y * w + x] - qb2) > 30f) hEdges++
                hCount++
            }
            if (y + 1 < h) {
                val q = pixels[(y + 1) * w + x]
                val qr = (q shr 16) and 0xFF; val qg = (q shr 8) and 0xFF; val qb = q and 0xFF
                val qb2 = 0.299f * qr + 0.587f * qg + 0.114f * qb
                if (kotlin.math.abs(brightness[y * w + x] - qb2) > 30f) vEdges++
                vCount++
            }
        }
        val hRate = hEdges.toFloat() / hCount.coerceAtLeast(1)
        val vRate = vEdges.toFloat() / vCount.coerceAtLeast(1)
        val hues = hueBuckets.count { it }
        val avgS = sSum / n; val avgV = vSum / n
        // Median-ish hue: reuse average bucket centre for denim check.
        var hueSum = 0f; var hueN = 0
        for (y in h / 4 until 3 * h / 4 step 2) for (x in w / 4 until 3 * w / 4 step 2) {
            val p = pixels[y * w + x]
            hueSum += rgbToHsv((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF).first
            hueN++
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
                // Many hues + dense edges: floral (natural greens/pinks) vs graphic.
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
        var rSum = 0L; var gSum = 0L; var bSum = 0L; var n = 0
        for (y in 8 until 24) for (x in 8 until 24) {
            val p = pixels[y * 32 + x]
            rSum += AndroidColor.red(p); gSum += AndroidColor.green(p); bSum += AndroidColor.blue(p); n++
        }
        val r = (rSum / n).toInt(); val g = (gSum / n).toInt(); val b = (bSum / n).toInt()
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
            // Solid blue could be jeans or a top — weak signal, stay honest.
            return Category.UNKNOWN to 0.3f
        }
        return Category.UNKNOWN to 0.3f
    }
}
