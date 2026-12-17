package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression checks for the active royal sapphire / gold design foundation. */
class DesignSystemAccessibilityTests {

    @Test
    fun activeLightAndDarkSemanticTextPairsMeetWcagAaContrast() {
        val pairs = listOf(
            "light primary" to (DaleelV2OnPrimaryLight to DaleelV2PrimaryLight),
            "light primary container" to (DaleelV2OnPrimaryContainerLight to DaleelV2PrimaryContainerLight),
            "light gold" to (DaleelV2OnAccentLight to DaleelV2AccentLight),
            "light gold container" to (DaleelV2OnAccentContainerLight to DaleelV2AccentContainerLight),
            "light tertiary" to (DaleelV2OnTertiaryLight to DaleelV2TertiaryLight),
            "light tertiary container" to (DaleelV2OnTertiaryContainerLight to DaleelV2TertiaryContainerLight),
            "light error" to (DaleelV2OnErrorLight to DaleelV2ErrorLight),
            "light error container" to (DaleelV2OnErrorContainerLight to DaleelV2ErrorContainerLight),
            "light background" to (DaleelV2TextPrimaryLight to DaleelV2BackgroundLight),
            "light surface" to (DaleelV2TextPrimaryLight to DaleelV2SurfaceLight),
            "light surface variant" to (DaleelV2TextSecondaryLight to DaleelV2SurfaceVariantLight),
            "dark primary" to (DaleelV2OnPrimaryDark to DaleelV2PrimaryDark),
            "dark primary container" to (DaleelV2OnPrimaryContainerDark to DaleelV2PrimaryContainerDark),
            "dark gold" to (DaleelV2OnAccentDark to DaleelV2AccentDark),
            "dark gold container" to (DaleelV2OnAccentContainerDark to DaleelV2AccentContainerDark),
            "dark tertiary" to (DaleelV2OnTertiaryDark to DaleelV2TertiaryDark),
            "dark tertiary container" to (DaleelV2OnTertiaryContainerDark to DaleelV2TertiaryContainerDark),
            "dark error" to (DaleelV2OnErrorDark to DaleelV2ErrorDark),
            "dark error container" to (DaleelV2OnErrorContainerDark to DaleelV2ErrorContainerDark),
            "dark background" to (DaleelV2TextPrimaryDark to DaleelV2BackgroundDark),
            "dark surface" to (DaleelV2TextPrimaryDark to DaleelV2SurfaceDark),
            "dark surface variant" to (DaleelV2TextSecondaryDark to DaleelV2SurfaceVariantDark),
            "light success" to (DaleelV2OnSuccessLight to DaleelV2SuccessLight),
            "light warning" to (DaleelV2OnWarningLight to DaleelV2WarningLight),
            "dark success" to (DaleelV2OnSuccessDark to DaleelV2SuccessDark),
            "dark warning" to (DaleelV2OnWarningDark to DaleelV2WarningDark)
        )

        pairs.forEach { (name, colors) ->
            val ratio = contrastRatio(colors.first, colors.second)
            assertTrue("$name contrast was $ratio:1; WCAG AA requires 4.5:1", ratio >= 4.5)
        }
    }

    @Test
    fun royalSapphireAndGoldPaletteMatchesApprovedLightAndDarkIdentity() {
        assertEquals(Color(0xFF0D47A1), DaleelV2PrimaryLight)
        assertEquals(Color(0xFFC59B27), DaleelV2AccentLight)
        assertEquals(Color(0xFFF5F7FA), DaleelV2BackgroundLight)
        assertEquals(Color.White, DaleelV2SurfaceLight)
        assertEquals(Color(0xFF0B141D), DaleelV2BackgroundDark)
        assertEquals(Color(0xFF4DA3FF), DaleelV2PrimaryDark)
        assertEquals(Color(0xFFE5C158), DaleelV2AccentDark)
        assertEquals(Color(0xFF13202E), DaleelV2SurfaceDark)
        assertEquals(Color(0xFF243649), DaleelV2SurfaceElevatedDark)
        assertEquals(16f, DaleelCorners.large.value)
    }

    @Test
    fun surfaceContainerLevelsMatchTheRoyalPalette() {
        assertEquals(Color(0xFFFFFFFF), DaleelV2SurfaceContainerLowestLight)
        assertEquals(Color(0xFFFAFBFD), DaleelV2SurfaceContainerLowLight)
        assertEquals(Color(0xFFF5F7FA), DaleelV2SurfaceContainerLight)
        assertEquals(Color(0xFFEEF2F8), DaleelV2SurfaceContainerHighLight)
        assertEquals(Color(0xFFE4EAF2), DaleelV2SurfaceContainerHighestLight)
        assertEquals(Color(0xFF0B141D), DaleelV2SurfaceContainerLowestDark)
        assertEquals(Color(0xFF101B28), DaleelV2SurfaceContainerLowDark)
        assertEquals(Color(0xFF13202E), DaleelV2SurfaceContainerDark)
        assertEquals(Color(0xFF243649), DaleelV2SurfaceContainerHighDark)
        assertEquals(Color(0xFF2C4054), DaleelV2SurfaceContainerHighestDark)
    }

    @Test
    fun typographyUsesTheFourExplicitIbmPlexArabicWeights() {
        assertTrue(DaleelTypography.displayLarge.fontFamily == IbmPlexArabic)
        assertEquals(FontWeight.Bold, DaleelTypography.displayLarge.fontWeight)
        assertEquals(FontWeight.Medium, DaleelTypography.titleMedium.fontWeight)
        assertEquals(FontWeight.SemiBold, DaleelTypography.headlineSmall.fontWeight)
        assertEquals(FontWeight.Normal, DaleelTypography.bodyMedium.fontWeight)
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
