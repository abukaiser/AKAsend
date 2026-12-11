package com.akasend.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.akasend.app.transfer.ThemeMode

val Navy = Color(0xFF0B1B3A)
val NavyDeep = Color(0xFF061026)
val ElectricBlue = Color(0xFF2F7BFF)

private val Light = lightColorScheme(
    primary = Color(0xFF1A5FE0), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FF), onPrimaryContainer = Navy,
    secondary = Color(0xFF2B3F6B), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE3F3), onSecondaryContainer = Navy,
    tertiary = Color(0xFF00897B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCDEFEA), onTertiaryContainer = Color(0xFF00332D),
    background = Color(0xFFF5F7FC), onBackground = Navy,
    surface = Color(0xFFF5F7FC), onSurface = Navy,
    surfaceVariant = Color(0xFFE3E8F4), onSurfaceVariant = Color(0xFF3D4A66),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFBFCFF),
    surfaceContainer = Color(0xFFEEF2FA), surfaceContainerHigh = Color(0xFFE8EDF8), surfaceContainerHighest = Color(0xFFE2E8F5),
    outline = Color(0xFF6E7A96), outlineVariant = Color(0xFFC3CBDD),
    error = Color(0xFFBA1A1A), onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF6EA3FF), onPrimary = Color(0xFF00225C),
    primaryContainer = Color(0xFF1C47A8), onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFFBCC7E6), onSecondary = Color(0xFF1A2B52),
    secondaryContainer = Color(0xFF26386A), onSecondaryContainer = Color(0xFFDDE3F3),
    tertiary = Color(0xFF6FD8C9), onTertiary = Color(0xFF003731),
    tertiaryContainer = Color(0xFF005047), onTertiaryContainer = Color(0xFFCDEFEA),
    background = NavyDeep, onBackground = Color(0xFFE6ECFA),
    surface = NavyDeep, onSurface = Color(0xFFE6ECFA),
    surfaceVariant = Color(0xFF1A2B52), onSurfaceVariant = Color(0xFFB8C3DE),
    surfaceContainerLowest = Color(0xFF040B1C), surfaceContainerLow = Color(0xFF0A1730),
    surfaceContainer = Navy, surfaceContainerHigh = Color(0xFF13254B), surfaceContainerHighest = Color(0xFF1A2E58),
    outline = Color(0xFF8792AE), outlineVariant = Color(0xFF34436A),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
)

private val Type = Typography().let {
    it.copy(
        headlineLarge = it.headlineLarge.copy(fontWeight = FontWeight.Bold),
        headlineMedium = it.headlineMedium.copy(fontWeight = FontWeight.Bold),
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    )
}

@Composable
fun AkasendTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Type, content = content)
}
