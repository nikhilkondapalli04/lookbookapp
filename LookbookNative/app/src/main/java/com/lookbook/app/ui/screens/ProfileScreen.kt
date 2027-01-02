package com.lookbook.app.ui.screens

import androidx.core.graphics.toColorInt
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.GoogleAuthClient
import com.lookbook.app.data.ImageDecoder
import com.lookbook.app.data.PROFILE_STYLE_OPTIONS
import com.lookbook.app.data.UserProfile
import com.lookbook.app.data.validateProfile
import com.lookbook.app.ui.theme.LookbookTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    onBack: () -> Unit = {},
    onGoToLogin: () -> Unit = {},
    onSignedOut: () -> Unit = {}
) {
    val profile by AuthSession.currentProfile.collectAsState()
    val savedFacePhoto by AuthSession.currentFacePhoto.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    ProfileScreenContent(
        profile = profile,
        facePhoto = savedFacePhoto,
        onBack = onBack,
        onGoToLogin = onGoToLogin,
        onCaptureFacePhoto = { email, bmp ->
            AuthSession.saveFacePhoto(email, bmp)
        },
        onSaveProfile = { updated, pendingBmp ->
            val localErr = AuthSession.updateProfile(updated)
            if (localErr != null) {
                Result.failure(IllegalArgumentException(localErr))
            } else {
                if (pendingBmp != null) {
                    AuthSession.saveFacePhoto(updated.email, pendingBmp)
                }
                val synced = AuthSession.syncCurrentProfileToBackend()
                Result.success(
                    if (synced != null) "Profile saved" else "Saved locally (offline)"
                )
            }
        },
        onSignOut = {
            AuthSession.signOut()
            scope.launch {
                GoogleAuthClient.signOut(context)
            }
            onSignedOut()
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfileScreenContent(
    profile: UserProfile?,
    facePhoto: Bitmap?,
    onBack: () -> Unit = {},
    onGoToLogin: () -> Unit = {},
    onCaptureFacePhoto: (String, Bitmap) -> Unit = { _, _ -> },
    onSaveProfile: suspend (UserProfile, Bitmap?) -> Result<String> = { _, _ -> Result.success("Profile saved") },
    onSignOut: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        // Explicit top header row with Back button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back"
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Profile",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleLarge
            )
        }

        if (profile == null) {
            Spacer(Modifier.height(48.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Please log in to view your profile",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Sign in to edit your measurements, style preferences, and face avatar.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = onGoToLogin,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(25.dp)
                    ) {
                        Text("Go to Login")
                    }
                }
            }
            return
        }

        var name by remember(profile.email) { mutableStateOf(profile.name) }
        var height by remember(profile.email) { mutableStateOf(profile.heightCm.toString()) }
        var weight by remember(profile.email) {
            mutableStateOf(
                if (profile.weightKg % 1f == 0f) profile.weightKg.toInt().toString()
                else profile.weightKg.toString()
            )
        }
        var selectedStyle by remember(profile.email) {
            mutableStateOf(
                profile.style.takeIf { it in PROFILE_STYLE_OPTIONS }
                    ?: PROFILE_STYLE_OPTIONS.first()
            )
        }
        var faceLabel by remember(profile.email) { mutableStateOf(profile.faceColorLabel) }
        var faceHex by remember(profile.email) { mutableStateOf(profile.faceColorHex) }
        var pendingFaceBmp by remember(profile.email) { mutableStateOf<Bitmap?>(null) }
        var saving by remember { mutableStateOf(false) }
        var errorMessage by remember { mutableStateOf<String?>(null) }
        var statusMessage by remember { mutableStateOf<String?>(null) }
        var cameraDenied by remember { mutableStateOf(false) }

        LaunchedEffect(profile) {
            name = profile.name
            height = profile.heightCm.toString()
            weight = if (profile.weightKg % 1f == 0f) profile.weightKg.toInt().toString()
            else profile.weightKg.toString()
            selectedStyle = profile.style.takeIf { it in PROFILE_STYLE_OPTIONS }
                ?: PROFILE_STYLE_OPTIONS.first()
            faceLabel = profile.faceColorLabel
            faceHex = profile.faceColorHex
        }

        fun applyFaceBitmap(bmp: Bitmap?) {
            if (bmp == null) return
            val normalized = ImageDecoder.normalizeBitmap(bmp, maxDim = 512)
            val (label, hex) = ImageTagger.estimateFaceColour(normalized)
            pendingFaceBmp = normalized
            faceLabel = label
            faceHex = hex
            errorMessage = null
            statusMessage = null
            onCaptureFacePhoto(profile.email, normalized)
        }

        val galleryLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.GetContent()
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val decoded = ImageDecoder.decodeNormalizedBitmap(context, uri, maxDim = 512)
                if (decoded != null) {
                    applyFaceBitmap(decoded)
                } else {
                    errorMessage = "Could not read that photo."
                }
            }
        }

        val cameraLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.TakePicturePreview()
        ) { bmp ->
            if (bmp != null) {
                cameraDenied = false
                applyFaceBitmap(bmp)
            }
        }

        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                cameraDenied = false
                cameraLauncher.launch(null)
            } else {
                cameraDenied = true
            }
        }

        val displayPhoto = pendingFaceBmp ?: facePhoto

        Spacer(Modifier.height(12.dp))

        // Account header summary
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (displayPhoto != null) {
                Image(
                    bitmap = displayPhoto.asImageBitmap(),
                    contentDescription = "Profile face photo",
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop
                )
            } else {
                val initials = profile.name
                    .trim()
                    .split(" ")
                    .filter { it.isNotBlank() }
                    .take(2)
                    .joinToString("") { it.first().uppercase() }
                    .ifBlank { "LB" }
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(
                            if (faceHex.isNotBlank()) faceHex.toProfileComposeColor()
                            else MaterialTheme.colorScheme.primaryContainer
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = initials,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = Color.White
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = profile.name.ifBlank { "Lookbook Member" },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Email",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = profile.email,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                errorMessage = null
                statusMessage = null
            },
            label = { Text("Full name") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = height,
                onValueChange = {
                    height = it.filter { c -> c.isDigit() }.take(3)
                    errorMessage = null
                    statusMessage = null
                },
                label = { Text("Height (cm)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                shape = RoundedCornerShape(12.dp)
            )
            OutlinedTextField(
                value = weight,
                onValueChange = {
                    weight = it.filter { c -> c.isDigit() || c == '.' }.take(5)
                    errorMessage = null
                    statusMessage = null
                },
                label = { Text("Weight (kg)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = RoundedCornerShape(12.dp)
            )
        }

        Spacer(Modifier.height(18.dp))

        Text("Style preference", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            PROFILE_STYLE_OPTIONS.forEach { option ->
                FilterChip(
                    selected = selectedStyle == option,
                    onClick = {
                        selectedStyle = option
                        statusMessage = null
                    },
                    label = { Text(option, fontSize = 12.sp) }
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Text("Face Colour & Avatar Photo", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(
                                if (faceHex.isNotBlank()) faceHex.toProfileComposeColor()
                                else MaterialTheme.colorScheme.outlineVariant
                            )
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = if (faceHex.isNotBlank()) {
                            "${faceLabel.ifBlank { "Detected" }} • $faceHex"
                        } else {
                            "No face colour scanned yet"
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { permissionLauncher.launch(android.Manifest.permission.CAMERA) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PhotoCamera,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Scan Face (Camera)", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { galleryLauncher.launch("image/*") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Upload Photo", fontSize = 12.sp)
                    }
                }
                if (cameraDenied) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Camera access denied — enable it in settings or upload a photo.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        if (errorMessage != null) {
            Text(
                text = errorMessage!!,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(8.dp))
        }

        if (statusMessage != null) {
            Text(
                text = statusMessage!!,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
        }

        Button(
            onClick = {
                val parsedHeight = height.toIntOrNull()
                val parsedWeight = weight.toFloatOrNull()
                val validationErr = validateProfile(
                    name = name,
                    heightCm = parsedHeight,
                    weightKg = parsedWeight,
                    faceHex = faceHex,
                    requireFaceHex = true
                )
                if (validationErr != null) {
                    errorMessage = validationErr
                    statusMessage = null
                    return@Button
                }
                if (!saving) {
                    saving = true
                    errorMessage = null
                    statusMessage = null
                    val updated = UserProfile(
                        name = name.trim(),
                        email = profile.email,
                        heightCm = parsedHeight!!,
                        weightKg = parsedWeight!!,
                        faceColorLabel = faceLabel,
                        faceColorHex = faceHex,
                        style = selectedStyle
                    )
                    scope.launch {
                        val result = onSaveProfile(updated, pendingFaceBmp)
                        result.fold(
                            onSuccess = { msg -> statusMessage = msg },
                            onFailure = { err -> errorMessage = err.message ?: "Could not save profile." }
                        )
                        saving = false
                    }
                }
            },
            enabled = !saving,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(26.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) {
            if (saving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text("Saving...")
            } else {
                Text("Save Profile")
            }
        }

        Spacer(Modifier.height(28.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        var allowAi by remember(profile.email) { mutableStateOf(AuthSession.aiAllowed()) }
        var confirmDelete by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf(false) }
        var deletionError by remember { mutableStateOf<String?>(null) }
        Text("Privacy", style = MaterialTheme.typography.titleMedium)
        Text("Standard photo analysis uses Lookbook servers. Optional AI sends garment photos to Gemini and style, wardrobe details, recent item IDs and notes to Gemini, OpenAI or Anthropic for suggestions. Leave off to use standard processing.")
        androidx.compose.material3.TextButton(onClick = {
            AuthSession.setAiAllowed(!allowAi)
            allowAi = AuthSession.aiAllowed()
        }) { Text(if (allowAi) "Turn off optional AI" else "Allow optional AI sharing") }
        PrivacyLink()
        androidx.compose.material3.TextButton(enabled = !deleting, onClick = { confirmDelete = true }) {
            Text(if (deleting) "Deleting…" else "Delete account", color = MaterialTheme.colorScheme.error)
        }
        deletionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (confirmDelete) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("Delete your Lookbook account?") },
                text = { Text("This permanently deletes your profile, cloud wardrobe, uploaded media, worn history and local items on this device. This cannot be undone.") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        confirmDelete = false
                        deleting = true
                        scope.launch {
                            deletionError = com.lookbook.app.data.BackendRepository.deleteAccount(profile.email)
                            deleting = false
                            if (deletionError == null) onSignOut()
                        }
                    }) { Text("Permanently delete") }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                }
            )
        }
        OutlinedButton(
            enabled = !deleting,
            onClick = onSignOut,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(25.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Logout,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text("Sign Out", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun String.toProfileComposeColor(): Color = try {
    Color(this.toColorInt())
} catch (_: Exception) {
    Color.Gray
}

@Preview(showBackground = true, name = "Profile - Signed In")
@Composable
fun ProfilePreviewSignedIn() {
    LookbookTheme(darkTheme = false) {
        ProfileScreenContent(
            profile = UserProfile(
                name = "Ava Lin",
                email = "ava@example.com",
                heightCm = 168,
                weightKg = 58f,
                faceColorLabel = "Light",
                faceColorHex = "#E1B99B",
                style = "Minimalist & Neutral"
            ),
            facePhoto = null
        )
    }
}

@Preview(showBackground = true, name = "Profile - Signed Out")
@Composable
fun ProfilePreviewSignedOut() {
    LookbookTheme(darkTheme = false) {
        ProfileScreenContent(
            profile = null,
            facePhoto = null
        )
    }
}
