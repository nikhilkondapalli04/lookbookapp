package com.lookbook.app.ui.components

import androidx.core.graphics.toColorInt
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.VirtualTryOnOutfit

private val DefaultSkinHex = "#D8B49A"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VirtualTryOnAvatar(
    outfit: VirtualTryOnOutfit,
    faceBitmap: Bitmap?,
    faceColorHex: String?,
    userName: String?,
    heightCm: Int?,
    weightKg: Float?,
    onClear: () -> Unit,
    onInspectFit: () -> Unit,
    modifier: Modifier = Modifier,
    wardrobe: List<ClothingItem> = emptyList(),
    onSwapSlot: ((Category, ClothingItem?) -> Unit)? = null,
    onCycleSlot: ((Category) -> Unit)? = null,
    compactMode: Boolean = false
) {
    val skinColor = parseSkinColor(faceColorHex)
    var useFlatLay by remember { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("virtual_tryon_avatar"),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(if (compactMode) 10.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (useFlatLay) "Outfit Board" else "Virtual Try-On",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = if (compactMode) 13.sp else 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { useFlatLay = !useFlatLay }
                        .testTag("tryon_mode_toggle")
                ) {
                    Text(
                        text = if (useFlatLay) "Avatar" else "Flat-Lay",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (useFlatLay) {
                FlatLayOutfitBoard(
                    outfit = outfit,
                    wardrobe = wardrobe,
                    boardHeight = if (compactMode) 300.dp else 250.dp,
                    interactive = onSwapSlot != null || onCycleSlot != null,
                    onSwapItem = onSwapSlot,
                    onCycleSlot = onCycleSlot
                )
            } else {
                HumanBodyTryOnCanvas(
                    outfit = outfit,
                    faceBitmap = faceBitmap,
                    skinColor = skinColor,
                    userName = userName,
                    heightCm = heightCm,
                    weightKg = weightKg,
                    boardHeight = if (compactMode) 320.dp else 280.dp,
                    onCycleSlot = onCycleSlot
                )
            }

            Text(
                text = outfit.summaryText(),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("tryon_active_summary")
            )

            if (!compactMode) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (outfit.dress != null) {
                        EquippedSlotPill(slotLabel = "Dress", item = outfit.dress)
                    } else {
                        EquippedSlotPill(slotLabel = "Top", item = outfit.top)
                        EquippedSlotPill(slotLabel = "Bottom", item = outfit.bottom)
                    }
                    EquippedSlotPill(slotLabel = "Outer", item = outfit.outerwear)
                    EquippedSlotPill(slotLabel = "Shoes", item = outfit.shoes)
                    if (outfit.accessory != null || wardrobe.any { it.category == Category.ACCESSORIES }) {
                        EquippedSlotPill(slotLabel = "Acc", item = outfit.accessory)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onClear,
                    enabled = !outfit.isEmpty,
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .testTag("tryon_clear_button"),
                    shape = RoundedCornerShape(17.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Clear,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text("Clear", fontSize = 11.sp, maxLines = 1)
                }

                Button(
                    onClick = onInspectFit,
                    modifier = Modifier
                        .weight(1.2f)
                        .height(34.dp)
                        .testTag("tryon_inspect_button"),
                    shape = RoundedCornerShape(17.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Checkroom,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text("Inspect", fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun HumanBodyTryOnCanvas(
    outfit: VirtualTryOnOutfit,
    faceBitmap: Bitmap?,
    skinColor: Color,
    userName: String?,
    heightCm: Int?,
    weightKg: Float?,
    boardHeight: Dp,
    onCycleSlot: ((Category) -> Unit)?
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.35f
    val backdropTop = if (isDark) Color(0xFF2B2A26) else Color(0xFFF8F5F0)
    val backdropBottom = if (isDark) Color(0xFF1E1E1B) else Color(0xFFEBE4DA)
    val skinHighlight = skinColor.copy(
        red = (skinColor.red * 1.07f).coerceIn(0f, 1f),
        green = (skinColor.green * 1.07f).coerceIn(0f, 1f),
        blue = (skinColor.blue * 1.07f).coerceIn(0f, 1f)
    )
    val skinShade = skinColor.copy(
        red = (skinColor.red * 0.84f).coerceIn(0f, 1f),
        green = (skinColor.green * 0.82f).coerceIn(0f, 1f),
        blue = (skinColor.blue * 0.80f).coerceIn(0f, 1f)
    )
    val hairColor = if (isDark) Color(0xFF1A1715) else Color(0xFF2C221E)

    val widthScale = remember(heightCm, weightKg) {
        val h = (heightCm ?: 170).coerceIn(140, 205) / 170f
        val w = (weightKg ?: 64f).coerceIn(40f, 130f) / 64f
        (w / (h * h)).coerceIn(0.86f, 1.16f)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(boardHeight)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.verticalGradient(listOf(backdropTop, backdropBottom)))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
            .testTag("human_body_avatar")
    ) {
        val boxW = maxWidth
        val boxH = maxHeight

        // 1. Realistic anatomical studio silhouette + basic tank top & shorts
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val h = size.height
            val w = size.width
            val s = widthScale

            val skinBrush = Brush.horizontalGradient(
                colors = listOf(skinShade, skinHighlight, skinColor, skinShade),
                startX = cx - w * 0.24f * s,
                endX = cx + w * 0.24f * s
            )

            // Soft studio floor shadow
            drawOval(
                color = Color.Black.copy(alpha = if (isDark) 0.30f else 0.12f),
                topLeft = Offset(cx - w * 0.17f * s, h * 0.905f),
                size = Size(w * 0.34f * s, h * 0.04f)
            )

            // Hair crown behind head
            drawOval(
                color = hairColor,
                topLeft = Offset(cx - w * 0.098f, h * 0.022f),
                size = Size(w * 0.196f, h * 0.148f)
            )

            // Tapered neck + chin shadow
            val neckPath = Path().apply {
                moveTo(cx - w * 0.036f, h * 0.142f)
                lineTo(cx + w * 0.036f, h * 0.142f)
                cubicTo(
                    cx + w * 0.040f, h * 0.180f,
                    cx + w * 0.055f, h * 0.192f,
                    cx + w * 0.085f * s, h * 0.205f
                )
                lineTo(cx - w * 0.085f * s, h * 0.205f)
                cubicTo(
                    cx - w * 0.055f, h * 0.192f,
                    cx - w * 0.040f, h * 0.180f,
                    cx - w * 0.036f, h * 0.142f
                )
                close()
            }
            drawPath(neckPath, brush = skinBrush)

            // Sculpted arms (shoulder -> elbow -> forearm -> hand)
            fun armPath(side: Float): Path {
                val shX = cx + side * w * 0.140f * s
                val shY = h * 0.212f
                val elOuterX = cx + side * w * 0.182f * s
                val elInnerX = cx + side * w * 0.134f * s
                val elY = h * 0.355f
                val wrOuterX = cx + side * w * 0.202f * s
                val wrInnerX = cx + side * w * 0.166f * s
                val wrY = h * 0.492f
                val handTipX = cx + side * w * 0.196f * s
                val handTipY = h * 0.548f
                return Path().apply {
                    moveTo(cx + side * w * 0.095f * s, h * 0.205f)
                    cubicTo(shX, shY, elOuterX, elY * 0.85f, elOuterX, elY)
                    cubicTo(elOuterX, elY + h * 0.05f, wrOuterX, wrY - h * 0.04f, wrOuterX, wrY)
                    cubicTo(wrOuterX + side * w * 0.008f, wrY + h * 0.03f, handTipX + side * w * 0.006f, handTipY, handTipX, handTipY)
                    cubicTo(wrInnerX - side * w * 0.005f, handTipY - h * 0.01f, wrInnerX, wrY + h * 0.015f, wrInnerX, wrY)
                    cubicTo(wrInnerX, wrY - h * 0.05f, elInnerX, elY + h * 0.04f, elInnerX, elY)
                    cubicTo(elInnerX, elY - h * 0.05f, cx + side * w * 0.105f * s, h * 0.26f, cx + side * w * 0.095f * s, h * 0.245f)
                    close()
                }
            }
            drawPath(armPath(-1f), brush = skinBrush)
            drawPath(armPath(1f), brush = skinBrush)

            // Sculpted legs (hip -> thigh -> knee -> calf -> ankle -> foot)
            fun legPath(side: Float): Path {
                val hipOuterX = cx + side * w * 0.132f * s
                val hipInnerX = cx + side * w * 0.012f
                val hipY = h * 0.475f
                val kneeOuterX = cx + side * w * 0.102f * s
                val kneeInnerX = cx + side * w * 0.022f
                val kneeY = h * 0.675f
                val calfOuterX = cx + side * w * 0.105f * s
                val calfInnerX = cx + side * w * 0.026f
                val calfY = h * 0.745f
                val ankleOuterX = cx + side * w * 0.082f * s
                val ankleInnerX = cx + side * w * 0.034f
                val ankleY = h * 0.880f
                val footY = h * 0.922f
                return Path().apply {
                    moveTo(hipInnerX, hipY)
                    lineTo(hipOuterX, hipY)
                    cubicTo(hipOuterX + side * w * 0.006f, h * 0.56f, kneeOuterX + side * w * 0.006f, h * 0.62f, kneeOuterX, kneeY)
                    cubicTo(calfOuterX + side * w * 0.005f, h * 0.71f, calfOuterX, calfY, calfOuterX, calfY)
                    cubicTo(calfOuterX, h * 0.81f, ankleOuterX, h * 0.85f, ankleOuterX, ankleY)
                    cubicTo(ankleOuterX + side * w * 0.012f, footY, cx + side * w * 0.055f * s, footY + h * 0.005f, cx + side * w * 0.038f, footY)
                    lineTo(ankleInnerX, ankleY)
                    cubicTo(calfInnerX, h * 0.82f, calfInnerX, calfY, calfInnerX, calfY)
                    cubicTo(kneeInnerX, h * 0.70f, kneeInnerX, kneeY, kneeInnerX, kneeY)
                    cubicTo(hipInnerX + side * w * 0.005f, h * 0.58f, hipInnerX, h * 0.52f, hipInnerX, hipY)
                    close()
                }
            }
            drawPath(legPath(-1f), brush = skinBrush)
            drawPath(legPath(1f), brush = skinBrush)

            // Sculpted torso & hips
            val torsoPath = Path().apply {
                moveTo(cx - w * 0.135f * s, h * 0.205f)
                cubicTo(cx - w * 0.05f, h * 0.195f, cx + w * 0.05f, h * 0.195f, cx + w * 0.135f * s, h * 0.205f)
                cubicTo(cx + w * 0.125f * s, h * 0.27f, cx + w * 0.098f * s, h * 0.35f, cx + w * 0.095f * s, h * 0.395f)
                cubicTo(cx + w * 0.125f * s, h * 0.435f, cx + w * 0.135f * s, h * 0.465f, cx + w * 0.132f * s, h * 0.488f)
                lineTo(cx - w * 0.132f * s, h * 0.488f)
                cubicTo(cx - w * 0.135f * s, h * 0.465f, cx - w * 0.125f * s, h * 0.435f, cx - w * 0.095f * s, h * 0.395f)
                cubicTo(cx - w * 0.098f * s, h * 0.35f, cx - w * 0.125f * s, h * 0.27f, cx - w * 0.135f * s, h * 0.205f)
                close()
            }
            drawPath(torsoPath, brush = skinBrush)

            // Basic studio tank top & shorts underneath
            val tankPath = Path().apply {
                moveTo(cx - w * 0.088f * s, h * 0.204f)
                lineTo(cx - w * 0.052f * s, h * 0.204f)
                cubicTo(cx - w * 0.025f, h * 0.245f, cx + w * 0.025f, h * 0.245f, cx + w * 0.052f * s, h * 0.204f)
                lineTo(cx + w * 0.088f * s, h * 0.204f)
                cubicTo(cx + w * 0.095f * s, h * 0.28f, cx + w * 0.094f * s, h * 0.36f, cx + w * 0.098f * s, h * 0.408f)
                lineTo(cx - w * 0.098f * s, h * 0.408f)
                cubicTo(cx - w * 0.094f * s, h * 0.36f, cx - w * 0.095f * s, h * 0.28f, cx - w * 0.088f * s, h * 0.204f)
                close()
            }
            drawPath(tankPath, color = Color(0xFFF2EFE9))
            drawPath(tankPath, color = Color.Black.copy(alpha = 0.09f), style = Stroke(width = 1.4f))

            val shortsPath = Path().apply {
                moveTo(cx - w * 0.098f * s, h * 0.408f)
                lineTo(cx + w * 0.098f * s, h * 0.408f)
                cubicTo(cx + w * 0.128f * s, h * 0.445f, cx + w * 0.135f * s, h * 0.485f, cx + w * 0.132f * s, h * 0.545f)
                lineTo(cx + w * 0.015f, h * 0.545f)
                lineTo(cx, h * 0.495f)
                lineTo(cx - w * 0.015f, h * 0.545f)
                lineTo(cx - w * 0.132f * s, h * 0.545f)
                cubicTo(cx - w * 0.135f * s, h * 0.485f, cx - w * 0.128f * s, h * 0.445f, cx - w * 0.098f * s, h * 0.408f)
                close()
            }
            drawPath(shortsPath, color = Color(0xFFDCD6CB))
            drawPath(shortsPath, color = Color.Black.copy(alpha = 0.09f), style = Stroke(width = 1.4f))
        }

        // 2. User's captured profile face blended naturally at the head
        val headW = boxW * 0.175f
        val headH = boxH * 0.126f
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = boxH * 0.030f)
                .size(width = headW, height = headH)
                .clip(CircleShape)
                .background(skinColor)
                .border(1.dp, skinShade.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (faceBitmap != null) {
                Image(
                    bitmap = faceBitmap.asImageBitmap(),
                    contentDescription = "Your profile face",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                val initials = userName.orEmpty()
                    .trim()
                    .split(" ")
                    .filter { it.isNotBlank() }
                    .take(2)
                    .joinToString("") { it.first().uppercase() }
                Text(
                    text = initials.ifEmpty { "YOU" },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2B2118)
                )
            }
        }

        // 3. Layered real garment cutout photos on top of the body
        if (outfit.dress != null) {
            BodyGarmentCutoutLayer(
                item = outfit.dress,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = boxH * 0.198f)
                    .size(width = boxW * 0.44f * widthScale, height = boxH * 0.50f),
                onClick = onCycleSlot?.let { cb -> { cb(Category.DRESSES) } }
            )
        } else {
            outfit.bottom?.let { bottom ->
                BodyGarmentCutoutLayer(
                    item = bottom,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = boxH * 0.405f)
                        .size(width = boxW * 0.42f * widthScale, height = boxH * 0.47f),
                    onClick = onCycleSlot?.let { cb -> { cb(Category.BOTTOMS) } }
                )
            }
            outfit.top?.let { top ->
                BodyGarmentCutoutLayer(
                    item = top,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = boxH * 0.198f)
                        .size(width = boxW * 0.42f * widthScale, height = boxH * 0.25f),
                    onClick = onCycleSlot?.let { cb -> { cb(Category.TOPS) } }
                )
            }
        }

        outfit.outerwear?.let { outer ->
            BodyGarmentCutoutLayer(
                item = outer,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = boxH * 0.192f)
                    .size(width = boxW * 0.48f * widthScale, height = boxH * 0.29f),
                onClick = onCycleSlot?.let { cb -> { cb(Category.OUTERWEAR) } }
            )
        }

        outfit.shoes?.let { shoes ->
            BodyGarmentCutoutLayer(
                item = shoes,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = boxH * 0.840f)
                    .size(width = boxW * 0.30f, height = boxH * 0.115f),
                onClick = onCycleSlot?.let { cb -> { cb(Category.SHOES) } }
            )
        }

        outfit.accessory?.let { acc ->
            BodyGarmentCutoutLayer(
                item = acc,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-8).dp, y = boxH * 0.38f)
                    .size(width = boxW * 0.22f, height = boxH * 0.14f),
                onClick = onCycleSlot?.let { cb -> { cb(Category.ACCESSORIES) } }
            )
        }
    }
}

@Composable
private fun BodyGarmentCutoutLayer(
    item: ClothingItem,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Box(
        modifier = modifier
            .then(
                if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        FlatLayGarmentImage(
            item = item,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun EquippedSlotPill(
    slotLabel: String,
    item: ClothingItem?
) {
    val active = item != null
    val containerColor = if (active) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
    }
    val borderColor = if (active) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (item != null) item.colour.toGarmentDisplayColor()
                        else MaterialTheme.colorScheme.outlineVariant
                    )
                    .border(0.5.dp, Color.Black.copy(alpha = 0.25f), CircleShape)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = if (item != null) "$slotLabel: ${item.name}" else "$slotLabel: —",
                fontSize = 10.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun parseSkinColor(faceColorHex: String?): Color {
    val candidate = faceColorHex?.takeIf { it.isNotBlank() } ?: DefaultSkinHex
    return try {
        Color(candidate.toColorInt())
    } catch (_: Exception) {
        Color(0xFFD8B49A)
    }
}

internal fun ColourFamily.toGarmentDisplayColor(): Color = when (this) {
    ColourFamily.WHITE -> Color(0xFFF5F4EF)
    ColourFamily.BLACK -> Color(0xFF232427)
    ColourFamily.BEIGE -> Color(0xFFD8C6A8)
    ColourFamily.GREY -> Color(0xFF8B9096)
    ColourFamily.NAVY -> Color(0xFF24344D)
    ColourFamily.GREEN -> Color(0xFF56744C)
    ColourFamily.BLUE -> Color(0xFF4C7BB3)
    ColourFamily.BROWN -> Color(0xFF7B543C)
    ColourFamily.RED -> Color(0xFFB33B40)
    ColourFamily.PINK -> Color(0xFFD88BA0)
    ColourFamily.YELLOW -> Color(0xFFDAB44B)
    ColourFamily.MULTI -> Color(0xFF8B6FA8)
    ColourFamily.UNKNOWN -> Color(0xFFB0ACA6)
}
