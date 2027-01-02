package com.lookbook.app

import android.graphics.Bitmap
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.UserProfile
import com.lookbook.app.ui.navigation.Routes
import com.lookbook.app.ui.navigation.resolveProfileIconRoute
import com.lookbook.app.ui.navigation.resolveStartDestination
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProfileAndNavigationTest {

    @Before
    fun setUp() {
        AuthSession.resetMemoryForTests()
    }

    @After
    fun tearDown() {
        AuthSession.resetMemoryForTests()
    }

    private fun allocateJvmTestBitmap(): Bitmap {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateMethod.invoke(unsafe, Bitmap::class.java) as Bitmap
    }

    @Test
    fun routesExposeProfileAndRemoveOnboarding() {
        assertEquals("profile", Routes.PROFILE)
        assertEquals("wardrobe", Routes.WARDROBE)
        val fieldNames = Routes::class.java.declaredFields.map { it.name }
        assertFalse("Routes.ONBOARDING must be removed", fieldNames.contains("ONBOARDING"))
    }

    @Test
    fun startupDestinationSkipsOnboardingAndRoutesDirectlyToStudio() {
        // Signed-out launches enter Capsule Preview Mode on Wardrobe.
        assertEquals(Routes.WARDROBE, resolveStartDestination(isSignedIn = false, isProfileComplete = false))
        assertEquals(Routes.WARDROBE, resolveStartDestination(isSignedIn = false, isProfileComplete = true))

        // Signed-in launches open Wardrobe when profile is complete, or Complete Profile if incomplete.
        assertEquals(Routes.WARDROBE, resolveStartDestination(isSignedIn = true, isProfileComplete = true))
        assertEquals(Routes.COMPLETE_PROFILE, resolveStartDestination(isSignedIn = true, isProfileComplete = false))
    }

    @Test
    fun profileIconRoutesToProfileWhenSignedInAndLoginWhenSignedOut() {
        assertEquals(Routes.PROFILE, resolveProfileIconRoute(isSignedIn = true))
        assertEquals(Routes.LOGIN, resolveProfileIconRoute(isSignedIn = false))
    }

    @Test
    fun updateProfilePersistsEditsAndValidatesFields() {
        assertNull(AuthSession.signUpCredentials("Ava@Example.com", "secret1"))
        assertFalse(AuthSession.isCurrentProfileComplete())

        val badNameErr = AuthSession.updateProfile(
            UserProfile(
                name = "A",
                email = "ava@example.com",
                heightCm = 168,
                weightKg = 58f,
                faceColorLabel = "Light",
                faceColorHex = "#E1B99B",
                style = "Smart Casual"
            )
        )
        assertNotNull(badNameErr)

        val updated = UserProfile(
            name = "  Ava Lin ",
            email = "AVA@example.com",
            heightCm = 168,
            weightKg = 58.5f,
            faceColorLabel = "Light",
            faceColorHex = "#E1B99B",
            style = "Smart Casual"
        )
        assertNull(AuthSession.updateProfile(updated))
        assertTrue(AuthSession.isCurrentProfileComplete())
        assertEquals("ava@example.com", AuthSession.currentEmail.value)
        assertEquals("Ava Lin", AuthSession.currentProfile.value?.name)
        assertEquals("Smart Casual", AuthSession.currentProfile.value?.style)

        // Sign out clears active session and prevents auto-restore on next launch.
        AuthSession.signOut()
        assertNull(AuthSession.currentEmail.value)
        assertNull(AuthSession.currentProfile.value)
        assertFalse(AuthSession.restoreLast())

        // Sign back in, simulate app process restart (StateFlows cleared, storage kept), and restoreLast.
        assertNull(AuthSession.signInWithGoogle("ava@example.com", "Ava"))
        AuthSession.simulateProcessRestartForTests()
        assertNull(AuthSession.currentProfile.value)

        assertTrue(AuthSession.restoreLast())
        assertEquals("Ava Lin", AuthSession.currentProfile.value?.name)
        assertEquals(168, AuthSession.currentProfile.value?.heightCm)
        assertEquals(58.5f, AuthSession.currentProfile.value?.weightKg ?: 0f, 0.01f)
        assertEquals("Smart Casual", AuthSession.currentProfile.value?.style)
    }

    @Test
    fun syncCurrentProfileToBackendHandlesSignedOutOfflineAndSuccess() = runTest {
        // Signed out -> returns null without failing.
        assertNull(AuthSession.syncCurrentProfileToBackend())

        // Signed in without Firebase in JVM test -> offline/null fallback.
        assertNull(AuthSession.signUpCredentials("nikhil@example.com", "secret1"))
        assertNull(
            AuthSession.updateProfile(
                UserProfile(
                    name = "Nikhil",
                    email = "nikhil@example.com",
                    heightCm = 176,
                    weightKg = 72f,
                    faceColorLabel = "Medium",
                    faceColorHex = "#B0826A",
                    style = "Streetwear"
                )
            )
        )
        assertNull(AuthSession.syncCurrentProfileToBackend())

        // When backend syncer succeeds, active currentProfile is forwarded and returned.
        var syncedInput: UserProfile? = null
        val result = AuthSession.syncCurrentProfileToBackend { profile ->
            syncedInput = profile
            profile.copy(name = "${profile.name} (Synced)")
        }
        assertEquals("nikhil@example.com", syncedInput?.email)
        assertEquals("Streetwear", syncedInput?.style)
        assertEquals("Nikhil (Synced)", result?.name)
    }

    @Test
    fun facePhotoUpdatesReactiveFlowAndClearsOnSignOut() {
        val avaBitmap = allocateJvmTestBitmap()
        assertNull(AuthSession.currentFacePhoto.value)

        assertNull(AuthSession.signUpCredentials("ava@example.com", "secret1"))
        AuthSession.saveFacePhoto("AVA@example.com", avaBitmap)
        assertSame(avaBitmap, AuthSession.currentFacePhoto.value)
        assertSame(avaBitmap, AuthSession.loadFacePhoto("ava@example.com"))

        // Sign out clears currentFacePhoto and prevents restoreLast.
        AuthSession.signOut()
        assertNull(AuthSession.currentFacePhoto.value)
        assertFalse(AuthSession.restoreLast())

        // Sign back in restores currentFacePhoto.
        assertNull(AuthSession.signInWithGoogle("ava@example.com", "Ava"))
        assertSame(avaBitmap, AuthSession.currentFacePhoto.value)

        // Switching to another user without a photo clears currentFacePhoto.
        assertNull(AuthSession.signInWithGoogle("other@example.com", "Other User"))
        assertNull(AuthSession.currentFacePhoto.value)

        // Restoring Ava after a simulated process restart reloads Ava's photo.
        assertNull(AuthSession.signInWithGoogle("ava@example.com", "Ava"))
        AuthSession.simulateProcessRestartForTests()
        assertNull(AuthSession.currentFacePhoto.value)
        assertTrue(AuthSession.restoreLast())
        assertSame(avaBitmap, AuthSession.currentFacePhoto.value)
    }
}
