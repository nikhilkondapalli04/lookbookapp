package com.lookbook.app.ui.screens

import androidx.core.net.toUri
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lookbook.app.R
import com.lookbook.app.ai.FlatLayBitmapProcessor
import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.BatchSaveOutcome
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Formality
import com.lookbook.app.data.ImageCache
import com.lookbook.app.data.ImageDecoder
import com.lookbook.app.data.IsolatedGarmentDraft
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.PendingUpload
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.ui.theme.LookbookTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// PAGE 3: AI Item-Tagging & Multi-Item Isolation Review — Objective 1 review step.
// Shows background-removed transparent cutouts from backend isolation (or local fallback),
// lets the user toggle inclusion and confirm/edit attributes, then batch-saves to wardrobe.
@Composable
fun CollectionsScreen(onApprove: () -> Unit = {}, onCancel: () -> Unit = {}) {
    val pendingDrafts = PendingUpload.isolatedDrafts
    val pendingUri = PendingUpload.imageUri
    val pendingBitmap = PendingUpload.bitmap
    val auto = PendingUpload.tags
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    androidx.activity.compose.BackHandler { PendingUpload.clear(); onCancel() }
    val clientIds = remember { mutableMapOf<String, String>() }
    val hasLegacyUpload = (pendingUri != null || pendingBitmap != null) && auto != null
    if (pendingDrafts.isEmpty() && !hasLegacyUpload) {
        // No upload in progress — demo fallback (original static review).
        Column(Modifier.fillMaxSize().padding(24.dp)) {
            Text("Your photo review is no longer available. Select the photo again.")
            OutlinedButton(onClick = onCancel) { Text("Back to wardrobe") }
        }
        return
    }

    var drafts by remember(pendingDrafts, pendingUri, pendingBitmap, auto) {
        mutableStateOf(
            if (pendingDrafts.isNotEmpty()) {
                pendingDrafts
            } else if (auto != null) {
                listOf(
                    IsolatedGarmentDraft(
                        tempId = "legacy-1",
                        suggestedName = "",
                        category = auto.category,
                        colour = auto.colour,
                        pattern = if (auto.pattern == Pattern.UNKNOWN) Pattern.SOLID else auto.pattern,
                        formality = Formality.CASUAL,
                        vibes = setOf(Vibe.MINIMALIST),
                        confidence = auto.categoryConfidence,
                        isolatedBitmap = pendingBitmap,
                        included = true
                    )
                )
            } else {
                emptyList()
            }
        )
    }

    // If a legacy single-item upload arrived without an extracted cutout, decode/extract asynchronously.
    LaunchedEffect(pendingUri, pendingBitmap, pendingDrafts.size) {
        if (pendingDrafts.isEmpty() && drafts.size == 1 && drafts.first().isolatedBitmap == null) {
            val baseBmp = pendingBitmap ?: pendingUri?.let {
                ImageDecoder.decodeNormalizedBitmap(context, it.toUri(), maxDim = 512)
            }
            if (baseBmp != null) {
                val cutout = withContext(Dispatchers.Default) {
                    FlatLayBitmapProcessor.extractCutout(baseBmp, maxDim = 512)
                }
                drafts = drafts.mapIndexed { idx, d -> if (idx == 0) d.copy(isolatedBitmap = cutout) else d }
            }
        }
    }

    var saving by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val includedDrafts = drafts.filter { it.included }
    val canSave = includedDrafts.isNotEmpty() && includedDrafts.all {
        it.suggestedName.isNotBlank() &&
            it.category != Category.UNKNOWN &&
            it.colour != ColourFamily.UNKNOWN
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.4f || isSystemInDarkTheme()
    val studioCanvas = if (isDark) Color(0xFF252522) else Color(0xFFF2F1EE)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Text(
            text = if (drafts.size > 1) "Review Isolated Garments" else "Review AI Tags",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = if (drafts.size > 1) {
                "Detected ${drafts.size} items with background removed. Confirm categories and save to your wardrobe."
            } else {
                auto?.explanation ?: "Background removed and classified — confirm tags below."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(16.dp))

        if (errorMessage != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        drafts.forEachIndexed { index, draft ->
            fun updateDraft(transform: (IsolatedGarmentDraft) -> IsolatedGarmentDraft) {
                drafts = drafts.mapIndexed { i, item -> if (i == index) transform(item) else item }
                errorMessage = null
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
                    .testTag("isolated_draft_card_${draft.tempId}"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(
                    width = if (draft.included) 1.5.dp else 1.dp,
                    color = if (draft.included) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    }
                )
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (drafts.size > 1) "Item ${index + 1} • ${draft.category.label}" else draft.category.label,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp
                            )
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            ) {
                                Text(
                                    text = "${(draft.confidence * 100).toInt()}%",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }

                        if (drafts.size > 1) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Include", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Checkbox(
                                    checked = draft.included,
                                    onCheckedChange = { checked ->
                                        if (!saving) updateDraft { it.copy(included = checked) }
                                    },
                                    enabled = !saving,
                                    modifier = Modifier.testTag("draft_include_${draft.tempId}")
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(210.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(studioCanvas),
                        contentAlignment = Alignment.Center
                    ) {
                        val isolatedBmp = draft.isolatedBitmap
                        val resolvedUrl = remember(draft.isolatedImageUrl) {
                            BackendRepository.resolveMediaUrl(draft.isolatedImageUrl)
                        }
                        when {
                            isolatedBmp != null -> {
                                Image(
                                    bitmap = isolatedBmp.asImageBitmap(),
                                    contentDescription = draft.suggestedName.ifBlank { draft.category.label },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(12.dp),
                                    contentScale = ContentScale.Fit
                                )
                            }
                            resolvedUrl != null -> {
                                AsyncImage(
                                    model = resolvedUrl,
                                    contentDescription = draft.suggestedName.ifBlank { draft.category.label },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(12.dp),
                                    contentScale = ContentScale.Fit
                                )
                            }
                            pendingBitmap != null -> {
                                Image(
                                    bitmap = pendingBitmap.asImageBitmap(),
                                    contentDescription = "Uploaded garment",
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(12.dp),
                                    contentScale = ContentScale.Fit
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = Icons.Filled.Checkroom,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (draft.included) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = draft.suggestedName,
                            onValueChange = { updated -> updateDraft { it.copy(suggestedName = updated) } },
                            label = { Text("Item name (e.g. Tailored Blazer)") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("draft_name_${draft.tempId}"),
                            singleLine = true,
                            enabled = !saving,
                            shape = RoundedCornerShape(12.dp)
                        )
                        Spacer(Modifier.height(10.dp))

                        AttributePicker(
                            title = "Category",
                            options = Category.entries.map { it.label },
                            selected = draft.category.label,
                            onSelect = { label ->
                                if (!saving) {
                                    val cat = Category.entries.first { it.label == label }
                                    updateDraft { it.copy(category = cat) }
                                }
                            }
                        )
                        AttributePicker(
                            title = "Colour",
                            options = ColourFamily.entries.map { it.label },
                            selected = draft.colour.label,
                            onSelect = { label ->
                                if (!saving) {
                                    val col = ColourFamily.entries.first { it.label == label }
                                    updateDraft { it.copy(colour = col) }
                                }
                            }
                        )
                        AttributePicker(
                            title = "Pattern",
                            options = Pattern.entries.map { it.label },
                            selected = draft.pattern.label,
                            onSelect = { label ->
                                if (!saving) {
                                    val pat = Pattern.entries.first { it.label == label }
                                    updateDraft { it.copy(pattern = pat) }
                                }
                            }
                        )
                        AttributePicker(
                            title = "Formality",
                            options = Formality.entries.map { it.label },
                            selected = draft.formality.label,
                            onSelect = { label ->
                                if (!saving) {
                                    val form = Formality.entries.first { it.label == label }
                                    updateDraft { it.copy(formality = form) }
                                }
                            }
                        )
                        AttributePicker(
                            title = "Vibe",
                            options = Vibe.entries.map { it.label },
                            selected = draft.vibes.firstOrNull()?.label ?: Vibe.MINIMALIST.label,
                            onSelect = { label ->
                                if (!saving) {
                                    val v = Vibe.entries.first { it.label == label }
                                    updateDraft { it.copy(vibes = setOf(v)) }
                                }
                            }
                        )
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    saving = true
                    errorMessage = null
                    scope.launch {
                        includedDrafts.forEach { clientIds.getOrPut(it.tempId) { java.util.UUID.randomUUID().toString() } }
                        when (val outcome = BackendRepository.saveBatchItemsOutcome(includedDrafts, clientIds)) {
                            is BatchSaveOutcome.Rejected -> {
                                saving = false
                                errorMessage = outcome.message
                            }
                            is BatchSaveOutcome.Success -> {
                                val savedItems = outcome.items
                                savedItems.forEachIndexed { idx, remoteItem ->
                                    val bmp = includedDrafts.getOrNull(idx)?.isolatedBitmap ?: pendingBitmap
                                    if (bmp != null) {
                                        ImageCache.put(remoteItem.id, bmp)
                                    }
                                }
                                val refreshed = BackendRepository.fetchWardrobe()
                                val savedIds = savedItems.map { it.id }.toSet()
                                if (refreshed != null && refreshed.any { it.id in savedIds }) {
                                    WardrobeStore.replaceAllForCurrentUser(refreshed)
                                } else {
                                    WardrobeStore.addAll(savedItems)
                                }
                                saving = false
                                PendingUpload.clear()
                                onApprove()
                            }
                            is BatchSaveOutcome.NetworkUnavailable -> {
                                // Enforce local wearable gate if raw image was not already isolated/verified.
                                val checkBmp = pendingBitmap
                                if (pendingDrafts.isEmpty() && checkBmp != null) {
                                    val localTags = withContext(Dispatchers.Default) {
                                        ImageTagger.analyzeWithAssets(context, checkBmp)
                                    }
                                    if (!localTags.isWearable) {
                                        saving = false
                                        errorMessage = localTags.rejectionReason
                                            ?: "Not a wearable garment — please choose a clothing, outerwear, dress, or footwear photo."
                                        return@launch
                                    }
                                }
                                val localItems = try {
                                    withContext(Dispatchers.IO) {
                                        includedDrafts.map { draft ->
                                            val localId = "offline-" + clientIds.getValue(draft.tempId)
                                            val bmp = draft.isolatedBitmap ?: pendingBitmap
                                            if (bmp != null) {
                                                ImageCache.put(localId, bmp)
                                            }
                                            ClothingItem(
                                                id = localId,
                                                name = draft.suggestedName.trim(),
                                                category = draft.category,
                                                colour = draft.colour,
                                                pattern = if (draft.pattern == Pattern.UNKNOWN) Pattern.SOLID else draft.pattern,
                                                formality = draft.formality,
                                                vibes = draft.vibes.ifEmpty { setOf(Vibe.MINIMALIST) },
                                                imageUri = com.lookbook.app.data.persistOfflinePhoto(context, localId, bmp, pendingUri?.toString())
                                            )
                                        }
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    saving = false
                                    errorMessage = "Could not save photos on this device. Check available storage and retry."
                                    return@launch
                                }
                                WardrobeStore.addAll(localItems)
                                saving = false
                                PendingUpload.clear()
                                onApprove()
                            }
                        }
                    }
                },
                enabled = canSave && !saving,
                modifier = Modifier
                    .weight(1f)
                    .testTag("collections_save_button"),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Saving...")
                } else {
                    Text(
                        if (includedDrafts.size > 1) "Save ${includedDrafts.size} Items"
                        else "Save to Wardrobe"
                    )
                }
            }
            Spacer(Modifier.padding(6.dp))
            OutlinedButton(
                onClick = { PendingUpload.clear(); onCancel() },
                enabled = !saving
            ) { Text("Discard") }
        }
        Text("Saved photos sync to your account when Lookbook is open and online.",
            style = MaterialTheme.typography.bodySmall)
        if (!canSave) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (includedDrafts.isEmpty()) {
                    "Include at least one item to save."
                } else {
                    "Name each included item and confirm category + colour to save."
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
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
    Text(
        title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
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
        Text(
            "Digitize a photo from Wardrobe (+) to review its AI tags here.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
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
