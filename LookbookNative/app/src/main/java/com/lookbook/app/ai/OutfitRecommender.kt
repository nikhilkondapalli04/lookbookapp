package com.lookbook.app.ai

import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.LayeringPreference
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.PalettePreference
import com.lookbook.app.data.ScoreBreakdown
import com.lookbook.app.data.ScoredOutfit
import com.lookbook.app.data.TailoringPreferences
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.WeatherCondition
import kotlin.math.abs

// ─── Objective 2: explainable outfit recommendation ─────────────────────────
// Rule-based ranker over the user's OWN wardrobe (WardrobeStore).
// Five signals, every point attributable:
//  occasion → formality target | vibe → tag overlap | colour → harmony logic |
//  formality → distance to target | completeness → category coverage
//   base (Top+Bottom or Dress alone) = 30, +Outerwear layer = +5, +Shoes = +5 (cap 40)
// Supports optional TailoringPreferences (weather, palette, layering, accessories, style notes).

object OutfitRecommender {

    // Complementary / tonal pairs that historically read as intentional.
    private val harmonyPairs = setOf(
        setOf("GREEN", "BEIGE"), setOf("GREEN", "WHITE"), setOf("GREEN", "BROWN"),
        setOf("BLUE", "BEIGE"), setOf("BLUE", "WHITE"), setOf("BLUE", "GREY"),
        setOf("BROWN", "BEIGE"), setOf("BROWN", "WHITE"),
        setOf("RED", "BLACK"), setOf("RED", "WHITE"),
        setOf("NAVY", "BEIGE"), setOf("NAVY", "WHITE"), setOf("NAVY", "GREY"),
        setOf("PINK", "GREY"), setOf("PINK", "WHITE"),
        setOf("YELLOW", "BLUE"), setOf("YELLOW", "GREY")
    )

    private val earthToneColours = setOf(
        ColourFamily.BROWN.name,
        ColourFamily.BEIGE.name,
        ColourFamily.GREEN.name
    )

    private val boldAccentColours = setOf(
        ColourFamily.RED.name,
        ColourFamily.YELLOW.name,
        ColourFamily.PINK.name,
        ColourFamily.BLUE.name,
        ColourFamily.GREEN.name,
        ColourFamily.MULTI.name
    )

    private val monochromeNeutrals = setOf(
        ColourFamily.BLACK.name,
        ColourFamily.WHITE.name,
        ColourFamily.GREY.name
    )

    private data class RankedCandidate(
        val outfit: ScoredOutfit,
        val rankScore: Float
    )

    fun recommend(
        wardrobe: List<ClothingItem>,
        occasion: Occasion,
        vibe: Vibe? = null,
        maxResults: Int = 5
    ): List<ScoredOutfit> = recommend(
        wardrobe = wardrobe,
        occasion = occasion,
        vibe = vibe,
        maxResults = maxResults,
        tailoring = TailoringPreferences()
    )

    fun recommend(
        wardrobe: List<ClothingItem>,
        occasion: Occasion,
        vibe: Vibe? = null,
        maxResults: Int = 5,
        tailoring: TailoringPreferences = TailoringPreferences()
    ): List<ScoredOutfit> {
        val tops = wardrobe.filter { it.category == Category.TOPS }
        val bottoms = wardrobe.filter { it.category == Category.BOTTOMS }
        val dresses = wardrobe.filter { it.category == Category.DRESSES }
        val outers = wardrobe.filter { it.category == Category.OUTERWEAR }
        val shoes = wardrobe.filter { it.category == Category.SHOES }
        val accessories = if (tailoring.includeAccessories) {
            wardrobe.filter { it.category == Category.ACCESSORIES }
        } else {
            emptyList()
        }

        val outerOpts: List<ClothingItem?> = listOf(null) + outers
        val shoeOpts: List<ClothingItem?> = listOf(null) + shoes

        val results = mutableListOf<RankedCandidate>()
        // Classic separates…
        if (tops.isNotEmpty() && bottoms.isNotEmpty()) {
            for (top in tops) for (bottom in bottoms) {
                for (o in outerOpts) for (s in shoeOpts) {
                    val baseItems = listOfNotNull(top, bottom, o, s)
                    val acc = pickBestAccessory(baseItems, accessories, occasion, tailoring)
                    results += scoreSeparates(top, bottom, o, s, acc, occasion, vibe, tailoring)
                }
            }
        }
        // …plus one-piece dresses (complete silhouette on their own).
        for (dress in dresses) {
            for (o in outerOpts) for (s in shoeOpts) {
                val baseItems = listOfNotNull(dress, o, s)
                val acc = pickBestAccessory(baseItems, accessories, occasion, tailoring)
                results += scoreDress(dress, o, s, acc, occasion, vibe, tailoring)
            }
        }
        return results
            .sortedByDescending { it.rankScore }
            .take(maxResults)
            .map { it.outfit }
    }

    /**
     * Recomputes score breakdown, match percent, title, and explanations for an arbitrary
     * live-swapped [items] list (used on Discover cards, OutfitDetailScreen, and Home Inspect Fit).
     */
    fun rescoreOutfit(
        items: List<ClothingItem>,
        occasion: Occasion,
        vibe: Vibe? = null,
        tailoring: TailoringPreferences = TailoringPreferences(),
        idOverride: String? = null
    ): ScoredOutfit {
        val dress = items.firstOrNull { it.category == Category.DRESSES }
        val top = items.firstOrNull { it.category == Category.TOPS }
        val bottom = items.firstOrNull { it.category == Category.BOTTOMS }
        val outer = items.firstOrNull { it.category == Category.OUTERWEAR }
        val shoe = items.firstOrNull { it.category == Category.SHOES }
        val accessory = items.firstOrNull { it.category == Category.ACCESSORIES }

        if (dress != null) {
            val candidate = scoreDress(dress, outer, shoe, accessory, occasion, vibe, tailoring)
            return if (idOverride != null) candidate.outfit.copy(id = idOverride) else candidate.outfit
        }
        if (top != null && bottom != null) {
            val candidate = scoreSeparates(top, bottom, outer, shoe, accessory, occasion, vibe, tailoring)
            return if (idOverride != null) candidate.outfit.copy(id = idOverride) else candidate.outfit
        }

        // Partial outfit (e.g. from Home Try-On when only a top or outer is equipped).
        val orderedItems = listOfNotNull(dress, top, bottom, outer, accessory, shoe)
            .ifEmpty { items }
        val why = mutableListOf<String>()
        val hasBase = orderedItems.any { it.category == Category.DRESSES } ||
            (orderedItems.any { it.category == Category.TOPS } && orderedItems.any { it.category == Category.BOTTOMS })
        val completeness = if (hasBase) {
            completenessScore(outer, shoe, why)
        } else {
            val partialBase = if (top != null || bottom != null) 20 else 10
            why += "Partial look — add ${if (top == null) "a top" else "bottoms"} for a complete base."
            (partialBase + (if (outer != null) 5 else 0) + (if (shoe != null) 5 else 0)).coerceAtMost(40)
        }
        val (breakdown, _) = finishScore(orderedItems, outer, accessory, occasion, vibe, completeness, why, tailoring)
        val title = if (orderedItems.isEmpty()) {
            "Empty Look"
        } else {
            orderedItems.joinToString(" + ") { it.name }
        }
        return ScoredOutfit(
            id = idOverride ?: "rec-custom-${orderedItems.joinToString("-") { it.id }}",
            title = title,
            items = orderedItems,
            occasion = occasion,
            score = breakdown,
            whyItWorks = why
        )
    }

    private fun pickBestAccessory(
        baseItems: List<ClothingItem>,
        accessories: List<ClothingItem>,
        occasion: Occasion,
        tailoring: TailoringPreferences
    ): ClothingItem? {
        if (accessories.isEmpty()) return null
        val baseColours = baseItems.map { it.colour.name }.toSet()
        val notesLower = tailoring.styleNotes.lowercase()
        return accessories.maxByOrNull { acc ->
            var score = 0f
            if (neutral(acc.colour.name)) score += 3f
            if (acc.colour.name in baseColours) score += 2.5f
            if (harmonyPairs.any { pair -> acc.colour.name in pair && baseColours.any { it in pair } }) {
                score += 2f
            }
            score -= abs(acc.formality.level - occasion.targetFormality) * 0.8f
            if (notesLower.isNotBlank() && acc.name.lowercase().split(" ").any { it.length >= 3 && it in notesLower }) {
                score += 5f
            }
            score
        }
    }

    private fun scoreSeparates(
        top: ClothingItem,
        bottom: ClothingItem,
        outer: ClothingItem?,
        shoe: ClothingItem?,
        accessory: ClothingItem?,
        occasion: Occasion,
        vibe: Vibe?,
        tailoring: TailoringPreferences
    ): RankedCandidate {
        val items = listOfNotNull(top, bottom, outer, shoe, accessory)
        val why = mutableListOf<String>()
        why += "Complete base: ${top.name} (${top.category.label}) + ${bottom.name} (${bottom.category.label})."
        val completeness = completenessScore(outer, shoe, why)
        if (accessory != null) {
            why += "Accented with ${accessory.name} for a polished finish."
        }
        val (breakdown, tailoringDelta) = finishScore(
            items = items,
            outer = outer,
            accessory = accessory,
            occasion = occasion,
            vibe = vibe,
            completeness = completeness,
            why = why,
            tailoring = tailoring
        )
        val title = buildString {
            append("${top.name} + ${bottom.name}")
            if (outer != null) append(" × ${outer.name}")
            if (shoe != null) append(" + ${shoe.name}")
            if (accessory != null) append(" + ${accessory.name}")
        }
        val id = buildString {
            append("rec-${top.id}-${bottom.id}-${outer?.id ?: "base"}-${shoe?.id ?: "noshoe"}")
            if (accessory != null) append("-${accessory.id}")
        }
        return RankedCandidate(
            outfit = ScoredOutfit(
                id = id,
                title = title,
                items = items,
                occasion = occasion,
                score = breakdown,
                whyItWorks = why
            ),
            rankScore = breakdown.total + tailoringDelta
        )
    }

    private fun scoreDress(
        dress: ClothingItem,
        outer: ClothingItem?,
        shoe: ClothingItem?,
        accessory: ClothingItem?,
        occasion: Occasion,
        vibe: Vibe?,
        tailoring: TailoringPreferences
    ): RankedCandidate {
        val items = listOfNotNull(dress, outer, shoe, accessory)
        val why = mutableListOf<String>()
        why += "One-piece base: ${dress.name} (Dresses) — complete silhouette alone."
        val completeness = completenessScore(outer, shoe, why)
        if (accessory != null) {
            why += "Accented with ${accessory.name} for a polished finish."
        }
        val (breakdown, tailoringDelta) = finishScore(
            items = items,
            outer = outer,
            accessory = accessory,
            occasion = occasion,
            vibe = vibe,
            completeness = completeness,
            why = why,
            tailoring = tailoring
        )
        val title = buildString {
            append(dress.name)
            if (outer != null) append(" × ${outer.name}")
            if (shoe != null) append(" + ${shoe.name}")
            if (accessory != null) append(" + ${accessory.name}")
        }
        val id = buildString {
            append("rec-dress-${dress.id}-${outer?.id ?: "base"}-${shoe?.id ?: "noshoe"}")
            if (accessory != null) append("-${accessory.id}")
        }
        return RankedCandidate(
            outfit = ScoredOutfit(
                id = id,
                title = title,
                items = items,
                occasion = occasion,
                score = breakdown,
                whyItWorks = why
            ),
            rankScore = breakdown.total + tailoringDelta
        )
    }

    /** 1) Completeness (/40): base 30 + outerwear 5 + shoes 5 (strictly {30, 35, 40}). */
    private fun completenessScore(
        outer: ClothingItem?,
        shoe: ClothingItem?,
        why: MutableList<String>
    ): Int {
        var c = 30
        if (outer != null) {
            c += 5
            why += "Layered ${outer.name} adds versatility for shifting weather."
        }
        if (shoe != null) {
            c += 5
            why += "Grounded with ${shoe.name} for a head-to-toe finish."
        }
        return c.coerceAtMost(40)
    }

    private fun finishScore(
        items: List<ClothingItem>,
        outer: ClothingItem?,
        accessory: ClothingItem?,
        occasion: Occasion,
        vibe: Vibe?,
        completeness: Int,
        why: MutableList<String>,
        tailoring: TailoringPreferences
    ): Pair<ScoreBreakdown, Float> {
        val safeItems = items.ifEmpty { return ScoreBreakdown(completeness, 0, 4, 0) to 0f }

        // 2) Colour (/20): neutrals match anything; known harmony pairs score full.
        val colours = safeItems.map { it.colour.name }.toSet()
        val colour = when {
            colours.size == 1 -> 18.also {
                why += "Tonal ${safeItems.first().colour.label.lowercase()} palette reads as intentional."
            }
            colours.all { neutral(it) } -> 20.also {
                why += "All-neutral palette (${colours.joinToString(", ").lowercase()}) always pairs."
            }
            colours.any { neutral(it) } -> 16.also {
                why += "Neutral anchor (${colours.firstOrNull(::neutral)?.lowercase()}) balances the palette."
            }
            harmonyPairs.any { pair -> colours.any { it in pair } } -> 17.also {
                why += "Complementary pairing: ${colours.joinToString(" + ").lowercase()}."
            }
            else -> 10.also {
                why += "Bold mix (${colours.joinToString(" + ").lowercase()}) — confident but high-contrast."
            }
        }

        // 3) Formality (/25): closeness of average formality to occasion target.
        val avg = safeItems.map { it.formality.level }.average()
        val gap = abs(avg - occasion.targetFormality)
        val baseFormality = (25 - (gap * 6)).toInt().coerceAtLeast(4)
        why += if (gap < 1.0) {
            "Formality ${"%.1f".format(avg)}/5 matches ${occasion.label} (target ${occasion.targetFormality}/5)."
        } else {
            "Formality ${"%.1f".format(avg)}/5 vs ${occasion.label} target ${occasion.targetFormality}/5 — dress ${if (avg < occasion.targetFormality) "up" else "down"} with accessories."
        }

        // 4) Vibe (/15): overlap between garment vibe tags and selected vibe.
        val baseVibe: Int
        if (vibe == null) {
            baseVibe = 10
            why += "No vibe filter — ranked on fit and colour only."
        } else {
            val hits = safeItems.count { vibe in it.vibes }
            baseVibe = (hits * 5).coerceAtMost(15)
            why += if (hits > 0) {
                "$hits piece${if (hits > 1) "s" else ""} tagged “${vibe.label}”."
            } else {
                "No “${vibe.label}” tags — consider tagging pieces to sharpen this filter."
            }
        }

        // 5) Tailoring adjustments (zero when default TailoringPreferences is used).
        var delta = 0f
        var vibeNudge = 0
        var formalityNudge = 0

        when (tailoring.weather) {
            WeatherCondition.COLD, WeatherCondition.RAINY -> {
                if (outer != null) {
                    delta += 8f
                    formalityNudge += 1
                    why += "Outerwear (${outer.name}) suits ${tailoring.weather.label.lowercase()} weather."
                } else {
                    delta -= 6f
                    formalityNudge -= 2
                    why += "Consider adding an outerwear layer for ${tailoring.weather.label.lowercase()} weather."
                }
            }
            WeatherCondition.COOL -> {
                if (outer != null) {
                    delta += 4f
                    why += "Light layer (${outer.name}) handles cool temperatures."
                } else {
                    delta -= 2f
                }
            }
            WeatherCondition.WARM -> {
                if (outer != null) {
                    delta -= 7f
                    vibeNudge -= 2
                    why += "Heavy outerwear may feel warm — try a lighter base."
                } else {
                    delta += 4f
                    vibeNudge += 1
                    why += "Breathable unlayered silhouette suits warm weather."
                }
            }
            WeatherCondition.MILD -> Unit
        }

        when (tailoring.preferredPalette) {
            PalettePreference.NEUTRALS -> {
                if (colours.all { neutral(it) }) {
                    delta += 6f
                    vibeNudge += 2
                    why += "Matches your Neutrals palette preference."
                } else {
                    delta -= 2f
                }
            }
            PalettePreference.EARTH_TONES -> {
                val hits = safeItems.count { it.colour.name in earthToneColours }
                if (hits > 0) {
                    delta += (hits * 3f).coerceAtMost(8f)
                    vibeNudge += 2
                    why += "Earthy tones (${safeItems.filter { it.colour.name in earthToneColours }.joinToString(", ") { it.colour.label.lowercase() }}) match your palette mood."
                } else {
                    delta -= 2f
                }
            }
            PalettePreference.MONOCHROME -> {
                if (colours.size == 1 || colours.all { it in monochromeNeutrals }) {
                    delta += 6f
                    vibeNudge += 2
                    why += "Clean monochrome palette matches your preference."
                } else {
                    delta -= 2f
                }
            }
            PalettePreference.BOLD_ACCENT -> {
                val accent = safeItems.firstOrNull { it.colour.name in boldAccentColours }
                if (accent != null) {
                    delta += 5f
                    vibeNudge += 2
                    why += "Features ${accent.colour.label.lowercase()} accent (${accent.name}) as requested."
                } else {
                    delta -= 2f
                }
            }
            PalettePreference.ANY -> Unit
        }

        when (tailoring.layering) {
            LayeringPreference.LIGHT -> {
                if (outer == null) {
                    delta += 5f
                    vibeNudge += 1
                    why += "Unlayered look aligns with your Light layering preference."
                } else {
                    delta -= 4f
                }
            }
            LayeringPreference.LAYERED -> {
                if (outer != null) {
                    delta += 5f
                    formalityNudge += 1
                    why += "Multi-layer styling (${outer.name}) matches Layered preference."
                } else {
                    delta -= 4f
                }
                if (accessory != null) delta += 2.5f
            }
            LayeringPreference.BALANCED -> Unit
        }

        val notes = tailoring.styleNotes.trim().lowercase()
        if (notes.isNotEmpty()) {
            val tokens = notes.split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.distinct()
            if (tokens.isNotEmpty()) {
                val itemHaystack = safeItems.joinToString(" ") { item ->
                    listOf(
                        item.name,
                        item.brand,
                        item.category.label,
                        item.colour.label,
                        item.pattern.label,
                        item.formality.label,
                        item.vibes.joinToString(" ") { v -> v.label }
                    ).joinToString(" ")
                }.lowercase()

                val matched = tokens.filter { token ->
                    token in itemHaystack ||
                        (token == "coat" && "trench" in itemHaystack) ||
                        (token == "jacket" && ("blazer" in itemHaystack || "outerwear" in itemHaystack)) ||
                        (token == "pants" && "trousers" in itemHaystack) ||
                        (token == "watch" && "accessories" in itemHaystack) ||
                        (token == "minimal" && "minimalist" in itemHaystack)
                }
                if (matched.isNotEmpty()) {
                    delta += (matched.size * 4f).coerceAtMost(12f)
                    vibeNudge += 2
                    why += "Tailored to your note (${matched.joinToString(", ")})."
                }
            }
        }

        val finalFormality = (baseFormality + formalityNudge).coerceIn(4, 25)
        val finalVibe = (baseVibe + vibeNudge).coerceIn(0, 15)
        return ScoreBreakdown(completeness, colour, finalFormality, finalVibe) to delta
    }

    private fun neutral(colourName: String): Boolean = when (colourName) {
        "WHITE", "BLACK", "BEIGE", "GREY", "NAVY" -> true
        else -> false
    }
}
