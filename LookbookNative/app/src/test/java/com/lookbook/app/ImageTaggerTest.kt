package com.lookbook.app

import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.AutoTags
import com.lookbook.app.data.Category
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageTaggerTest {

    private fun solidPixels(w: Int, h: Int, argb: Int): IntArray =
        IntArray(w * h) { argb }

    @Test
    fun bucketColourPrimaryFamilies() {
        assertEquals(ColourFamily.WHITE, ImageTagger.bucketColour(250, 250, 250).first)
        assertEquals(ColourFamily.BLACK, ImageTagger.bucketColour(10, 10, 12).first)
        assertEquals(ColourFamily.RED, ImageTagger.bucketColour(200, 30, 30).first)
        assertEquals(ColourFamily.BLUE, ImageTagger.bucketColour(30, 150, 200).first)
    }

    @Test
    fun solidImageDetectsSolid() {
        val (pattern, conf) = ImageTagger.detectPattern(solidPixels(24, 24, 0xFF808080.toInt()), 24, 24)
        assertEquals(Pattern.SOLID, pattern)
        assertTrue(conf >= 0.6f)
    }

    @Test
    fun horizontalStripesDetectStriped() {
        val w = 24; val h = 24
        val pixels = IntArray(w * h) { i ->
            val y = i / w
            if ((y / 4) % 2 == 0) 0xFF111111.toInt() else 0xFFF2F2F2.toInt()
        }
        assertEquals(Pattern.STRIPED, ImageTagger.detectPattern(pixels, w, h).first)
    }

    @Test
    fun checkerDetectsChecked() {
        val w = 24; val h = 24
        val pixels = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (((x / 4) + (y / 4)) % 2 == 0) 0xFF111111.toInt() else 0xFFF2F2F2.toInt()
        }
        assertEquals(Pattern.CHECKED, ImageTagger.detectPattern(pixels, w, h).first)
    }

    @Test
    fun denimTextureDetectsDenim() {
        val w = 24; val h = 24
        val pixels = IntArray(w * h) { i ->
            val y = i / w
            if (y % 2 == 0) (0xFF shl 24) or (80 shl 16) or (110 shl 8) or 160
            else (0xFF shl 24) or (40 shl 16) or (70 shl 8) or 120
        }
        assertEquals(Pattern.DENIM, ImageTagger.detectPattern(pixels, w, h).first)
    }

    @Test
    fun suggestCategoryHeuristics() {
        assertEquals(
            Category.BOTTOMS,
            ImageTagger.suggestCategory(ColourFamily.BLUE, Pattern.DENIM, 1.0f).first
        )
        assertEquals(
            Category.DRESSES,
            ImageTagger.suggestCategory(ColourFamily.RED, Pattern.SOLID, 1.6f).first
        )
        assertEquals(
            Category.OUTERWEAR,
            ImageTagger.suggestCategory(ColourFamily.BEIGE, Pattern.SOLID, 0.6f).first
        )
        assertEquals(
            Category.UNKNOWN,
            ImageTagger.suggestCategory(ColourFamily.WHITE, Pattern.SOLID, 1.0f).first
        )
    }

    @Test
    fun autoTagsDefaultsPreserveCompatibility() {
        val tags = AutoTags(
            category = Category.TOPS,
            categoryConfidence = 0.8f,
            colour = ColourFamily.WHITE,
            colourConfidence = 0.9f,
            pattern = Pattern.SOLID,
            patternConfidence = 0.85f,
            explanation = "Test shirt"
        )
        assertTrue(tags.isWearable)
        assertNull(tags.rejectionReason)
    }

    @Test
    fun analyzeNullBitmapMarksNotWearable() {
        val tags = ImageTagger.analyze(null)
        assertFalse(tags.isWearable)
        assertTrue(!tags.rejectionReason.isNullOrBlank())
    }
}
