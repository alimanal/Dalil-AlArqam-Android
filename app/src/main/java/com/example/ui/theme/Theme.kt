package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

private val LightColorScheme = lightColorScheme(
    primary = DaleelV2PrimaryLight,
    onPrimary = DaleelV2OnPrimaryLight,
    primaryContainer = DaleelV2PrimaryContainerLight,
    onPrimaryContainer = DaleelV2OnPrimaryContainerLight,
    secondary = DaleelV2AccentLight,
    onSecondary = DaleelV2OnAccentLight,
    secondaryContainer = DaleelV2AccentContainerLight,
    onSecondaryContainer = DaleelV2OnAccentContainerLight,
    tertiary = DaleelV2TertiaryLight,
    onTertiary = DaleelV2OnTertiaryLight,
    tertiaryContainer = DaleelV2TertiaryContainerLight,
    onTertiaryContainer = DaleelV2OnTertiaryContainerLight,
    error = DaleelV2ErrorLight,
    onError = DaleelV2OnErrorLight,
    errorContainer = DaleelV2ErrorContainerLight,
    onErrorContainer = DaleelV2OnErrorContainerLight,
    background = DaleelV2BackgroundLight,
    onBackground = DaleelV2TextPrimaryLight,
    surface = DaleelV2SurfaceLight,
    surfaceContainerLowest = DaleelV2SurfaceContainerLowestLight,
    surfaceContainerLow = DaleelV2SurfaceContainerLowLight,
    surfaceContainer = DaleelV2SurfaceContainerLight,
    surfaceContainerHigh = DaleelV2SurfaceContainerHighLight,
    surfaceContainerHighest = DaleelV2SurfaceContainerHighestLight,
    onSurface = DaleelV2TextPrimaryLight,
    surfaceVariant = DaleelV2SurfaceVariantLight,
    onSurfaceVariant = DaleelV2TextSecondaryLight,
    outline = DaleelV2OutlineLight
)

private val DarkColorScheme = darkColorScheme(
    primary = DaleelV2PrimaryDark,
    onPrimary = DaleelV2OnPrimaryDark,
    primaryContainer = DaleelV2PrimaryContainerDark,
    onPrimaryContainer = DaleelV2OnPrimaryContainerDark,
    secondary = DaleelV2AccentDark,
    onSecondary = DaleelV2OnAccentDark,
    secondaryContainer = DaleelV2AccentContainerDark,
    onSecondaryContainer = DaleelV2OnAccentContainerDark,
    tertiary = DaleelV2TertiaryDark,
    onTertiary = DaleelV2OnTertiaryDark,
    tertiaryContainer = DaleelV2TertiaryContainerDark,
    onTertiaryContainer = DaleelV2OnTertiaryContainerDark,
    error = DaleelV2ErrorDark,
    onError = DaleelV2OnErrorDark,
    errorContainer = DaleelV2ErrorContainerDark,
    onErrorContainer = DaleelV2OnErrorContainerDark,
    background = DaleelV2BackgroundDark,
    onBackground = DaleelV2TextPrimaryDark,
    surface = DaleelV2SurfaceDark,
    surfaceContainerLowest = DaleelV2SurfaceContainerLowestDark,
    surfaceContainerLow = DaleelV2SurfaceContainerLowDark,
    surfaceContainer = DaleelV2SurfaceContainerDark,
    surfaceContainerHigh = DaleelV2SurfaceContainerHighDark,
    surfaceContainerHighest = DaleelV2SurfaceContainerHighestDark,
    onSurface = DaleelV2TextPrimaryDark,
    surfaceVariant = DaleelV2SurfaceVariantDark,
    onSurfaceVariant = DaleelV2TextSecondaryDark,
    outline = DaleelV2OutlineDark
)

val DaleelShapes = Shapes(
    extraSmall = RoundedCornerShape(DaleelCorners.extraSmall),
    small = RoundedCornerShape(DaleelCorners.small),
    medium = RoundedCornerShape(DaleelCorners.medium),
    large = RoundedCornerShape(DaleelCorners.large),
    extraLarge = RoundedCornerShape(DaleelCorners.extraLarge)
)

@Composable
fun DaleelTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val context = LocalContext.current
    val colorScheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (isDark) DarkColorScheme else LightColorScheme
    }

    // The app is Arabic-first: use native RTL layout direction throughout Compose.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = DaleelTypography,
            shapes = DaleelShapes,
            content = content
        )
    }
}
