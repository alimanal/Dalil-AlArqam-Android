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
    primary = DaleelPrimaryLight,
    onPrimary = DaleelOnPrimaryLight,
    primaryContainer = DaleelPrimaryContainerLight,
    onPrimaryContainer = DaleelOnPrimaryContainerLight,
    secondary = DaleelSecondaryLight,
    onSecondary = DaleelOnSecondaryLight,
    secondaryContainer = DaleelSecondaryContainerLight,
    onSecondaryContainer = DaleelOnSecondaryContainerLight,
    tertiary = DaleelTertiaryLight,
    onTertiary = DaleelOnTertiaryLight,
    tertiaryContainer = DaleelTertiaryContainerLight,
    onTertiaryContainer = DaleelOnTertiaryContainerLight,
    error = DaleelErrorLight,
    onError = DaleelOnErrorLight,
    errorContainer = DaleelErrorContainerLight,
    onErrorContainer = DaleelOnErrorContainerLight,
    background = DaleelBackgroundLight,
    onBackground = DaleelOnBackgroundLight,
    surface = DaleelSurfaceLight,
    onSurface = DaleelOnSurfaceLight,
    surfaceVariant = DaleelSurfaceVariantLight,
    onSurfaceVariant = DaleelOnSurfaceVariantLight,
    outline = DaleelOutlineLight
)

private val DarkColorScheme = darkColorScheme(
    primary = DaleelPrimaryDark,
    onPrimary = DaleelOnPrimaryDark,
    primaryContainer = DaleelPrimaryContainerDark,
    onPrimaryContainer = DaleelOnPrimaryContainerDark,
    secondary = DaleelSecondaryDark,
    onSecondary = DaleelOnSecondaryDark,
    secondaryContainer = DaleelSecondaryContainerDark,
    onSecondaryContainer = DaleelOnSecondaryContainerDark,
    tertiary = DaleelTertiaryDark,
    onTertiary = DaleelOnTertiaryDark,
    tertiaryContainer = DaleelTertiaryContainerDark,
    onTertiaryContainer = DaleelOnTertiaryContainerDark,
    error = DaleelErrorDark,
    onError = DaleelOnErrorDark,
    errorContainer = DaleelErrorContainerDark,
    onErrorContainer = DaleelOnErrorContainerDark,
    background = DaleelBackgroundDark,
    onBackground = DaleelOnBackgroundDark,
    surface = DaleelSurfaceDark,
    onSurface = DaleelOnSurfaceDark,
    surfaceVariant = DaleelSurfaceVariantDark,
    onSurfaceVariant = DaleelOnSurfaceVariantDark,
    outline = DaleelOutlineDark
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

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> DarkColorScheme
        else -> LightColorScheme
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
