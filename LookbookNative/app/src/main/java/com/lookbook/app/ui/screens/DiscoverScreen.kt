package com.lookbook.app.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lookbook.app.ai.OutfitRecommender
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.Occasion
import com.lookbook.app.data.RecommendationSession
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.ui.theme.LookbookTheme

// PAGE 4: Discover — Objective 2 surface.
// Occasion + vibe filters feed the rule-based ranker; every card shows its
// match score and expands to the human-readable reasons ("Why this works").
@Composable
fun DiscoverScreen(onOutfitClick: (String) -> Unit = {}) {
    var occasion by remember { mutableStateOf(Occasion.WORK) }
    var vibe by remember { mutableStateOf<Vibe?>(null) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    val wardrobe by WardrobeStore.items.collectAsState()

    var results by remember(wardrobe, occasion, vibe) {
        mutableStateOf(
            OutfitRecommender.recommend(wardrobe, occasion, vibe).also {
                RecommendationSession.lastResults = it
            }
        )
    }

    LaunchedEffect(wardrobe, occasion, vibe) {
        val remote = BackendRepository.recommend(occasion, vibe)
        if (remote != null && remote.isNotEmpty()) {
            results = remote
            RecommendationSession.lastResults = remote
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(20.dp)) {
        item {
            AssistChip(
                onClick = {},
                label = { Text("68°F • Slightly Overcast") },
                leadingIcon = { Icon(Icons.Filled.Cloud, contentDescription = null) }
            )
            Spacer(Modifier.height(12.dp))
            Text("Today's AI Recommendations", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                "Ranked from your ${wardrobe.size} digitized pieces — every score is explained.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Text("Occasion", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Occasion.entries) { o ->
                    FilterChip(
                        selected = o == occasion,
                        onClick = { occasion = o },
                        label = { Text(o.label, fontSize = 12.sp) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Vibe (optional)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = vibe == null,
                        onClick = { vibe = null },
                        label = { Text("Any", fontSize = 12.sp) }
                    )
                }
                items(Vibe.entries) { v ->
                    FilterChip(
                        selected = v == vibe,
                        onClick = { vibe = if (vibe == v) null else v },
                        label = { Text(v.label, fontSize = 12.sp) }
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (results.isEmpty()) {
            item {
                Text(
                    "Add a Top + Bottom — or a Dress — to unlock recommendations.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(results, key = { it.id }) { outfit ->
            val expanded = expandedId == outfit.id
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).clickable { onOutfitClick(outfit.id) },
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(170.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        val hero = outfit.items.firstOrNull()
                        if (hero != null) {
                            Image(
                                painter = painterResource(hero.fallbackRes),
                                contentDescription = outfit.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                        Text(
                            "${outfit.matchPercent}% Match",
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(outfit.title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        outfit.items.joinToString(" • ") { "${it.name} (${it.colour.label})" },
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable {
                            expandedId = if (expanded) null else outfit.id
                        }) {
                        Icon(Icons.Filled.Info, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.padding(2.dp))
                        Text("Why this works", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary)
                    }
                    if (expanded) {
                        Spacer(Modifier.height(8.dp))
                        Column(
                            Modifier.clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Filled.List, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.padding(4.dp))
                                Text(
                                    "Fit ${outfit.score.completeness}/40 • Colour ${outfit.score.colour}/20 • " +
                                        "Formality ${outfit.score.formality}/25 • Vibe ${outfit.score.vibe}/15",
                                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            outfit.whyItWorks.forEach { reason ->
                                Text("• $reason", fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(outfit.occasion.label, fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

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
