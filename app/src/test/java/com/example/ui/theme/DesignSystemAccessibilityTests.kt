package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression checks for the visual foundation. These tests deliberately validate
 * semantic foreground/background pairs, not individual screen implementations.
 */
class DesignSystemAccessibilityTests {

    @Test
    fun semanticTextColorsMeetWcagAaContrast() {
        val pairs = listOf(
            "light primary" to (DaleelOnPrimaryLight to DaleelPrimaryLight),
            "light primary container" to (DaleelOnPrimaryContainerLight to DaleelPrimaryContainerLight),
            "light secondary" to (DaleelOnSecondaryLight to DaleelSecondaryLight),
            "light secondary container" to (DaleelOnSecondaryContainerLight to DaleelSecondaryContainerLight),
            "light tertiary" to (DaleelOnTertiaryLight to DaleelTertiaryLight),
            "light tertiary container" to (DaleelOnTertiaryContainerLight to DaleelTertiaryContainerLight),
            "light error" to (DaleelOnErrorLight to DaleelErrorLight),
            "light error container" to (DaleelOnErrorContainerLight to DaleelErrorContainerLight),
            "light background" to (DaleelOnBackgroundLight to DaleelBackgroundLight),
            "light surface" to (DaleelOnSurfaceLight to DaleelSurfaceLight),
            "light surface variant" to (DaleelOnSurfaceVariantLight to DaleelSurfaceVariantLight),
            "dark primary" to (DaleelOnPrimaryDark to DaleelPrimaryDark),
            "dark primary container" to (DaleelOnPrimaryContainerDark to DaleelPrimaryContainerDark),
            "dark secondary" to (DaleelOnSecondaryDark to DaleelSecondaryDark),
            "dark secondary container" to (DaleelOnSecondaryContainerDark to DaleelSecondaryContainerDark),
            "dark tertiary" to (DaleelOnTertiaryDark to DaleelTertiaryDark),
            "dark tertiary container" to (DaleelOnTertiaryContainerDark to DaleelTertiaryContainerDark),
            "dark error" to (DaleelOnErrorDark to DaleelErrorDark),
            "dark error container" to (DaleelOnErrorContainerDark to DaleelErrorContainerDark),
            "dark background" to (DaleelOnBackgroundDark to DaleelBackgroundDark),
            "dark surface" to (DaleelOnSurfaceDark to DaleelSurfaceDark),
            "dark surface variant" to (DaleelOnSurfaceVariantDark to DaleelSurfaceVariantDark),
            // Active Design System v2 palette actually installed by DaleelTheme.
            "active light primary" to (DaleelV2OnPrimaryLight to DaleelV2PrimaryLight),
            "active light primary container" to (DaleelV2OnPrimaryContainerLight to DaleelV2PrimaryContainerLight),
            "active light gold" to (DaleelV2OnAccentLight to DaleelV2AccentLight),
            "active light gold container" to (DaleelV2OnAccentContainerLight to DaleelV2AccentContainerLight),
            "active light tertiary" to (DaleelV2OnTertiaryLight to DaleelV2TertiaryLight),
            "active light tertiary container" to (DaleelV2OnTertiaryContainerLight to DaleelV2TertiaryContainerLight),
            "active light background" to (DaleelV2TextPrimaryLight to DaleelV2BackgroundLight),
            "active light surface" to (DaleelV2TextPrimaryLight to DaleelV2SurfaceLight),
            "active light surface variant" to (DaleelV2TextSecondaryLight to DaleelV2SurfaceVariantLight),
            "active dark primary" to (DaleelV2OnPrimaryDark to DaleelV2PrimaryDark),
            "active dark primary container" to (DaleelV2OnPrimaryContainerDark to DaleelV2PrimaryContainerDark),
            "active dark gold" to (DaleelV2OnAccentDark to DaleelV2AccentDark),
            "active dark gold container" to (DaleelV2OnAccentContainerDark to DaleelV2AccentContainerDark),
            "active dark tertiary" to (DaleelV2OnTertiaryDark to DaleelV2TertiaryDark),
            "active dark tertiary container" to (DaleelV2OnTertiaryContainerDark to DaleelV2TertiaryContainerDark),
            "active dark background" to (DaleelV2TextPrimaryDark to DaleelV2BackgroundDark),
            "active dark surface" to (DaleelV2TextPrimaryDark to DaleelV2SurfaceDark),
            "active dark surface variant" to (DaleelV2TextSecondaryDark to DaleelV2SurfaceVariantDark),
            "success" to (DaleelOnSuccess to DaleelSuccess),
            "success container" to (DaleelOnSuccessContainer to DaleelSuccessContainer),
            "warning" to (DaleelOnWarning to DaleelWarning),
            "warning container" to (DaleelOnWarningContainer to DaleelWarningContainer),
            "info" to (Color.White to DaleelInfo)
        )

        pairs.forEach { (name, colors) ->
            val ratio = contrastRatio(colors.first, colors.second)
            assertTrue("$name contrast was $ratio:1; WCAG AA requires 4.5:1", ratio >= 4.5)
        }
    }

    @Test
    fun activeBrandPaletteMatchesApprovedTealGoldIdentity() {
        assertTrue(DaleelV2PrimaryLight == Color(0xFF0E6B5E))
        assertTrue(DaleelV2AccentLight == Color(0xFFC9A227))
        assertTrue(DaleelV2BackgroundLight == Color(0xFFF5F7FA))
        assertTrue(DaleelV2SurfaceLight == Color.White)
        assertTrue(DaleelCorners.large.value == 16f)
    }

    @Test
    fun surfaceContainerLevelsMatchLightAndDarkBrandFoundations() {
        assertTrue(DaleelV2BackgroundDark == Color(0xFF0B141D))
        assertTrue(DaleelV2SurfaceContainerLowestLight == Color(0xFFFFFFFF))
        assertTrue(DaleelV2SurfaceContainerLowLight == Color(0xFFFAFBFD))
        assertTrue(DaleelV2SurfaceContainerLight == Color(0xFFF5F7FA))
        assertTrue(DaleelV2SurfaceContainerHighLight == Color(0xFFEEF2F6))
        assertTrue(DaleelV2SurfaceContainerHighestLight == Color(0xFFE5EBF1))
        assertTrue(DaleelV2SurfaceContainerLowestDark == Color(0xFF0B141D))
        assertTrue(DaleelV2SurfaceContainerLowDark == Color(0xFF101C27))
        assertTrue(DaleelV2SurfaceContainerDark == Color(0xFF15232F))
        assertTrue(DaleelV2SurfaceContainerHighDark == Color(0xFF1C2D3A))
        assertTrue(DaleelV2SurfaceContainerHighestDark == Color(0xFF253744))
    }

    @Test
    fun typographyUsesTheFourExplicitIBMFontWeights() {
        assertTrue(DaleelTypography.displayLarge.fontFamily == IbmPlexArabic)
        assertTrue(DaleelTypography.displayLarge.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold)
        assertTrue(DaleelTypography.titleMedium.fontWeight == androidx.compose.ui.text.font.FontWeight.Medium)
        assertTrue(DaleelTypography.headlineSmall.fontWeight == androidx.compose.ui.text.font.FontWeight.SemiBold)
        assertTrue(DaleelTypography.bodyMedium.fontWeight == androidx.compose.ui.text.font.FontWeight.Normal)
    }

    @Test
    fun interactiveTargetsAndMotionStayWithinFoundationScale() {
        assertTrue("Minimum touch target must be at least 48dp", DaleelControlSize.minimumTouchTarget.value >= 48f)
        assertTrue("Standard button height must be at least 48dp", DaleelControlSize.button.value >= 48f)
        assertTrue("Standard feedback should not be abrupt", DaleelMotion.immediateFeedbackMillis >= 100)
        assertTrue("Navigation motion should remain short", DaleelMotion.navigationMillis <= 300)
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val first = relativeLuminance(foreground)
        val second = relativeLuminance(background)
        val lighter = maxOf(first, second)
        val darker = minOf(first, second)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val value = channel.toDouble()
            return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }
}
