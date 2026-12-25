package com.example.core.platform

/**
 * Platform-agnostic abstraction layer for the Sayan Keyboard Engine.
 * Designed so the core prediction, transliteration, RAG, privacy, and agent
 * engines can target Android IME, Tablet/Foldable split layouts, floating keyboards,
 * and cross-platform targets without coupling core logic to Android InputConnection.
 */
enum class PlatformTarget {
    ANDROID_HANDHELD_IME,
    ANDROID_TABLET_SPLIT,
    ANDROID_FOLDABLE_ADAPTIVE,
    FUTURE_WINDOWS_TSF,
    FUTURE_CROSS_PLATFORM_ENGINE
}

enum class KeyboardLayoutMode(val label: String) {
    STANDARD_QWERTY("Standard"),
    ONE_HANDED_LEFT("Left 1-Hand"),
    ONE_HANDED_RIGHT("Right 1-Hand"),
    FLOATING_COMPACT("Floating"),
    SPLIT_WIDE("Split Tablet")
}

enum class KeyShapeStyle(val label: String) {
    ROUNDED("Rounded"),
    PILL("Pill"),
    SHARP("Crisp"),
    GLASS("Glassmorphic")
}

enum class KeyboardThemeId(val displayName: String) {
    // Core curated & legacy-compatible IDs
    MIDNIGHT_NEURAL("AI Futuristic"),
    EMERALD_BANGLA("Nature Emerald"),
    WARM_PAPER_LIGHT("Warm Light"),
    AMBER_TERMINAL("Amber Pro"),
    CYBER_INDIGO("Cyber Indigo"),
    // Extended Sayan Keyboard theme catalog
    CLASSIC("Classic"),
    AMOLED("AMOLED"),
    GLASS("Glass"),
    GLASSMORPHISM("Glassmorphism"),
    NEON("Neon"),
    CYBER("Cyber"),
    AI_FUTURISTIC("Neural Pulse"),
    MATERIAL("Material"),
    MINIMAL("Minimal"),
    PROFESSIONAL("Professional"),
    NATURE("Nature"),
    GRADIENT("Gradient"),
    TRANSPARENT("Transparent"),
    DARK("Dark Onyx"),
    LIGHT("Light Clean"),
    SUNSET_HORIZON("Sunset Horizon")
}

enum class UserOperatingMode(val label: String, val subtitle: String) {
    STANDARD("Standard Mode", "Balanced daily typing across all active languages"),
    AI_MODE("AI Mode", "Full Gemini assistant, smart replies & context completion"),
    PROFESSIONAL("Professional", "Formal/executive rewrites, crisp spacing & verification"),
    DEVELOPER("Developer Mode", "Number row + Engineering, SQL, JSON, Regex & Git shortcuts"),
    STUDENT("Student Mode", "Calculator, study notes RAG, summarize & explain tools"),
    ELDERLY("Elderly Mode", "Extra-large 64dp keys, 22sp font & voice-first controls"),
    CHILD_SAFE("Child Safe Mode", "Strict privacy: cloud AI & unrestricted web tools disabled"),
    PRIVATE("Private Mode", "100% local on-device AI, zero style learning & clipboard lock")
}

enum class HapticIntensity(val label: String, val amplitudeFactor: Float) {
    OFF("Off", 0f),
    LIGHT("Soft", 0.4f),
    MEDIUM("Medium", 0.75f),
    STRONG("Strong", 1.0f)
}

enum class KeySoundPack(val label: String) {
    SILENT("Silent"),
    SOFT_TAP("Soft Tap"),
    MECHANICAL("Mechanical"),
    CRYSTAL("Crystal Pop"),
    TYPEWRITER("Classic Typewriter")
}

enum class WallpaperPreset(val label: String) {
    NONE("Theme Background"),
    AURORA_GRADIENT("Aurora Gradient"),
    NEURAL_GRID("Neural Matrix Grid"),
    OCEAN_WAVE("Midnight Waves"),
    DOT_MATRIX("Minimal Dots"),
    CUSTOM_PHOTO("Local Device Photo")
}

enum class DynamicThemeTrigger(val label: String) {
    MANUAL("Manual Selection"),
    DAY_NIGHT_AUTO("Auto Day / Night"),
    AMOLED_NIGHT("AMOLED at Night"),
    BATTERY_SAVER("Battery Saver -> AMOLED"),
    WORK_MODE("Work Focus Theme"),
    GAMING_MODE("Gaming Neon Theme"),
    PRIVATE_MODE("Private Stealth Theme")
}

data class CustomAiThemeSpec(
    val name: String = "",
    val prompt: String = "",
    val boardBgHex: Long = 0xFF091124L,
    val boardGradientEndHex: Long = 0xFF0F1F3DL,
    val keyBgHex: Long = 0xFF16223FL,
    val specialKeyBgHex: Long = 0xFF1F2F54L,
    val accentHex: Long = 0xFF2DD4BFL,
    val textPrimaryHex: Long = 0xFFF1F5F9L,
    val textMutedHex: Long = 0xFF94A3B8L,
    val borderHex: Long = 0xFF38BDF8L,
    val keyAlpha: Float = 0.92f,
    val keyBorderWidthDp: Float = 1.0f,
    val keyShadowDp: Float = 2.0f,
    val useGradient: Boolean = false
)

data class InputContextSnapshot(
    val textBeforeCursor: String,
    val textAfterCursor: String,
    val isPasswordField: Boolean = false,
    val isEmailField: Boolean = false,
    val isEmailAppHost: Boolean = false,
    val isNumericField: Boolean = false,
    val isUriOrCodeField: Boolean = false,
    val imeNoPersonalizedLearning: Boolean = false,
    val packageName: String = "",
    val platformTarget: PlatformTarget = PlatformTarget.ANDROID_HANDHELD_IME
)

interface InputBridge {
    fun commitText(text: String)
    fun setComposingText(text: String)
    fun finishComposing()
    fun deleteSurrounding(beforeLength: Int, afterLength: Int)
    fun performEnter()
    fun moveCursor(delta: Int)
    fun selectAllText(): Boolean = false
    fun deleteSelection(): Boolean = false
    fun getContextSnapshot(): InputContextSnapshot
}
