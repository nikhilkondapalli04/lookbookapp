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
import com.lookbook.app.ai.OutfitRecommender
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.GoogleAuthClient
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.RecommendationSession
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.ui.components.AppScaffold
import com.lookbook.app.ui.navigation.Routes
import com.lookbook.app.ui.navigation.resolveProfileIconRoute
import com.lookbook.app.ui.navigation.resolveStartDestination
import com.lookbook.app.ui.screens.BuildWardrobeScreen
import com.lookbook.app.ui.screens.CollectionsScreen
import com.lookbook.app.ui.screens.CompleteProfileScreen
import com.lookbook.app.ui.screens.DiscoverScreen
import com.lookbook.app.ui.screens.LoginScreen
import com.lookbook.app.ui.screens.OutfitDetailScreen
import com.lookbook.app.ui.screens.ProfileScreen
import com.lookbook.app.ui.screens.WardrobeScreen
import com.lookbook.app.ui.theme.LookbookTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WardrobeStore.init(applicationContext)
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

    val wardrobeItems by WardrobeStore.items.collectAsState()
    val offlineIds = wardrobeItems.filter { it.id.startsWith("offline-") }.map { it.id }
    LaunchedEffect(currentEmail, offlineIds) {
        val owner = currentEmail ?: return@LaunchedEffect
        var retryMs = 15000L
        while (offlineIds.isNotEmpty() && owner == AuthSession.currentEmail.value) {
            for (item in WardrobeStore.items.value.filter { it.id in offlineIds }) {
                if (item.id.matches(Regex("offline-[a-fA-F0-9-]{36}"))) {
                    val file = java.io.File(context.filesDir, item.id + ".png")
                    val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        android.graphics.BitmapFactory.decodeFile(file.path)
                    } ?: continue
                    val result = BackendRepository.uploadAndCreateItemOutcome(item, bitmap, owner)
                    if (result is com.lookbook.app.data.UploadCreateOutcome.Success &&
                        WardrobeStore.completeUpload(owner, item.id, result.item)) {
                        file.delete()
                        break
                    }
                }
            }
            kotlinx.coroutines.delay(retryMs)
            retryMs = minOf(300000L, retryMs * 2)
        }
    }

    LaunchedEffect(currentEmail) {
        if (currentEmail != null) {
            BackendRepository.fetchWardrobe()?.let { remoteItems ->
                if (AuthSession.currentEmail.value == currentEmail) {
                    WardrobeStore.replaceAllForCurrentUser(remoteItems)
                }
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
                        popUpTo(Routes.WARDROBE) { inclusive = true }
                        launchSingleTop = true
                    }
                }
                err
            },
            onFailure = { it.message ?: "Google sign-in failed." }
        )

    fun go(route: String) {
        navController.navigate(route) {
            // Keep back-stack clean for bottom tabs
            popUpTo(Routes.WARDROBE) { saveState = true }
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
                onProfileClick = {
                    val target = resolveProfileIconRoute(AuthSession.currentEmail.value != null)
                    navController.navigate(target) {
                        launchSingleTop = true
                    }
                }
            ) { padding ->
                NavHost(
                    navController = navController,
                    startDestination = resolveStartDestination(
                        isSignedIn = startLoggedIn,
                        isProfileComplete = AuthSession.isCurrentProfileComplete()
                    ),
                    modifier = Modifier.padding(padding)
                ) {
                    composable(Routes.WARDROBE) {
                        WardrobeScreen(
                            onItemClick = { itemId ->
                                val store = WardrobeStore.items.value
                                val recs = OutfitRecommender.recommend(store, Occasion.WORK)
                                val matching = recs.firstOrNull { o -> o.items.any { it.id == itemId } }
                                if (matching != null) {
                                    RecommendationSession.lastResults =
                                        listOf(matching) + RecommendationSession.lastResults.filter { it.id != matching.id }
                                    navController.navigate(Routes.outfitDetail(matching.id))
                                } else {
                                    navController.navigate(Routes.OUTFIT_DETAIL)
                                }
                            },
                            onInspectOutfit = { tryOnOutfit ->
                                val rescored = OutfitRecommender.rescoreOutfit(
                                    items = tryOnOutfit.equippedItems,
                                    occasion = Occasion.WORK,
                                    idOverride = "home-tryon"
                                )
                                RecommendationSession.lastResults =
                                    listOf(rescored) + RecommendationSession.lastResults.filter { it.id != "home-tryon" }
                                navController.navigate(Routes.outfitDetail("home-tryon"))
                            },
                            onReviewUpload = {
                                navController.navigate(Routes.COLLECTIONS)
                            },
                            requireAuth = false,
                            userName = profile?.name,
                            faceHex = profile?.faceColorHex,
                            onSignInRequired = { navController.navigate(Routes.LOGIN) },
                            onCreateAccount = { navController.navigate(Routes.BUILD_WARDROBE) }
                        )
                    }
                    composable(Routes.PROFILE) {
                        ProfileScreen(
                            onBack = { navController.popBackStack() },
                            onGoToLogin = {
                                navController.navigate(Routes.LOGIN) {
                                    launchSingleTop = true
                                }
                            },
                            onSignedOut = {
                                navController.navigate(Routes.LOGIN) {
                                    popUpTo(0) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                    composable(Routes.COLLECTIONS) {
                        CollectionsScreen(
                            onApprove = { navController.popBackStack(Routes.WARDROBE, false) },
                            onCancel = { navController.popBackStack(Routes.WARDROBE, false) }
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
                                        popUpTo(Routes.WARDROBE) { inclusive = true }
                                        launchSingleTop = true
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
                                        popUpTo(Routes.WARDROBE) { inclusive = true }
                                        launchSingleTop = true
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
