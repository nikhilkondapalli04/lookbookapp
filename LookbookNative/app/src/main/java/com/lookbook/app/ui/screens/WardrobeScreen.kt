package com.lookbook.app.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ImageCache
import com.lookbook.app.data.PendingUpload
import com.lookbook.app.data.WardrobeStore
import com.lookbook.app.ui.theme.LookbookTheme
import kotlinx.coroutines.launch

// PAGE: Home — the user's own shelf (per email). Scan a dress with the
// camera or pick from the gallery → on-device classify → review → grid.
@Composable
fun WardrobeScreen(
    onItemClick: (String) -> Unit = {},
    onReviewUpload: () -> Unit = {},
    requireAuth: Boolean = false,
    userName: String? = null,
    faceHex: String? = null,
    onSignInRequired: () -> Unit = {},
    onSignOut: () -> Unit = {}
) {
    var selected by remember { mutableStateOf("All") }
    var showChoice by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val storeItems by WardrobeStore.items.collectAsState()
    val sessionEmail by AuthSession.currentEmail.collectAsState()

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

    fun handleBitmap(bmp: Bitmap?) {
        if (bmp == null) return
        PendingUpload.bitmap = bmp
        PendingUpload.imageUri = null
        PendingUpload.tags = ImageTagger.analyze(bmp)
        onReviewUpload()
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bitmap = try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            } catch (e: Exception) { null }
            PendingUpload.imageUri = uri.toString()
            PendingUpload.bitmap = null
            PendingUpload.tags = ImageTagger.analyze(bitmap)
            onReviewUpload()
        }
    }
    val cameraShot =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
            handleBitmap(bmp)
        }
    val cameraPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                cameraDenied = false
                cameraShot.launch(null)
            } else {
                cameraDenied = true
                scope.launch { snackbar.showSnackbar("Camera blocked — use gallery instead.") }
            }
        }

    val visible = storeItems.filter {
        selected == "All" || it.category.label == selected
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showChoice = true },
                containerColor = MaterialTheme.colorScheme.primary,
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Scan a new dress")
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { scaffoldPadding ->
        Column(Modifier.fillMaxSize().padding(20.dp).padding(scaffoldPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Home", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (!userName.isNullOrBlank()) "Hi, $userName — your shelf, your rules."
                        else "${storeItems.size} digitized pieces — tap + to scan a new one.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!faceHex.isNullOrBlank()) {
                    Box(
                        modifier = Modifier.size(28.dp).clip(CircleShape)
                            .background(faceHex.toHomeColor()),
                    )
                    Spacer(Modifier.padding(4.dp))
                }
                if (sessionEmail != null) {
                    TextButton(onClick = onSignOut) { Text("Sign out", fontSize = 12.sp) }
                }
            }
            Spacer(Modifier.height(16.dp))

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("All") + Category.entries.filter { it != Category.UNKNOWN }.map { it.label }) { chip ->
                    AssistChip(
                        onClick = { selected = chip },
                        label = { Text(chip) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = if (selected == chip)
                                MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surface
                        )
                    )
                }
            }
            Spacer(Modifier.height(16.dp))

            if (visible.isEmpty()) {
                Text(
                    "Nothing here yet — tap + to scan your first dress with the camera.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                items(visible, key = { it.id }) { item ->
                    Column(Modifier.clickable { onItemClick(item.id) }) {
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth().aspectRatio(0.75f)
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                StoreImage(item)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(item.name, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 4.dp))
                        Text(
                            "${item.category.label} • ${item.colour.label}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }
        }
    }

    if (showChoice) {
        AlertDialog(
            onDismissRequest = { showChoice = false },
            title = { Text("Scan a dress") },
            text = { Text("Camera classifies it on-device; gallery works too.") },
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
    if (cameraDenied) {
        Text(
            "Camera access was denied — enable it in system settings to scan.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
    }
}

private fun String.toHomeColor(): Color {
    return try {
        val c = android.graphics.Color.parseColor(this)
        Color(c)
    } catch (e: Exception) {
        Color.Gray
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
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        return
    }
    if (item.imageUri == null) {
        Image(
            painter = painterResource(item.fallbackRes),
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        return
    }
    if (item.imageUri.startsWith("http")) {
        AsyncImage(
            model = item.imageUri,
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        return
    }
    val bitmap = remember(item.imageUri) {
        try {
            val uri = android.net.Uri.parse(item.imageUri)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                BitmapFactory.decodeStream(stream, null, opts)
            }
        } catch (e: Exception) { null }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
    } else {
        Icon(
            Icons.Filled.Checkroom, contentDescription = item.name,
            modifier = Modifier.fillMaxSize(0.4f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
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
