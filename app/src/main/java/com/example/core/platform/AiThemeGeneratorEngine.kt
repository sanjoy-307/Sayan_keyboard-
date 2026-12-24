package com.example.core.platform

import android.content.Context
import android.os.PowerManager
import org.json.JSONObject
import java.util.Calendar

/**
 * Deterministic on-device AI Theme Generator & Dynamic Context Theme Resolver for Sayan Keyboard.
 * Converts natural language descriptions (e.g., "Create a dark blue cyber glass keyboard")
 * into calibrated KeyboardTheme palettes with zero network latency or privacy leakage.
 */
object AiThemeGeneratorEngine {

    fun generateFromPrompt(prompt: String): CustomAiThemeSpec {
        val lower = prompt.trim().lowercase()
        val lastLightIdx = listOf("light", "white", "paper", "pastel", "day").maxOf { lower.lastIndexOf(it) }
        val lastDarkIdx = listOf("dark", "night", "midnight", "amoled", "oled", "pitch black").maxOf { lower.lastIndexOf(it) }
        val isLight = lastLightIdx >= 0 && lastLightIdx > lastDarkIdx
        val isAmoled = lower.contains("amoled") || lower.contains("pitch black") || lower.contains("oled")
        val isGlass = lower.contains("glass") || lower.contains("transparent") || lower.contains("crystal") || lower.contains("frosted")
        val isCyber = lower.contains("cyber") || lower.contains("neon") || lower.contains("futuristic") || lower.contains("matrix")
        val isGradient = lower.contains("gradient") || lower.contains("aurora") || lower.contains("sunset") || isGlass || isCyber

        val accentHex = when {
            lower.contains("gold") || lower.contains("amber") -> 0xFFF59E0BL
            lower.contains("emerald") || lower.contains("green") || lower.contains("nature") -> 0xFF10B981L
            lower.contains("pink") || lower.contains("sakura") || lower.contains("rose") -> 0xFFF472B6L
            lower.contains("purple") || lower.contains("violet") || lower.contains("indigo") -> 0xFFA78BFAL
            lower.contains("red") || lower.contains("crimson") -> 0xFFEF4444L
            lower.contains("cyan") || lower.contains("blue") || lower.contains("cyber") -> 0xFF38BDF8L
            else -> 0xFF2DD4BFL
        }

        val bundle = when {
            isLight -> PaletteBundle(
                0xFFEAF0F6L,
                0xFFDCE7F5L,
                0xFFFFFFFFL,
                0xFFCBD5E1L,
                0xFF0F172AL,
                0xFF475569L
            )
            isAmoled -> PaletteBundle(
                0xFF000000L,
                0xFF050814L,
                0xFF0A0D14L,
                0xFF141926L,
                0xFFF8FAFCL,
                0xFF94A3B8L
            )
            lower.contains("pink") || lower.contains("sakura") || lower.contains("rose") -> PaletteBundle(
                0xFF1F0A18L,
                0xFF3A122CL,
                0xFF2D1023L,
                0xFF441835L,
                0xFFFDF2F8L,
                0xFFF9A8D4L
            )
            lower.contains("blue") || lower.contains("ocean") || lower.contains("cyber") -> PaletteBundle(
                0xFF050C1EL,
                0xFF0D2149L,
                0xFF0E1D3BL,
                0xFF162C58L,
                0xFFF1F5F9L,
                0xFF93C5FDL
            )
            lower.contains("green") || lower.contains("emerald") || lower.contains("forest") -> PaletteBundle(
                0xFF041C16L,
                0xFF0A3328L,
                0xFF0D2D24L,
                0xFF144537L,
                0xFFECFDF5L,
                0xFF6EE7B7L
            )
            lower.contains("purple") || lower.contains("violet") || lower.contains("indigo") -> PaletteBundle(
                0xFF0D081FL,
                0xFF22134AL,
                0xFF191038L,
                0xFF291A5CL,
                0xFFF3E8FFL,
                0xFFC4B5FDL
            )
            lower.contains("red") || lower.contains("sunset") || lower.contains("gold") -> PaletteBundle(
                0xFF1A0B0EL,
                0xFF33151AL,
                0xFF291217L,
                0xFF3D1D24L,
                0xFFFFF1F2L,
                0xFFFDA4AFL
            )
            else -> PaletteBundle(
                0xFF091124L,
                0xFF132245L,
                0xFF15223EL,
                0xFF1E2F54L,
                0xFFF1F5F9L,
                0xFF94A3B8L
            )
        }
        val boardBg = bundle.boardBg
        val boardEnd = bundle.boardEnd
        val keyBg = bundle.keyBg
        val specialBg = bundle.specialBg
        val textPrimary = bundle.textPrimary
        val textMuted = bundle.textMuted

        val cleanName = prompt.trim().take(36).ifBlank { "Custom AI Theme" }
        return CustomAiThemeSpec(
            name = cleanName,
            prompt = prompt.trim(),
            boardBgHex = boardBg,
            boardGradientEndHex = boardEnd,
            keyBgHex = keyBg,
            specialKeyBgHex = specialBg,
            accentHex = accentHex,
            textPrimaryHex = textPrimary,
            textMutedHex = textMuted,
            borderHex = accentHex,
            keyAlpha = if (isGlass) 0.72f else 0.94f,
            keyBorderWidthDp = if (isGlass || isCyber) 1.2f else 0.5f,
            keyShadowDp = if (isCyber) 3.0f else 1.5f,
            useGradient = isGradient
        )
    }

    fun toJson(spec: CustomAiThemeSpec): String = JSONObject().apply {
        put("name", spec.name)
        put("prompt", spec.prompt)
        put("boardBgHex", spec.boardBgHex)
        put("boardGradientEndHex", spec.boardGradientEndHex)
        put("keyBgHex", spec.keyBgHex)
        put("specialKeyBgHex", spec.specialKeyBgHex)
        put("accentHex", spec.accentHex)
        put("textPrimaryHex", spec.textPrimaryHex)
        put("textMutedHex", spec.textMutedHex)
        put("borderHex", spec.borderHex)
        put("keyAlpha", spec.keyAlpha.toDouble())
        put("keyBorderWidthDp", spec.keyBorderWidthDp.toDouble())
        put("keyShadowDp", spec.keyShadowDp.toDouble())
        put("useGradient", spec.useGradient)
    }.toString()

    fun fromJson(raw: String): CustomAiThemeSpec? {
        if (raw.isBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            CustomAiThemeSpec(
                name = obj.optString("name", "AI Theme"),
                prompt = obj.optString("prompt", ""),
                boardBgHex = obj.optLong("boardBgHex", 0xFF091124L),
                boardGradientEndHex = obj.optLong("boardGradientEndHex", 0xFF0F1F3DL),
                keyBgHex = obj.optLong("keyBgHex", 0xFF16223FL),
                specialKeyBgHex = obj.optLong("specialKeyBgHex", 0xFF1F2F54L),
                accentHex = obj.optLong("accentHex", 0xFF2DD4BFL),
                textPrimaryHex = obj.optLong("textPrimaryHex", 0xFFF1F5F9L),
                textMutedHex = obj.optLong("textMutedHex", 0xFF94A3B8L),
                borderHex = obj.optLong("borderHex", 0xFF38BDF8L),
                keyAlpha = obj.optDouble("keyAlpha", 0.92).toFloat().coerceIn(0.35f, 1.0f),
                keyBorderWidthDp = obj.optDouble("keyBorderWidthDp", 1.0).toFloat().coerceIn(0f, 3f),
                keyShadowDp = obj.optDouble("keyShadowDp", 2.0).toFloat().coerceIn(0f, 6f),
                useGradient = obj.optBoolean("useGradient", false)
            )
        }.getOrNull()
    }

    fun resolveEffectiveTheme(
        selectedTheme: KeyboardThemeId,
        trigger: DynamicThemeTrigger,
        operatingMode: UserOperatingMode,
        isSystemDark: Boolean,
        context: Context? = null,
        hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    ): KeyboardThemeId {
        if (operatingMode == UserOperatingMode.PRIVATE) return KeyboardThemeId.AMOLED
        val powerSave = runCatching {
            (context?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
        }.getOrDefault(false)

        val isNight = hourOfDay >= 19 || hourOfDay < 6
        return when (trigger) {
            DynamicThemeTrigger.MANUAL -> selectedTheme
            DynamicThemeTrigger.DAY_NIGHT_AUTO -> if (isSystemDark || isNight) KeyboardThemeId.DARK else KeyboardThemeId.LIGHT
            DynamicThemeTrigger.AMOLED_NIGHT -> if (isNight || isSystemDark) KeyboardThemeId.AMOLED else selectedTheme
            DynamicThemeTrigger.BATTERY_SAVER -> if (powerSave) KeyboardThemeId.AMOLED else selectedTheme
            DynamicThemeTrigger.WORK_MODE -> KeyboardThemeId.PROFESSIONAL
            DynamicThemeTrigger.GAMING_MODE -> KeyboardThemeId.NEON
            DynamicThemeTrigger.PRIVATE_MODE -> KeyboardThemeId.AMOLED
        }
    }
}

private data class PaletteBundle(
    val boardBg: Long,
    val boardEnd: Long,
    val keyBg: Long,
    val specialBg: Long,
    val textPrimary: Long,
    val textMuted: Long
)
