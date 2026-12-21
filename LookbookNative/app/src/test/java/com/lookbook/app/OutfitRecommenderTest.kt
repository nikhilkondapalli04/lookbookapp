package com.lookbook.app

import com.lookbook.app.ai.OutfitRecommender
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Formality
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.Vibe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutfitRecommenderTest {

    private fun item(id: String, cat: Category, colour: ColourFamily, form: Formality) =
        ClothingItem(id, id, category = cat, colour = colour, pattern = Pattern.SOLID,
            formality = form, vibes = setOf(Vibe.MINIMALIST))

    @Test
    fun emptyWithoutTopAndBottom() {
        val only = listOf(item("1", Category.TOPS, ColourFamily.WHITE, Formality.CASUAL))
        assertTrue(OutfitRecommender.recommend(only, Occasion.WEEKEND).isEmpty())
    }

    @Test
    fun completeBaseScores30AndRanksFormality() {
        val wardrobe = listOf(
            item("t1", Category.TOPS, ColourFamily.WHITE, Formality.FORMAL),
            item("b1", Category.BOTTOMS, ColourFamily.BLACK, Formality.FORMAL),
            item("t2", Category.TOPS, ColourFamily.RED, Formality.CASUAL),
            item("b2", Category.BOTTOMS, ColourFamily.YELLOW, Formality.CASUAL)
        )
        val ranked = OutfitRecommender.recommend(wardrobe, Occasion.FORMAL)
        assertTrue(ranked.isNotEmpty())
        // Formal pair should outrank the casual pair for a FORMAL occasion.
        assertEquals("t1", ranked.first().items.first { it.category == Category.TOPS }.id)
        assertTrue(ranked.first().whyItWorks.isNotEmpty())
        assertEquals(
            ranked.first().score.total,
            ranked.first().score.completeness + ranked.first().score.colour +
                ranked.first().score.formality + ranked.first().score.vibe
        )
    }

    @Test
    fun outerwearAddsCompletenessBonus() {
        val wardrobe = listOf(
            item("t", Category.TOPS, ColourFamily.WHITE, Formality.CASUAL),
            item("b", Category.BOTTOMS, ColourFamily.BLUE, Formality.CASUAL),
            item("o", Category.OUTERWEAR, ColourFamily.BEIGE, Formality.CASUAL)
        )
        val ranked = OutfitRecommender.recommend(wardrobe, Occasion.WEEKEND)
        // Base 30 + outerwear 5 = 35 (shoes would add the final 5 → 40).
        assertTrue(ranked.any { it.items.size == 3 && it.score.completeness == 35 })
    }

    @Test
    fun shoesCompleteHeadToToe() {
        val wardrobe = listOf(
            item("t", Category.TOPS, ColourFamily.WHITE, Formality.CASUAL),
            item("b", Category.BOTTOMS, ColourFamily.BLUE, Formality.CASUAL),
            item("o", Category.OUTERWEAR, ColourFamily.BEIGE, Formality.CASUAL),
            ClothingItem(
                "s", "White Sneakers", category = Category.SHOES,
                colour = ColourFamily.WHITE, pattern = Pattern.SOLID,
                formality = Formality.CASUAL, vibes = setOf(Vibe.MINIMALIST)
            )
        )
        val ranked = OutfitRecommender.recommend(wardrobe, Occasion.WEEKEND)
        assertTrue(ranked.any { it.items.size == 4 && it.score.completeness == 40 })
    }

    @Test
    fun dressFormsCompleteBase() {
        val wardrobe = listOf(
            ClothingItem(
                "d", "Summer Dress", category = Category.DRESSES,
                colour = ColourFamily.RED, pattern = Pattern.FLORAL,
                formality = Formality.CASUAL, vibes = setOf(Vibe.MINIMALIST)
            )
        )
        val ranked = OutfitRecommender.recommend(wardrobe, Occasion.WEEKEND)
        assertTrue(ranked.isNotEmpty())
        assertTrue(ranked.first().items.any { it.category == Category.DRESSES })
        assertEquals(30, ranked.first().score.completeness)
    }
}
