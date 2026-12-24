@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.achooluv.nikonlink.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.achooluv.nikonlink.R

/** Nikon's signal yellow, used sparingly as the single accent. */
val NikonYellow = Color(0xFFFDE804)
val NikonYellowDim = Color(0xFF6D6402)

val Ink = Color(0xFF09090A)
val InkRaised = Color(0xFF131315)
val InkCard = Color(0xFF1A1A1E)
val InkLine = Color(0xFF2C2C33)
val Paper = Color(0xFFF5F2E9)
val PaperDim = Color(0xFFA09C91)
val Mint = Color(0xFF6FE0A8)
val Ember = Color(0xFFFF7A6B)

/**
 * 思源黑体 / Source Han Sans (Google's Noto Sans SC variable build, the same
 * typeface and glyph set). One variable file covers every weight so the APK does
 * not carry four separate 8 MB fonts.
 */
val SourceHanSans = FontFamily(
    Font(
        R.font.source_han_sans_sc,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
        R.font.source_han_sans_sc,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
        R.font.source_han_sans_sc,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600)),
    ),
    Font(
        R.font.source_han_sans_sc,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700)),
    ),
)

private val AppTypography: Typography = Typography().let { t ->
    Typography(
        displayLarge = t.displayLarge.copy(fontFamily = SourceHanSans),
        displayMedium = t.displayMedium.copy(fontFamily = SourceHanSans),
        displaySmall = t.displaySmall.copy(fontFamily = SourceHanSans),
        headlineLarge = t.headlineLarge.copy(fontFamily = SourceHanSans),
        headlineMedium = t.headlineMedium.copy(fontFamily = SourceHanSans),
        headlineSmall = t.headlineSmall.copy(fontFamily = SourceHanSans),
        titleLarge = t.titleLarge.copy(fontFamily = SourceHanSans),
        titleMedium = t.titleMedium.copy(fontFamily = SourceHanSans),
        titleSmall = t.titleSmall.copy(fontFamily = SourceHanSans),
        bodyLarge = t.bodyLarge.copy(fontFamily = SourceHanSans),
        bodyMedium = t.bodyMedium.copy(fontFamily = SourceHanSans),
        bodySmall = t.bodySmall.copy(fontFamily = SourceHanSans),
        labelLarge = t.labelLarge.copy(fontFamily = SourceHanSans),
        labelMedium = t.labelMedium.copy(fontFamily = SourceHanSans),
        labelSmall = t.labelSmall.copy(fontFamily = SourceHanSans),
    )
}

private val scheme = darkColorScheme(
    primary = NikonYellow,
    onPrimary = Color(0xFF161200),
    primaryContainer = Color(0xFF3D3300),
    onPrimaryContainer = NikonYellow,
    secondary = Paper,
    onSecondary = Ink,
    secondaryContainer = InkCard,
    onSecondaryContainer = Paper,
    tertiary = Mint,
    background = Ink,
    onBackground = Paper,
    surface = InkRaised,
    onSurface = Paper,
    surfaceVariant = InkCard,
    onSurfaceVariant = PaperDim,
    outline = InkLine,
    outlineVariant = InkLine,
    error = Ember,
    onError = Color(0xFF2B0B08),
)

data class NikonLinkColors(
    val card: Color = InkCard,
    val line: Color = InkLine,
    val dim: Color = PaperDim,
    val accent: Color = NikonYellow,
)

private val LocalColors = staticCompositionLocalOf { NikonLinkColors() }

object NikonLinkTheme {
    val colors: NikonLinkColors
        @Composable get() = LocalColors.current
}

@Composable
fun ProvideNikonLinkTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalColors provides NikonLinkColors(),
        androidx.compose.material3.LocalTextStyle provides TextStyle(
            fontFamily = SourceHanSans,
            color = Paper,
        ),
    ) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
    }
}
