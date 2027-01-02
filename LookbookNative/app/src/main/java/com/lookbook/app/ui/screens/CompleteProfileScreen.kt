package com.lookbook.app.ui.screens

import androidx.core.graphics.toColorInt
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lookbook.app.ai.ImageTagger
import com.lookbook.app.data.AuthSession
import com.lookbook.app.data.ImageDecoder
import com.lookbook.app.data.PROFILE_STYLE_OPTIONS
import com.lookbook.app.data.UserProfile
import com.lookbook.app.data.validateProfile
import com.lookbook.app.ui.theme.LookbookTheme

// PAGE: Complete Profile — shown after Google sign-in or email sign-up.
// Collects full name, height, weight, style preference, and face colour scan.
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompleteProfileScreen(
    email: String = "",
    initialName: String = "",
    onSaveProfile: suspend (UserProfile) -> String? = { null }
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var height by remember { mutableStateOf("") }
    var weight by remember { mutableStateOf("") }
    var selectedStyle by remember { mutableStateOf(PROFILE_STYLE_OPTIONS.first()) }
    var faceLabel by remember { mutableStateOf("") }
    var faceHex by remember { mutableStateOf("") }
    var faceBmp by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun applyFace(bmp: Bitmap?) {
        if (bmp == null) return
        val normalized = ImageDecoder.normalizeBitmap(bmp, maxDim = 512)
        val (label, hex) = ImageTagger.estimateFaceColour(normalized)
        faceBmp = normalized
        faceLabel = label
        faceHex = hex
        error = null
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val decoded = ImageDecoder.decodeNormalizedBitmap(context, uri, maxDim = 512)
            if (decoded != null) {
                applyFace(decoded)
            } else {
                error = "Could not read that photo."
            }
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) applyFace(bmp)
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) camera.launch(null) else cameraDenied = true
        }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(24.dp))
        Text(
            "LOOKBOOK",
            fontSize = 26.sp,
            letterSpacing = 4.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text("Complete Your Profile", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            if (email.isNotBlank()) "Signed in as $email" else "Tell us about you to personalize your outfits.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(20.dp))

        OutlinedTextField(
            value = name,
            onValueChange = { name = it; error = null },
            label = { Text("Full name") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Spacer(Modifier.height(10.dp))
        Row {
            OutlinedTextField(
                value = height,
                onValueChange = { height = it.filter { c -> c.isDigit() }.take(3); error = null },
                label = { Text("Height (cm)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.padding(6.dp))
            OutlinedTextField(
                value = weight,
                onValueChange = { weight = it.filter { c -> c.isDigit() || c == '.' }.take(5); error = null },
                label = { Text("Weight (kg)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )
        }
        Spacer(Modifier.height(16.dp))

        Column(Modifier.fillMaxWidth()) {
            Text("Style preference", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PROFILE_STYLE_OPTIONS.forEach { option ->
                    FilterChip(
                        selected = selectedStyle == option,
                        onClick = { selectedStyle = option },
                        label = { Text(option, fontSize = 12.sp) }
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Face colour scan", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    "Face the light, keep a neutral expression.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                if (faceBmp != null) {
                    Image(
                        bitmap = faceBmp!!.asImageBitmap(),
                        contentDescription = "Face scan",
                        modifier = Modifier.size(120.dp).clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(faceHex.toComposeColor())
                        )
                        Spacer(Modifier.padding(4.dp))
                        Text("$faceLabel • $faceHex", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(120.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "No scan yet",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row {
                    Button(
                        onClick = { permission.launch(android.Manifest.permission.CAMERA) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Scan face") }
                    Spacer(Modifier.padding(6.dp))
                    OutlinedButton(
                        onClick = { gallery.launch("image/*") },
                        modifier = Modifier.weight(1f)
                    ) { Text("Upload photo") }
                }
                if (cameraDenied) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Camera blocked — allow it in system settings, or upload a photo instead.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        if (error != null) {
            Text(error!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
        }

        Button(
            onClick = {
                val h = height.toIntOrNull()
                val w = weight.toFloatOrNull()
                val validationError = validateProfile(
                    name = name,
                    heightCm = h,
                    weightKg = w,
                    faceHex = faceHex,
                    requireFaceHex = true
                )
                if (validationError != null) {
                    error = validationError
                    return@Button
                }
                if (!saving) {
                    saving = true
                    error = null
                    val profile = UserProfile(
                        name = name.trim(),
                        email = email,
                        heightCm = h!!,
                        weightKg = w!!,
                        faceColorLabel = faceLabel,
                        faceColorHex = faceHex,
                        style = selectedStyle
                    )
                    scope.launch {
                        val photo = faceBmp
                        if (photo != null && email.isNotBlank()) {
                            AuthSession.saveFacePhoto(email, photo)
                        }
                        val saveErr = onSaveProfile(profile)
                        error = saveErr
                        saving = false
                    }
                }
            },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(27.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) { Text(if (saving) "Saving profile..." else "Save Profile & Go Home") }
        Spacer(Modifier.height(24.dp))
    }
}

private fun String.toComposeColor(): Color {
    return try {
        Color(this.toColorInt())
    } catch (e: Exception) {
        Color.Gray
    }
}

@Preview(showBackground = true, name = "CompleteProfile - Light")
@Composable
fun CompleteProfilePreviewLight() {
    LookbookTheme(darkTheme = false) {
        CompleteProfileScreen(email = "nikhil@example.com", initialName = "Nikhil")
    }
}
