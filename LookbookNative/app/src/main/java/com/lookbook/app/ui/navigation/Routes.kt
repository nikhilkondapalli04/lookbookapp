package com.lookbook.app.ui.navigation

// Auth-first flow: ONBOARDING → LOGIN ⇄ BUILD_WARDROBE (sign-up + profile) → WARDROBE (Home).
// WARDROBE is the home shelf, isolated per account email.
object Routes {
    const val ONBOARDING = "onboarding"
    const val WARDROBE = "wardrobe"
    const val COLLECTIONS = "collections"
    const val DISCOVER = "discover"
    const val OUTFIT_DETAIL = "outfit_detail"
    const val OUTFIT_DETAIL_WITH_ARG = "outfit_detail/{outfitId}"
    const val LOGIN = "login"
    const val BUILD_WARDROBE = "build_wardrobe"
    const val COMPLETE_PROFILE = "complete_profile"

    fun outfitDetail(outfitId: String) = "$OUTFIT_DETAIL/$outfitId"
}
