package com.lookbook.app.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lookbook.app.R
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Formality
import com.lookbook.app.data.ImageCache
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.PendingUpload
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.ui.theme.LookbookTheme

// PAGE 3: AI Item-Tagging Review — Objective 1 review step.
// Shows the auto-tags from ImageTagger, lets the user correct every
// attribute, then stores the structured item in WardrobeStore.
@Composable
fun CollectionsScreen(onApprove: () -> Unit = {}, onCancel: () -> Unit = {}) {
    val pendingUri = PendingUpload.imageUri
    val pendingBitmap = PendingUpload.bitmap
    val auto = PendingUpload.tags
    val scope = rememberCoroutineScope()

    if ((pendingUri == null && pendingBitmap == null) || auto == null) {
        // No upload in progress — demo fallback (original static review).
        LegacyReview(onApprove = onApprove, onCancel = onCancel)
        return
    }

    var name by remember { mutableStateOf("") }
    var category by remember(auto) { mutableStateOf(auto.category) }
    var colour by remember(auto) { mutableStateOf(auto.colour) }
    var pattern by remember(auto) { mutableStateOf(if (auto.pattern == Pattern.UNKNOWN) Pattern.SOLID else auto.pattern) }
    var formality by remember { mutableStateOf(Formality.CASUAL) }
    var vibe by remember { mutableStateOf(Vibe.MINIMALIST) }
    val context = LocalContext.current
    val previewBitmap = remember(pendingUri, pendingBitmap) {
        pendingBitmap ?: try {
            context.contentResolver.openInputStream(android.net.Uri.parse(pendingUri))?.use {
                BitmapFactory.decodeStream(it)
            }
        } catch (e: Exception) { null }
    }

    val canSave = name.isNotBlank() && category != Category.UNKNOWN && colour != ColourFamily.UNKNOWN

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("Review AI Tags", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(auto.explanation, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        Spacer(Modifier.height(16.dp))

        Box(
            modifier = Modifier.fillMaxWidth().height(300.dp)
                .clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            if (previewBitmap != null) {
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = "Uploaded garment",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Image(
                    painter = painterResource(R.drawable.sage_green_blazer),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = name, onValueChange = { name = it },
            label = { Text("Item name (e.g. Sage Linen Blazer)") },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Spacer(Modifier.height(12.dp))

        AttributePicker(
            title = "Category — AI: ${auto.category.label} (${(auto.categoryConfidence * 100).toInt()}%)",
            options = Category.entries.map { it.label },
            selected = category.label,
            onSelect = { label -> category = Category.entries.first { it.label == label } }
        )
        AttributePicker(
            title = "Colour — AI: ${auto.colour.label} (${(auto.colourConfidence * 100).toInt()}%)",
            options = ColourFamily.entries.map { it.label },
            selected = colour.label,
            onSelect = { label -> colour = ColourFamily.entries.first { it.label == label } }
        )
        AttributePicker(
            title = "Pattern — AI: ${auto.pattern.label} (${(auto.patternConfidence * 100).toInt()}%)",
            options = Pattern.entries.map { it.label },
            selected = pattern.label,
            onSelect = { label -> pattern = Pattern.entries.first { it.label == label } }
        )
        AttributePicker(
            title = "Formality",
            options = Formality.entries.map { it.label },
            selected = formality.label,
            onSelect = { label -> formality = Formality.entries.first { it.label == label } }
        )
        AttributePicker(
            title = "Vibe",
            options = Vibe.entries.map { it.label },
            selected = vibe.label,
            onSelect = { label -> vibe = Vibe.entries.first { it.label == label } }
        )
        Spacer(Modifier.height(16.dp))

        Row {
            Button(
                onClick = {
                    val id = System.currentTimeMillis().toString()
                    pendingBitmap?.let { ImageCache.put(id, it) }
                    val newItem = ClothingItem(
                        id = id,
                        name = name.trim(),
                        category = category,
                        colour = colour,
                        pattern = pattern,
                        formality = formality,
                        vibes = setOf(vibe),
                        imageUri = pendingUri
                    )
                    WardrobeStore.add(newItem)
                    scope.launch {
                        val remote = BackendRepository.uploadAndCreateItem(newItem, pendingBitmap)
                        if (remote != null) {
                            BackendRepository.fetchWardrobe()?.let {
                                WardrobeStore.replaceAllForCurrentUser(it)
                            }
                        }
                    }
                    PendingUpload.clear()
                    onApprove()
                },
                enabled = canSave,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) { Text("Save to Wardrobe") }
            Spacer(Modifier.padding(6.dp))
            OutlinedButton(onClick = { PendingUpload.clear(); onCancel() }) { Text("Discard") }
        }
        if (!canSave) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Name the item and confirm category + colour to save.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AttributePicker(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options) { opt ->
            FilterChip(
                selected = opt == selected,
                onClick = { onSelect(opt) },
                label = { Text(opt, fontSize = 12.sp) }
            )
        }
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun LegacyReview(onApprove: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("Refine Details & Collections", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("Digitize a photo from Wardrobe (+) to review its AI tags here.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        Box(
            modifier = Modifier.fillMaxWidth().height(300.dp)
                .clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.sage_green_blazer),
                contentDescription = "Sage green blazer",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
        Spacer(Modifier.height(16.dp))
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Sample Tags", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(12.dp))
                TagRow("Category", "Outerwear / Blazer")
                TagRow("Color", "Sage Green")
                TagRow("Material", "Linen")
                Spacer(Modifier.height(16.dp))
                Row {
                    Button(
                        onClick = onApprove, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) { Text("Go to Wardrobe") }
                    Spacer(Modifier.padding(6.dp))
                    OutlinedButton(onClick = onCancel) { Text("Back") }
                }
            }
        }
    }
}

@Composable
private fun TagRow(label: String, value: String) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label.uppercase(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, fontWeight = FontWeight.Medium)
            }
            Icon(Icons.Filled.Edit, contentDescription = "Edit", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Preview(showBackground = true, name = "Collections - Light")
@Composable
fun CollectionsPreviewLight() {
    LookbookTheme(darkTheme = false) { CollectionsScreen() }
}

@Preview(showBackground = true, name = "Collections - Dark")
@Composable
fun CollectionsPreviewDark() {
    LookbookTheme(darkTheme = true) { CollectionsScreen() }
}
