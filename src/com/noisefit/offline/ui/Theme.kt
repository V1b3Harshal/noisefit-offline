package com.noisefit.offline.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noisefit.offline.R

// Design tokens ported from the CMF Watch Client (MIT): warm light surfaces, orange accent,
// concentric activity rings, 32dp cards. Names kept close to the source for easy diffing.
val CmfBackground = Color(0xFFF3F3F6)
val CmfSurfaceLowest = Color(0xFFFFFFFF)
val CmfSurfaceContainer = Color(0xFFEEEEF0)
val CmfSurfaceHigh = Color(0xFFE8E8EA)
val CmfOnSurface = Color(0xFF1A1C1E)
val CmfOnSurfaceVariant = Color(0xFF5B4039)
val CmfOutlineVariant = Color(0xFFE4BEB4)
val CmfCardBorder = Color(0x141A1C1E)

val CmfPrimary = Color(0xFFB02F00)
val CmfPrimaryContainer = Color(0xFFFF5722)
val CmfSecondary = Color(0xFF4C4ACA)
val CmfSecondaryContainer = Color(0xFF6664E4)
val CmfTertiary = Color(0xFF006B27)
val CmfTertiaryContainer = Color(0xFF008733)
val CmfError = Color(0xFFBA1A1A)
val CmfErrorContainer = Color(0xFFFFDAD6)

val RingOrange = CmfPrimaryContainer
val RingGreen = CmfTertiaryContainer
val RingPurple = CmfSecondaryContainer
val SleepPurple = CmfSecondary
val SleepPurpleBg = Color(0x1A4C4ACA)

val InterFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

val HeadlineFamily = FontFamily(
    Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold),
)

private val NoiseFitColors = lightColorScheme(
    primary = CmfPrimaryContainer,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBD1),
    onPrimaryContainer = Color(0xFF541200),
    secondary = CmfSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2DFFF),
    tertiary = CmfTertiary,
    onTertiary = Color.White,
    error = CmfError,
    background = CmfBackground,
    onBackground = CmfOnSurface,
    surface = CmfSurfaceLowest,
    onSurface = CmfOnSurface,
    surfaceVariant = CmfSurfaceContainer,
    onSurfaceVariant = CmfOnSurfaceVariant,
    outline = Color(0xFF907067),
    outlineVariant = CmfOutlineVariant,
)

private val NoiseFitTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = HeadlineFamily, fontWeight = FontWeight.Bold,
        fontSize = 48.sp, lineHeight = 52.sp, letterSpacing = (-1.4).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = HeadlineFamily, fontWeight = FontWeight.Bold,
        fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.8).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = HeadlineFamily, fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.22).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = HeadlineFamily, fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp, lineHeight = 24.sp, letterSpacing = (-0.09).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = HeadlineFamily, fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp, lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = InterFamily, fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp, lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = InterFamily, fontWeight = FontWeight.Normal,
        fontSize = 17.sp, lineHeight = 24.sp, letterSpacing = (-0.17).sp, color = CmfOnSurface,
    ),
    bodyMedium = TextStyle(
        fontFamily = InterFamily, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 21.sp, color = CmfOnSurfaceVariant,
    ),
    bodySmall = TextStyle(
        fontFamily = InterFamily, fontWeight = FontWeight.Normal,
        fontSize = 13.sp, lineHeight = 18.sp, color = CmfOnSurfaceVariant,
    ),
    labelLarge = TextStyle(
        fontFamily = InterFamily, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 16.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = InterFamily, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.4.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = InterFamily, fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.66.sp,
    ),
)

fun Modifier.cmfCard(radius: Dp = 32.dp, elevation: Dp = 10.dp): Modifier {
    val shape = RoundedCornerShape(radius)
    return this
        .shadow(
            elevation = elevation,
            shape = shape,
            ambientColor = Color(0x24000000),
            spotColor = Color(0x3D000000),
        )
        .clip(shape)
        .background(CmfSurfaceLowest)
        .border(0.75.dp, CmfCardBorder, shape)
}

@Composable
fun CmfCard(
    modifier: Modifier = Modifier,
    padding: Dp = 20.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.cmfCard().fillMaxWidth().padding(padding), content = content)
}

@Composable
fun NoiseFitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NoiseFitColors,
        typography = NoiseFitTypography,
        content = content,
    )
}
