package org.lsposed.lspatch.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Icewater Semantic Status Tokens
val StatusSuccess = Color(0xFF137333)
val StatusOnSuccess = Color(0xFFFFFFFF)
val StatusSuccessContainer = Color(0xFFD8F5E1)
val StatusOnSuccessContainer = Color(0xFF0B461E)

val StatusWarning = Color(0xFF9A5B00)
val StatusOnWarning = Color(0xFFFFFFFF)
val StatusWarningContainer = Color(0xFFFFE8C2)
val StatusOnWarningContainer = Color(0xFF5C3400)

val IcewaterLightColorScheme = lightColorScheme(
    primary = Color(0xFF00545A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF0B6E75),
    onPrimaryContainer = Color(0xFF9EEDF5),
    secondary = Color(0xFF476366),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC7E5E8),
    onSecondaryContainer = Color(0xFF4B676A),
    tertiary = Color(0xFF733D17),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF90542C),
    onTertiaryContainer = Color(0xFFFFD8C3),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    background = Color(0xFFF7FAFA),
    onBackground = Color(0xFF181C1D),
    surface = Color(0xFFF7FAFA),
    surfaceDim = Color(0xFFD7DBDB),
    surfaceBright = Color(0xFFF7FAFA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F4F4),
    surfaceContainer = Color(0xFFEBEEEE),
    surfaceContainerHigh = Color(0xFFE6E9E9),
    surfaceContainerHighest = Color(0xFFE0E3E3),
    onSurface = Color(0xFF181C1D),
    surfaceVariant = Color(0xFFDAE4E5),
    onSurfaceVariant = Color(0xFF3E494A),
    outline = Color(0xFF6F797A),
    outlineVariant = Color(0xFFBEC8C9),
    inverseSurface = Color(0xFF2D3131),
    inverseOnSurface = Color(0xFFEEF1F1),
    inversePrimary = Color(0xFF84D3DB),
)

val IcewaterDarkColorScheme = darkColorScheme(
    primary = Color(0xFF84D3DB),
    onPrimary = Color(0xFF00363A),
    primaryContainer = Color(0xFF0B6E75),
    onPrimaryContainer = Color(0xFF9EEDF5),
    secondary = Color(0xFFAECCCF),
    onSecondary = Color(0xFF183537),
    secondaryContainer = Color(0xFF2F4B4E),
    onSecondaryContainer = Color(0xFF9DBBBD),
    tertiary = Color(0xFFFFB68A),
    onTertiary = Color(0xFF522300),
    tertiaryContainer = Color(0xFF90542C),
    onTertiaryContainer = Color(0xFFFFD8C3),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF101414),
    onBackground = Color(0xFFE0E3E3),
    surface = Color(0xFF101414),
    surfaceDim = Color(0xFF101414),
    surfaceBright = Color(0xFF363A3A),
    surfaceContainerLowest = Color(0xFF0B0F0F),
    surfaceContainerLow = Color(0xFF181C1D),
    surfaceContainer = Color(0xFF1C2021),
    surfaceContainerHigh = Color(0xFF272B2B),
    surfaceContainerHighest = Color(0xFF313536),
    onSurface = Color(0xFFE0E3E3),
    surfaceVariant = Color(0xFF3E494A),
    onSurfaceVariant = Color(0xFFBEC8C9),
    outline = Color(0xFF889394),
    outlineVariant = Color(0xFF3E494A),
    inverseSurface = Color(0xFFE0E3E3),
    inverseOnSurface = Color(0xFF2D3131),
    inversePrimary = Color(0xFF006970),
)

/**
 * Collapses every background role to true black, for OLED panels.
 *
 * Applied on top of whichever dark scheme is in use — including a dynamic one — so the accent
 * colours the user's wallpaper produced survive.
 */
fun ColorScheme.toAmoled(): ColorScheme =
    copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0A0A0A),
        surfaceContainer = Color(0xFF101010),
        surfaceContainerHigh = Color(0xFF161616),
        surfaceContainerHighest = Color(0xFF1C1C1C),
    )
