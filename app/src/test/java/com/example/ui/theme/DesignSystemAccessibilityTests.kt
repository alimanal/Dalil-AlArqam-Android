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
