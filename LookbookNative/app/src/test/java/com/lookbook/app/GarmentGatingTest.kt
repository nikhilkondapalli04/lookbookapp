package com.lookbook.app

import com.google.gson.Gson
import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.AutoTags
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.GarmentAnalysisOutcome
import com.lookbook.app.data.GarmentAnalysisResult
import com.lookbook.app.data.ImageDecoder
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.PendingUpload
import com.lookbook.app.data.UploadCreateOutcome
import java.io.File
import kotlin.math.exp
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GarmentGatingTest {
    @Test
    fun studioAccessoryDetectionMatchesSingleItemFixtures() {
        // Regenerate with java LookbookNative/tools/AccessoryFixtures.java from the repo root.
        val resource = requireNotNull(javaClass.getResourceAsStream("/accessory-grids.bin"))
        java.io.DataInputStream(resource.buffered()).use { input ->
            val count = input.readInt()
            assertTrue("Expected at least 18 studio photos", count >= 18)
            var accessories = 0
            repeat(count) {
                val name = input.readUTF()
                val expected = input.readBoolean()
                if (expected) accessories++
                val pixels = IntArray(48 * 48) { input.readInt() }
                assertEquals(name, expected, ImageTagger.classifyAccessoryHeuristic(pixels, 48, 48).first)
            }
            assertTrue("Missing positive fixtures", accessories >= 5)
            assertTrue("Missing negative fixtures", count - accessories >= 13)
            assertEquals("Unexpected trailing fixture data", -1, input.read())
        }
    }

    private fun solidPixels(w: Int, h: Int, r: Int, g: Int, b: Int): IntArray {
        val argb = (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
        return IntArray(w * h) { argb }
    }

    /** Builds a synthetic centered garment silhouette on a neutral studio background. */
    private fun garmentSilhouettePixels(w: Int = 32, h: Int = 32): IntArray {
        val bg = (0xFF shl 24) or (240 shl 16) or (240 shl 8) or 240
        val shirtA = (0xFF shl 24) or (32 shl 16) or (85 shl 8) or 145
        val shirtB = (0xFF shl 24) or (45 shl 16) or (105 shl 8) or 170
        return IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val inTorso = x in (w / 4) until (3 * w / 4) && y in (h / 5) until (4 * h / 5)
            val inSleeves = x in (w / 8) until (7 * w / 8) && y in (h / 5) until (2 * h / 5)
            if (inTorso || inSleeves) {
                if ((x + y) % 2 == 0) shirtA else shirtB
            } else {
                bg
            }
        }
    }

    private fun buildMlpWeightsJson(
        hiddenDim: Int = 2,
        w1: Array<FloatArray>,
        b1: FloatArray,
        w2: FloatArray,
        b2: Float,
        threshold: Float = 0.5f
    ): String {
        val payload = mapOf(
            "version" to 1,
            "input_size" to 32,
            "feature_dim" to 128,
            "hidden_dim" to hiddenDim,
            "mean" to FloatArray(128) { 0f },
            "std" to FloatArray(128) { 1f },
            "w1" to w1,
            "b1" to b1,
            "w2" to w2,
            "b2" to b2,
            "threshold" to threshold
        )
        return Gson().toJson(payload)
    }

    @Test
    fun extractLiteFeaturesMatchesFrozen128Contract() {
        val pixels = garmentSilhouettePixels(32, 32)
        val features = ImageTagger.extractLiteFeatures(pixels, 32, 32)

        assertEquals(128, features.size)
        assertTrue(features.all { it.isFinite() })

        // Global histograms must each sum to ~1.0 (1024 / 1024).
        val hueHistSum = (96..107).sumOf { features[it].toDouble() }
        val satHistSum = (108..111).sumOf { features[it].toDouble() }
        val valHistSum = (112..115).sumOf { features[it].toDouble() }
        val edgeHistSum = (116..119).sumOf { features[it].toDouble() }
        assertEquals(1.0, hueHistSum, 1e-4)
        assertEquals(1.0, satHistSum, 1e-4)
        assertEquals(1.0, valHistSum, 1e-4)
        assertEquals(1.0, edgeHistSum, 1e-4)

        // Center (dark blue garment) should have significantly lower brightness than bright border.
        assertTrue(features[120] < features[123]) // center_R < border_R
        assertTrue(features[126] > features[127]) // center_E > border_E
    }

    @Test
    fun extractLiteFeaturesResamplesArbitraryResolution() {
        val pixels64 = garmentSilhouettePixels(64, 48)
        val features = ImageTagger.extractLiteFeatures(pixels64, 64, 48)
        assertEquals(128, features.size)
        assertTrue(features.all { it.isFinite() })
        assertTrue(features[120] < features[123])
    }

    @Test
    fun classifyWearableLiteEvaluatesMlpJsonCorrectly() {
        val garment = garmentSilhouettePixels(32, 32)
        // Feature[123] (border_R) is ~0.94 and Feature[120] (center_R) is ~0.15 -> (border_R - center_R) > 0.5
        val row0 = FloatArray(128) { 0f }.apply {
            this[123] = 4.0f
            this[120] = -4.0f
        }
        val row1 = FloatArray(128) { 0f }

        val positiveJson = buildMlpWeightsJson(
            hiddenDim = 2,
            w1 = arrayOf(row0, row1),
            b1 = floatArrayOf(0f, 0f),
            w2 = floatArrayOf(2.0f, 0f),
            b2 = -1.0f,
            threshold = 0.65f
        )
        val (wearablePos, reasonPos) = ImageTagger.classifyWearableLite(garment, 32, 32, positiveJson)
        assertTrue("Expected garment to pass MLP gate, got: $reasonPos", wearablePos)

        val negativeJson = buildMlpWeightsJson(
            hiddenDim = 2,
            w1 = arrayOf(row0, row1),
            b1 = floatArrayOf(0f, 0f),
            w2 = floatArrayOf(-3.0f, 0f),
            b2 = 0.0f,
            threshold = 0.65f
        )
        val (wearableNeg, reasonNeg) = ImageTagger.classifyWearableLite(garment, 32, 32, negativeJson)
        assertFalse("Expected negative MLP logit to reject", wearableNeg)
        assertTrue(reasonNeg.contains("Non-clothing", ignoreCase = true))
    }

    @Test
    fun uniformWallAndBlankFramesAreDeterministicallyRejected() {
        val alwaysPassJson = buildMlpWeightsJson(
            hiddenDim = 1,
            w1 = arrayOf(FloatArray(128) { 0f }),
            b1 = floatArrayOf(5.0f),
            w2 = floatArrayOf(5.0f),
            b2 = 5.0f,
            threshold = 0.5f
        )

        val whiteBlank = solidPixels(32, 32, 252, 252, 252)
        val greyWall = solidPixels(32, 32, 165, 162, 158)
        val blackFrame = solidPixels(32, 32, 4, 4, 4)
        val skinCloseup = solidPixels(32, 32, 212, 162, 132)

        assertFalse(ImageTagger.classifyWearableLite(whiteBlank, 32, 32, alwaysPassJson).first)
        assertFalse(ImageTagger.classifyWearableLite(greyWall, 32, 32, alwaysPassJson).first)
        assertFalse(ImageTagger.classifyWearableLite(blackFrame, 32, 32, alwaysPassJson).first)
        assertFalse(ImageTagger.classifyWearableLite(skinCloseup, 32, 32, alwaysPassJson).first)

        // Also verified with null assetWeightsJson (fallback mode)
        assertFalse(ImageTagger.classifyWearableLite(whiteBlank, 32, 32, null).first)
        assertFalse(ImageTagger.classifyWearableLite(greyWall, 32, 32, null).first)
        assertFalse(ImageTagger.classifyWearableLite(skinCloseup, 32, 32, null).first)
    }

    @Test
    fun fallbackModeAcceptsDistinctGarmentSilhouette() {
        val garment = garmentSilhouettePixels(48, 48)
        val (wearable, reason) = ImageTagger.classifyWearableLite(garment, 48, 48, null)
        assertTrue("Expected garment silhouette to pass offline fallback: $reason", wearable)
    }

    @Test
    fun fastApiDetailAndHttpFailureClassification() {
        // 422 FastAPI rejection with string detail
        val detail422 = """{"detail": "Rejected non-clothing image: non_clothing"}"""
        assertEquals(
            "Rejected non-clothing image: non_clothing",
            BackendRepository.parseFastApiDetail(detail422)
        )
        val res422 = BackendRepository.classifyHttpFailure(422, detail422)
        assertTrue(res422.isRejection)
        assertEquals("Rejected non-clothing image: non_clothing", res422.message)

        // 400 corrupt/invalid image rejection
        val detail400 = """{"detail": "Invalid or unreadable image file."}"""
        val res400 = BackendRepository.classifyHttpFailure(400, detail400)
        assertTrue(res400.isRejection)
        assertEquals("Invalid or unreadable image file.", res400.message)

        // 422 FastAPI Pydantic list detail
        val listDetail = """{"detail": [{"loc": ["body", "category"], "msg": "Input should be valid", "type": "enum"}]}"""
        assertEquals("Input should be valid", BackendRepository.parseFastApiDetail(listDetail))

        // 503 / 502 must NOT map to rejection (allows offline/local fallback)
        val detail503 = """{"detail": "ImageKit not configured"}"""
        val res503 = BackendRepository.classifyHttpFailure(503, detail503)
        assertFalse(res503.isRejection)
        assertEquals("ImageKit not configured", res503.message)

        val res502 = BackendRepository.classifyHttpFailure(502, "<html>Bad Gateway</html>")
        assertFalse(res502.isRejection)
        assertNull(BackendRepository.parseFastApiDetail("<html>Bad Gateway</html>"))
    }

    @Test
    fun outcomeSealedClassesAndSampleSizeContract() {
        val sampleItem = ClothingItem(
            id = "id-1",
            name = "Navy Blazer",
            category = Category.OUTERWEAR,
            colour = ColourFamily.NAVY,
            pattern = Pattern.SOLID
        )
        val success: UploadCreateOutcome = UploadCreateOutcome.Success(sampleItem)
        val rejected: UploadCreateOutcome = UploadCreateOutcome.Rejected("Not a garment")
        val unavailable: UploadCreateOutcome = UploadCreateOutcome.NetworkUnavailable("Offline")

        assertTrue(success is UploadCreateOutcome.Success)
        assertTrue(rejected is UploadCreateOutcome.Rejected)
        assertTrue(unavailable is UploadCreateOutcome.NetworkUnavailable)

        val tags = AutoTags(
            category = Category.DRESSES,
            categoryConfidence = 0.9f,
            colour = ColourFamily.RED,
            colourConfidence = 0.85f,
            pattern = Pattern.FLORAL,
            patternConfidence = 0.8f,
            explanation = "Floral red dress",
            isWearable = true,
            rejectionReason = null
        )
        val analysisOutcome: GarmentAnalysisOutcome =
            GarmentAnalysisOutcome.Result(GarmentAnalysisResult(true, "wearable", tags))
        assertTrue(analysisOutcome is GarmentAnalysisOutcome.Result)

        // Power-of-2 sample size checks
        assertEquals(1, ImageDecoder.computeInSampleSize(800, 600, 1024))
        assertEquals(2, ImageDecoder.computeInSampleSize(2400, 2200, 1024))
        assertEquals(4, ImageDecoder.computeInSampleSize(4200, 4200, 1024))
    }

    private fun loadActualLiteAssetJson(): String {
        val candidates = listOf(
            File("src/main/assets/garment_classifier_lite.json"),
            File("app/src/main/assets/garment_classifier_lite.json")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate garment_classifier_lite.json from ${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    private fun referenceMlpProbability(features: FloatArray, weights: ImageTagger.GarmentLiteWeights): Double {
        val z = DoubleArray(128) { i ->
            val denom = max(weights.std[i].toDouble(), 1e-6)
            (features[i].toDouble() - weights.mean[i].toDouble()) / denom
        }
        var logit = weights.b2.toDouble()
        for (j in 0 until weights.hiddenDim) {
            var acc = weights.b1[j].toDouble()
            val row = weights.w1[j]
            for (i in 0 until 128) {
                acc += row[i].toDouble() * z[i]
            }
            val hidden = max(0.0, acc)
            logit += weights.w2[j].toDouble() * hidden
        }
        return 1.0 / (1.0 + exp(-logit))
    }

    @Test
    fun actualLiteAssetSchemaAndCrossLanguageFeatureParity() {
        val assetJson = loadActualLiteAssetJson()
        val weights = Gson().fromJson(assetJson, ImageTagger.GarmentLiteWeights::class.java)
        assertTrue("garment_classifier_lite.json failed schema validation", weights.isValid())
        assertEquals(1, weights.version)
        assertEquals(32, weights.inputSize)
        assertEquals(128, weights.featureDim)
        assertTrue(weights.threshold in 0.1f..0.95f)

        // 1. Left-half pure red (255,0,0), right-half pure blue (0,0,255) — matches test_garment_classifier.py
        val splitPixels = IntArray(32 * 32) { idx ->
            val x = idx % 32
            if (x < 16) (0xFF shl 24) or (255 shl 16) else (0xFF shl 24) or 255
        }
        val splitFeat = ImageTagger.extractLiteFeatures(splitPixels, 32, 32)
        assertEquals(1.0f, splitFeat[0], 1e-5f)
        assertEquals(0.0f, splitFeat[1], 1e-5f)
        assertEquals(0.0f, splitFeat[2], 1e-5f)
        assertEquals(0.0f, splitFeat[9], 1e-5f)
        assertEquals(0.0f, splitFeat[10], 1e-5f)
        assertEquals(1.0f, splitFeat[11], 1e-5f)
        assertEquals(0.5f, splitFeat[96 + 0], 1e-5f) // H=0 bin
        assertEquals(0.5f, splitFeat[96 + 8], 1e-5f) // H=240 bin
        assertEquals(1.0f, splitFeat[108 + 3], 1e-5f) // S=1 bin 3
        assertEquals(1.0f, splitFeat[112 + 3], 1e-5f) // V=1 bin 3
        assertEquals(0.5f, splitFeat[120], 1e-5f) // center_R
        assertEquals(0.5f, splitFeat[122], 1e-5f) // center_B
        assertEquals(0.5f, splitFeat[123], 1e-5f) // border_R
        assertEquals(0.5f, splitFeat[125], 1e-5f) // border_B

        // 2. Hue wrap near 360: RGB(255, 0, 1) -> H ≈ 359.76 -> bin 11
        val wrapPixels = solidPixels(32, 32, 255, 0, 1)
        val wrapFeat = ImageTagger.extractLiteFeatures(wrapPixels, 32, 32)
        assertEquals(1.0f, wrapFeat[96 + 11], 1e-5f)
        assertEquals(1.0f, wrapFeat[108 + 3], 1e-5f)
        assertEquals(1.0f, wrapFeat[112 + 3], 1e-5f)
        assertEquals(1.0f, wrapFeat[116 + 0], 1e-5f) // zero edges

        // 3. Deterministic gradient pattern — verify finite-diff edge scaling and MLP decision matches reference math
        val gradPixels = IntArray(32 * 32) { idx ->
            val x = idx % 32
            val y = idx / 32
            val r = (x * 8) % 256
            val g = (y * 8) % 256
            val b = ((x + y) * 4) % 256
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val gradFeat = ImageTagger.extractLiteFeatures(gradPixels, 32, 32)
        val refProb = referenceMlpProbability(gradFeat, weights)
        val (kotlinWearable, reason) = ImageTagger.classifyWearableLite(gradPixels, 32, 32, assetJson)
        assertEquals(
            "Kotlin classifyWearableLite diverged from reference MLP prob=$refProb thr=${weights.threshold} ($reason)",
            refProb >= weights.threshold,
            kotlinWearable
        )
    }

    @Test
    fun actualLiteAssetPredictsGarmentsVsAdversarialObjectsConsistently() {
        val assetJson = loadActualLiteAssetJson()

        // Studio dress silhouette on light neutral background -> wearable
        val bg = (0xFF shl 24) or (245 shl 16) or (245 shl 8) or 245
        val dressCol = (0xFF shl 24) or (165 shl 16) or (34 shl 8) or 52
        val dressPixels = IntArray(32 * 32) { idx ->
            val x = idx % 32
            val y = idx / 32
            val inBodice = x in 10..21 && y in 4..13
            val inSkirt = y in 14..28 && x in (10 - (y - 14) / 3)..(21 + (y - 14) / 3)
            if (inBodice || inSkirt) dressCol else bg
        }
        val (dressOk, dressReason) = ImageTagger.classifyWearableLite(dressPixels, 32, 32, assetJson)
        assertTrue("Expected studio dress silhouette to pass actual lite model: $dressReason", dressOk)

        // Smooth studio shirt silhouette on light neutral background -> wearable
        val shirtCol = (0xFF shl 24) or (32 shl 16) or (85 shl 8) or 145
        val shirtPixels = IntArray(32 * 32) { idx ->
            val x = idx % 32
            val y = idx / 32
            val inTorso = x in 8 until 24 && y in 6 until 26
            val inSleeves = x in 4 until 28 && y in 6 until 13
            if (inTorso || inSleeves) shirtCol else bg
        }
        val (shirtOk, shirtReason) = ImageTagger.classifyWearableLite(shirtPixels, 32, 32, assetJson)
        assertTrue("Expected studio shirt silhouette to pass actual lite model: $shirtReason", shirtOk)

        // Adversarial non-clothing inputs -> rejected
        val blankWhite = solidPixels(32, 32, 255, 255, 255)
        val greyWall = solidPixels(32, 32, 185, 182, 175)
        val darkFrame = solidPixels(32, 32, 8, 8, 8)
        val skinCloseup = solidPixels(32, 32, 212, 162, 132)
        // High-frequency pseudo-random noise
        var seed = 42L
        val noisePixels = IntArray(32 * 32) {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            val r = ((seed ushr 16) and 0xFF).toInt()
            val g = ((seed ushr 24) and 0xFF).toInt()
            val b = ((seed ushr 32) and 0xFF).toInt()
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        assertFalse(ImageTagger.classifyWearableLite(blankWhite, 32, 32, assetJson).first)
        assertFalse(ImageTagger.classifyWearableLite(greyWall, 32, 32, assetJson).first)
        assertFalse(ImageTagger.classifyWearableLite(darkFrame, 32, 32, assetJson).first)
        assertFalse(ImageTagger.classifyWearableLite(skinCloseup, 32, 32, assetJson).first)
        assertFalse(ImageTagger.classifyWearableLite(noisePixels, 32, 32, assetJson).first)
    }

    @Test
    fun pendingUploadClearResetsAllFields() {
        PendingUpload.imageUri = "content://media/external/images/media/42"
        PendingUpload.tags = AutoTags(
            category = Category.TOPS,
            categoryConfidence = 0.9f,
            colour = ColourFamily.BLUE,
            colourConfidence = 0.8f,
            pattern = Pattern.SOLID,
            patternConfidence = 0.9f,
            explanation = "Blue tee"
        )
        PendingUpload.clear()
        assertNull(PendingUpload.imageUri)
        assertNull(PendingUpload.bitmap)
        assertNull(PendingUpload.tags)
    }
}
