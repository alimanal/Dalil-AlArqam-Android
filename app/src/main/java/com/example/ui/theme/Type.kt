package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font as LocalFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.R

/**
 * Bundled IBM Plex Arabic faces are used directly so text shaping and font metrics
 * remain identical offline and across Android/Google Fonts provider versions.
 */
val IbmPlexArabicLocalFallback = FontFamily(
    LocalFont(R.font.ibm_plex_sans_arabic, FontWeight.Normal),
    LocalFont(R.font.ibm_plex_sans_arabic_medium, FontWeight.Medium),
    LocalFont(R.font.ibm_plex_sans_arabic_semibold, FontWeight.SemiBold),
    LocalFont(R.font.ibm_plex_sans_arabic_bold, FontWeight.Bold),
)
val IbmPlexArabic = IbmPlexArabicLocalFallback

// Compatibility alias retained for existing call sites.
@Deprecated("Use IbmPlexArabic")
val IbmPlexArabicFontFamily = IbmPlexArabic

/** Monospaced technical text style for hashes, identifiers, and diagnostic values. */
val technicalStyle = TextStyle(
    fontFamily = FontFamily(LocalFont(R.font.jetbrains_mono_regular, FontWeight.Normal)),
    fontWeight = FontWeight.Normal,
    fontSize = 13.sp,
    lineHeight = 19.sp
)

/** Shared Arabic typography scale with extra vertical room for Arabic glyphs and marks. */
val DaleelTypography = Typography(
    displayLarge = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 44.sp, fontFeatureSettings = "tnum"),
    displayMedium = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Bold, fontSize = 31.sp, lineHeight = 42.sp, fontFeatureSettings = "tnum"),
    displaySmall = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 40.sp, fontFeatureSettings = "tnum"),
    headlineLarge = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 34.sp, fontFeatureSettings = "tnum"),
    headlineMedium = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 32.sp, fontFeatureSettings = "tnum"),
    headlineSmall = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 28.sp, fontFeatureSettings = "tnum"),
    titleLarge = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 28.sp, fontFeatureSettings = "tnum"),
    titleMedium = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 26.sp, fontFeatureSettings = "tnum"),
    titleSmall = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 24.sp, fontFeatureSettings = "tnum"),
    bodyLarge = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 27.sp, fontFeatureSettings = "tnum"),
    bodyMedium = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 25.sp, fontFeatureSettings = "tnum"),
    bodySmall = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 21.sp, fontFeatureSettings = "tnum"),
    labelLarge = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 24.sp, fontFeatureSettings = "tnum"),
    labelMedium = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 21.sp, fontFeatureSettings = "tnum"),
    labelSmall = TextStyle(fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 19.sp, fontFeatureSettings = "tnum")
)
