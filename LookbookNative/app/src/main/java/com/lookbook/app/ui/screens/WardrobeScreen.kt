package com.lookbook.app.ui.screens

import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.luminance
import coil.compose.AsyncImage
import com.lookbook.app.ai.FlatLayBitmapProcessor
import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.BackendRepository
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.Formality
import com.lookbook.app.data.ImageCache
import com.lookbook.app.data.ImageDecoder
import com.lookbook.app.data.IsolatedGarmentDraft
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.PendingUpload
import com.lookbook.app.data.PhotoIsolationOutcome
import com.lookbook.app.data.Vibe
import com.lookbook.app.data.VirtualTryOnOutfit
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.data.cycleCategoryItem
import com.lookbook.app.data.defaultForWardrobe
import com.lookbook.app.data.isWearing
import com.lookbook.app.data.swapSlotItem
import com.lookbook.app.data.syncWithWardrobe
import com.lookbook.app.data.toggleItem
import com.lookbook.app.ui.components.VirtualTryOnAvatar
import com.lookbook.app.ui.theme.LookbookTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// PAGE: Home — Capsule Studio & user's own shelf (per email).
// Interactive Virtual Try-On Avatar at the top, followed by filter chips and wardrobe cards.
// Scanning a garment enforces EXIF-normalized decoding and strict wearable gating before review.
@Composable
fun WardrobeScreen(
    onItemClick: (String) -> Unit = {},
    onReviewUpload: () -> Unit = {},
    requireAuth: Boolean = false,
    userName: String? = null,
    faceHex: String? = null,
    onSignInRequired: () -> Unit = {},
    onCreateAccount: () -> Unit = {},
    onInspectOutfit: ((VirtualTryOnOutfit) -> Unit)? = null
) {
    var selected by remember { mutableStateOf("All") }
    var showChoice by remember { mutableStateOf(false) }
    var showGuestUploadPrompt by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    var analyzing by remember { mutableStateOf(false) }
    var rejectedReason by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val storeItems by WardrobeStore.items.collectAsState()
    val sessionEmail by AuthSession.currentEmail.collectAsState()
    val currentProfile by AuthSession.currentProfile.collectAsState()
    val facePhoto by AuthSession.currentFacePhoto.collectAsState()

    var tryOnOutfit by remember(sessionEmail) {
        mutableStateOf(defaultForWardrobe(storeItems))
    }
    var userClearedTryOn by remember(sessionEmail) {
        mutableStateOf(false)
    }

    LaunchedEffect(storeItems) {
        val synced = syncWithWardrobe(tryOnOutfit, storeItems)
        tryOnOutfit = if (synced.isEmpty && storeItems.isNotEmpty() && !userClearedTryOn) {
            defaultForWardrobe(storeItems)
        } else {
            synced
        }
    }

    if (requireAuth && sessionEmail == null) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(64.dp))
            Text("You're signed out", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                "Log in to open your home shelf.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onSignInRequired) { Text("Go to Login") }
        }
        return
    }

    fun gateAndProcessBitmap(rawBmp: Bitmap?, uriString: String?) {
        if (rawBmp == null) {
            PendingUpload.clear()
            scope.launch { snackbar.showSnackbar("Could not read image — please retry.") }
            return
        }
        scope.launch {
            analyzing = true
            val normalizedBmp = withContext(Dispatchers.Default) {
                ImageDecoder.normalizeBitmap(rawBmp, maxDim = 1024)
            }
            when (val outcome = BackendRepository.isolateAndClassifyOutcome(normalizedBmp)) {
                is PhotoIsolationOutcome.Success -> {
                    val result = outcome.result
                    if (!result.isWearable || result.drafts.isEmpty()) {
                        analyzing = false
                        PendingUpload.clear()
                        rejectedReason = result.reason.ifBlank {
                            "Not a wearable garment — please retry with a clear clothing photo."
                        }
                        return@launch
                    }
                    PendingUpload.clear()
                    PendingUpload.imageUri = uriString
                    PendingUpload.bitmap = normalizedBmp
                    PendingUpload.isolatedDrafts = result.drafts
                    analyzing = false
                    onReviewUpload()
                }
                is PhotoIsolationOutcome.Rejected -> {
                    analyzing = false
                    PendingUpload.clear()
                    rejectedReason = outcome.message
                }
                is PhotoIsolationOutcome.NetworkUnavailable -> {
                    val localTags = withContext(Dispatchers.Default) {
                        ImageTagger.analyzeWithAssets(context, normalizedBmp)
                    }
                    if (!localTags.isWearable) {
                        analyzing = false
                        PendingUpload.clear()
                        rejectedReason = localTags.rejectionReason
                            ?: "Not a wearable garment — please retry with a clear clothing photo."
                        return@launch
                    }
                    val cutout = withContext(Dispatchers.Default) {
                        FlatLayBitmapProcessor.extractCutout(normalizedBmp, maxDim = 512)
                    }
                    val suggestedCategory = localTags.category
                    val fallbackName = if (suggestedCategory == Category.UNKNOWN) {
                        "${localTags.colour.label} Garment"
                    } else {
                        "${localTags.colour.label} ${suggestedCategory.label}"
                    }.trim()
                    val draft = IsolatedGarmentDraft(
                        tempId = "local-1",
                        suggestedName = fallbackName,
                        category = suggestedCategory,
                        colour = localTags.colour,
                        pattern = if (localTags.pattern == Pattern.UNKNOWN) Pattern.SOLID else localTags.pattern,
                        formality = Formality.CASUAL,
                        vibes = setOf(Vibe.MINIMALIST),
                        confidence = localTags.categoryConfidence,
                        isolatedBitmap = cutout,
                        included = true
                    )
                    PendingUpload.clear()
                    PendingUpload.imageUri = uriString
                    PendingUpload.bitmap = normalizedBmp
                    PendingUpload.tags = localTags
                    PendingUpload.isolatedDrafts = listOf(draft)
                    analyzing = false
                    onReviewUpload()
                }
            }
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            analyzing = true
            val decoded = ImageDecoder.decodeNormalizedBitmap(context, uri, maxDim = 1024)
            analyzing = false
            gateAndProcessBitmap(decoded, uri.toString())
        }
    }
    var captureName by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val captureDir = java.io.File(context.cacheDir, "captures")
    fun captureUri(photo: java.io.File) = androidx.core.content.FileProvider.getUriForFile(
        context, context.packageName + ".capture", photo
    )
    val cameraShot =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
            val name = captureName ?: return@rememberLauncherForActivityResult
            captureName = null
            val photo = java.io.File(captureDir, name)
            scope.launch {
                try {
                    if (taken) {
                        val decoded = ImageDecoder.decodeNormalizedBitmap(context, captureUri(photo), maxDim = 1024)
                        gateAndProcessBitmap(decoded, null)
                    }
                } finally {
                    photo.delete()
                }
            }
        }
    val cameraPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                cameraDenied = false
                runCatching {
                    captureDir.mkdirs()
                    val photo = java.io.File.createTempFile("photo_", ".jpg", captureDir)
                    captureName = photo.name
                    cameraShot.launch(captureUri(photo))
                }.onFailure {
                    scope.launch { snackbar.showSnackbar("Camera unavailable. Choose a gallery photo instead.") }
                }
            } else {
                cameraDenied = true
                scope.launch { snackbar.showSnackbar("Camera blocked — use gallery instead.") }
            }
        }

    val visible = storeItems.filter {
        selected == "All" || it.category.label == selected
    }

    val resolvedName = userName?.takeIf { it.isNotBlank() } ?: currentProfile?.name
    val resolvedFaceHex = faceHex?.takeIf { it.isNotBlank() } ?: currentProfile?.faceColorHex

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    if (sessionEmail == null) {
                        showGuestUploadPrompt = true
                    } else {
                        showChoice = true
                    }
                },
                containerColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("wardrobe_add_fab")
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Scan a new dress")
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { scaffoldPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(scaffoldPadding)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Home", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (!resolvedName.isNullOrBlank()) "Hi, $resolvedName — tap pieces to try on."
                        else "${storeItems.size} capsule pieces — tap to try on.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!resolvedFaceHex.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(resolvedFaceHex.toHomeColor()),
                    )
                }
            }

            if (sessionEmail == null) {
                StudioPreviewBanner(
                    onSignIn = onSignInRequired,
                    onCreateAccount = onCreateAccount
                )
            }

            if (cameraDenied) {
                Text(
                    "Camera access was denied — enable it in system settings to scan.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Split-pane Try-On Studio: Left = Full-body User Avatar, Right = My Closet
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Left: Sticky full-body avatar with user's profile face & layered clothes
                Box(
                    modifier = Modifier
                        .weight(0.46f)
                        .fillMaxSize()
                ) {
                    VirtualTryOnAvatar(
                        outfit = tryOnOutfit,
                        faceBitmap = facePhoto,
                        faceColorHex = resolvedFaceHex,
                        userName = resolvedName,
                        heightCm = currentProfile?.heightCm,
                        weightKg = currentProfile?.weightKg,
                        wardrobe = storeItems,
                        compactMode = true,
                        onSwapSlot = { cat, replacement ->
                            userClearedTryOn = false
                            tryOnOutfit = swapSlotItem(tryOnOutfit, cat, replacement)
                        },
                        onCycleSlot = { cat ->
                            userClearedTryOn = false
                            tryOnOutfit = cycleCategoryItem(tryOnOutfit, cat, storeItems)
                        },
                        onClear = {
                            userClearedTryOn = true
                            tryOnOutfit = VirtualTryOnOutfit()
                        },
                        onInspectFit = {
                            if (!tryOnOutfit.isEmpty && onInspectOutfit != null) {
                                onInspectOutfit(tryOnOutfit)
                            } else {
                                val target = tryOnOutfit.equippedItems.firstOrNull() ?: storeItems.firstOrNull()
                                if (target != null) {
                                    onItemClick(target.id)
                                } else {
                                    scope.launch { snackbar.showSnackbar("Add or select a garment to inspect fit.") }
                                }
                            }
                        }
                    )
                }

                // Right: Categorized My Closet grid
                Column(
                    modifier = Modifier
                        .weight(0.54f)
                        .fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("My Closet", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "${storeItems.size} items",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(listOf("All") + Category.entries.filter { it != Category.UNKNOWN }.map { it.label }) { chip ->
                            AssistChip(
                                onClick = { selected = chip },
                                label = { Text(chip, fontSize = 11.sp) },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = if (selected == chip)
                                        MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surface
                                )
                            )
                        }
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("wardrobe_grid"),
                        contentPadding = PaddingValues(bottom = 84.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (visible.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Text(
                                    if (selected == "All") {
                                        "Nothing here yet — tap + to scan."
                                    } else {
                                        "No $selected items yet."
                                    },
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            }
                        }

                        if (selected == "All") {
                            val categoryOrder = listOf(
                                Category.TOPS,
                                Category.OUTERWEAR,
                                Category.BOTTOMS,
                                Category.DRESSES,
                                Category.SHOES,
                                Category.ACCESSORIES,
                                Category.UNKNOWN
                            )
                            categoryOrder.forEach { cat ->
                                val groupItems = visible.filter { it.category == cat }
                                if (groupItems.isNotEmpty()) {
                                    item(
                                        key = "section_${cat.name}",
                                        span = { GridItemSpan(maxLineSpan) }
                                    ) {
                                        Text(
                                            text = "${cat.label} (${groupItems.size})",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .testTag("wardrobe_section_${cat.name}")
                                        )
                                    }
                                    items(groupItems, key = { it.id }) { item ->
                                        WardrobeGridCard(
                                            item = item,
                                            wearing = isWearing(tryOnOutfit, item),
                                            onToggle = {
                                                userClearedTryOn = false
                                                tryOnOutfit = toggleItem(tryOnOutfit, item)
                                            },
                                            onInspect = { onItemClick(item.id) }
                                        )
                                    }
                                }
                            }
                        } else {
                            items(visible, key = { it.id }) { item ->
                                WardrobeGridCard(
                                    item = item,
                                    wearing = isWearing(tryOnOutfit, item),
                                    onToggle = {
                                        userClearedTryOn = false
                                        tryOnOutfit = toggleItem(tryOnOutfit, item)
                                    },
                                    onInspect = { onItemClick(item.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showGuestUploadPrompt) {
        AlertDialog(
            onDismissRequest = { showGuestUploadPrompt = false },
            title = { Text("Sign in to add garments") },
            text = {
                Text("Capsule Preview lets you explore outfit styling and try-ons right away. Sign in or create an account to digitize your own wardrobe.")
            },
            confirmButton = {
                Button(onClick = {
                    showGuestUploadPrompt = false
                    onSignInRequired()
                }) {
                    Text("Sign In")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showGuestUploadPrompt = false }) {
                        Text("Cancel")
                    }
                    TextButton(onClick = {
                        showGuestUploadPrompt = false
                        onCreateAccount()
                    }) {
                        Text("Create Account")
                    }
                }
            }
        )
    }

    if (showChoice) {
        AlertDialog(
            onDismissRequest = { showChoice = false },
            title = { Text("Scan an outfit or garment") },
            text = { Text("Camera or gallery — detects single items or full outfits.") },
            confirmButton = {
                TextButton(onClick = {
                    showChoice = false
                    cameraPermission.launch(android.Manifest.permission.CAMERA)
                }) {
                    Icon(Icons.Filled.PhotoCamera, contentDescription = null)
                    Spacer(Modifier.padding(4.dp))
                    Text("Camera")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showChoice = false
                    gallery.launch("image/*")
                }) {
                    Icon(Icons.Filled.PhotoLibrary, contentDescription = null)
                    Spacer(Modifier.padding(4.dp))
                    Text("Gallery")
                }
            }
        )
    }
    if (analyzing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Isolating garments...") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.padding(8.dp))
                    Text("Detecting wearable pieces and removing backgrounds.")
                }
            },
            confirmButton = {}
        )
    }
    if (rejectedReason != null) {
        AlertDialog(
            onDismissRequest = { rejectedReason = null },
            title = { Text("Not a Wearable Item") },
            text = {
                Text(
                    "It is not a dress or wearable item. Please retry with a clear photo of clothing, outerwear, or shoes.\n\nDetected: ${rejectedReason!!}"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    rejectedReason = null
                    showChoice = true
                }) { Text("Retake") }
            },
            dismissButton = {
                TextButton(onClick = { rejectedReason = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun StudioPreviewBanner(
    onSignIn: () -> Unit,
    onCreateAccount: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("studio_preview_banner"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                text = "Studio Preview",
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Sign in to digitize your own wardrobe & save try-ons.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onSignIn,
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Sign In", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onCreateAccount,
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Create Account", fontSize = 12.sp)
                }
            }
        }
    }
}

private fun String.toHomeColor(): Color {
    return try {
        val c = this.toColorInt()
        Color(c)
    } catch (e: Exception) {
        Color.Gray
    }
}

@Composable
private fun WardrobeGridCard(
    item: ClothingItem,
    wearing: Boolean,
    onToggle: () -> Unit,
    onInspect: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.4f
    val cardCanvas = if (isDark) Color(0xFF252522) else Color(0xFFF2F1EE)

    Column(
        modifier = Modifier
            .testTag("wardrobe_card_${item.id}")
            .clickable(onClick = onToggle)
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = cardCanvas),
            border = if (wearing) {
                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
        ) {
            Box(Modifier.fillMaxSize()) {
                StoreImage(item)
                if (wearing) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .testTag("wardrobe_wearing_badge_${item.id}")
                    ) {
                        Text(
                            text = "Wearing",
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(30.dp)
                ) {
                    IconButton(
                        onClick = onInspect,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("wardrobe_inspect_${item.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = "Inspect ${item.name}",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = item.name,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Text(
            "${item.category.label} • ${item.colour.label}",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun StoreImage(item: ClothingItem) {
    val context = LocalContext.current
    val cached = remember(item.id) { ImageCache.get(item.id) }
    if (cached != null) {
        Image(
            bitmap = cached.asImageBitmap(),
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize().padding(8.dp),
            contentScale = ContentScale.Fit
        )
        return
    }
    val resolvedUri = remember(item.imageUri) { BackendRepository.resolveMediaUrl(item.imageUri) }
    if (resolvedUri == null) {
        Image(
            painter = painterResource(item.fallbackRes),
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        return
    }
    if (resolvedUri.startsWith("http://") || resolvedUri.startsWith("https://")) {
        AsyncImage(
            model = resolvedUri,
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize().padding(8.dp),
            contentScale = ContentScale.Fit
        )
        return
    }
    var decoded by remember(resolvedUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(resolvedUri) {
        decoded = ImageDecoder.decodeNormalizedBitmap(context, resolvedUri.toUri(), maxDim = 512)
    }
    val bmp = decoded
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Filled.Checkroom,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(0.4f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Preview(showBackground = true, name = "Wardrobe - Light")
@Composable
fun WardrobePreviewLight() {
    LookbookTheme(darkTheme = false) { WardrobeScreen() }
}

@Preview(showBackground = true, name = "Wardrobe - Dark")
@Composable
fun WardrobePreviewDark() {
    LookbookTheme(darkTheme = true) { WardrobeScreen() }
}
