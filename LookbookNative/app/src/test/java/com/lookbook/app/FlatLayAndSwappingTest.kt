package com.lookbook.app

import com.lookbook.app.ai.FlatLayBitmapProcessor
import com.lookbook.app.ai.OutfitRecommender
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.BboxDto
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Formality
import com.lookbook.app.data.IsolatedGarmentDraft
import com.lookbook.app.data.IsolatedItemDto
import com.lookbook.app.data.LayeringPreference
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.PalettePreference
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.PendingUpload
import com.lookbook.app.data.PhotoIsolationResponseDto
import com.lookbook.app.data.RecommendationRequestDto
import com.lookbook.app.data.TailoringPreferences
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.VirtualTryOnOutfit
import com.lookbook.app.data.WardrobeBatchCreateDto
import com.lookbook.app.data.WardrobeByCategoryResponseDto
import com.lookbook.app.data.WardrobeItemCreateDto
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.data.WeatherCondition
import com.lookbook.app.data.cycleCategoryItem
import com.lookbook.app.data.defaultForWardrobe
import com.lookbook.app.data.isWearing
import com.lookbook.app.data.swapSlotItem
import com.lookbook.app.data.syncWithWardrobe
import com.lookbook.app.data.toggleItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlatLayAndSwappingTest {

    private val shirtWhite = ClothingItem(
        id = "top-white",
        name = "Crisp Linen Shirt",
        category = Category.TOPS,
        colour = ColourFamily.WHITE,
        pattern = Pattern.SOLID,
        formality = Formality.SMART_CASUAL,
        vibes = setOf(Vibe.MINIMALIST, Vibe.SMART)
    )
    private val teeRed = ClothingItem(
        id = "top-red",
        name = "Crimson Graphic Tee",
        category = Category.TOPS,
        colour = ColourFamily.RED,
        pattern = Pattern.GRAPHIC,
        formality = Formality.CASUAL,
        vibes = setOf(Vibe.STREETWEAR)
    )
    private val teeBeige = ClothingItem(
        id = "top-beige",
        name = "Oatmeal Knit Tee",
        category = Category.TOPS,
        colour = ColourFamily.BEIGE,
        pattern = Pattern.SOLID,
        formality = Formality.CASUAL,
        vibes = setOf(Vibe.COZY, Vibe.MINIMALIST)
    )
    private val trousersGrey = ClothingItem(
        id = "bot-grey",
        name = "Tailored Trousers",
        category = Category.BOTTOMS,
        colour = ColourFamily.GREY,
        pattern = Pattern.SOLID,
        formality = Formality.FORMAL,
        vibes = setOf(Vibe.SMART, Vibe.MINIMALIST)
    )
    private val chinosBrown = ClothingItem(
        id = "bot-brown",
        name = "Earth Chinos",
        category = Category.BOTTOMS,
        colour = ColourFamily.BROWN,
        pattern = Pattern.SOLID,
        formality = Formality.SMART_CASUAL,
        vibes = setOf(Vibe.MINIMALIST)
    )
    private val blazerBrown = ClothingItem(
        id = "out-blazer",
        name = "Tailored Wool Blazer",
        category = Category.OUTERWEAR,
        colour = ColourFamily.BROWN,
        pattern = Pattern.SOLID,
        formality = Formality.FORMAL,
        vibes = setOf(Vibe.SMART)
    )
    private val trenchBeige = ClothingItem(
        id = "out-trench",
        name = "Classic Trench",
        category = Category.OUTERWEAR,
        colour = ColourFamily.BEIGE,
        pattern = Pattern.SOLID,
        formality = Formality.FORMAL,
        vibes = setOf(Vibe.SMART, Vibe.MINIMALIST)
    )
    private val loafersBlack = ClothingItem(
        id = "sho-loafers",
        name = "Leather Loafers",
        category = Category.SHOES,
        colour = ColourFamily.BLACK,
        pattern = Pattern.SOLID,
        formality = Formality.FORMAL,
        vibes = setOf(Vibe.SMART)
    )
    private val watchSilver = ClothingItem(
        id = "acc-watch",
        name = "Silver Dress Watch",
        category = Category.ACCESSORIES,
        colour = ColourFamily.GREY,
        pattern = Pattern.SOLID,
        formality = Formality.SMART_CASUAL,
        vibes = setOf(Vibe.MINIMALIST, Vibe.SMART)
    )
    private val beltBrown = ClothingItem(
        id = "acc-belt",
        name = "Woven Leather Belt",
        category = Category.ACCESSORIES,
        colour = ColourFamily.BROWN,
        pattern = Pattern.SOLID,
        formality = Formality.SMART_CASUAL,
        vibes = setOf(Vibe.MINIMALIST)
    )
    private val silkDress = ClothingItem(
        id = "drs-1",
        name = "Black Midi Dress",
        category = Category.DRESSES,
        colour = ColourFamily.BLACK,
        pattern = Pattern.SOLID,
        formality = Formality.FORMAL,
        vibes = setOf(Vibe.MINIMALIST, Vibe.SMART)
    )

    @Test
    fun accessorySlotSupportsToggleSwapCycleDefaultAndSync() {
        val wardrobe = listOf(shirtWhite, teeRed, trousersGrey, blazerBrown, loafersBlack, watchSilver, beltBrown)

        var state = defaultForWardrobe(wardrobe)
        assertEquals(shirtWhite, state.top)
        assertEquals(trousersGrey, state.bottom)
        assertEquals(blazerBrown, state.outerwear)
        assertEquals(loafersBlack, state.shoes)
        assertEquals(watchSilver, state.accessory)
        assertTrue(isWearing(state, watchSilver))
        assertTrue(watchSilver in state.equippedItems)

        // Cycle accessory from Silver Watch -> Brown Belt -> wraps back to Silver Watch
        state = cycleCategoryItem(state, Category.ACCESSORIES, wardrobe)
        assertEquals(beltBrown, state.accessory)
        state = cycleCategoryItem(state, Category.ACCESSORIES, wardrobe)
        assertEquals(watchSilver, state.accessory)

        // Swap top directly
        state = swapSlotItem(state, Category.TOPS, teeRed)
        assertEquals(teeRed, state.top)
        assertNull(state.dress)

        // Swapping a dress clears top and bottom while keeping accessory & outerwear
        state = swapSlotItem(state, Category.DRESSES, silkDress)
        assertEquals(silkDress, state.dress)
        assertNull(state.top)
        assertNull(state.bottom)
        assertEquals(blazerBrown, state.outerwear)
        assertEquals(watchSilver, state.accessory)

        // Remove optional accessory slot
        state = swapSlotItem(state, Category.ACCESSORIES, null)
        assertNull(state.accessory)

        // Toggle accessory on and off
        state = toggleItem(state, beltBrown)
        assertEquals(beltBrown, state.accessory)
        state = toggleItem(state, beltBrown)
        assertNull(state.accessory)

        // Sync drops removed items
        val equipped = VirtualTryOnOutfit(top = shirtWhite, accessory = watchSilver)
        val synced = syncWithWardrobe(equipped, listOf(shirtWhite))
        assertEquals(shirtWhite, synced.top)
        assertNull(synced.accessory)
    }

    @Test
    fun tailoringWeatherAndLayeringChangeTopRankedOutfit() {
        val wardrobe = listOf(shirtWhite, teeBeige, trousersGrey, blazerBrown, loafersBlack, watchSilver)

        val coldRecs = OutfitRecommender.recommend(
            wardrobe = wardrobe,
            occasion = Occasion.WORK,
            vibe = Vibe.SMART,
            maxResults = 5,
            tailoring = TailoringPreferences(
                weather = WeatherCondition.COLD,
                layering = LayeringPreference.LAYERED,
                includeAccessories = true
            )
        )
        assertTrue(coldRecs.isNotEmpty())
        val coldTop = coldRecs.first()
        assertTrue(
            "Cold/Layered top recommendation should include outerwear",
            coldTop.items.any { it.category == Category.OUTERWEAR }
        )
        assertTrue(
            "Accessory should be paired when includeAccessories=true",
            coldTop.items.any { it.category == Category.ACCESSORIES }
        )

        val warmLightRecs = OutfitRecommender.recommend(
            wardrobe = wardrobe,
            occasion = Occasion.CASUAL,
            vibe = null,
            maxResults = 5,
            tailoring = TailoringPreferences(
                weather = WeatherCondition.WARM,
                layering = LayeringPreference.LIGHT,
                includeAccessories = false
            )
        )
        assertTrue(warmLightRecs.isNotEmpty())
        val warmTop = warmLightRecs.first()
        assertFalse(
            "Warm/Light top recommendation should avoid outerwear",
            warmTop.items.any { it.category == Category.OUTERWEAR }
        )
        assertFalse(
            "Accessories should be excluded when includeAccessories=false",
            warmTop.items.any { it.category == Category.ACCESSORIES }
        )
    }

    @Test
    fun tailoringPaletteAndStyleNotesInfluenceRanking() {
        val wardrobe = listOf(shirtWhite, teeRed, teeBeige, trousersGrey, chinosBrown, trenchBeige, blazerBrown, loafersBlack)

        val earthRecs = OutfitRecommender.recommend(
            wardrobe = wardrobe,
            occasion = Occasion.WEEKEND,
            vibe = null,
            maxResults = 5,
            tailoring = TailoringPreferences(
                preferredPalette = PalettePreference.EARTH_TONES,
                styleNotes = "pair with trench"
            )
        )
        assertTrue(earthRecs.isNotEmpty())
        val topEarth = earthRecs.first()
        assertTrue(topEarth.items.any { it.id == trenchBeige.id })
        assertTrue(
            topEarth.whyItWorks.any { "trench" in it.lowercase() || "earthy" in it.lowercase() }
        )

        val boldRecs = OutfitRecommender.recommend(
            wardrobe = wardrobe,
            occasion = Occasion.WEEKEND,
            vibe = null,
            maxResults = 5,
            tailoring = TailoringPreferences(
                preferredPalette = PalettePreference.BOLD_ACCENT,
                styleNotes = "crimson graphic tee"
            )
        )
        assertTrue(boldRecs.isNotEmpty())
        assertTrue(boldRecs.first().items.any { it.id == teeRed.id })
    }

    @Test
    fun rescoreOutfitRecomputesBreakdownWithinStrictBoundsOnLiveSwap() {
        val initial = listOf(shirtWhite, trousersGrey, blazerBrown, loafersBlack, watchSilver)
        val initialScored = OutfitRecommender.rescoreOutfit(
            items = initial,
            occasion = Occasion.WORK,
            vibe = Vibe.SMART
        )
        assertEquals(40, initialScored.score.completeness)
        assertTrue(initialScored.score.colour in 0..20)
        assertTrue(initialScored.score.formality in 4..25)
        assertTrue(initialScored.score.vibe in 0..15)
        assertEquals(initialScored.score.total.coerceIn(0, 100), initialScored.matchPercent)

        // Live swap: replace formal white shirt with casual red graphic tee and drop outerwear
        val swapped = listOf(teeRed, trousersGrey, loafersBlack, watchSilver)
        val swappedScored = OutfitRecommender.rescoreOutfit(
            items = swapped,
            occasion = Occasion.WORK,
            vibe = Vibe.SMART
        )
        assertEquals(35, swappedScored.score.completeness) // Top+Bottom(30) + Shoes(5)
        assertTrue(swappedScored.matchPercent < initialScored.matchPercent)
        assertTrue(swappedScored.items.any { it.id == teeRed.id })
        assertTrue(swappedScored.whyItWorks.isNotEmpty())
    }

    @Test
    fun flatLayCutoutRemovesStudioBackgroundAndPreservesLightGarment() {
        val w = 96
        val h = 96
        val studioBg = (0xFF shl 24) or (242 shl 16) or (241 shl 8) or 238
        val navyShirt = (0xFF shl 24) or (28 shl 16) or (46 shl 8) or 78
        val pixels = IntArray(w * h) { studioBg }
        for (y in 20 until 76) {
            for (x in 24 until 72) {
                pixels[y * w + x] = navyShirt
            }
        }

        val cutout = FlatLayBitmapProcessor.extractCutoutPixels(pixels, w, h)
        // Trimmed dimensions should be tighter than original 96x96
        assertTrue(cutout.width < w)
        assertTrue(cutout.height < h)

        // Top-left corner of cutout should be transparent
        val cornerAlpha = (cutout.pixels[0] ushr 24) and 0xFF
        assertTrue("Expected transparent corner, got alpha=$cornerAlpha", cornerAlpha < 32)

        // Center pixel should be opaque navy
        val centerAlpha = (cutout.pixels[(cutout.height / 2) * cutout.width + (cutout.width / 2)] ushr 24) and 0xFF
        assertTrue("Expected opaque garment center, got alpha=$centerAlpha", centerAlpha > 200)

        // Already-transparent RGBA input should trigger fast trim path
        val preCutout = IntArray(w * h) { 0x00FFFFFF }
        for (y in 24 until 68) {
            for (x in 28 until 64) {
                preCutout[y * w + x] = navyShirt
            }
        }
        val trimmed = FlatLayBitmapProcessor.extractCutoutPixels(preCutout, w, h)
        assertTrue(trimmed.width < w)
        assertTrue(trimmed.height < h)
        val trimmedCenterAlpha = (trimmed.pixels[(trimmed.height / 2) * trimmed.width + (trimmed.width / 2)] ushr 24) and 0xFF
        assertEquals(255, trimmedCenterAlpha)
    }

    @Test
    fun wardrobeStoreAddAllAndPendingUploadAndBackendDtosBehaveCorrectly() {
        WardrobeStore.switchUser("flatlay-test@example.com")
        WardrobeStore.replaceAllForCurrentUser(emptyList())
        assertEquals(0, WardrobeStore.count())

        WardrobeStore.addAll(listOf(shirtWhite, watchSilver, shirtWhite))
        assertEquals(2, WardrobeStore.count())

        PendingUpload.isolatedDrafts = listOf(
            IsolatedGarmentDraft(
                tempId = "iso-1",
                suggestedName = "Silver Watch",
                category = Category.ACCESSORIES,
                colour = ColourFamily.GREY,
                isolatedImageUrl = "/media/files/iso_test.png"
            )
        )
        assertEquals(1, PendingUpload.isolatedDrafts.size)
        PendingUpload.clear()
        assertTrue(PendingUpload.isolatedDrafts.isEmpty())

        // Verify DTO contracts & HTTP failure classification
        val isoDto = PhotoIsolationResponseDto(
            isWearable = true,
            isMultiItem = true,
            reason = "Detected 2 items.",
            items = listOf(
                IsolatedItemDto(
                    tempId = "iso-1",
                    suggestedName = "Blue Blazer",
                    category = "OUTERWEAR",
                    colour = "BLUE",
                    pattern = "SOLID",
                    bbox = BboxDto(0.1f, 0.1f, 0.5f, 0.6f),
                    isolatedImageUrl = "/media/files/iso_1.png",
                    hasAlpha = true
                )
            )
        )
        assertTrue(isoDto.isMultiItem)
        assertEquals("OUTERWEAR", isoDto.items.first().category)

        val batchDto = WardrobeBatchCreateDto(
            items = listOf(
                WardrobeItemCreateDto(
                    name = "Silver Watch",
                    category = "ACCESSORIES",
                    colour = "GREY",
                    pattern = "SOLID",
                    formality = "SMART_CASUAL",
                    vibes = listOf("SMART")
                )
            )
        )
        assertEquals(1, batchDto.items.size)

        val groupedDto = WardrobeByCategoryResponseDto(totalCount = 0, categories = emptyMap())
        assertEquals(0, groupedDto.totalCount)

        val reqDto = RecommendationRequestDto(
            occasion = "WORK",
            vibe = "SMART",
            weather = "RAINY",
            preferredPalette = "EARTH_TONES",
            layering = "LAYERED",
            includeAccessories = true,
            styleNotes = "pair with loafers"
        )
        assertEquals("RAINY", reqDto.weather)
        assertNotNull(reqDto.styleNotes)

        val rej = BackendRepository.classifyHttpFailure(422, """{"detail":"Unknown category not allowed"}""")
        assertTrue(rej.isRejection)
        assertEquals("Unknown category not allowed", rej.message)

        val unavail = BackendRepository.classifyHttpFailure(503, """{"detail":"Service unavailable"}""")
        assertFalse(unavail.isRejection)
    }
}
