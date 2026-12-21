package com.lookbook.app

import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Formality
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.data.isEmailValid
import com.lookbook.app.data.normalizeEmail
import com.lookbook.app.data.validateSignup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserProfileTest {

    private fun valid() = validateSignup(
        name = "Ava",
        email = "ava@example.com",
        password = "secret1",
        heightCm = 165,
        weightKg = 60f,
        faceHex = "#C8917A"
    )

    @Test
    fun validSignupPasses() {
        assertTrue(valid().isEmpty())
    }

    @Test
    fun signupRejectsBadFields() {
        assertTrue(
            validateSignup("", "ava@example.com", "secret1", 165, 60f, "#C8917A")
                .any { it.contains("name", ignoreCase = true) }
        )
        assertTrue(
            validateSignup("Ava", "not-an-email", "secret1", 165, 60f, "#C8917A")
                .any { it.contains("email", ignoreCase = true) }
        )
        assertTrue(
            validateSignup("Ava", "ava@example.com", "123", 165, 60f, "#C8917A")
                .any { it.contains("Password", ignoreCase = true) }
        )
        assertTrue(
            validateSignup("Ava", "ava@example.com", "secret1", 90, 60f, "#C8917A")
                .any { it.contains("Height", ignoreCase = true) }
        )
        assertTrue(
            validateSignup("Ava", "ava@example.com", "secret1", 165, 10f, "#C8917A")
                .any { it.contains("Weight", ignoreCase = true) }
        )
        assertTrue(
            validateSignup("Ava", "ava@example.com", "secret1", 165, 60f, "")
                .any { it.contains("face", ignoreCase = true) }
        )
    }

    @Test
    fun emailHelpers() {
        assertEquals("ava@example.com", normalizeEmail("  Ava@Example.COM "))
        assertTrue(isEmailValid("ava@example.com"))
        assertTrue(!isEmailValid("ava"))
    }

    @Test
    fun skinToneBuckets() {
        assertEquals("Fair", ImageTagger.skinToneLabel(245, 225, 210))
        assertEquals("Light", ImageTagger.skinToneLabel(225, 185, 155))
        assertEquals("Medium", ImageTagger.skinToneLabel(175, 130, 105))
        assertEquals("Olive", ImageTagger.skinToneLabel(150, 120, 85))
        assertEquals("Brown", ImageTagger.skinToneLabel(110, 80, 60))
        assertEquals("Deep", ImageTagger.skinToneLabel(60, 45, 35))
    }

    @Test
    fun shelvesAreIsolatedPerUser() {
        WardrobeStore.switchUser("a@test.com")
        assertEquals(0, WardrobeStore.count())
        WardrobeStore.add(
            ClothingItem(
                "t1", "Tee", category = Category.TOPS, colour = ColourFamily.WHITE,
                pattern = Pattern.SOLID, formality = Formality.CASUAL,
                vibes = setOf(Vibe.MINIMALIST)
            )
        )
        assertEquals(1, WardrobeStore.count())
        WardrobeStore.switchUser("b@test.com")
        assertEquals(0, WardrobeStore.count())
        WardrobeStore.switchUser("a@test.com")
        assertEquals(1, WardrobeStore.count())
        WardrobeStore.switchUser(null) // back to guest demo
    }
}
