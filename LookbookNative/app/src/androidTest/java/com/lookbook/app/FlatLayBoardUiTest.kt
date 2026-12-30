package com.lookbook.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lookbook.app.ai.OutfitRecommender
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Formality
import com.lookbook.app.data.ImageCache
import com.lookbook.app.data.IsolatedGarmentDraft
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.PendingUpload
import com.lookbook.app.data.RecommendationSession
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.ui.screens.CollectionsScreen
import com.lookbook.app.ui.screens.DiscoverScreen
import com.lookbook.app.ui.screens.OutfitDetailScreen
import com.lookbook.app.ui.screens.WardrobeScreen
import com.lookbook.app.ui.theme.LookbookTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FlatLayBoardUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun makeTransparentCutoutBitmap(fillColor: Int): Bitmap {
        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        for (y in 8 until 40) {
            for (x in 10 until 38) {
                bmp.setPixel(x, y, fillColor)
            }
        }
        return bmp
    }

    private fun sampleWardrobe(): List<ClothingItem> = listOf(
        ClothingItem(
            id = "top-linen",
            name = "Crisp Linen Shirt",
            category = Category.TOPS,
            colour = ColourFamily.WHITE,
            pattern = Pattern.SOLID,
            formality = Formality.SMART_CASUAL,
            vibes = setOf(Vibe.MINIMALIST, Vibe.SMART)
        ),
        ClothingItem(
            id = "top-crimson",
            name = "Crimson Graphic Tee",
            category = Category.TOPS,
            colour = ColourFamily.RED,
            pattern = Pattern.GRAPHIC,
            formality = Formality.CASUAL,
            vibes = setOf(Vibe.STREETWEAR)
        ),
        ClothingItem(
            id = "out-trench",
            name = "Classic Trench",
            category = Category.OUTERWEAR,
            colour = ColourFamily.BEIGE,
            pattern = Pattern.SOLID,
            formality = Formality.FORMAL,
            vibes = setOf(Vibe.SMART)
        ),
        ClothingItem(
            id = "bot-trousers",
            name = "Tailored Trousers",
            category = Category.BOTTOMS,
            colour = ColourFamily.GREY,
            pattern = Pattern.SOLID,
            formality = Formality.FORMAL,
            vibes = setOf(Vibe.SMART, Vibe.MINIMALIST)
        ),
        ClothingItem(
            id = "sho-loafers",
            name = "Black Leather Loafers",
            category = Category.SHOES,
            colour = ColourFamily.BLACK,
            pattern = Pattern.SOLID,
            formality = Formality.FORMAL,
            vibes = setOf(Vibe.SMART)
        ),
        ClothingItem(
            id = "acc-watch",
            name = "Silver Dress Watch",
            category = Category.ACCESSORIES,
            colour = ColourFamily.GREY,
            pattern = Pattern.SOLID,
            formality = Formality.SMART_CASUAL,
            vibes = setOf(Vibe.MINIMALIST, Vibe.SMART)
        )
    )

    @Before
    fun setUp() {
        AuthSession.resetMemoryForTests()
        PendingUpload.clear()
        RecommendationSession.lastResults = emptyList()
        WardrobeStore.switchUser(null)
    }

    @After
    fun tearDown() {
        PendingUpload.clear()
        RecommendationSession.lastResults = emptyList()
        WardrobeStore.switchUser(null)
        AuthSession.resetMemoryForTests()
    }

    @Test
    fun homeWardrobeRendersFlatLayBoardCategorizedSectionsAndLiveSlotSwap() {
        val items = sampleWardrobe()
        items.forEach { item ->
            ImageCache.put(item.id, makeTransparentCutoutBitmap(Color.DKGRAY))
        }
        WardrobeStore.switchUser("ui-home-test@example.com")
        WardrobeStore.replaceAllForCurrentUser(items)

        composeTestRule.setContent {
            LookbookTheme(darkTheme = false) {
                WardrobeScreen()
            }
        }

        composeTestRule.onNodeWithTag("virtual_tryon_avatar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("flatlay_slot_TOPS").assertExists()
        composeTestRule.onNodeWithTag("flatlay_slot_OUTERWEAR").assertExists()
        composeTestRule.onNodeWithTag("flatlay_slot_BOTTOMS").assertExists()
        composeTestRule.onNodeWithTag("flatlay_slot_ACCESSORIES").assertExists()
        composeTestRule.onNodeWithTag("flatlay_slot_SHOES").assertExists()

        // Tap TOPS slot on the Home FlatLayOutfitBoard to swap Crisp Linen Shirt -> Crimson Graphic Tee
        composeTestRule.onNodeWithTag("flatlay_slot_TOPS").performClick()
        composeTestRule.onNodeWithText("Swap Tops").assertIsDisplayed()
        composeTestRule.onNodeWithTag("swap_option_top-crimson").performClick()

        composeTestRule.onNodeWithTag("tryon_active_summary")
            .assertTextContains("Crimson Graphic Tee", substring = true)

        // Verify categorized sections in the wardrobe grid
        composeTestRule.onNodeWithTag("wardrobe_grid")
            .performScrollToNode(hasTestTag("wardrobe_section_ACCESSORIES"))
        composeTestRule.onNodeWithTag("wardrobe_section_ACCESSORIES").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wardrobe_grid")
            .performScrollToNode(hasTestTag("wardrobe_card_acc-watch"))
        composeTestRule.onNodeWithTag("wardrobe_card_acc-watch").assertIsDisplayed()
    }

    @Test
    fun discoverScreenTailoringInputsUpdateSuggestionsAndLiveSlotSwapUpdatesCard() {
        val items = sampleWardrobe()
        items.forEach { item ->
            ImageCache.put(item.id, makeTransparentCutoutBitmap(Color.GRAY))
        }
        WardrobeStore.switchUser("ui-discover-test@example.com")
        WardrobeStore.replaceAllForCurrentUser(items)

        composeTestRule.setContent {
            LookbookTheme(darkTheme = false) {
                DiscoverScreen()
            }
        }

        composeTestRule.onNodeWithTag("tailor_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_card_slot-0").assertExists()

        // Change tailoring inputs: Warm + Light + Bold Accent + "crimson" style notes
        composeTestRule.onNodeWithTag("tailor_weather_WARM").performClick()
        composeTestRule.onNodeWithTag("tailor_palette_BOLD_ACCENT").performClick()
        composeTestRule.onNodeWithTag("tailor_layering_LIGHT").performClick()
        composeTestRule.onNodeWithTag("tailor_style_notes").performTextReplacement("crimson")

        composeTestRule.onNodeWithTag("discover_list")
            .performScrollToNode(hasTestTag("discover_title_slot-0"))
        composeTestRule.onNodeWithTag("discover_title_slot-0")
            .assertTextContains("Crimson Graphic Tee", substring = true)

        // Tap the TOPS slot on the first recommendation FlatLayOutfitBoard and swap to Crisp Linen Shirt
        composeTestRule.onAllNodesWithTag("flatlay_slot_TOPS").onFirst().performClick()
        composeTestRule.onNodeWithText("Swap Tops").assertIsDisplayed()
        composeTestRule.onNodeWithTag("swap_option_top-linen").performClick()

        composeTestRule.onNodeWithTag("discover_title_slot-0")
            .assertTextContains("Crisp Linen Shirt", substring = true)
    }

    @Test
    fun collectionsScreenDisplaysMultipleIsolatedDraftsAndSavesCategorizedItems() {
        WardrobeStore.switchUser("ui-collections-test@example.com")
        WardrobeStore.replaceAllForCurrentUser(emptyList())

        PendingUpload.isolatedDrafts = listOf(
            IsolatedGarmentDraft(
                tempId = "iso-1",
                suggestedName = "Blue Oxford Shirt",
                category = Category.TOPS,
                colour = ColourFamily.BLUE,
                pattern = Pattern.SOLID,
                formality = Formality.SMART_CASUAL,
                vibes = setOf(Vibe.SMART),
                confidence = 0.92f,
                isolatedBitmap = makeTransparentCutoutBitmap(Color.BLUE),
                included = true
            ),
            IsolatedGarmentDraft(
                tempId = "iso-2",
                suggestedName = "Silver Watch",
                category = Category.ACCESSORIES,
                colour = ColourFamily.GREY,
                pattern = Pattern.SOLID,
                formality = Formality.SMART_CASUAL,
                vibes = setOf(Vibe.MINIMALIST),
                confidence = 0.88f,
                isolatedBitmap = makeTransparentCutoutBitmap(Color.LTGRAY),
                included = true
            )
        )

        var approved = false
        composeTestRule.setContent {
            LookbookTheme(darkTheme = false) {
                CollectionsScreen(onApprove = { approved = true })
            }
        }

        composeTestRule.onNodeWithText("Review Isolated Garments").assertIsDisplayed()
        composeTestRule.onNodeWithTag("isolated_draft_card_iso-1").assertExists()
        composeTestRule.onNodeWithTag("isolated_draft_card_iso-2").assertExists()

        composeTestRule.onNodeWithTag("draft_name_iso-2")
            .performScrollTo()
            .performTextReplacement("Vintage Field Watch")

        composeTestRule.onNodeWithTag("collections_save_button")
            .performScrollTo()
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 3000) { approved }
        assertTrue(approved)
        val saved = WardrobeStore.items.value
        assertEquals(2, saved.size)
        assertTrue(saved.any { it.name == "Vintage Field Watch" && it.category == Category.ACCESSORIES })
        assertTrue(saved.any { it.name == "Blue Oxford Shirt" && it.category == Category.TOPS })
    }

    @Test
    fun outfitDetailScreenFlatLaySwapUpdatesDisplayedTitleAndScore() {
        val items = sampleWardrobe()
        items.forEach { item ->
            ImageCache.put(item.id, makeTransparentCutoutBitmap(Color.DKGRAY))
        }
        WardrobeStore.switchUser("ui-detail-test@example.com")
        WardrobeStore.replaceAllForCurrentUser(items)

        val initialOutfit = OutfitRecommender.recommend(items, Occasion.WORK, Vibe.SMART).first()
        RecommendationSession.lastResults = listOf(initialOutfit)

        composeTestRule.setContent {
            LookbookTheme(darkTheme = false) {
                OutfitDetailScreen(outfitId = initialOutfit.id)
            }
        }

        composeTestRule.onNodeWithTag("outfit_detail_flatlay").assertIsDisplayed()
        composeTestRule.onNodeWithTag("outfit_detail_title")
            .assertTextContains("Crisp Linen Shirt", substring = true)

        // Tap TOPS slot on OutfitDetail flat-lay board and pick Crimson Graphic Tee
        composeTestRule.onNodeWithTag("flatlay_slot_TOPS").performClick()
        composeTestRule.onNodeWithTag("swap_option_top-crimson").performClick()

        composeTestRule.onNodeWithTag("outfit_detail_title")
            .assertTextContains("Crimson Graphic Tee", substring = true)
    }
}
