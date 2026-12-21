package com.lookbook.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.GoogleAuthClient
import com.lookbook.app.data.WardrobeStore
import kotlinx.coroutines.launch
import com.lookbook.app.ui.components.AppScaffold
import com.lookbook.app.ui.navigation.Routes
import com.lookbook.app.ui.screens.BuildWardrobeScreen
import com.lookbook.app.ui.screens.CollectionsScreen
import com.lookbook.app.ui.screens.CompleteProfileScreen
import com.lookbook.app.ui.screens.DiscoverScreen
import com.lookbook.app.ui.screens.LoginScreen
import com.lookbook.app.ui.screens.OnboardingScreen
import com.lookbook.app.ui.screens.OutfitDetailScreen
import com.lookbook.app.ui.screens.WardrobeScreen
import com.lookbook.app.ui.theme.LookbookTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AuthSession.init(applicationContext)
        val loggedIn = AuthSession.restoreLast()
        enableEdgeToEdge()
        setContent {
            LookbookApp(startLoggedIn = loggedIn)
        }
    }
}

@Composable
fun LookbookApp(startLoggedIn: Boolean = false) {
    var darkTheme by remember { mutableStateOf(false) }
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val profile by AuthSession.currentProfile.collectAsState()
    val currentEmail by AuthSession.currentEmail.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(currentEmail) {
        if (currentEmail != null) {
            BackendRepository.fetchWardrobe()?.let { remoteItems ->
                WardrobeStore.replaceAllForCurrentUser(remoteItems)
            }
        }
    }

    suspend fun handleGoogleSignIn(): String? =
        GoogleAuthClient.signIn(context).fold(
            onSuccess = { (email, displayName) ->
                val err = AuthSession.signInWithGoogle(email, displayName)
                if (err == null) {
                    AuthSession.syncCurrentProfileToBackend()
                    val nextRoute = if (AuthSession.isCurrentProfileComplete()) {
                        Routes.WARDROBE
                    } else {
                        Routes.COMPLETE_PROFILE
                    }
                    navController.navigate(nextRoute) {
                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                    }
                }
                err
            },
            onFailure = { it.message ?: "Google sign-in failed." }
        )

    fun go(route: String) {
        // Onboarding is a pre-login screen: once signed in, Home resolves to
        // the home shelf so onboarding is never seen after login.
        val target = if (route == Routes.ONBOARDING && AuthSession.currentEmail.value != null) {
            Routes.WARDROBE
        } else route
        navController.navigate(target) {
            // Keep back-stack clean for bottom tabs
            popUpTo(Routes.ONBOARDING) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    LookbookTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize()) {
            AppScaffold(
                currentRoute = currentRoute,
                darkTheme = darkTheme,
                onToggleTheme = { darkTheme = !darkTheme },
                onNavigate = ::go,
                onProfileClick = { navController.navigate(Routes.LOGIN) }
            ) { padding ->
                NavHost(
                    navController = navController,
                    startDestination = when {
                        !startLoggedIn -> Routes.ONBOARDING
                        AuthSession.isCurrentProfileComplete() -> Routes.WARDROBE
                        else -> Routes.COMPLETE_PROFILE
                    },
                    modifier = Modifier.padding(padding)
                ) {
                    composable(Routes.ONBOARDING) {
                        OnboardingScreen(
                            onGetStarted = {
                                if (AuthSession.currentEmail.value != null) {
                                    navController.navigate(Routes.WARDROBE) {
                                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                                    }
                                } else {
                                    navController.navigate(Routes.LOGIN)
                                }
                            }
                        )
                    }
                    composable(Routes.WARDROBE) {
                        WardrobeScreen(
                            onItemClick = {
                                // Wardrobe cards open the detail fallback (top-ranked fit).
                                navController.navigate(Routes.OUTFIT_DETAIL)
                            },
                            onReviewUpload = {
                                navController.navigate(Routes.COLLECTIONS)
                            },
                            requireAuth = true,
                            userName = profile?.name,
                            faceHex = profile?.faceColorHex,
                            onSignInRequired = { navController.navigate(Routes.LOGIN) },
                            onSignOut = {
                                AuthSession.signOut()
                                scope.launch { GoogleAuthClient.signOut(context) }
                                navController.navigate(Routes.LOGIN) {
                                    popUpTo(Routes.WARDROBE) { inclusive = true }
                                }
                            }
                        )
                    }
                    composable(Routes.COLLECTIONS) {
                        CollectionsScreen(
                            onApprove = { navController.navigate(Routes.WARDROBE) },
                            onCancel = { navController.navigate(Routes.WARDROBE) }
                        )
                    }
                    composable(Routes.DISCOVER) {
                        DiscoverScreen(onOutfitClick = { outfitId ->
                            navController.navigate(Routes.outfitDetail(outfitId))
                        })
                    }
                    composable(
                        route = Routes.OUTFIT_DETAIL_WITH_ARG,
                        arguments = listOf(navArgument("outfitId") { type = NavType.StringType })
                    ) { backStackEntry ->
                        val outfitId = backStackEntry.arguments?.getString("outfitId")
                        OutfitDetailScreen(
                            outfitId = outfitId,
                            onBack = { navController.popBackStack() },
                            onLogWorn = { navController.navigate(Routes.WARDROBE) }
                        )
                    }
                    // Legacy deep-link without arg (fallback to first outfit)
                    composable(Routes.OUTFIT_DETAIL) {
                        OutfitDetailScreen(
                            outfitId = null,
                            onBack = { navController.popBackStack() },
                            onLogWorn = { navController.navigate(Routes.WARDROBE) }
                        )
                    }
                    composable(Routes.LOGIN) {
                        LoginScreen(
                            onLogin = { email, pass ->
                                val err = AuthSession.signInEmailWithFirebase(email, pass)
                                if (err == null) {
                                    AuthSession.syncCurrentProfileToBackend()
                                    val nextRoute = if (AuthSession.isCurrentProfileComplete()) {
                                        Routes.WARDROBE
                                    } else {
                                        Routes.COMPLETE_PROFILE
                                    }
                                    navController.navigate(nextRoute) {
                                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                                    }
                                }
                                err
                            },
                            onGoSignup = { navController.navigate(Routes.BUILD_WARDROBE) },
                            onGoogle = ::handleGoogleSignIn
                        )
                    }
                    composable(Routes.BUILD_WARDROBE) {
                        BuildWardrobeScreen(
                            onComplete = { email, pass ->
                                val err = AuthSession.signUpEmailWithFirebase(email, pass)
                                if (err == null) {
                                    AuthSession.syncCurrentProfileToBackend()
                                    navController.navigate(Routes.COMPLETE_PROFILE) {
                                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                                    }
                                }
                                err
                            },
                            onBackToLogin = { navController.popBackStack() },
                            onGoogle = ::handleGoogleSignIn
                        )
                    }
                    composable(Routes.COMPLETE_PROFILE) {
                        CompleteProfileScreen(
                            email = currentEmail.orEmpty(),
                            initialName = profile?.name.orEmpty(),
                            onSaveProfile = { updated ->
                                val err = AuthSession.updateProfile(updated)
                                if (err == null) {
                                    AuthSession.syncCurrentProfileToBackend()
                                    navController.navigate(Routes.WARDROBE) {
                                        popUpTo(Routes.COMPLETE_PROFILE) { inclusive = true }
                                    }
                                }
                                err
                            }
                        )
                    }
                }
            }
        }
    }
}

// ---- Android Studio Preview entry points ----
// Open any of these in Design / Split view to preview without an emulator.

@Preview(showBackground = true, showSystemUi = true, name = "Full App - Light")
@Composable
fun LookbookAppPreviewLight() {
    LookbookApp()
}
