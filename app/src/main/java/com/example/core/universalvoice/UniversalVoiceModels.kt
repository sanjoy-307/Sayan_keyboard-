package com.example.core.universalvoice

import com.example.core.language.LanguageDetector

enum class UniversalVoiceMode(val label: String) {
    AUTO("AUTO"),
    MANUAL("MANUAL")
}

enum class UniversalVoiceStatus(val label: String, val badgeDot: String) {
    OFF("OFF", "⚪"),
    READY("READY", "🟢"),
    TRANSLATING("TRANSLATING", "🔵"),
    PAUSED("PAUSED", "⏸️")
}

enum class UniversalVoiceScenario(
    val label: String,
    val emoji: String,
    val subtitle: String
) {
    MOVIE("Movie", "🎬", "Subtitle or speaker-mic translation (DRM protected audio noted honestly)"),
    DRAMA("Drama", "📺", "Dialogue subtitles & continuous turn-based drama translation"),
    VIDEO("Video", "🎥", "Video clip / speaker-mic transcription & live translated captions"),
    MEETING("Meeting", "🎤", "Live transcription, speaker labels, notes & AI summary"),
    CONVERSATION("Conversation", "🗣️", "Two-way real-time turn-based interpreter"),
    LIVE_TRANSLATION("Live Translation", "🌐", "Continuous live speech detection, translation & captions"),
    // Legacy/extended modes preserved for compatibility
    MOVIE_VIDEO("Movie / Video", "🎬", "Subtitle or speaker-mic translation (DRM audio protected)"),
    PHONE_CALL("Phone Call", "📞", "Honest capability check + speaker/mic alternative"),
    SUPPORTED_APP("Supported App", "📱", "WhatsApp, Messenger, Telegram, SMS & Meet workflows"),
    LIVE_SPEECH("Live Speech", "🎤", "Continuous turn-based microphone translation"),
    PRESENTATION("Presentation", "🖥", "Live audience subtitle & translated speech"),
    SUBTITLE_TEXT("Subtitle / Text", "📝", "Instant live captioning & typed text translation"),
    CAMERA_CONVERSATION("Camera Conversation", "📷", "Visual OCR & document translation via AI Lab");

    fun isMediaScenario(): Boolean =
        this == MOVIE || this == DRAMA || this == VIDEO || this == MOVIE_VIDEO

    companion object {
        val primaryModes: List<UniversalVoiceScenario> = listOf(
            MOVIE,
            DRAMA,
            VIDEO,
            MEETING,
            CONVERSATION,
            LIVE_TRANSLATION
        )
    }
}

enum class AudioCaptureCapability(val badge: String, val shortLabel: String) {
    DIRECT_AVAILABLE("🟢 Direct Translation Available", "Direct"),
    ALTERNATIVE_MODE("🟡 Alternative Translation Mode Available", "Alternative"),
    HOST_RESTRICTED("🔴 Host App Restriction", "Restricted")
}

data class CapabilityAssessment(
    val level: AudioCaptureCapability,
    val headline: String,
    val detail: String,
    val recommendedAlternative: String
)

enum class MovieOutputMode(val label: String) {
    TRANSLATED_VOICE("Translated Voice"),
    SUBTITLE_ONLY("Subtitle Only"),
    ORIGINAL_PLUS_TRANSLATION("Original + Translation"),
    ORIGINAL_AUDIO("Original Audio")
}

enum class VoiceProfile(
    val label: String,
    val pitchMultiplier: Float,
    val rateMultiplier: Float
) {
    NATURAL_FEMALE("Natural Female", 1.12f, 1.0f),
    NATURAL_MALE("Natural Male", 0.86f, 0.98f),
    CALM("Calm", 0.96f, 0.90f),
    PROFESSIONAL("Professional", 1.0f, 1.02f),
    SOFT("Soft", 1.06f, 0.92f),
    ENERGETIC("Energetic", 1.15f, 1.10f)
}

enum class TranslationRetention(val label: String, val durationMs: Long) {
    DELETE_AFTER_SESSION("Delete after session", 0L),
    MINUTES_15("15 minutes", 15L * 60_000L),
    HOUR_1("1 hour", 60L * 60_000L),
    NEVER("Never (Keep encrypted)", -1L)
}

enum class ConversationDirection {
    USER_TO_OTHER,
    OTHER_TO_USER
}

data class SupportedTranslationLanguage(
    val code: String,
    val bcp47Tag: String,
    val displayName: String,
    val nativeName: String,
    val flag: String,
    val isRtl: Boolean = false
)

object UniversalVoiceLanguages {
    val all: List<SupportedTranslationLanguage> = listOf(
        SupportedTranslationLanguage("bn", "bn-BD", "Bangla", "বাংলা", "🇧🇩"),
        SupportedTranslationLanguage("en", "en-US", "English", "English", "🇺🇸"),
        SupportedTranslationLanguage("hi", "hi-IN", "Hindi", "हिन्दी", "🇮🇳"),
        SupportedTranslationLanguage("ar", "ar-SA", "Arabic", "العربية", "🇸🇦", isRtl = true),
        SupportedTranslationLanguage("ja", "ja-JP", "Japanese", "日本語", "🇯🇵"),
        SupportedTranslationLanguage("zh", "zh-CN", "Chinese", "中文", "🇨🇳"),
        SupportedTranslationLanguage("es", "es-ES", "Spanish", "Español", "🇪🇸"),
        SupportedTranslationLanguage("fr", "fr-FR", "French", "Français", "🇫🇷"),
        SupportedTranslationLanguage("de", "de-DE", "German", "Deutsch", "🇩🇪"),
        SupportedTranslationLanguage("ko", "ko-KR", "Korean", "한국어", "🇰🇷"),
        SupportedTranslationLanguage("ru", "ru-RU", "Russian", "Русский", "🇷🇺"),
        SupportedTranslationLanguage("bn-Latn", "bn-BD", "Banglish", "Banglish", "🇧🇩")
    )

    fun byCode(code: String): SupportedTranslationLanguage {
        val normalized = code.lowercase().trim()
        return all.firstOrNull { it.code.lowercase() == normalized }
            ?: all.firstOrNull { normalized.startsWith(it.code.lowercase()) }
            ?: all[1] // English fallback
    }

    fun resolveDetectedLanguage(text: String): SupportedTranslationLanguage {
        val detected = LanguageDetector.detect(text)
        return when {
            detected.languageCode.startsWith("bn-Latn") -> byCode("bn-Latn")
            detected.languageCode.startsWith("bn") -> byCode("bn")
            detected.languageCode.startsWith("hi") -> byCode("hi")
            detected.languageCode.startsWith("ar") -> byCode("ar")
            detected.languageCode.startsWith("ru") -> byCode("ru")
            detected.languageCode.startsWith("ko") -> byCode("ko")
            detected.languageCode == "ja" -> byCode("ja")
            detected.languageCode == "zh" -> byCode("zh")
            detected.languageCode.startsWith("zh-ja") -> {
                val hasHiraganaKatakana = text.any { it.code in 0x3040..0x30FF }
                if (hasHiraganaKatakana) byCode("ja") else byCode("zh")
            }
            detected.languageCode.startsWith("es") -> byCode("es")
            detected.languageCode.startsWith("fr") -> byCode("fr")
            detected.languageCode.startsWith("de") -> byCode("de")
            else -> byCode("en")
        }
    }
}

data class TranscriptSegment(
    val id: Long,
    val speakerLabel: String,
    val sourceLangCode: String,
    val targetLangCode: String,
    val originalText: String,
    val translatedText: String,
    val direction: ConversationDirection,
    val timestampMs: Long
)

data class UniversalVoiceSessionSummary(
    val id: String,
    val scenario: UniversalVoiceScenario,
    val durationSec: Long,
    val languagesUsed: List<String>,
    val encryptedTranscriptPayload: String,
    val transcriptPreview: String,
    val summary: String,
    val keyPoints: List<String>,
    val actionItems: List<String>,
    val retention: TranslationRetention,
    val createdAtMs: Long,
    val expiresAtMs: Long?
)

data class UniversalVoiceUiState(
    val status: UniversalVoiceStatus = UniversalVoiceStatus.OFF,
    val mode: UniversalVoiceMode = UniversalVoiceMode.AUTO,
    val scenario: UniversalVoiceScenario = UniversalVoiceScenario.CONVERSATION,
    val capability: CapabilityAssessment = CapabilityAssessment(
        level = AudioCaptureCapability.DIRECT_AVAILABLE,
        headline = "Ready for turn-based microphone translation",
        detail = "Mic activates only when you explicitly start listening.",
        recommendedAlternative = "Use Speak → Translate → Insert or live subtitles."
    ),
    val preferredLanguageCode: String = "bn",
    val otherLanguageCode: String = "en",
    val autoDetectLanguage: Boolean = true,
    val twoWayEnabled: Boolean = true,
    val subtitleEnabled: Boolean = true,
    val activeDirection: ConversationDirection = ConversationDirection.OTHER_TO_USER,
    val activeSpeakerLabel: String = "Speaker 1",
    val detectedSourceLangCode: String = "en",
    val activeRecognitionLangCode: String = "en",
    val activeTargetLangCode: String = "bn",
    val lastOriginalText: String = "",
    val lastTranslatedText: String = "",
    val isTranslatingChunk: Boolean = false,
    val isMicActive: Boolean = false,
    val isPaused: Boolean = false,
    val isAutoLoopActive: Boolean = false,
    val isSessionActive: Boolean = false,
    val consecutiveEmptyRetries: Int = 0,
    val maxAutoRetries: Int = 3,
    val insertIntoFieldOnNextResult: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val segments: List<TranscriptSegment> = emptyList(),
    val meetingNotes: String = "",
    val latestSessionSummary: UniversalVoiceSessionSummary? = null,
    val savedSessionHistory: List<UniversalVoiceSessionSummary> = emptyList(),
    val isGeneratingSummary: Boolean = false,
    val sessionStartedAtMs: Long = 0L,
    val floatingBubbleExpanded: Boolean = false,
    val activeTargetHostEpoch: Long = -1L
) {
    val preferredLanguage: SupportedTranslationLanguage
        get() = UniversalVoiceLanguages.byCode(preferredLanguageCode)

    val otherLanguage: SupportedTranslationLanguage
        get() = UniversalVoiceLanguages.byCode(otherLanguageCode)

    val detectedSourceLanguage: SupportedTranslationLanguage
        get() = UniversalVoiceLanguages.byCode(detectedSourceLangCode)

    val activeTargetLanguage: SupportedTranslationLanguage
        get() = UniversalVoiceLanguages.byCode(activeTargetLangCode)
}
