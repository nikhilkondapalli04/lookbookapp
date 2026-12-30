package com.lookbook.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lookbook.app.ai.OutfitRecommender
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.LayeringPreference
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.PalettePreference
import com.lookbook.app.data.RecommendationSession
import com.lookbook.app.data.ScoredOutfit
import com.lookbook.app.data.TailoringPreferences
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.VirtualTryOnOutfit
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.data.WeatherCondition
import com.lookbook.app.data.swapSlotItem
import com.lookbook.app.ui.components.FlatLayOutfitBoard
import com.lookbook.app.ui.theme.LookbookTheme

data class DiscoverCardState(
    val slotKey: String,
    val outfit: ScoredOutfit
)

// PAGE 4: Discover — Interactive Flat-Lay Recommendations & Tailoring Inputs.
// Collects weather, palette mood, layering, accessory preference, and style notes,
// renders each recommendation as an interactive FlatLayOutfitBoard with live item swapping.
@Composable
fun DiscoverScreen(onOutfitClick: (String) -> Unit = {}) {
    var occasion by remember { mutableStateOf(Occasion.WORK) }
    var vibe by remember { mutableStateOf<Vibe?>(null) }
    var tailoring by remember { mutableStateOf(TailoringPreferences()) }
    var showTailoring by remember { mutableStateOf(true) }
    var expandedSlotKey by remember { mutableStateOf<String?>(null) }
    var requestGeneration by remember { mutableLongStateOf(0L) }
    val wardrobe by WardrobeStore.items.collectAsState()

    var cards by remember {
        val initial = OutfitRecommender.recommend(wardrobe, occasion, vibe, tailoring = tailoring)
        RecommendationSession.lastResults = initial
        mutableStateOf(
            initial.mapIndexed { idx, outfit ->
                DiscoverCardState(slotKey = "slot-$idx", outfit = outfit)
            }
        )
    }

    fun recomputeLocal(
        nextOccasion: Occasion = occasion,
        nextVibe: Vibe? = vibe,
        nextTailoring: TailoringPreferences = tailoring
    ) {
        requestGeneration += 1L
        val local = OutfitRecommender.recommend(
            wardrobe = wardrobe,
            occasion = nextOccasion,
            vibe = nextVibe,
            tailoring = nextTailoring
        )
        RecommendationSession.lastResults = local
        cards = local.mapIndexed { idx, outfit ->
            DiscoverCardState(slotKey = "slot-$idx", outfit = outfit)
        }
    }

    // Recompute immediately only when wardrobe contents change externally (e.g. saved new items).
    var lastObservedWardrobe by remember { mutableStateOf(wardrobe) }
    LaunchedEffect(wardrobe) {
        if (wardrobe != lastObservedWardrobe) {
            lastObservedWardrobe = wardrobe
            recomputeLocal()
        }
    }

    // Reconcile cards against RecommendationSession.lastResults when returning from OutfitDetailScreen.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val sessionById = RecommendationSession.lastResults.associateBy { it.id }
                if (sessionById.isNotEmpty()) {
                    var anyUpdated = false
                    val reconciled = cards.map { card ->
                        val fromSession = sessionById[card.outfit.id]
                        if (fromSession != null && fromSession != card.outfit) {
                            anyUpdated = true
                            card.copy(outfit = fromSession)
                        } else {
                            card
                        }
                    }
                    if (anyUpdated) {
                        requestGeneration += 1L
                        cards = reconciled
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Fetch backend tailored recommendations with stale-response generation guard.
    LaunchedEffect(wardrobe, occasion, vibe, tailoring) {
        val myGen = requestGeneration
        val remote = BackendRepository.recommend(occasion, vibe, tailoring)
        if (myGen == requestGeneration && remote != null && remote.isNotEmpty()) {
            RecommendationSession.lastResults = remote
            cards = remote.mapIndexed { idx, outfit ->
                DiscoverCardState(slotKey = "slot-$idx", outfit = outfit)
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .testTag("discover_list")
    ) {
        item {
            Text("Today's AI Recommendations", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                "Ranked from your ${wardrobe.size} digitized pieces — tap any garment on a board to swap live.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(12.dp))

            Text(
                "Occasion",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Occasion.entries) { o ->
                    FilterChip(
                        selected = o == occasion,
                        onClick = {
                            occasion = o
                            recomputeLocal(nextOccasion = o)
                        },
                        label = { Text(o.label, fontSize = 12.sp) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            Text(
                "Vibe (optional)",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = vibe == null,
                        onClick = {
                            vibe = null
                            recomputeLocal(nextVibe = null)
                        },
                        label = { Text("Any", fontSize = 12.sp) }
                    )
                }
                items(Vibe.entries) { v ->
                    FilterChip(
                        selected = v == vibe,
                        onClick = {
                            val updated = if (vibe == v) null else v
                            vibe = updated
                            recomputeLocal(nextVibe = updated)
                        },
                        label = { Text(v.label, fontSize = 12.sp) }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            // Interactive Tailoring Panel (R4)
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tailor_panel"),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showTailoring = !showTailoring },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Tailor Your Suggestions",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${tailoring.weather.label} • ${tailoring.preferredPalette.label}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = if (showTailoring) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (showTailoring) "Collapse tailoring" else "Expand tailoring",
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    if (showTailoring) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Weather",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(WeatherCondition.entries) { w ->
                                FilterChip(
                                    selected = tailoring.weather == w,
                                    onClick = {
                                        val updated = tailoring.copy(weather = w)
                                        tailoring = updated
                                        recomputeLocal(nextTailoring = updated)
                                    },
                                    label = { Text(w.label, fontSize = 11.sp) },
                                    modifier = Modifier.testTag("tailor_weather_${w.name}")
                                )
                            }
                        }

                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Colour Palette",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(PalettePreference.entries) { p ->
                                FilterChip(
                                    selected = tailoring.preferredPalette == p,
                                    onClick = {
                                        val updated = tailoring.copy(preferredPalette = p)
                                        tailoring = updated
                                        recomputeLocal(nextTailoring = updated)
                                    },
                                    label = { Text(p.label, fontSize = 11.sp) },
                                    modifier = Modifier.testTag("tailor_palette_${p.name}")
                                )
                            }
                        }

                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Layering & Accessories",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(LayeringPreference.entries) { l ->
                                FilterChip(
                                    selected = tailoring.layering == l,
                                    onClick = {
                                        val updated = tailoring.copy(layering = l)
                                        tailoring = updated
                                        recomputeLocal(nextTailoring = updated)
                                    },
                                    label = { Text(l.label, fontSize = 11.sp) },
                                    modifier = Modifier.testTag("tailor_layering_${l.name}")
                                )
                            }
                            item {
                                FilterChip(
                                    selected = tailoring.includeAccessories,
                                    onClick = {
                                        val updated = tailoring.copy(includeAccessories = !tailoring.includeAccessories)
                                        tailoring = updated
                                        recomputeLocal(nextTailoring = updated)
                                    },
                                    leadingIcon = if (tailoring.includeAccessories) {
                                        {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    label = { Text("Include Accessories", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("tailor_accessories_toggle")
                                )
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = tailoring.styleNotes,
                            onValueChange = { raw ->
                                val trimmed = raw.take(240)
                                val updated = tailoring.copy(styleNotes = trimmed)
                                tailoring = updated
                                recomputeLocal(nextTailoring = updated)
                            },
                            label = { Text("Style notes (optional)") },
                            placeholder = { Text("e.g. outdoor brunch, blazer, earth tones", fontSize = 12.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tailor_style_notes")
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (cards.isEmpty()) {
            item {
                Text(
                    "Add a Top + Bottom — or a Dress — to unlock recommendations.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        }

        items(cards, key = { it.slotKey }) { card ->
            val outfit = card.outfit
            val expanded = expandedSlotKey == card.slotKey

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .testTag("discover_card_${card.slotKey}")
                    .clickable { onOutfitClick(outfit.id) },
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        FlatLayOutfitBoard(
                            items = outfit.items,
                            wardrobe = wardrobe,
                            boardHeight = 232.dp,
                            interactive = true,
                            compact = true,
                            onSwapItem = { category, replacement ->
                                requestGeneration += 1L
                                val swappedState = swapSlotItem(
                                    outfit.items.toTryOnOutfit(),
                                    category,
                                    replacement
                                )
                                val rescored = OutfitRecommender.rescoreOutfit(
                                    items = swappedState.equippedItems,
                                    occasion = outfit.occasion,
                                    vibe = vibe,
                                    tailoring = tailoring,
                                    idOverride = outfit.id
                                )
                                val nextCards = cards.map {
                                    if (it.slotKey == card.slotKey) it.copy(outfit = rescored) else it
                                }
                                cards = nextCards
                                RecommendationSession.lastResults = nextCards.map { it.outfit }
                            }
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .testTag("discover_match_${card.slotKey}")
                        ) {
                            Text(
                                "${outfit.matchPercent}% Match",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = outfit.title,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("discover_title_${card.slotKey}")
                    )
                    Text(
                        outfit.items.joinToString(" • ") { "${it.name} (${it.colour.label})" },
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable {
                            expandedSlotKey = if (expanded) null else card.slotKey
                        }
                    ) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Why this works",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (expanded) {
                        Spacer(Modifier.height(8.dp))
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.AutoMirrored.Filled.List,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Fit ${outfit.score.completeness}/40 • Colour ${outfit.score.colour}/20 • " +
                                        "Formality ${outfit.score.formality}/25 • Vibe ${outfit.score.vibe}/15",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            outfit.whyItWorks.forEach { reason ->
                                Text(
                                    "• $reason",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            outfit.occasion.label,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

private fun List<ClothingItem>.toTryOnOutfit(): VirtualTryOnOutfit =
    VirtualTryOnOutfit(
        top = firstOrNull { it.category == Category.TOPS },
        bottom = firstOrNull { it.category == Category.BOTTOMS },
        outerwear = firstOrNull { it.category == Category.OUTERWEAR },
        dress = firstOrNull { it.category == Category.DRESSES },
        shoes = firstOrNull { it.category == Category.SHOES },
        accessory = firstOrNull { it.category == Category.ACCESSORIES }
    )

@Preview(showBackground = true, name = "Discover - Light")
@Composable
fun DiscoverPreviewLight() {
    LookbookTheme(darkTheme = false) { DiscoverScreen() }
}

@Preview(showBackground = true, name = "Discover - Dark")
@Composable
fun DiscoverPreviewDark() {
    LookbookTheme(darkTheme = true) { DiscoverScreen() }
}
