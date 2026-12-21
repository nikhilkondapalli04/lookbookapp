package com.lookbook.app.data

import androidx.annotation.DrawableRes
import com.lookbook.app.R

// ─── Objective 1: structured digital wardrobe ───────────────────────────────
// Every garment uploaded by the user is stored with these attributes.
// Category / colour / pattern are auto-suggested by ImageTagger, then
// confirmed or corrected by the user on the Collections (review) screen.

enum class Category(val label: String) {
    TOPS("Tops"), BOTTOMS("Bottoms"), OUTERWEAR("Outerwear"),
    DRESSES("Dresses"), SHOES("Shoes"), UNKNOWN("Unknown")
}

enum class ColourFamily(val label: String, val isNeutral: Boolean = false) {
    WHITE("White", true), BLACK("Black", true), BEIGE("Beige", true),
    GREY("Grey", true), NAVY("Navy", true),
    GREEN("Green"), BLUE("Blue"), BROWN("Brown"), RED("Red"),
    PINK("Pink"), YELLOW("Yellow"), MULTI("Multicolor"), UNKNOWN("Unknown")
}

enum class Pattern(val label: String) {
    SOLID("Solid"), STRIPED("Striped"), CHECKED("Checked"),
    FLORAL("Floral"), GRAPHIC("Graphic"), DENIM("Denim"), UNKNOWN("Unknown")
}

// 1 (ultra-casual) … 5 (formal)
enum class Formality(val level: Int, val label: String) {
    CASUAL(1, "Casual"), SMART_CASUAL(3, "Smart casual"), FORMAL(5, "Formal")
}

enum class Vibe(val label: String) {
    MINIMALIST("Minimalist"), SMART("Smart"), STREETWEAR("Streetwear"), COZY("Cozy")
}

enum class Occasion(val label: String, val targetFormality: Int) {
    WORK("Work", 4), CASUAL("Casual", 2), WEEKEND("Weekend", 2),
    FORMAL("Formal", 5), EVENING("Evening", 4)
}

data class ClothingItem(
    val id: String,
    val name: String,
    val brand: String = "",
    val size: String = "",
    val category: Category,
    val colour: ColourFamily,
    val pattern: Pattern = Pattern.SOLID,
    val formality: Formality = Formality.CASUAL,
    val vibes: Set<Vibe> = emptySet(),
    /** Local gallery URI (content://…) for user uploads, null for bundled samples. */
    val imageUri: String? = null,
    @DrawableRes val fallbackRes: Int = R.drawable.crisp_linen_shirt
)

data class AutoTags(
    val category: Category,
    val categoryConfidence: Float, // 0..1 — low means "user must confirm"
    val colour: ColourFamily,
    val colourConfidence: Float,
    val pattern: Pattern,
    val patternConfidence: Float, // 0..1 — on-device texture analysis
    val explanation: String
)

// ─── Objective 2: explainable recommendation ────────────────────────────────

data class ScoreBreakdown(
    val completeness: Int,   // /40 — base (Top+Bottom or Dress = 30) + Outerwear +5 + Shoes +5
    val colour: Int,         // /20 — neutral / complementary logic
    val formality: Int,      // /25 — distance to occasion target
    val vibe: Int            // /15 — vibe tag overlap
) {
    val total: Int get() = completeness + colour + formality + vibe
}

data class ScoredOutfit(
    val id: String,
    val title: String,
    val items: List<ClothingItem>,
    val occasion: Occasion,
    val score: ScoreBreakdown,
    val whyItWorks: List<String>
) {
    val matchPercent: Int get() = score.total.coerceIn(0, 100)
}
