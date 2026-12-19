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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val LipiDarkColorScheme = darkColorScheme(
    primary = ElectricTeal,
    onPrimary = MidnightBg,
    primaryContainer = Color(0xFF113946),
    onPrimaryContainer = Color(0xFF99F6E4),
    secondary = AmberGold,
    onSecondary = MidnightBg,
    secondaryContainer = Color(0xFF3F2A0C),
    onSecondaryContainer = AmberGoldSoft,
    tertiary = NeuralIndigo,
    onTertiary = MidnightBg,
    background = MidnightBg,
    onBackground = InkWhite,
    surface = MidnightSurface,
    onSurface = InkWhite,
    surfaceVariant = MidnightSurfaceVariant,
    onSurfaceVariant = SlateMuted,
    outline = Color(0xFF283A5E),
    error = CrimsonAlert,
    onError = Color.White
)

private val LipiLightColorScheme = lightColorScheme(
    primary = DeepTeal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCCFBF1),
    onPrimaryContainer = Color(0xFF042F2E),
    secondary = DeepAmber,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFEF3C7),
    onSecondaryContainer = Color(0xFF451A03),
    tertiary = DeepIndigo,
    onTertiary = Color.White,
    background = PaperBg,
    onBackground = InkDark,
    surface = PaperSurface,
    onSurface = InkDark,
    surfaceVariant = PaperSurfaceVariant,
    onSurfaceVariant = SlateDarkMuted,
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626),
    onError = Color.White
)

val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun LipiAITheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> LipiDarkColorScheme
        else -> LipiLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}
