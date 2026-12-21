package com.lookbook.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.ui.theme.CardCream
import com.lookbook.app.ui.theme.LookbookTheme

// PAGE 5: Outfit Detail — Objective 2 explanation surface.
// Resolves the ranked outfit by id, shows the score breakdown
// (completeness / colour / formality / vibe) plus every rule as a bullet.
@Composable
fun OutfitDetailScreen(
    outfitId: String? = null,
    onBack: () -> Unit = {},
    onLogWorn: () -> Unit = {}
) {
    val wardrobe by WardrobeStore.items.collectAsState()
    val scope = rememberCoroutineScope()
    val outfit = remember(outfitId, wardrobe) {
        RecommendationSession.lastResults.find { it.id == outfitId }
            ?: OutfitRecommender.recommend(wardrobe, Occasion.WORK).firstOrNull()
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Back to Recommendations", fontSize = 14.sp)
        }
        Spacer(Modifier.height(8.dp))

        if (outfit == null) {
            Text("No outfit available — digitize a Top and a Bottom first.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return
        }

        val hero = outfit.items.firstOrNull()
        Box(
            modifier = Modifier.fillMaxWidth().height(340.dp)
                .clip(RoundedCornerShape(24.dp)).background(CardCream),
            contentAlignment = Alignment.Center
        ) {
            if (hero != null) {
                Image(
                    painter = painterResource(hero.fallbackRes),
                    contentDescription = outfit.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("TODAY'S SELECTION • ${outfit.matchPercent}% MATCH",
            fontSize = 11.sp, letterSpacing = 2.sp,
            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        Text(outfit.title, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))

        // Explainable score breakdown.
        ScoreBar("Completeness", outfit.score.completeness, 40)
        ScoreBar("Colour harmony", outfit.score.colour, 20)
        ScoreBar("Formality fit", outfit.score.formality, 25)
        ScoreBar("Vibe match", outfit.score.vibe, 15)
        Spacer(Modifier.height(12.dp))
        Text("Why this works:", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Spacer(Modifier.height(6.dp))
        outfit.whyItWorks.forEach { reason ->
            Text("• $reason", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
        }

        Spacer(Modifier.height(16.dp))
        Text("Featured Items:", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        outfit.items.forEach { item ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(CardCream),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(item.fallbackRes),
                            contentDescription = item.name,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(item.name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("${item.category.label} • ${item.colour.label} • ${item.pattern.label} • ${item.formality.label}",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = {
                scope.launch {
                    BackendRepository.logWorn(outfit)
                    onLogWorn()
                }
            }, modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(27.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) { Text("Log as Worn Today") }
    }
}

@Composable
private fun ScoreBar(label: String, value: Int, max: Int) {
    Column(Modifier.padding(vertical = 3.dp)) {
        Row {
            Text(label, fontSize = 12.sp, modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$value/$max", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(2.dp))
        LinearProgressIndicator(
            progress = { (value.toFloat() / max).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
        )
    }
}

@Preview(showBackground = true, name = "OutfitDetail - Light")
@Composable
fun OutfitDetailPreviewLight() {
    LookbookTheme(darkTheme = false) { OutfitDetailScreen() }
}

@Preview(showBackground = true, name = "OutfitDetail - Dark")
@Composable
fun OutfitDetailPreviewDark() {
    LookbookTheme(darkTheme = true) { OutfitDetailScreen() }
}
