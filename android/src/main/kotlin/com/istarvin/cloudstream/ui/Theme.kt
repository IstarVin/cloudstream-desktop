package com.istarvin.cloudstream.ui

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.istarvin.cloudstream.R

/** The web UI's palette (`web/src/app.css`). */
object Palette {
    val bg = Color(0xFF0D0D0D)
    val surface = Color(0xFF1A1A1A)
    val surface2 = Color(0xFF222222)
    val surface3 = Color(0xFF303030)
    val text = Color(0xFFF5F7F8)
    val muted = Color(0xFF969CA3)
    val accent = Color(0xFFF5F5F5)
    val accentInk = Color(0xFF111111)
    val accentSoft = accent.copy(alpha = 0.15f)
    /** The logo's orange, for the logo alone. */
    val brand = Color(0xFFFF8A4C)
    val line = Color(0x1AFFFFFF)
    val good = Color(0xFF66BB6A)

    /** What needs attention but hasn't failed. The accent is white, so it can't say this by itself. */
    val warning = Color(0xFFFFC857)
    val danger = Color(0xFFE36A8A)

    /** Text and icons over artwork: the image behind them is unknown, so they never take the theme's text role. */
    val onImage = Color.White
    val scrim = Color.Black.copy(alpha = 0.55f)
    /** The tint of the floating navigation, over what it blurs, and what is not selected on it. */
    val glass = Color(0xFF1C1C1E)
    val onGlass = Color(0xFFC3C8CD)
}

private val colors = darkColorScheme(
    primary = Palette.accent,
    onPrimary = Palette.accentInk,
    primaryContainer = Palette.accentSoft,
    onPrimaryContainer = Palette.accent,
    secondary = Palette.accent,
    onSecondary = Palette.accentInk,
    secondaryContainer = Palette.accentSoft,
    onSecondaryContainer = Palette.accent,
    background = Palette.bg,
    onBackground = Palette.text,
    surface = Palette.bg,
    onSurface = Palette.text,
    surfaceVariant = Palette.surface2,
    onSurfaceVariant = Palette.muted,
    surfaceContainerLowest = Palette.bg,
    surfaceContainerLow = Palette.surface,
    surfaceContainer = Palette.surface,
    surfaceContainerHigh = Palette.surface2,
    surfaceContainerHighest = Palette.surface3,
    outline = Color(0x33FFFFFF),
    outlineVariant = Palette.line,
    error = Palette.danger,
    onError = Palette.accentInk,
    errorContainer = Color(0xFF462028),
    onErrorContainer = Color(0xFFFFDADD),
    surfaceTint = Palette.accent,
    // Snackbars: a raised surface, as the web UI's toasts.
    inverseSurface = Palette.surface3,
    inverseOnSurface = Palette.text,
    inversePrimary = Palette.accent,
)

/** One variable file, so every weight in between is available too. Scripts it lacks fall back to the system's fonts. */
@OptIn(ExperimentalTextApi::class)
private val Inter = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(R.font.inter, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    },
)

private val base = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = Inter),
        displayMedium = displayMedium.copy(fontFamily = Inter),
        displaySmall = displaySmall.copy(fontFamily = Inter),
        headlineLarge = headlineLarge.copy(fontFamily = Inter),
        headlineMedium = headlineMedium.copy(fontFamily = Inter),
        headlineSmall = headlineSmall.copy(fontFamily = Inter),
        titleLarge = titleLarge.copy(fontFamily = Inter),
        titleMedium = titleMedium.copy(fontFamily = Inter),
        titleSmall = titleSmall.copy(fontFamily = Inter),
        bodyLarge = bodyLarge.copy(fontFamily = Inter),
        bodyMedium = bodyMedium.copy(fontFamily = Inter),
        bodySmall = bodySmall.copy(fontFamily = Inter),
        labelLarge = labelLarge.copy(fontFamily = Inter),
        labelMedium = labelMedium.copy(fontFamily = Inter),
        labelSmall = labelSmall.copy(fontFamily = Inter),
    )
}

// A product scale on one family: large tight page headings over small quiet ones, and nothing under 12sp, so metadata
// under posters and episodes stays readable at the system font size.
private val type = base.copy(
    headlineLarge = base.headlineLarge.copy(fontSize = 38.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp),
    headlineMedium = base.headlineMedium.copy(fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp),
    headlineSmall = base.headlineSmall.copy(fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
    titleLarge = base.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleMedium = base.titleMedium.copy(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleSmall = base.titleSmall.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    bodyLarge = base.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodySmall = base.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
    labelLarge = base.labelLarge.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    labelMedium = base.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    labelSmall = base.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
)

// Read from across a room: the sizes its layout was made for, whatever phones use.
private val tvType = type.copy(
    headlineLarge = type.headlineLarge.copy(fontSize = 36.sp, letterSpacing = (-0.9).sp),
    headlineMedium = type.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
    headlineSmall = type.headlineSmall.copy(lineHeight = 28.sp),
    titleLarge = type.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleMedium = type.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp),
    titleSmall = type.titleSmall.copy(fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = type.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
    bodyMedium = type.bodyMedium.copy(fontSize = 16.sp, lineHeight = 22.sp),
    bodySmall = type.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = type.labelLarge.copy(lineHeight = 20.sp),
    labelMedium = type.labelMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
    labelSmall = type.labelSmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Buttons, text fields, and what is picked in a bar: rounder than artwork, which is `medium`. `small` is for thumbnails. */
val Shapes.control: CornerBasedShape get() = large

/** Tabular figures for numbers that change in place (times, counts, priorities). */
val TabularNumbers = TextStyle(fontFeatureSettings = "tnum")

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val television = isTelevision()
    CompositionLocalProvider(LocalTv provides television, LocalCatalogLayout provides CatalogLayout(television = television)) {
        MaterialTheme(colorScheme = colors, typography = if (LocalTv.current) tvType else type, shapes = shapes, content = content)
    }
}
