package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.language.KeyboardLayoutKind
import com.example.core.platform.DynamicThemeTrigger
import com.example.core.platform.HapticIntensity
import com.example.core.platform.KeyShapeStyle
import com.example.core.platform.KeySoundPack
import com.example.core.platform.KeyboardLayoutMode
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.UserOperatingMode
import com.example.core.platform.WallpaperPreset
import com.example.core.universalvoice.MovieOutputMode
import com.example.core.universalvoice.TranslationRetention
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.VoiceProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.lipiDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "lipiai_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

private const val DEFAULT_CUSTOM_BANGLA_CSV =
    "দ,ূ,ী,র,ট,এ,ু,ি,ও,প|া,স,ড,ত,গ,হ,জ,ক,ল|য,শ,চ,ভ,ব,ন,ম"

private val DEFAULT_ACTIVE_SLOTS = listOf(
    KeyboardLayoutKind.ENGLISH_QWERTY,
    KeyboardLayoutKind.BANGLA_PHONETIC,
    KeyboardLayoutKind.BANGLA_PROVAT,
    KeyboardLayoutKind.BANGLISH_HYBRID
)

private val DEFAULT_TOOLBAR_TOOLS = listOf("Voice", "Translate", "AI", "Clip", "Speak", "Write", "Emoji", "Tools")

data class KeyboardPreferences(
    val allowCloudAi: Boolean = true,
    val incognitoMode: Boolean = false,
    val autoBlockSensitiveData: Boolean = true,
    val allowStyleLearning: Boolean = true,
    val activeLayout: KeyboardLayoutKind = KeyboardLayoutKind.ENGLISH_QWERTY,
    val themeId: KeyboardThemeId = KeyboardThemeId.SUNSET_HORIZON,
    val layoutMode: KeyboardLayoutMode = KeyboardLayoutMode.STANDARD_QWERTY,
    val keyShape: KeyShapeStyle = KeyShapeStyle.ROUNDED,
    val keyHeightDp: Int = 52,
    val keySpacingDp: Int = 4,
    val fontSizeSp: Int = 19,
    val hapticEnabled: Boolean = true,
    val soundEnabled: Boolean = false,
    val animationsEnabled: Boolean = true,
    val darkModeOverride: String = "SYSTEM", // SYSTEM, DARK, LIGHT
    val dynamicColorEnabled: Boolean = false,
    val customAiButtons: List<String> = listOf("Rewrite", "Translate", "Tone", "Verify", "Agent"),
    val downloadedLanguagePacks: Set<String> = setOf("en", "bn", "bn-Latn"),
    // Sayan Keyboard Pro preferences
    val activeLanguageSlots: List<KeyboardLayoutKind> = DEFAULT_ACTIVE_SLOTS,
    val perSlotAutocorrectDisabled: Set<String> = emptySet(),
    val operatingMode: UserOperatingMode = UserOperatingMode.STANDARD,
    val showNumberRow: Boolean = true,
    val showFunctionRow: Boolean = false,
    val hapticIntensity: HapticIntensity = HapticIntensity.MEDIUM,
    val soundPack: KeySoundPack = KeySoundPack.SOFT_TAP,
    val customBanglaLayoutCsv: String = DEFAULT_CUSTOM_BANGLA_CSV,
    val customToolbarTools: List<String> = DEFAULT_TOOLBAR_TOOLS,
    val wallpaperPreset: WallpaperPreset = WallpaperPreset.NONE,
    val localWallpaperPath: String = "",
    val keyAlpha: Float = 0.94f,
    val keyBorderWidthDp: Float = 0f,
    val keyShadowDp: Float = 1f,
    val dynamicThemeTrigger: DynamicThemeTrigger = DynamicThemeTrigger.MANUAL,
    val customAiThemeJson: String = "",
    val useCustomAiTheme: Boolean = false,
    val clipboardAutoExpireHours: Int = 0, // 0 = never, 1, 24
    val onboardingCompleted: Boolean = false,
    // Sayan Universal Voice preferences (privacy-first defaults)
    val universalVoiceMode: UniversalVoiceMode = UniversalVoiceMode.AUTO,
    val uvPreferredLanguageCode: String = "bn",
    val uvOtherLanguageCode: String = "en",
    val uvMyLanguagesCsv: String = "bn,en,hi,ar,ja",
    val uvAutoDetectLanguage: Boolean = true,
    val uvTwoWayEnabled: Boolean = true,
    val uvSubtitleEnabled: Boolean = true,
    val uvVoiceProfile: VoiceProfile = VoiceProfile.NATURAL_FEMALE,
    val uvVoiceSpeed: Float = 1.0f,
    val uvMovieOutputMode: MovieOutputMode = MovieOutputMode.TRANSLATED_VOICE,
    val uvSpeakerIdEnabled: Boolean = true,
    val uvHistoryRetention: TranslationRetention = TranslationRetention.DELETE_AFTER_SESSION,
    val uvFloatingBubbleEnabled: Boolean = false,
    // Voice Settings & Performance Mode
    val voiceSilenceTimeoutSec: Int = 5, // 5 or 10 seconds
    val voiceAutoStopEnabled: Boolean = true,
    val voiceLanguageOverride: String = "AUTO", // AUTO, en-US, bn-BD, hi-IN, ar-SA
    val performanceModeEnabled: Boolean = false,
    // One-shot user-shared text handoff from MainActivity (ACTION_SEND / ACTION_PROCESS_TEXT) to IME
    val pendingSharedSmartReplyText: String = "",
    val pendingSharedSmartReplyAtMs: Long = 0L,
    // App Lock & Biometric Authentication (DEF-066)
    val appLockEnabled: Boolean = false,
    val biometricUnlockEnabled: Boolean = false,
    val appLockPinHash: String = "",
    val appLockPinSalt: String = "",
    val appLockFailedAttempts: Int = 0,
    val appLockLockoutUntilMs: Long = 0L,
    val appLockLockoutUntilElapsedMs: Long = 0L,
    val appLockLockoutBootCount: Int = -1,
    // Independent optional feature toggles (each strictly isolated)
    val showTypingSpeedMeter: Boolean = true,
    val voiceEnabled: Boolean = true,
    val universalVoiceEnabled: Boolean = true,
    val ttsEnabled: Boolean = true,
    val smartReplyEnabled: Boolean = true,
    val suggestionsEnabled: Boolean = true,
    val autocorrectEnabled: Boolean = true,
    val swipeTypingEnabled: Boolean = true,
    val clipboardHistoryEnabled: Boolean = true,
    val translationEnabled: Boolean = true,
    val cameraOcrEnabled: Boolean = true,
    val developerToolsEnabled: Boolean = true
) {
    fun isAppLockConfigured(): Boolean =
        appLockEnabled && appLockPinHash.isNotBlank() && appLockPinSalt.isNotBlank()

    fun isCloudAiPermitted(): Boolean =
        allowCloudAi &&
            !incognitoMode &&
            operatingMode != UserOperatingMode.CHILD_SAFE &&
            operatingMode != UserOperatingMode.PRIVATE

    fun isAutocorrectEnabledFor(layout: KeyboardLayoutKind): Boolean =
        layout.name !in perSlotAutocorrectDisabled

    fun resolveVoiceLocale(layout: KeyboardLayoutKind): String {
        val override = voiceLanguageOverride.trim()
        if (override.isNotEmpty() && !override.equals("AUTO", ignoreCase = true)) {
            return override
        }
        return when (layout) {
            KeyboardLayoutKind.BANGLA_PHONETIC,
            KeyboardLayoutKind.BANGLA_FIXED,
            KeyboardLayoutKind.BANGLA_PROVAT,
            KeyboardLayoutKind.BANGLA_NATIONAL,
            KeyboardLayoutKind.BANGLA_CUSTOM,
            KeyboardLayoutKind.BANGLISH_HYBRID -> "bn-BD"
            KeyboardLayoutKind.HINDI_DEVANAGARI -> "hi-IN"
            KeyboardLayoutKind.ARABIC_STANDARD -> "ar-SA"
            KeyboardLayoutKind.ENGLISH_QWERTY -> "en-US"
        }
    }

    fun resolvePreferredTtsLocale(layout: KeyboardLayoutKind): String {
        val pref = uvPreferredLanguageCode.lowercase().trim()
        return when {
            pref == "bn-latn" -> "en-US"
            pref == "bn" -> "bn-BD"
            pref == "en" -> "en-US"
            pref == "hi" -> "hi-IN"
            pref == "ar" -> "ar-SA"
            pref == "ja" -> "ja-JP"
            pref == "zh" -> "zh-CN"
            pref == "es" -> "es-ES"
            pref == "fr" -> "fr-FR"
            pref == "de" -> "de-DE"
            pref == "ko" -> "ko-KR"
            pref == "ru" -> "ru-RU"
            else -> resolveVoiceLocale(layout)
        }
    }

    fun preferredLanguageLabel(layout: KeyboardLayoutKind): String {
        val pref = uvPreferredLanguageCode.lowercase().trim()
        return when (pref) {
            "bn" -> "Bangla"
            "bn-latn" -> "Banglish"
            "en" -> "English"
            "hi" -> "Hindi"
            "ar" -> "Arabic"
            "ja" -> "Japanese"
            "zh" -> "Chinese"
            "es" -> "Spanish"
            "fr" -> "French"
            "de" -> "German"
            "ko" -> "Korean"
            "ru" -> "Russian"
            else -> when (layout) {
                KeyboardLayoutKind.BANGLA_PHONETIC,
                KeyboardLayoutKind.BANGLA_FIXED,
                KeyboardLayoutKind.BANGLA_PROVAT,
                KeyboardLayoutKind.BANGLA_NATIONAL,
                KeyboardLayoutKind.BANGLA_CUSTOM -> "Bangla"
                KeyboardLayoutKind.BANGLISH_HYBRID -> "Banglish"
                KeyboardLayoutKind.HINDI_DEVANAGARI -> "Hindi"
                KeyboardLayoutKind.ARABIC_STANDARD -> "Arabic"
                KeyboardLayoutKind.ENGLISH_QWERTY -> "English"
            }
        }
    }

    /**
     * Single source of truth: updating Preferred Language keeps keyboard layout,
     * voice locale override, and partner language pair consistent (never X -> X).
     */
    fun withPreferredLanguage(code: String): KeyboardPreferences {
        val normalized = code.lowercase().trim().ifEmpty { "bn" }
        val prevPreferred = uvPreferredLanguageCode.lowercase().trim()
        val prevOther = uvOtherLanguageCode.lowercase().trim()
        val nextOther = when {
            normalized == prevOther && prevPreferred.isNotEmpty() && prevPreferred != normalized -> prevPreferred
            normalized == prevOther -> if (normalized == "en") "bn" else "en"
            else -> uvOtherLanguageCode
        }
        val nextLayout = when (normalized) {
            "bn" -> when (activeLayout) {
                KeyboardLayoutKind.BANGLA_PHONETIC,
                KeyboardLayoutKind.BANGLA_FIXED,
                KeyboardLayoutKind.BANGLA_PROVAT,
                KeyboardLayoutKind.BANGLA_NATIONAL,
                KeyboardLayoutKind.BANGLA_CUSTOM -> activeLayout
                else -> KeyboardLayoutKind.BANGLA_PHONETIC
            }
            "bn-latn" -> KeyboardLayoutKind.BANGLISH_HYBRID
            "en" -> KeyboardLayoutKind.ENGLISH_QWERTY
            "hi" -> KeyboardLayoutKind.HINDI_DEVANAGARI
            "ar" -> KeyboardLayoutKind.ARABIC_STANDARD
            else -> activeLayout
        }
        return copy(
            uvPreferredLanguageCode = normalized,
            uvOtherLanguageCode = nextOther,
            activeLayout = nextLayout,
            voiceLanguageOverride = "AUTO"
        )
    }

    /**
     * Single source of truth: switching keyboard layout also updates Preferred Language
     * and auto-swaps the partner language if they would collide.
     */
    fun withLayoutSwitched(newLayout: KeyboardLayoutKind): KeyboardPreferences {
        val mappedCode = when (newLayout) {
            KeyboardLayoutKind.BANGLA_PHONETIC,
            KeyboardLayoutKind.BANGLA_FIXED,
            KeyboardLayoutKind.BANGLA_PROVAT,
            KeyboardLayoutKind.BANGLA_NATIONAL,
            KeyboardLayoutKind.BANGLA_CUSTOM -> "bn"
            KeyboardLayoutKind.BANGLISH_HYBRID -> "bn-Latn"
            KeyboardLayoutKind.HINDI_DEVANAGARI -> "hi"
            KeyboardLayoutKind.ARABIC_STANDARD -> "ar"
            KeyboardLayoutKind.ENGLISH_QWERTY -> "en"
        }
        val prevPreferred = uvPreferredLanguageCode.lowercase().trim()
        val prevOther = uvOtherLanguageCode.lowercase().trim()
        val mappedLower = mappedCode.lowercase()
        val nextOther = when {
            mappedLower == prevOther && prevPreferred.isNotEmpty() && prevPreferred != mappedLower -> prevPreferred
            mappedLower == prevOther -> if (mappedLower == "en") "bn" else "en"
            else -> uvOtherLanguageCode
        }
        return copy(
            activeLayout = newLayout,
            voiceLanguageOverride = "AUTO",
            uvPreferredLanguageCode = mappedCode,
            uvOtherLanguageCode = nextOther
        )
    }

    fun resolveVoiceLocaleShortLabel(layout: KeyboardLayoutKind): String {
        val tag = resolveVoiceLocale(layout)
        return when {
            layout == KeyboardLayoutKind.BANGLISH_HYBRID && voiceLanguageOverride.equals("AUTO", ignoreCase = true) -> "BN→En"
            tag.startsWith("bn", ignoreCase = true) -> "BN"
            tag.startsWith("hi", ignoreCase = true) -> "HI"
            tag.startsWith("ar", ignoreCase = true) -> "AR"
            else -> "EN"
        }
    }
}

class LipiPreferencesRepository(private val context: Context) {

    private object Keys {
        val ALLOW_CLOUD_AI = booleanPreferencesKey("allow_cloud_ai")
        val INCOGNITO_MODE = booleanPreferencesKey("incognito_mode")
        val AUTO_BLOCK_SENSITIVE = booleanPreferencesKey("auto_block_sensitive")
        val ALLOW_STYLE_LEARNING = booleanPreferencesKey("allow_style_learning")
        val ACTIVE_LAYOUT = stringPreferencesKey("active_layout")
        val THEME_ID = stringPreferencesKey("theme_id")
        val LAYOUT_MODE = stringPreferencesKey("layout_mode")
        val KEY_SHAPE = stringPreferencesKey("key_shape")
        val KEY_HEIGHT_DP = intPreferencesKey("key_height_dp")
        val KEY_SPACING_DP = intPreferencesKey("key_spacing_dp")
        val FONT_SIZE_SP = intPreferencesKey("font_size_sp")
        val HAPTIC_ENABLED = booleanPreferencesKey("haptic_enabled")
        val SOUND_ENABLED = booleanPreferencesKey("sound_enabled")
        val ANIMATIONS_ENABLED = booleanPreferencesKey("animations_enabled")
        val DARK_MODE_OVERRIDE = stringPreferencesKey("dark_mode_override")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val CUSTOM_AI_BUTTONS = stringPreferencesKey("custom_ai_buttons")
        val OFFLINE_PACKS = stringPreferencesKey("offline_packs")

        val ACTIVE_LANGUAGE_SLOTS = stringPreferencesKey("active_language_slots")
        val PER_SLOT_AUTOCORRECT_DISABLED = stringPreferencesKey("per_slot_autocorrect_disabled")
        val OPERATING_MODE = stringPreferencesKey("operating_mode")
        val SHOW_NUMBER_ROW = booleanPreferencesKey("show_number_row")
        val SHOW_FUNCTION_ROW = booleanPreferencesKey("show_function_row")
        val HAPTIC_INTENSITY = stringPreferencesKey("haptic_intensity")
        val SOUND_PACK = stringPreferencesKey("sound_pack")
        val CUSTOM_BANGLA_CSV = stringPreferencesKey("custom_bangla_csv")
        val CUSTOM_TOOLBAR_TOOLS = stringPreferencesKey("custom_toolbar_tools")
        val WALLPAPER_PRESET = stringPreferencesKey("wallpaper_preset")
        val LOCAL_WALLPAPER_PATH = stringPreferencesKey("local_wallpaper_path")
        val KEY_ALPHA = floatPreferencesKey("key_alpha")
        val KEY_BORDER_WIDTH_DP = floatPreferencesKey("key_border_width_dp")
        val KEY_SHADOW_DP = floatPreferencesKey("key_shadow_dp")
        val DYNAMIC_THEME_TRIGGER = stringPreferencesKey("dynamic_theme_trigger")
        val CUSTOM_AI_THEME_JSON = stringPreferencesKey("custom_ai_theme_json")
        val USE_CUSTOM_AI_THEME = booleanPreferencesKey("use_custom_ai_theme")
        val CLIPBOARD_EXPIRE_HOURS = intPreferencesKey("clipboard_expire_hours")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val UV_MODE = stringPreferencesKey("uv_mode")
        val UV_PREFERRED_LANG = stringPreferencesKey("uv_preferred_lang")
        val UV_OTHER_LANG = stringPreferencesKey("uv_other_lang")
        val UV_MY_LANGUAGES = stringPreferencesKey("uv_my_languages")
        val UV_AUTO_DETECT = booleanPreferencesKey("uv_auto_detect")
        val UV_TWO_WAY = booleanPreferencesKey("uv_two_way")
        val UV_SUBTITLE = booleanPreferencesKey("uv_subtitle")
        val UV_VOICE_PROFILE = stringPreferencesKey("uv_voice_profile")
        val UV_VOICE_SPEED = floatPreferencesKey("uv_voice_speed")
        val UV_MOVIE_OUTPUT = stringPreferencesKey("uv_movie_output")
        val UV_SPEAKER_ID = booleanPreferencesKey("uv_speaker_id")
        val UV_RETENTION = stringPreferencesKey("uv_retention")
        val UV_FLOATING_BUBBLE = booleanPreferencesKey("uv_floating_bubble")
        val VOICE_SILENCE_TIMEOUT_SEC = intPreferencesKey("voice_silence_timeout_sec")
        val VOICE_AUTO_STOP_ENABLED = booleanPreferencesKey("voice_auto_stop_enabled")
        val VOICE_LANGUAGE_OVERRIDE = stringPreferencesKey("voice_language_override")
        val PERFORMANCE_MODE_ENABLED = booleanPreferencesKey("performance_mode_enabled")
        val PENDING_SHARED_SR_TEXT = stringPreferencesKey("pending_shared_sr_text")
        val PENDING_SHARED_SR_AT_MS = longPreferencesKey("pending_shared_sr_at_ms")
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val BIOMETRIC_UNLOCK_ENABLED = booleanPreferencesKey("biometric_unlock_enabled")
        val APP_LOCK_PIN_HASH = stringPreferencesKey("app_lock_pin_hash")
        val APP_LOCK_PIN_SALT = stringPreferencesKey("app_lock_pin_salt")
        val APP_LOCK_FAILED_ATTEMPTS = intPreferencesKey("app_lock_failed_attempts")
        val APP_LOCK_LOCKOUT_UNTIL_MS = longPreferencesKey("app_lock_lockout_until_ms")
        val APP_LOCK_LOCKOUT_UNTIL_ELAPSED_MS = longPreferencesKey("app_lock_lockout_until_elapsed_ms")
        val APP_LOCK_LOCKOUT_BOOT_COUNT = intPreferencesKey("app_lock_lockout_boot_count")
        val SHOW_TYPING_SPEED_METER = booleanPreferencesKey("show_typing_speed_meter")
        val VOICE_ENABLED = booleanPreferencesKey("voice_enabled")
        val UNIVERSAL_VOICE_ENABLED = booleanPreferencesKey("universal_voice_enabled")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val SMART_REPLY_ENABLED = booleanPreferencesKey("smart_reply_enabled")
        val SUGGESTIONS_ENABLED = booleanPreferencesKey("suggestions_enabled")
        val AUTOCORRECT_ENABLED = booleanPreferencesKey("autocorrect_enabled")
        val SWIPE_TYPING_ENABLED = booleanPreferencesKey("swipe_typing_enabled")
        val CLIPBOARD_HISTORY_ENABLED = booleanPreferencesKey("clipboard_history_enabled")
        val TRANSLATION_ENABLED = booleanPreferencesKey("translation_enabled")
        val CAMERA_OCR_ENABLED = booleanPreferencesKey("camera_ocr_enabled")
        val DEVELOPER_TOOLS_ENABLED = booleanPreferencesKey("developer_tools_enabled")
    }

    val preferences: Flow<KeyboardPreferences> = context.lipiDataStore.data
        .catch { exception ->
            if (exception is kotlinx.coroutines.CancellationException) throw exception
            emit(emptyPreferences())
        }
        .map(::fromPreferences)

    suspend fun update(transform: suspend (KeyboardPreferences) -> KeyboardPreferences) {
        context.lipiDataStore.edit { mutable ->
            val current = fromPreferences(mutable)
            val next = transform(current)
            val sanitizedSlots = next.activeLanguageSlots.distinct().take(4)
                .ifEmpty { listOf(KeyboardLayoutKind.ENGLISH_QWERTY) }

            mutable[Keys.ALLOW_CLOUD_AI] = next.allowCloudAi
            mutable[Keys.INCOGNITO_MODE] = next.incognitoMode
            mutable[Keys.AUTO_BLOCK_SENSITIVE] = next.autoBlockSensitiveData
            mutable[Keys.ALLOW_STYLE_LEARNING] = next.allowStyleLearning
            mutable[Keys.ACTIVE_LAYOUT] = next.activeLayout.name
            mutable[Keys.THEME_ID] = next.themeId.name
            mutable[Keys.LAYOUT_MODE] = next.layoutMode.name
            mutable[Keys.KEY_SHAPE] = next.keyShape.name
            mutable[Keys.KEY_HEIGHT_DP] = next.keyHeightDp.coerceIn(48, 68)
            mutable[Keys.KEY_SPACING_DP] = next.keySpacingDp.coerceIn(2, 10)
            mutable[Keys.FONT_SIZE_SP] = next.fontSizeSp.coerceIn(13, 24)
            mutable[Keys.HAPTIC_ENABLED] = next.hapticEnabled
            mutable[Keys.SOUND_ENABLED] = next.soundEnabled
            mutable[Keys.ANIMATIONS_ENABLED] = next.animationsEnabled
            mutable[Keys.DARK_MODE_OVERRIDE] = next.darkModeOverride
            mutable[Keys.DYNAMIC_COLOR] = next.dynamicColorEnabled
            mutable[Keys.CUSTOM_AI_BUTTONS] = next.customAiButtons.joinToString(",")
            mutable[Keys.OFFLINE_PACKS] = next.downloadedLanguagePacks.joinToString(",")

            mutable[Keys.ACTIVE_LANGUAGE_SLOTS] = sanitizedSlots.joinToString(",") { it.name }
            mutable[Keys.PER_SLOT_AUTOCORRECT_DISABLED] = next.perSlotAutocorrectDisabled.joinToString(",")
            mutable[Keys.OPERATING_MODE] = next.operatingMode.name
            mutable[Keys.SHOW_NUMBER_ROW] = next.showNumberRow
            mutable[Keys.SHOW_FUNCTION_ROW] = next.showFunctionRow
            mutable[Keys.HAPTIC_INTENSITY] = next.hapticIntensity.name
            mutable[Keys.SOUND_PACK] = next.soundPack.name
            mutable[Keys.CUSTOM_BANGLA_CSV] = next.customBanglaLayoutCsv
            mutable[Keys.CUSTOM_TOOLBAR_TOOLS] = next.customToolbarTools
                .ifEmpty { DEFAULT_TOOLBAR_TOOLS }.joinToString(",")
            mutable[Keys.WALLPAPER_PRESET] = next.wallpaperPreset.name
            mutable[Keys.LOCAL_WALLPAPER_PATH] = next.localWallpaperPath
            mutable[Keys.KEY_ALPHA] = next.keyAlpha.coerceIn(0.35f, 1.0f)
            mutable[Keys.KEY_BORDER_WIDTH_DP] = next.keyBorderWidthDp.coerceIn(0f, 3f)
            mutable[Keys.KEY_SHADOW_DP] = next.keyShadowDp.coerceIn(0f, 6f)
            mutable[Keys.DYNAMIC_THEME_TRIGGER] = next.dynamicThemeTrigger.name
            mutable[Keys.CUSTOM_AI_THEME_JSON] = next.customAiThemeJson
            mutable[Keys.USE_CUSTOM_AI_THEME] = next.useCustomAiTheme
            mutable[Keys.CLIPBOARD_EXPIRE_HOURS] = next.clipboardAutoExpireHours.coerceIn(0, 168)
            mutable[Keys.ONBOARDING_COMPLETED] = next.onboardingCompleted
            mutable[Keys.UV_MODE] = next.universalVoiceMode.name
            val rawPref = next.uvPreferredLanguageCode.trim().ifBlank { "bn" }
            val rawOther = next.uvOtherLanguageCode.trim().ifBlank {
                if (rawPref.equals("en", ignoreCase = true)) "bn" else "en"
            }
            val safeOther = if (rawPref.equals(rawOther, ignoreCase = true) && !rawPref.equals("auto", ignoreCase = true)) {
                if (rawPref.equals("en", ignoreCase = true)) "bn" else "en"
            } else {
                rawOther
            }
            mutable[Keys.UV_PREFERRED_LANG] = rawPref
            mutable[Keys.UV_OTHER_LANG] = safeOther
            mutable[Keys.UV_MY_LANGUAGES] = next.uvMyLanguagesCsv.ifBlank { "bn,en,hi,ar,ja" }
            mutable[Keys.UV_AUTO_DETECT] = next.uvAutoDetectLanguage
            mutable[Keys.UV_TWO_WAY] = next.uvTwoWayEnabled
            mutable[Keys.UV_SUBTITLE] = next.uvSubtitleEnabled
            mutable[Keys.UV_VOICE_PROFILE] = next.uvVoiceProfile.name
            mutable[Keys.UV_VOICE_SPEED] = next.uvVoiceSpeed.coerceIn(0.6f, 2.0f)
            mutable[Keys.UV_MOVIE_OUTPUT] = next.uvMovieOutputMode.name
            mutable[Keys.UV_SPEAKER_ID] = next.uvSpeakerIdEnabled
            mutable[Keys.UV_RETENTION] = next.uvHistoryRetention.name
            mutable[Keys.UV_FLOATING_BUBBLE] = next.uvFloatingBubbleEnabled
            mutable[Keys.VOICE_SILENCE_TIMEOUT_SEC] = if (next.voiceSilenceTimeoutSec < 5) 5 else next.voiceSilenceTimeoutSec.coerceAtMost(30)
            mutable[Keys.VOICE_AUTO_STOP_ENABLED] = next.voiceAutoStopEnabled
            mutable[Keys.VOICE_LANGUAGE_OVERRIDE] = next.voiceLanguageOverride.ifBlank { "AUTO" }
            mutable[Keys.PERFORMANCE_MODE_ENABLED] = next.performanceModeEnabled
            mutable[Keys.PENDING_SHARED_SR_TEXT] = next.pendingSharedSmartReplyText.take(2000)
            mutable[Keys.PENDING_SHARED_SR_AT_MS] = next.pendingSharedSmartReplyAtMs
            mutable[Keys.APP_LOCK_ENABLED] = next.appLockEnabled
            mutable[Keys.BIOMETRIC_UNLOCK_ENABLED] = next.biometricUnlockEnabled
            mutable[Keys.APP_LOCK_PIN_HASH] = next.appLockPinHash
            mutable[Keys.APP_LOCK_PIN_SALT] = next.appLockPinSalt
            mutable[Keys.APP_LOCK_FAILED_ATTEMPTS] = next.appLockFailedAttempts.coerceAtLeast(0)
            mutable[Keys.APP_LOCK_LOCKOUT_UNTIL_MS] = next.appLockLockoutUntilMs.coerceAtLeast(0L)
            mutable[Keys.APP_LOCK_LOCKOUT_UNTIL_ELAPSED_MS] = next.appLockLockoutUntilElapsedMs.coerceAtLeast(0L)
            mutable[Keys.APP_LOCK_LOCKOUT_BOOT_COUNT] = next.appLockLockoutBootCount
            mutable[Keys.SHOW_TYPING_SPEED_METER] = next.showTypingSpeedMeter
            mutable[Keys.VOICE_ENABLED] = next.voiceEnabled
            mutable[Keys.UNIVERSAL_VOICE_ENABLED] = next.universalVoiceEnabled
            mutable[Keys.TTS_ENABLED] = next.ttsEnabled
            mutable[Keys.SMART_REPLY_ENABLED] = next.smartReplyEnabled
            mutable[Keys.SUGGESTIONS_ENABLED] = next.suggestionsEnabled
            mutable[Keys.AUTOCORRECT_ENABLED] = next.autocorrectEnabled
            mutable[Keys.SWIPE_TYPING_ENABLED] = next.swipeTypingEnabled
            mutable[Keys.CLIPBOARD_HISTORY_ENABLED] = next.clipboardHistoryEnabled
            mutable[Keys.TRANSLATION_ENABLED] = next.translationEnabled
            mutable[Keys.CAMERA_OCR_ENABLED] = next.cameraOcrEnabled
            mutable[Keys.DEVELOPER_TOOLS_ENABLED] = next.developerToolsEnabled
        }
    }

    suspend fun setPendingSharedSmartReplyText(
        rawText: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleaned = rawText.trim().take(2000)
        if (cleaned.isEmpty()) return
        context.lipiDataStore.edit { mutable ->
            mutable[Keys.PENDING_SHARED_SR_TEXT] = cleaned
            mutable[Keys.PENDING_SHARED_SR_AT_MS] = nowMs
        }
    }

    suspend fun consumePendingSharedSmartReplyText(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = 300_000L
    ): String? {
        var result: String? = null
        context.lipiDataStore.edit { mutable ->
            val stored = mutable[Keys.PENDING_SHARED_SR_TEXT]?.trim().orEmpty()
            val atMs = mutable[Keys.PENDING_SHARED_SR_AT_MS] ?: 0L
            if (stored.isNotEmpty() && atMs > 0L && (nowMs - atMs) in 0L..maxAgeMs) {
                result = stored
            }
            mutable[Keys.PENDING_SHARED_SR_TEXT] = ""
            mutable[Keys.PENDING_SHARED_SR_AT_MS] = 0L
        }
        return result
    }

    private fun fromPreferences(prefs: Preferences): KeyboardPreferences {
        val slots = (prefs[Keys.ACTIVE_LANGUAGE_SLOTS] ?: "")
            .split(",")
            .mapNotNull { token -> runCatching { KeyboardLayoutKind.valueOf(token.trim()) }.getOrNull() }
            .distinct()
            .take(4)
            .ifEmpty { DEFAULT_ACTIVE_SLOTS }

        return KeyboardPreferences(
            allowCloudAi = prefs[Keys.ALLOW_CLOUD_AI] ?: true,
            incognitoMode = prefs[Keys.INCOGNITO_MODE] ?: false,
            autoBlockSensitiveData = prefs[Keys.AUTO_BLOCK_SENSITIVE] ?: true,
            allowStyleLearning = prefs[Keys.ALLOW_STYLE_LEARNING] ?: true,
            activeLayout = runCatching {
                KeyboardLayoutKind.valueOf(prefs[Keys.ACTIVE_LAYOUT] ?: "")
            }.getOrDefault(KeyboardLayoutKind.ENGLISH_QWERTY),
            themeId = runCatching {
                KeyboardThemeId.valueOf(prefs[Keys.THEME_ID] ?: "")
            }.getOrDefault(KeyboardThemeId.SUNSET_HORIZON),
            layoutMode = runCatching {
                KeyboardLayoutMode.valueOf(prefs[Keys.LAYOUT_MODE] ?: "")
            }.getOrDefault(KeyboardLayoutMode.STANDARD_QWERTY),
            keyShape = runCatching {
                KeyShapeStyle.valueOf(prefs[Keys.KEY_SHAPE] ?: "")
            }.getOrDefault(KeyShapeStyle.ROUNDED),
            keyHeightDp = prefs[Keys.KEY_HEIGHT_DP] ?: 52,
            keySpacingDp = prefs[Keys.KEY_SPACING_DP] ?: 4,
            fontSizeSp = prefs[Keys.FONT_SIZE_SP] ?: 19,
            hapticEnabled = prefs[Keys.HAPTIC_ENABLED] ?: true,
            soundEnabled = prefs[Keys.SOUND_ENABLED] ?: false,
            animationsEnabled = prefs[Keys.ANIMATIONS_ENABLED] ?: true,
            darkModeOverride = prefs[Keys.DARK_MODE_OVERRIDE] ?: "SYSTEM",
            dynamicColorEnabled = prefs[Keys.DYNAMIC_COLOR] ?: false,
            customAiButtons = (prefs[Keys.CUSTOM_AI_BUTTONS] ?: "Rewrite,Translate,Tone,Verify,Agent")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() },
            downloadedLanguagePacks = (prefs[Keys.OFFLINE_PACKS] ?: "en,bn,bn-Latn")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            activeLanguageSlots = slots,
            perSlotAutocorrectDisabled = (prefs[Keys.PER_SLOT_AUTOCORRECT_DISABLED] ?: "")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            operatingMode = runCatching {
                UserOperatingMode.valueOf(prefs[Keys.OPERATING_MODE] ?: "")
            }.getOrDefault(UserOperatingMode.STANDARD),
            showNumberRow = prefs[Keys.SHOW_NUMBER_ROW] ?: true,
            showFunctionRow = prefs[Keys.SHOW_FUNCTION_ROW] ?: false,
            hapticIntensity = runCatching {
                HapticIntensity.valueOf(prefs[Keys.HAPTIC_INTENSITY] ?: "")
            }.getOrDefault(HapticIntensity.MEDIUM),
            soundPack = runCatching {
                KeySoundPack.valueOf(prefs[Keys.SOUND_PACK] ?: "")
            }.getOrDefault(KeySoundPack.SOFT_TAP),
            customBanglaLayoutCsv = prefs[Keys.CUSTOM_BANGLA_CSV] ?: DEFAULT_CUSTOM_BANGLA_CSV,
            customToolbarTools = (prefs[Keys.CUSTOM_TOOLBAR_TOOLS] ?: "")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { DEFAULT_TOOLBAR_TOOLS },
            wallpaperPreset = runCatching {
                WallpaperPreset.valueOf(prefs[Keys.WALLPAPER_PRESET] ?: "")
            }.getOrDefault(WallpaperPreset.NONE),
            localWallpaperPath = prefs[Keys.LOCAL_WALLPAPER_PATH] ?: "",
            keyAlpha = prefs[Keys.KEY_ALPHA] ?: 0.94f,
            keyBorderWidthDp = prefs[Keys.KEY_BORDER_WIDTH_DP] ?: 0f,
            keyShadowDp = prefs[Keys.KEY_SHADOW_DP] ?: 1f,
            dynamicThemeTrigger = runCatching {
                DynamicThemeTrigger.valueOf(prefs[Keys.DYNAMIC_THEME_TRIGGER] ?: "")
            }.getOrDefault(DynamicThemeTrigger.MANUAL),
            customAiThemeJson = prefs[Keys.CUSTOM_AI_THEME_JSON] ?: "",
            useCustomAiTheme = prefs[Keys.USE_CUSTOM_AI_THEME] ?: false,
            clipboardAutoExpireHours = prefs[Keys.CLIPBOARD_EXPIRE_HOURS] ?: 0,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            universalVoiceMode = runCatching {
                UniversalVoiceMode.valueOf(prefs[Keys.UV_MODE] ?: "")
            }.getOrDefault(UniversalVoiceMode.AUTO),
            uvPreferredLanguageCode = prefs[Keys.UV_PREFERRED_LANG] ?: "bn",
            uvOtherLanguageCode = prefs[Keys.UV_OTHER_LANG] ?: "en",
            uvMyLanguagesCsv = prefs[Keys.UV_MY_LANGUAGES] ?: "bn,en,hi,ar,ja",
            uvAutoDetectLanguage = prefs[Keys.UV_AUTO_DETECT] ?: true,
            uvTwoWayEnabled = prefs[Keys.UV_TWO_WAY] ?: true,
            uvSubtitleEnabled = prefs[Keys.UV_SUBTITLE] ?: true,
            uvVoiceProfile = runCatching {
                VoiceProfile.valueOf(prefs[Keys.UV_VOICE_PROFILE] ?: "")
            }.getOrDefault(VoiceProfile.NATURAL_FEMALE),
            uvVoiceSpeed = prefs[Keys.UV_VOICE_SPEED] ?: 1.0f,
            uvMovieOutputMode = runCatching {
                MovieOutputMode.valueOf(prefs[Keys.UV_MOVIE_OUTPUT] ?: "")
            }.getOrDefault(MovieOutputMode.TRANSLATED_VOICE),
            uvSpeakerIdEnabled = prefs[Keys.UV_SPEAKER_ID] ?: true,
            uvHistoryRetention = runCatching {
                TranslationRetention.valueOf(prefs[Keys.UV_RETENTION] ?: "")
            }.getOrDefault(TranslationRetention.DELETE_AFTER_SESSION),
            uvFloatingBubbleEnabled = prefs[Keys.UV_FLOATING_BUBBLE] ?: false,
            voiceSilenceTimeoutSec = (prefs[Keys.VOICE_SILENCE_TIMEOUT_SEC] ?: 5).let { if (it < 5) 5 else it.coerceAtMost(30) },
            voiceAutoStopEnabled = prefs[Keys.VOICE_AUTO_STOP_ENABLED] ?: true,
            voiceLanguageOverride = prefs[Keys.VOICE_LANGUAGE_OVERRIDE]?.ifBlank { "AUTO" } ?: "AUTO",
            performanceModeEnabled = prefs[Keys.PERFORMANCE_MODE_ENABLED] ?: false,
            pendingSharedSmartReplyText = prefs[Keys.PENDING_SHARED_SR_TEXT].orEmpty(),
            pendingSharedSmartReplyAtMs = prefs[Keys.PENDING_SHARED_SR_AT_MS] ?: 0L,
            appLockEnabled = prefs[Keys.APP_LOCK_ENABLED] ?: false,
            biometricUnlockEnabled = prefs[Keys.BIOMETRIC_UNLOCK_ENABLED] ?: false,
            appLockPinHash = prefs[Keys.APP_LOCK_PIN_HASH].orEmpty(),
            appLockPinSalt = prefs[Keys.APP_LOCK_PIN_SALT].orEmpty(),
            appLockFailedAttempts = (prefs[Keys.APP_LOCK_FAILED_ATTEMPTS] ?: 0).coerceAtLeast(0),
            appLockLockoutUntilMs = (prefs[Keys.APP_LOCK_LOCKOUT_UNTIL_MS] ?: 0L).coerceAtLeast(0L),
            appLockLockoutUntilElapsedMs = (prefs[Keys.APP_LOCK_LOCKOUT_UNTIL_ELAPSED_MS] ?: 0L).coerceAtLeast(0L),
            appLockLockoutBootCount = prefs[Keys.APP_LOCK_LOCKOUT_BOOT_COUNT] ?: -1,
            showTypingSpeedMeter = prefs[Keys.SHOW_TYPING_SPEED_METER] ?: true,
            voiceEnabled = prefs[Keys.VOICE_ENABLED] ?: true,
            universalVoiceEnabled = prefs[Keys.UNIVERSAL_VOICE_ENABLED] ?: true,
            ttsEnabled = prefs[Keys.TTS_ENABLED] ?: true,
            smartReplyEnabled = prefs[Keys.SMART_REPLY_ENABLED] ?: true,
            suggestionsEnabled = prefs[Keys.SUGGESTIONS_ENABLED] ?: true,
            autocorrectEnabled = prefs[Keys.AUTOCORRECT_ENABLED] ?: true,
            swipeTypingEnabled = prefs[Keys.SWIPE_TYPING_ENABLED] ?: true,
            clipboardHistoryEnabled = prefs[Keys.CLIPBOARD_HISTORY_ENABLED] ?: true,
            translationEnabled = prefs[Keys.TRANSLATION_ENABLED] ?: true,
            cameraOcrEnabled = prefs[Keys.CAMERA_OCR_ENABLED] ?: true,
            developerToolsEnabled = prefs[Keys.DEVELOPER_TOOLS_ENABLED] ?: true
        )
    }
}
