package com.lookbook.app.ui.navigation

// Immediate Capsule Studio flow: launches directly into WARDROBE (Home).
// Signed-out users explore Capsule Preview Mode and can enter LOGIN / BUILD_WARDROBE,
// while signed-in users open PROFILE from the top app bar.
object Routes {
    const val WARDROBE = "wardrobe"
    const val COLLECTIONS = "collections"
    const val DISCOVER = "discover"
    const val OUTFIT_DETAIL = "outfit_detail"
    const val OUTFIT_DETAIL_WITH_ARG = "outfit_detail/{outfitId}"
    const val LOGIN = "login"
    const val BUILD_WARDROBE = "build_wardrobe"
    const val COMPLETE_PROFILE = "complete_profile"
    const val PROFILE = "profile"

    fun outfitDetail(outfitId: String) = "$OUTFIT_DETAIL/$outfitId"
}

fun resolveStartDestination(isSignedIn: Boolean, isProfileComplete: Boolean): String =
    when {
        !isSignedIn -> Routes.WARDROBE
        isProfileComplete -> Routes.WARDROBE
        else -> Routes.COMPLETE_PROFILE
    }

fun resolveProfileIconRoute(isSignedIn: Boolean): String =
    if (isSignedIn) Routes.PROFILE else Routes.LOGIN
