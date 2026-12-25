package com.example.ime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import com.example.core.platform.AiThemeGeneratorEngine
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.WallpaperPreset
import com.example.data.local.KeyboardPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

data class KeyboardPalette(
    val boardBg: Color,
    val keyBg: Color,
    val specialKeyBg: Color,
    val accent: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val boardGradientEnd: Color = boardBg,
    val borderColor: Color = accent.copy(alpha = 0.28f),
    val useGradient: Boolean = false
) {
    val onAccent: Color
        get() {
            val l = accent.luminance() + 0.05f
            val darkInk = Color(0xFF071318)
            val whiteInk = Color(0xFFFFFFFF)
            val darkContrast = l / (darkInk.luminance() + 0.05f)
            val whiteContrast = (whiteInk.luminance() + 0.05f) / l
            return if (darkContrast >= whiteContrast) darkInk else whiteInk
        }
}

fun paletteForTheme(id: KeyboardThemeId): KeyboardPalette = when (id) {
    KeyboardThemeId.MIDNIGHT_NEURAL -> KeyboardPalette(
        boardBg = Color(0xFF091124),
        boardGradientEnd = Color(0xFF0E1D3B),
        keyBg = Color(0xFF16223F),
        specialKeyBg = Color(0xFF1F2F54),
        accent = Color(0xFF2DD4BF),
        textPrimary = Color(0xFFF1F5F9),
        textMuted = Color(0xFF94A3B8)
    )
    KeyboardThemeId.EMERALD_BANGLA -> KeyboardPalette(
        boardBg = Color(0xFF062019),
        boardGradientEnd = Color(0xFF0A3328),
        keyBg = Color(0xFF0E352B),
        specialKeyBg = Color(0xFF144B3C),
        accent = Color(0xFFF59E0B),
        textPrimary = Color(0xFFECFDF5),
        textMuted = Color(0xFF6EE7B7)
    )
    KeyboardThemeId.WARM_PAPER_LIGHT -> KeyboardPalette(
        boardBg = Color(0xFFE2E8F0),
        boardGradientEnd = Color(0xFFCBD5E1),
        keyBg = Color(0xFFFFFFFF),
        specialKeyBg = Color(0xFFCBD5E1),
        accent = Color(0xFF0F766E),
        textPrimary = Color(0xFF0F172A),
        textMuted = Color(0xFF475569)
    )
    KeyboardThemeId.AMBER_TERMINAL -> KeyboardPalette(
        boardBg = Color(0xFF141008),
        boardGradientEnd = Color(0xFF241C0E),
        keyBg = Color(0xFF241C0E),
        specialKeyBg = Color(0xFF332612),
        accent = Color(0xFFFBBF24),
        textPrimary = Color(0xFFFEF3C7),
        textMuted = Color(0xFFD97706)
    )
    KeyboardThemeId.CYBER_INDIGO -> KeyboardPalette(
        boardBg = Color(0xFF100B24),
        boardGradientEnd = Color(0xFF21164D),
        keyBg = Color(0xFF1E1642),
        specialKeyBg = Color(0xFF2C2061),
        accent = Color(0xFF818CF8),
        textPrimary = Color(0xFFEEF2FF),
        textMuted = Color(0xFFA5B4FC)
    )
    KeyboardThemeId.CLASSIC -> KeyboardPalette(
        boardBg = Color(0xFF1F232A),
        keyBg = Color(0xFF2C313B),
        specialKeyBg = Color(0xFF383F4C),
        accent = Color(0xFF60A5FA),
        textPrimary = Color(0xFFF8FAFC),
        textMuted = Color(0xFF9CA3AF)
    )
    KeyboardThemeId.AMOLED -> KeyboardPalette(
        boardBg = Color(0xFF000000),
        keyBg = Color(0xFF0B0E14),
        specialKeyBg = Color(0xFF161B24),
        accent = Color(0xFF2DD4BF),
        textPrimary = Color(0xFFF8FAFC),
        textMuted = Color(0xFF94A3B8)
    )
    KeyboardThemeId.GLASS -> KeyboardPalette(
        boardBg = Color(0xFF0B162C),
        boardGradientEnd = Color(0xFF162B4D),
        keyBg = Color(0xCC1E293B),
        specialKeyBg = Color(0xCC334155),
        accent = Color(0xFF38BDF8),
        textPrimary = Color(0xFFF8FAFC),
        textMuted = Color(0xFFBAE6FD),
        useGradient = true
    )
    KeyboardThemeId.GLASSMORPHISM -> KeyboardPalette(
        boardBg = Color(0xFF0F172A),
        boardGradientEnd = Color(0xFF1E1B4B),
        keyBg = Color(0xB8253252),
        specialKeyBg = Color(0xCC312E81),
        accent = Color(0xFF5EEAD4),
        textPrimary = Color(0xFFF8FAFC),
        textMuted = Color(0xFFC7D2FE),
        borderColor = Color(0x665EEAD4),
        useGradient = true
    )
    KeyboardThemeId.NEON -> KeyboardPalette(
        boardBg = Color(0xFF070512),
        boardGradientEnd = Color(0xFF150A2E),
        keyBg = Color(0xFF130E24),
        specialKeyBg = Color(0xFF22133F),
        accent = Color(0xFFF43F5E),
        textPrimary = Color(0xFFFFF1F2),
        textMuted = Color(0xFFFB7185),
        borderColor = Color(0x99F43F5E),
        useGradient = true
    )
    KeyboardThemeId.CYBER -> KeyboardPalette(
        boardBg = Color(0xFF050F1E),
        boardGradientEnd = Color(0xFF092342),
        keyBg = Color(0xFF0C1D3A),
        specialKeyBg = Color(0xFF132D58),
        accent = Color(0xFF06B6D4),
        textPrimary = Color(0xFFECFEFF),
        textMuted = Color(0xFF67E8F9),
        borderColor = Color(0x8806B6D4),
        useGradient = true
    )
    KeyboardThemeId.AI_FUTURISTIC -> KeyboardPalette(
        boardBg = Color(0xFF060B19),
        boardGradientEnd = Color(0xFF17133D),
        keyBg = Color(0xFF111B33),
        specialKeyBg = Color(0xFF1E2654),
        accent = Color(0xFFA78BFA),
        textPrimary = Color(0xFFF5F3FF),
        textMuted = Color(0xFFC4B5FD),
        useGradient = true
    )
    KeyboardThemeId.MATERIAL -> KeyboardPalette(
        boardBg = Color(0xFF1B232B),
        keyBg = Color(0xFF27323D),
        specialKeyBg = Color(0xFF334352),
        accent = Color(0xFF38BDF8),
        textPrimary = Color(0xFFF1F5F9),
        textMuted = Color(0xFF94A3B8)
    )
    KeyboardThemeId.MINIMAL -> KeyboardPalette(
        boardBg = Color(0xFF18181B),
        keyBg = Color(0xFF27272A),
        specialKeyBg = Color(0xFF3F3F46),
        accent = Color(0xFFE4E4E7),
        textPrimary = Color(0xFFFAFAFA),
        textMuted = Color(0xFFA1A1AA)
    )
    KeyboardThemeId.PROFESSIONAL -> KeyboardPalette(
        boardBg = Color(0xFF111827),
        keyBg = Color(0xFF1F2937),
        specialKeyBg = Color(0xFF374151),
        accent = Color(0xFF3B82F6),
        textPrimary = Color(0xFFF9FAFB),
        textMuted = Color(0xFF9CA3AF)
    )
    KeyboardThemeId.NATURE -> KeyboardPalette(
        boardBg = Color(0xFF0C1F17),
        boardGradientEnd = Color(0xFF153829),
        keyBg = Color(0xFF143125),
        specialKeyBg = Color(0xFF1D4735),
        accent = Color(0xFF34D399),
        textPrimary = Color(0xFFECFDF5),
        textMuted = Color(0xFF6EE7B7),
        useGradient = true
    )
    KeyboardThemeId.GRADIENT -> KeyboardPalette(
        boardBg = Color(0xFF141838),
        boardGradientEnd = Color(0xFF3B154A),
        keyBg = Color(0xCC211F4D),
        specialKeyBg = Color(0xCC3A235E),
        accent = Color(0xFFF472B6),
        textPrimary = Color(0xFFFDF2F8),
        textMuted = Color(0xFFF9A8D4),
        useGradient = true
    )
    KeyboardThemeId.TRANSPARENT -> KeyboardPalette(
        boardBg = Color(0x990A101D),
        keyBg = Color(0x881A2438),
        specialKeyBg = Color(0x99283652),
        accent = Color(0xFF38BDF8),
        textPrimary = Color(0xFFF8FAFC),
        textMuted = Color(0xFFCBD5E1),
        borderColor = Color(0x44FFFFFF)
    )
    KeyboardThemeId.DARK -> KeyboardPalette(
        boardBg = Color(0xFF121212),
        keyBg = Color(0xFF222222),
        specialKeyBg = Color(0xFF2F2F2F),
        accent = Color(0xFF2DD4BF),
        textPrimary = Color(0xFFFFFFFF),
        textMuted = Color(0xFFB0B0B0)
    )
    KeyboardThemeId.LIGHT -> KeyboardPalette(
        boardBg = Color(0xFFF1F5F9),
        keyBg = Color(0xFFFFFFFF),
        specialKeyBg = Color(0xFFDDE5EE),
        accent = Color(0xFF0F766E),
        textPrimary = Color(0xFF0F172A),
        textMuted = Color(0xFF475569)
    )
    KeyboardThemeId.SUNSET_HORIZON -> KeyboardPalette(
        boardBg = Color(0xFF0A4D43),
        boardGradientEnd = Color(0xFF151218),
        keyBg = Color(0x9E0F1F24),
        specialKeyBg = Color(0xB80A161A),
        accent = Color(0xFF34D399),
        textPrimary = Color(0xFFFFFFFF),
        textMuted = Color(0xFFDCEEEB),
        borderColor = Color(0x2EFFFFFF),
        useGradient = true
    )
}

fun resolveKeyboardPalette(
    preferences: KeyboardPreferences,
    isSystemDark: Boolean,
    context: Context?
): KeyboardPalette {
    if (preferences.useCustomAiTheme && preferences.customAiThemeJson.isNotBlank()) {
        val spec = AiThemeGeneratorEngine.fromJson(preferences.customAiThemeJson)
        if (spec != null) {
            return KeyboardPalette(
                boardBg = Color(spec.boardBgHex),
                boardGradientEnd = Color(spec.boardGradientEndHex),
                keyBg = Color(spec.keyBgHex),
                specialKeyBg = Color(spec.specialKeyBgHex),
                accent = Color(spec.accentHex),
                textPrimary = Color(spec.textPrimaryHex),
                textMuted = Color(spec.textMutedHex),
                borderColor = Color(spec.borderHex),
                useGradient = spec.useGradient
            )
        }
    }
    val effectiveTheme = AiThemeGeneratorEngine.resolveEffectiveTheme(
        selectedTheme = preferences.themeId,
        trigger = preferences.dynamicThemeTrigger,
        operatingMode = preferences.operatingMode,
        isSystemDark = isSystemDark,
        context = context
    )
    return paletteForTheme(effectiveTheme)
}

@Composable
fun BoxScope.KeyboardBackgroundLayer(
    preferences: KeyboardPreferences,
    palette: KeyboardPalette
) {
    val bgModifier = if (palette.useGradient) {
        Modifier
            .matchParentSize()
            .background(Brush.verticalGradient(listOf(palette.boardBg, palette.boardGradientEnd)))
    } else {
        Modifier
            .matchParentSize()
            .background(palette.boardBg)
    }

    androidx.compose.foundation.layout.Box(modifier = bgModifier)

    if (preferences.themeId == KeyboardThemeId.SUNSET_HORIZON &&
        preferences.wallpaperPreset == WallpaperPreset.NONE &&
        !preferences.useCustomAiTheme
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            // Atmospheric teal-to-amber-to-plum dusk sky
            drawRect(
                brush = Brush.verticalGradient(
                    0.0f to Color(0xFF064B41),
                    0.34f to Color(0xFF2E6B57),
                    0.56f to Color(0xFFD98A54),
                    0.78f to Color(0xFF2C1821),
                    1.0f to Color(0xFF0F1316)
                )
            )
            // Soft warm rising sun behind the central mountain ridge
            val sunCenter = Offset(w * 0.30f, h * 0.42f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x66FFE066), Color(0x00FF9E44)),
                    center = sunCenter,
                    radius = h * 0.50f
                ),
                radius = h * 0.50f,
                center = sunCenter
            )
            drawCircle(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFF2D457), Color(0xFFE46D3D))
                ),
                radius = minOf(w, h) * 0.22f,
                center = sunCenter
            )
            // Far coral ridge
            val farRidge = Path().apply {
                moveTo(0f, h * 0.58f)
                lineTo(w * 0.14f, h * 0.49f)
                lineTo(w * 0.32f, h * 0.55f)
                lineTo(w * 0.54f, h * 0.36f)
                lineTo(w * 0.72f, h * 0.46f)
                lineTo(w * 0.88f, h * 0.39f)
                lineTo(w, h * 0.48f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(farRidge, color = Color(0xFFE05252).copy(alpha = 0.88f))
            // Mid crimson-terracotta ridge
            val midRidge = Path().apply {
                moveTo(0f, h * 0.66f)
                lineTo(w * 0.18f, h * 0.58f)
                lineTo(w * 0.38f, h * 0.63f)
                lineTo(w * 0.60f, h * 0.49f)
                lineTo(w * 0.82f, h * 0.57f)
                lineTo(w, h * 0.53f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(midRidge, color = Color(0xFFB83A44).copy(alpha = 0.90f))
            // Deep plum foreground ridge
            val nearRidge = Path().apply {
                moveTo(0f, h * 0.75f)
                lineTo(w * 0.22f, h * 0.68f)
                lineTo(w * 0.48f, h * 0.72f)
                lineTo(w * 0.76f, h * 0.64f)
                lineTo(w, h * 0.71f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(nearRidge, color = Color(0xFF42232B).copy(alpha = 0.92f))
            // Dark foreground valley scrim so bottom action row stays razor-sharp
            val baseValley = Path().apply {
                moveTo(0f, h * 0.83f)
                lineTo(w * 0.28f, h * 0.79f)
                lineTo(w * 0.64f, h * 0.84f)
                lineTo(w, h * 0.78f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(baseValley, color = Color(0xFF14191C).copy(alpha = 0.96f))
            // Subtle top-bar & overall contrast tint for effortless reading of every glyph
            drawRect(
                brush = Brush.verticalGradient(
                    0.0f to Color(0x55062621),
                    0.18f to Color(0x18000000),
                    0.82f to Color(0x28000000),
                    1.0f to Color(0x6606090B)
                )
            )
        }
    }

    if (preferences.wallpaperPreset == WallpaperPreset.CUSTOM_PHOTO && preferences.localWallpaperPath.isNotBlank()) {
        val bitmap by produceState<Bitmap?>(initialValue = null, preferences.localWallpaperPath) {
            value = withContext(Dispatchers.IO) {
                decodeSampledFile(preferences.localWallpaperPath, maxDim = 960)
            }
        }
        bitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Keyboard wallpaper",
                contentScale = ContentScale.Crop,
                alpha = 0.42f,
                modifier = Modifier.matchParentSize()
            )
        }
    } else {
        when (preferences.wallpaperPreset) {
            WallpaperPreset.AURORA_GRADIENT -> {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    palette.boardBg.copy(alpha = 0.7f),
                                    palette.accent.copy(alpha = 0.16f),
                                    palette.boardGradientEnd.copy(alpha = 0.85f)
                                )
                            )
                        )
                )
            }
            WallpaperPreset.NEURAL_GRID -> {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val step = 42f
                    val lineColor = palette.accent.copy(alpha = 0.12f)
                    var x = 0f
                    while (x < size.width) {
                        drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                        x += step
                    }
                    var y = 0f
                    while (y < size.height) {
                        drawLine(lineColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                        y += step
                    }
                }
            }
            WallpaperPreset.OCEAN_WAVE -> {
                Canvas(modifier = Modifier.matchParentSize()) {
                    drawCircle(
                        color = palette.accent.copy(alpha = 0.11f),
                        radius = size.width * 0.45f,
                        center = Offset(size.width * 0.18f, size.height * 0.1f)
                    )
                    drawCircle(
                        color = palette.accent.copy(alpha = 0.08f),
                        radius = size.width * 0.55f,
                        center = Offset(size.width * 0.88f, size.height * 0.9f)
                    )
                }
            }
            WallpaperPreset.DOT_MATRIX -> {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val step = 30f
                    val dotColor = palette.textMuted.copy(alpha = 0.16f)
                    var x = 15f
                    while (x < size.width) {
                        var y = 15f
                        while (y < size.height) {
                            drawCircle(dotColor, radius = 1.6f, center = Offset(x, y))
                            y += step
                        }
                        x += step
                    }
                }
            }
            WallpaperPreset.NONE, WallpaperPreset.CUSTOM_PHOTO -> {}
        }
    }
}

private fun decodeSampledFile(path: String, maxDim: Int): Bitmap? {
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > maxDim * 2 || opts.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply {
                inSampleSize = max(1, sample)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        ) ?: return null
        val orientation = runCatching {
            android.media.ExifInterface(path).getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
        val rotationDeg = when (orientation) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rotationDeg == 0f) {
            decoded
        } else {
            val matrix = android.graphics.Matrix().apply { postRotate(rotationDeg) }
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated !== decoded) decoded.recycle()
            rotated
        }
    }.getOrNull()
}
