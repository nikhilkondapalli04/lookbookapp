package com.lookbook.app.ai

import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.ScoredOutfit
import com.lookbook.app.data.ScoreBreakdown
import com.lookbook.app.data.Vibe
import kotlin.math.abs

// ─── Objective 2: explainable outfit recommendation ─────────────────────────
// Rule-based ranker over the user's OWN wardrobe (WardrobeStore).
// Five signals, every point attributable:
//  occasion → formality target | vibe → tag overlap | colour → harmony logic |
//  formality → distance to target | completeness → category coverage
//   base (Top+Bottom or Dress alone) = 30, +Outerwear layer = +5, +Shoes = +5 (cap 40)
// The returned ScoreBreakdown + whyItWorks list explain exactly which rule
// fired, so the UI can show "Why this works".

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

    fun recommend(
        wardrobe: List<ClothingItem>,
        occasion: Occasion,
        vibe: Vibe? = null,
        maxResults: Int = 5
    ): List<ScoredOutfit> {
        val tops = wardrobe.filter { it.category == Category.TOPS }
        val bottoms = wardrobe.filter { it.category == Category.BOTTOMS }
        val dresses = wardrobe.filter { it.category == Category.DRESSES }
        val outers = wardrobe.filter { it.category == Category.OUTERWEAR }
        val shoes = wardrobe.filter { it.category == Category.SHOES }

        val outerOpts: List<ClothingItem?> = listOf(null) + outers
        val shoeOpts: List<ClothingItem?> = listOf(null) + shoes

        val results = mutableListOf<ScoredOutfit>()
        // Classic separates…
        if (tops.isNotEmpty() && bottoms.isNotEmpty()) {
            for (top in tops) for (bottom in bottoms) {
                for (o in outerOpts) for (s in shoeOpts) {
                    results += scoreSeparates(top, bottom, o, s, occasion, vibe)
                }
            }
        }
        // …plus one-piece dresses (complete silhouette on their own).
        for (dress in dresses) {
            for (o in outerOpts) for (s in shoeOpts) {
                results += scoreDress(dress, o, s, occasion, vibe)
            }
        }
        return results.sortedByDescending { it.score.total }.take(maxResults)
    }

    private fun scoreSeparates(
        top: ClothingItem,
        bottom: ClothingItem,
        outer: ClothingItem?,
        shoe: ClothingItem?,
        occasion: Occasion,
        vibe: Vibe?
    ): ScoredOutfit {
        val items = listOfNotNull(top, bottom, outer, shoe)
        val why = mutableListOf<String>()
        why += "Complete base: ${top.name} (${top.category.label}) + ${bottom.name} (${bottom.category.label})."
        val completeness = completenessScore(outer, shoe, why)
        val breakdown = finishScore(items, occasion, vibe, completeness, why)
        val title = buildString {
            append("${top.name} + ${bottom.name}")
            if (outer != null) append(" × ${outer.name}")
            if (shoe != null) append(" + ${shoe.name}")
        }
        return ScoredOutfit(
            id = "rec-${top.id}-${bottom.id}-${outer?.id ?: "base"}-${shoe?.id ?: "noshoe"}",
            title = title, items = items, occasion = occasion,
            score = breakdown, whyItWorks = why
        )
    }

    private fun scoreDress(
        dress: ClothingItem,
        outer: ClothingItem?,
        shoe: ClothingItem?,
        occasion: Occasion,
        vibe: Vibe?
    ): ScoredOutfit {
        val items = listOfNotNull(dress, outer, shoe)
        val why = mutableListOf<String>()
        why += "One-piece base: ${dress.name} (Dresses) — complete silhouette alone."
        val completeness = completenessScore(outer, shoe, why)
        val breakdown = finishScore(items, occasion, vibe, completeness, why)
        val title = buildString {
            append(dress.name)
            if (outer != null) append(" × ${outer.name}")
            if (shoe != null) append(" + ${shoe.name}")
        }
        return ScoredOutfit(
            id = "rec-dress-${dress.id}-${outer?.id ?: "base"}-${shoe?.id ?: "noshoe"}",
            title = title, items = items, occasion = occasion,
            score = breakdown, whyItWorks = why
        )
    }

    /** 1) Completeness (/40): base 30 + outerwear 5 + shoes 5. */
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
        occasion: Occasion,
        vibe: Vibe?,
        completeness: Int,
        why: MutableList<String>
    ): ScoreBreakdown {
        // 2) Colour (/20): neutrals match anything; known harmony pairs score full.
        val colours = items.map { it.colour.name }.toSet()
        val colour = when {
            colours.size == 1 -> 18.also {
                why += "Tonal ${items.first().colour.label.lowercase()} palette reads as intentional."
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
        val avg = items.map { it.formality.level }.average()
        val gap = abs(avg - occasion.targetFormality)
        val formality = (25 - (gap * 6)).toInt().coerceAtLeast(4)
        why += if (gap < 1.0) {
            "Formality ${"%.1f".format(avg)}/5 matches ${occasion.label} (target ${occasion.targetFormality}/5)."
        } else {
            "Formality ${"%.1f".format(avg)}/5 vs ${occasion.label} target ${occasion.targetFormality}/5 — dress ${if (avg < occasion.targetFormality) "up" else "down"} with accessories."
        }

        // 4) Vibe (/15): overlap between garment vibe tags and selected vibe.
        val vibeScore: Int
        if (vibe == null) {
            vibeScore = 10
            why += "No vibe filter — ranked on fit and colour only."
        } else {
            val hits = items.count { vibe in it.vibes }
            vibeScore = (hits * 5).coerceAtMost(15)
            why += if (hits > 0) {
                "$hits piece${if (hits > 1) "s" else ""} tagged “${vibe.label}”."
            } else {
                "No “${vibe.label}” tags — consider tagging pieces to sharpen this filter."
            }
        }

        return ScoreBreakdown(completeness, colour, formality, vibeScore)
    }

    private fun neutral(colourName: String): Boolean = when (colourName) {
        "WHITE", "BLACK", "BEIGE", "GREY", "NAVY" -> true
        else -> false
    }
}
