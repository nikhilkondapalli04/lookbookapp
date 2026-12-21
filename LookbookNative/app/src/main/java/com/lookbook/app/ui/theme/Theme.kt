package com.lookbook.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.lookbook.app.R

// Brand fonts — mirrors Google Fonts in app.html (Inter body, Playfair Display headings)
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold)
)

val PlayfairDisplay = FontFamily(
    Font(R.font.playfairdisplay_regular, FontWeight.Normal),
    Font(R.font.playfairdisplay_medium, FontWeight.Medium),
    Font(R.font.playfairdisplay_semibold, FontWeight.SemiBold)
)

private val LookbookTypography = Typography(
    displayLarge = Typography().displayLarge.copy(fontFamily = PlayfairDisplay),
    displayMedium = Typography().displayMedium.copy(fontFamily = PlayfairDisplay),
    headlineLarge = Typography().headlineLarge.copy(fontFamily = PlayfairDisplay),
    headlineMedium = Typography().headlineMedium.copy(fontFamily = PlayfairDisplay),
    titleLarge = Typography().titleLarge.copy(fontFamily = PlayfairDisplay, fontWeight = FontWeight.SemiBold),
    bodyLarge = Typography().bodyLarge.copy(fontFamily = Inter),
    bodyMedium = Typography().bodyMedium.copy(fontFamily = Inter),
    labelLarge = Typography().labelLarge.copy(fontFamily = Inter, fontWeight = FontWeight.Medium)
)

// Brand palette — mirrors app.html Tailwind config
val Primary = Color(0xFF486730)
val PrimaryContainer = Color(0xFF87A96B)
val OnPrimaryContainer = Color(0xFF213D0B)
val SurfaceLight = Color(0xFFFAF9F6)
val SurfaceDark = Color(0xFF181816)
val CardCream = Color(0xFFF5F5DC)
val CardDark = Color(0xFF22221F)

private val LightColors = lightColorScheme(
    primary = Primary,
    onPrimary = Color.White,
    primaryContainer = PrimaryContainer,
    onPrimaryContainer = OnPrimaryContainer,
    background = SurfaceLight,
    surface = SurfaceLight,
    surfaceVariant = Color(0xFFE5E2E1),
    onSurface = Color(0xFF1C1B1B),
    onSurfaceVariant = Color(0xFF43483D)
)

private val DarkColors = darkColorScheme(
    primary = PrimaryContainer,
    onPrimary = OnPrimaryContainer,
    primaryContainer = Primary,
    onPrimaryContainer = Color.White,
    background = SurfaceDark,
    surface = SurfaceDark,
    surfaceVariant = CardDark,
    onSurface = Color(0xFFE6E4DF),
    onSurfaceVariant = Color(0xFFC4C8BB)
)

@Composable
fun LookbookTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = LookbookTypography,
        content = content
    )
}
