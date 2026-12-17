package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font as LocalFont
import androidx.compose.ui.text.googlefonts.Font as GoogleFontResource
import androidx.compose.ui.text.googlefonts.GoogleFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.R

// Retained legacy family for staged migration; do not remove.
val CairoFontFamily = FontFamily(
    LocalFont(R.font.cairo, FontWeight.Normal)
)

// Each downloadable face is paired with a same-weight bundled static fallback.
private val IbmPlexSansArabicGoogleFont = GoogleFont("IBM Plex Sans Arabic", bestEffort = false)
private val DaleelGoogleFontProvider = GoogleFont.Provider(
    providerAuthority = "com.google.android.gms.fonts",
    providerPackage = "com.google.android.gms",
    certificates = R.array.com_google_android_gms_fonts_certs
)

val IbmPlexArabicLocalFallback = FontFamily(
    LocalFont(R.font.ibm_plex_sans_arabic, FontWeight.Normal),
    LocalFont(R.font.ibm_plex_sans_arabic_medium, FontWeight.Medium),
    LocalFont(R.font.ibm_plex_sans_arabic_semibold, FontWeight.SemiBold),
    LocalFont(R.font.ibm_plex_sans_arabic_bold, FontWeight.Bold),
)

val IbmPlexArabic = FontFamily(
    GoogleFontResource(IbmPlexSansArabicGoogleFont, DaleelGoogleFontProvider, FontWeight.Normal),
    LocalFont(R.font.ibm_plex_sans_arabic, FontWeight.Normal),
    GoogleFontResource(IbmPlexSansArabicGoogleFont, DaleelGoogleFontProvider, FontWeight.Medium),
    LocalFont(R.font.ibm_plex_sans_arabic_medium, FontWeight.Medium),
    GoogleFontResource(IbmPlexSansArabicGoogleFont, DaleelGoogleFontProvider, FontWeight.SemiBold),
    LocalFont(R.font.ibm_plex_sans_arabic_semibold, FontWeight.SemiBold),
    GoogleFontResource(IbmPlexSansArabicGoogleFont, DaleelGoogleFontProvider, FontWeight.Bold),
    LocalFont(R.font.ibm_plex_sans_arabic_bold, FontWeight.Bold),
)

// JetBrains Mono — technical values such as SHA and IDs.
val JetBrainsMono = FontFamily(
    LocalFont(R.font.jetbrains_mono_regular, FontWeight.Normal),
)

// Compatibility alias retained for existing call sites.
@Deprecated("Use IbmPlexArabic")
val IbmPlexArabicFontFamily = IbmPlexArabic

/** Monospaced technical text style for hashes, identifiers, and diagnostic values. */
val technicalStyle = TextStyle(
    fontFamily = JetBrainsMono,
    fontWeight = FontWeight.Normal,
    fontSize = 13.sp,
    lineHeight = 18.sp
)

/** Shared Arabic typography scale for the application. */
val DaleelTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Bold,
        fontSize = 32.sp, lineHeight = 40.sp, fontFeatureSettings = "tnum"
    ),
    displayMedium = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Bold,
        fontSize = 31.sp, lineHeight = 39.sp, fontFeatureSettings = "tnum"
    ),
    displaySmall = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Bold,
        fontSize = 30.sp, lineHeight = 38.sp, fontFeatureSettings = "tnum"
    ),
    headlineLarge = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp, lineHeight = 32.sp, fontFeatureSettings = "tnum"
    ),
    headlineMedium = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp, lineHeight = 30.sp, fontFeatureSettings = "tnum"
    ),
    headlineSmall = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp, lineHeight = 26.sp, fontFeatureSettings = "tnum"
    ),
    titleLarge = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp, lineHeight = 26.sp, fontFeatureSettings = "tnum"
    ),
    titleMedium = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium,
        fontSize = 16.sp, lineHeight = 24.sp, fontFeatureSettings = "tnum"
    ),
    titleSmall = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 22.sp, fontFeatureSettings = "tnum"
    ),
    bodyLarge = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 25.sp, fontFeatureSettings = "tnum"
    ),
    bodyMedium = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 22.sp, fontFeatureSettings = "tnum"
    ),
    bodySmall = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 18.sp, fontFeatureSettings = "tnum"
    ),
    labelLarge = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum"
    ),
    labelMedium = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 18.sp, fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = IbmPlexArabic, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum"
    )
)
