package com.lookbook.app.data

// Holds the latest ranked results so OutfitDetail can resolve an id
// even after navigation (ScoredOutfit is computed, not stored).
object RecommendationSession {
    var lastResults: List<ScoredOutfit> = emptyList()
}
