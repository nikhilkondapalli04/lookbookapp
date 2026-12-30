package com.lookbook.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.UserProfile
import com.lookbook.app.ui.screens.ProfileScreenContent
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
class LookbookUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Before
    fun setUp() {
        AuthSession.resetMemoryForTests()
    }

    @After
    fun tearDown() {
        AuthSession.resetMemoryForTests()
    }

    @Test
    fun launchSkipsGetStartedShowsCapsulePreviewAndOmitsSignOutOnHome() {
        composeTestRule.setContent {
            LookbookApp(startLoggedIn = false)
        }

        composeTestRule.onNodeWithText("Get Started").assertDoesNotExist()
        composeTestRule.onAllNodesWithText("Home").onFirst().assertIsDisplayed()
        composeTestRule.onNodeWithTag("studio_preview_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("Studio Preview").assertIsDisplayed()
        composeTestRule.onNodeWithText("Sign out", ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun wardrobeAvatarUpdatesWhenGarmentCardsAreTappedAndClearsOnClearButton() {
        composeTestRule.setContent {
            LookbookTheme(darkTheme = false) {
                WardrobeScreen()
            }
        }

        composeTestRule.onNodeWithTag("virtual_tryon_avatar").assertIsDisplayed()
        // Default capsule auto-equips Crisp Linen Shirt + Tailored Trousers + Classic Trench
        composeTestRule.onNodeWithTag("tryon_active_summary")
            .assertTextContains("Crisp Linen Shirt", substring = true)

        // Scroll grid to Chunky Knit Sweater (id = "3") and tap it to swap top onto the avatar
        composeTestRule.onNodeWithTag("wardrobe_grid")
            .performScrollToNode(hasTestTag("wardrobe_card_3"))
        composeTestRule.onNodeWithTag("wardrobe_card_3").performClick()

        // Sticky avatar on the left pane updates immediately
        composeTestRule.onNodeWithTag("virtual_tryon_avatar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tryon_active_summary")
            .assertTextContains("Chunky Knit Sweater", substring = true)

        // Verify badge on card 3
        composeTestRule.onNodeWithTag("wardrobe_wearing_badge_3").assertExists()

        // Tap Clear button to return avatar to basic studio essentials
        composeTestRule.onNodeWithTag("tryon_clear_button").performClick()

        composeTestRule.onNodeWithTag("tryon_active_summary")
            .assertTextContains("No garments equipped", substring = true)
    }

    @Test
    fun profileScreenRendersEditableFieldsInvokesSaveAndBottomSignOut() {
        var savedProfile: UserProfile? = null
        var signedOutClicked = false
        val initialProfile = UserProfile(
            name = "Ava Lin",
            email = "ava@example.com",
            heightCm = 168,
            weightKg = 58f,
            faceColorLabel = "Light",
            faceColorHex = "#E1B99B",
            style = "Minimalist & Neutral"
        )

        composeTestRule.setContent {
            LookbookTheme(darkTheme = false) {
                ProfileScreenContent(
                    profile = initialProfile,
                    facePhoto = null,
                    onSaveProfile = { updated, _ ->
                        savedProfile = updated
                        Result.success("Profile saved")
                    },
                    onSignOut = { signedOutClicked = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Full name").performTextReplacement("Ava Updated")
        composeTestRule.onNodeWithText("Save Profile")
            .performScrollTo()
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 3000) { savedProfile != null }
        assertEquals("Ava Updated", savedProfile?.name)

        composeTestRule.onNodeWithText("Sign Out")
            .performScrollTo()
            .performClick()
        assertTrue(signedOutClicked)
    }
}
