package com.example.core.multimodal

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.max

sealed interface VoiceUiState {
    data object Idle : VoiceUiState
    data object Starting : VoiceUiState
    data object Listening : VoiceUiState
    data object Processing : VoiceUiState
    data class PartialResult(val text: String) : VoiceUiState
    data class FinalResult(
        val text: String,
        val detectedCommand: VoiceCommand?,
        val rawCandidates: List<String> = emptyList()
    ) : VoiceUiState
    data class Error(val message: String) : VoiceUiState
}

/**
 * Single canonical mapping for user-facing voice status labels so the UI never
 * shows "Listening..." before onReadyForSpeech() fires or when stopped/idle.
 */
fun voiceStatusLabel(state: VoiceUiState, isTtsSpeaking: Boolean): String {
    if (isTtsSpeaking) return "Speaking..."
    return when (state) {
        is VoiceUiState.Idle,
        is VoiceUiState.FinalResult -> "Speak Now"
        is VoiceUiState.Starting -> "Starting mic..."
        is VoiceUiState.Listening,
        is VoiceUiState.PartialResult -> "Listening..."
        is VoiceUiState.Processing -> "Processing..."
        is VoiceUiState.Error -> state.message.ifBlank { "Voice error. Tap Speak Now to retry." }
    }
}

enum class VoiceSessionPhase {
    IDLE,
    WAITING_FOR_SPEECH,
    SPEAKING_DETECTED,
    SILENCE_COUNTDOWN,
    PROCESSING
}

sealed interface VoiceCommand {
    data object ClearText : VoiceCommand
    data object SelectAll : VoiceCommand
    data object DeleteWord : VoiceCommand
    data object CopyText : VoiceCommand
    data object CutText : VoiceCommand
    data object PasteText : VoiceCommand
    data object UndoAction : VoiceCommand
    data object RedoAction : VoiceCommand
    data object InsertSpace : VoiceCommand
    data object NewLine : VoiceCommand
    data class MoveCursor(val delta: Int) : VoiceCommand
    data object OpenKeyboard : VoiceCommand
    data object CloseKeyboard : VoiceCommand
    data object StartVoice : VoiceCommand
    data object SwitchBangla : VoiceCommand
    data object SwitchEnglish : VoiceCommand
    data object SwitchHindi : VoiceCommand
    data object SwitchArabic : VoiceCommand
    data object EnableIncognito : VoiceCommand
    data object OpenCalculator : VoiceCommand
    data object OpenClipboard : VoiceCommand
    data object OpenEmoji : VoiceCommand
    data object OpenTools : VoiceCommand
    data object OpenMovieMode : VoiceCommand
    data object OpenMeetingMode : VoiceCommand
    data object SmartReply : VoiceCommand
    data object WriteEmailReply : VoiceCommand
    data object StopListening : VoiceCommand
    data object StopSpeaking : VoiceCommand
    data class SetPreferredLanguage(val languageCode: String) : VoiceCommand
    data class VoiceRewrite(val tone: String, val payload: String) : VoiceCommand
    data class VoiceSearch(val query: String) : VoiceCommand
    data class TranslateText(val targetLanguage: String, val payload: String) : VoiceCommand
    data class Calculate(val expression: String) : VoiceCommand
}

data class VoicePipelineEvent(
    val timestampMs: Long,
    val stage: String,
    val detail: String
)

object VoicePipelineLog {
    private val _events = MutableStateFlow<List<VoicePipelineEvent>>(emptyList())
    val events: StateFlow<List<VoicePipelineEvent>> = _events.asStateFlow()

    @Synchronized
    fun record(stage: String, detail: String) {
        val next = VoicePipelineEvent(System.currentTimeMillis(), stage, detail)
        _events.value = (listOf(next) + _events.value).take(25)
    }

    @Synchronized
    fun clear() {
        _events.value = emptyList()
    }
}

/**
 * Thread-safe command deduplication guard so repeated/rapid STT callbacks
 * (e.g. saying "মিটিং মোড চালু করো" 2–3x quickly) execute only once within
 * a short cooldown window instead of launching duplicate panels or AI requests.
 */
class VoiceCommandDispatcherGuard(
    private val defaultCooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val editCooldownMs: Long = EDIT_COOLDOWN_MS,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {
    private var lastCommandKey: String? = null
    private var lastExecutedAtMs: Long = 0L

    @Synchronized
    fun shouldExecute(command: VoiceCommand, nowMs: Long = nowMsProvider()): Boolean {
        val key = commandKey(command)
        val cooldown = when (command) {
            is VoiceCommand.ClearText,
            is VoiceCommand.DeleteWord,
            is VoiceCommand.PasteText,
            is VoiceCommand.CutText,
            is VoiceCommand.InsertSpace,
            is VoiceCommand.NewLine,
            is VoiceCommand.MoveCursor -> editCooldownMs
            else -> defaultCooldownMs
        }
        val prevKey = lastCommandKey
        val elapsed = nowMs - lastExecutedAtMs
        if (prevKey == key && elapsed in 0L until cooldown) {
            VoicePipelineLog.record("DEDUP", "Skipped duplicate ${command::class.simpleName} (${elapsed}ms)")
            return false
        }
        lastCommandKey = key
        lastExecutedAtMs = nowMs
        return true
    }

    @Synchronized
    fun reset() {
        lastCommandKey = null
        lastExecutedAtMs = 0L
    }

    private fun commandKey(cmd: VoiceCommand): String = when (cmd) {
        is VoiceCommand.SetPreferredLanguage -> "SetPreferredLanguage:${cmd.languageCode.lowercase()}"
        is VoiceCommand.TranslateText -> "TranslateText:${cmd.targetLanguage.lowercase()}:${cmd.payload.trim().lowercase()}"
        is VoiceCommand.VoiceRewrite -> "VoiceRewrite:${cmd.tone.lowercase()}:${cmd.payload.trim().lowercase()}"
        is VoiceCommand.VoiceSearch -> "VoiceSearch:${cmd.query.lowercase()}"
        is VoiceCommand.Calculate -> "Calculate:${cmd.expression}"
        is VoiceCommand.MoveCursor -> "MoveCursor:${cmd.delta}"
        else -> cmd::class.simpleName.orEmpty()
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 1_200L
        const val EDIT_COOLDOWN_MS = 750L
    }
}

object VoiceCommandParser {

    private val fillerPrefixRegex = Regex(
        """^(?:hey\s+(?:sayan|shuvo)|hi\s+(?:sayan|shuvo)|ok\s+(?:sayan|shuvo)|okay\s+(?:sayan|shuvo)|অ্যাই\s+(?:সা\u09DFান|শুভ)|হেই\s+(?:সা\u09DFান|শুভ)|ওকে\s+(?:সা\u09DFান|শুভ)|সা\u09DFান|শুভ|হ্যালো|হেলো|আরে|শোনো|তাহলে|হুম+|um+|uh+|erm|please|plz|pls|প্লিজ|প্লিস|দ\u09DFা\s+করে|অনুগ্রহ\s+করে|ই\u09DFে|মানে)[,\s]+""",
        RegexOption.IGNORE_CASE
    )
    private val fillerSuffixRegex = Regex(
        """[,\s]+(?:please|plz|pls|bro|boss|প্লিজ|প্লিস|দাদা|আপা|স্যার|দ\u09DFা\s+করে)$""",
        RegexOption.IGNORE_CASE
    )
    private val trailingSpokenPunctRegex = Regex(
        """(?:\s+(?:full\s*stop|period|comma|question\s+mark|exclamation\s+mark|দাঁ[ড়]ি|দা[ড়]ি|ফুল\s*স্টপ|কমা|প্রশ্নবোধক\s+চিহ্ন|আশ্চর্যবোধক\s+চিহ্ন))+$""",
        RegexOption.IGNORE_CASE
    )
    private val stutterCollapseRegex = Regex(
        """\b(stop|copy|kopi|paste|pest|select|silect|clear|delete|del|enter|open|kholo|khulo|khulen|close)\s+\1\b""",
        RegexOption.IGNORE_CASE
    )
    private val bnStutterCollapseRegex = Regex(
        """(?<=^|\s)(কপি|পেস্ট|বন্ধ|থামো|সিলেক্ট|মুছে|এন্টার|খোলো|খুলো|খুলেন)\s+\1(?=\s|$)"""
    )
    private val trailingPunctRegex = Regex("""[\s.,!?।;:]+$""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val quotedUtteranceRegex = Regex("""^["'“”‘’].+["'“”‘’]$""")
    private val narrativeSentenceGuardRegex = Regex(
        """(?:\b(?:i\s+want\s+to|i\s+need\s+to|i\s+will|i\s+used|i\s+tried|i\s+was|thinking\s+(?:of|about)|talking\s+about|plan\s+to|going\s+to|he\s+told|she\s+told|they\s+asked|told\s+me\s+to|told\s+us|said\s+to|asked\s+me\s+to|how\s+to|what\s+is|why\s+is|when\s+to|where\s+is|of\s+the\s+products|later|yesterday|tomorrow\s+morning|for\s+my\s+report)\b|আমি\s+চাই|কীভাবে|কিভাবে|কেন|বলেছিল|বলছিলাম|ভাবছিলাম|ভাবছি|শুনেছিলাম|মনে\s+হয়|মনে\s+হয়|পরিকল্পনা|প্ল্যান|করার\s+কথা|নিয়ে\s+(?:একটা\s+)?কথা|নিয়ে\s+(?:একটা\s+)?কথা|নিয়ে\s+ভাব|নিয়ে\s+ভাব|নিয়ে\s+বল|নিয়ে\s+বল)""",
        RegexOption.IGNORE_CASE
    )
    private val placeholderPayloadRegex = Regex(
        """^(?:this|it|that|eta|eita|this\s+text|the\s+text|that\s+text|this\s+message|the\s+message|that\s+message|this\s+sentence|the\s+sentence|this\s+paragraph|the\s+paragraph|this\s+line|the\s+line|this\s+note|the\s+note|my\s+text|my\s+message|this\s+draft|the\s+draft|this\s+email|the\s+email|এটা|এই\s+লেখা(?:টা)?|এই\s+মেসেজ(?:টা)?|এই\s+ইমেইল(?:টা)?|এই\s+প্যারাগ্রাফ(?:টা)?|এই\s+লাইন(?:টা)?|এই\s+কথা(?:টা)?)$""",
        RegexOption.IGNORE_CASE
    )
    private val banglaDigitToAscii = mapOf(
        '০' to '0', '১' to '1', '২' to '2', '৩' to '3', '৪' to '4',
        '৫' to '5', '৬' to '6', '৭' to '7', '৮' to '8', '৯' to '9'
    )

    private fun normalizeDigits(input: String): String =
        buildString(input.length) {
            for (ch in input) {
                append(banglaDigitToAscii[ch] ?: ch)
            }
        }

    private fun sanitizeOptionalPayload(rawPayload: String): String {
        val trimmed = rawPayload.trim()
        return if (trimmed.isEmpty() || placeholderPayloadRegex.matches(trimmed)) "" else trimmed
    }

    /**
     * Normalizes Android STT Unicode & orthographic inconsistencies:
     * - Standardizes decomposed Bengali nukta letters (য়/ড়/ঢ়) to precomposed (য়/ড়/ঢ়)
     * - Normalizes common Google STT Bengali spellings (কীবোর্ড -> কিবোর্ড, ই-মেইল -> ইমেইল)
     * - Strips invisible ZWJ/ZWNJ inside command matching
     * - Collapses duplicate spaces
     */
    fun normalizeForMatch(raw: String): String {
        return raw
            .replace("\u09AF\u09BC", "\u09DF") // য় -> য়
            .replace("\u09A1\u09BC", "\u09DC") // ড় -> ড়
            .replace("\u09A2\u09BC", "\u09DD") // ঢ় -> ঢ়
            .replace("\u091C\u093C", "\u095B") // ज + nukta -> ज़
            .replace("\u0921\u093C", "\u095C") // ड + nukta -> ड़
            .replace("\u0922\u093C", "\u095D") // ढ + nukta -> ढ़
            .replace("\u092B\u093C", "\u095E") // फ + nukta -> फ़
            .replace("\u0915\u093C", "\u0958") // क + nukta -> क़
            .replace("\u0916\u093C", "\u0959") // ख + nukta -> ख़
            .replace("\u0917\u093C", "\u095A") // ग + nukta -> ग़
            .replace("কীবোর্ড", "কিবোর্ড")
            .replace("ই-মেইল", "ইমেইল")
            .replace("ক্লিয়ার", "ক্লিয়ার")
            .replace("-টা", "টা")
            .replace("-এ", " এ")
            .replace("-এর", " এর")
            .replace("-তে", " তে")
            .replace("\u200C", "")
            .replace("\u200D", "")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    /**
     * Determines whether a recognized VoiceCommand must preempt an active
     * Universal Voice / Movie / Meeting translation session instead of being
     * treated as spoken transcript text to translate.
     */
    fun shouldCommandOverrideUniversalVoice(command: VoiceCommand?): Boolean = when (command) {
        is VoiceCommand.StopListening,
        is VoiceCommand.StopSpeaking,
        is VoiceCommand.OpenMeetingMode,
        is VoiceCommand.OpenMovieMode,
        is VoiceCommand.SwitchBangla,
        is VoiceCommand.SwitchEnglish,
        is VoiceCommand.SwitchHindi,
        is VoiceCommand.SwitchArabic,
        is VoiceCommand.SetPreferredLanguage,
        is VoiceCommand.CloseKeyboard,
        is VoiceCommand.OpenKeyboard,
        is VoiceCommand.EnableIncognito,
        is VoiceCommand.OpenCalculator,
        is VoiceCommand.OpenClipboard,
        is VoiceCommand.OpenEmoji,
        is VoiceCommand.OpenTools -> true
        else -> false
    }

    private fun stripFillers(raw: String): String {
        var cur = raw.trim()
        for (i in 0 until 4) {
            val next = cur.replaceFirst(fillerPrefixRegex, "").trim()
            if (next == cur) break
            cur = next
        }
        for (i in 0 until 3) {
            val next = cur.replaceFirst(fillerSuffixRegex, "").trim()
            if (next == cur) break
            cur = next
        }
        return cur
    }

    internal fun stripTrailingSpokenPunctuation(raw: String): String {
        val noPunct = normalizeForMatch(raw).replace(trailingPunctRegex, "").trim()
        return noPunct.replaceFirst(trailingSpokenPunctRegex, "").replace(trailingPunctRegex, "").trim()
    }

    private fun stripTrailingPunctuation(raw: String): String =
        raw.replace(trailingPunctRegex, "").trim()

    private fun collapseImmediateCommandStutter(raw: String): String {
        val trimmed = raw.replace(multiSpaceRegex, " ").trim()
        if (trimmed == "বন্ধ বন্ধ") return "বন্ধ করো"
        return trimmed
            .replace(stutterCollapseRegex, "$1")
            .replace(bnStutterCollapseRegex, "$1")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    /**
     * Picks the best command match across N-best SpeechRecognizer alternatives.
     * Alternative candidates (#2/#3) are only considered when candidate #1 is short
     * (<= 6 words) and is not a quoted, question, or narrative dictation sentence.
     */
    fun parseBest(candidates: List<String>): Pair<String, VoiceCommand?> {
        val cleaned = candidates.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return "" to null
        val primary = cleaned.first()
        val primaryCmd = parse(primary)
        if (primaryCmd != null) return primary to primaryCmd

        val primaryNorm = normalizeForMatch(primary)
        val wordCount = primaryNorm.split(multiSpaceRegex).count { it.isNotBlank() }
        val primaryLower = primaryNorm.lowercase()
        val isProtectedDictation = quotedUtteranceRegex.matches(primaryNorm) ||
            primaryNorm.endsWith("?") ||
            narrativeSentenceGuardRegex.containsMatchIn(primaryLower)
        if (wordCount <= 6 && !isProtectedDictation) {
            for (alt in cleaned.drop(1)) {
                val altCmd = parse(alt)
                if (altCmd != null) return alt to altCmd
            }
        }
        return primary to null
    }

    fun parse(spoken: String): VoiceCommand? {
        val rawNorm = normalizeForMatch(spoken)
        if (rawNorm.isEmpty()) return null
        // Quoted phrases or obvious narrative/question sentences are dictation, never commands.
        if (quotedUtteranceRegex.matches(rawNorm)) return null

        val noTrailingSpoken = stripTrailingSpokenPunctuation(rawNorm)
        val fillerStripped = stripFillers(noTrailingSpoken.ifEmpty { rawNorm })
        if (fillerStripped.isEmpty()) return null
        val trimmed = collapseImmediateCommandStutter(stripTrailingPunctuation(stripFillers(stripTrailingSpokenPunctuation(fillerStripped))))
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        val isNarrativeOrQuestion = rawNorm.endsWith("?") ||
            narrativeSentenceGuardRegex.containsMatchIn(lower)

        val wordCount = lower.split(multiSpaceRegex).count { it.isNotBlank() }

        // 1. Stop speaking / TTS (check BEFORE StopListening so "Speak বন্ধ করো" stops speech cleanly)
        val stopSpeakingRegex = Regex(
            """^(?:speak|speaking|tts|read|reading|স্পিক|টিটিএস|পড়া|বলা|কথা|কথা\s+বলা|kotha)\s+(?:বন্ধ|অফ|থামাও|থামান|থামা|off|stop|bondho|thamao|thaman)(?:\s+(?:করো|কর|করুন|করে\s+দাও|koro|kor|korun|kore\s+dao))?$|^stop\s+(?:speaking|tts|talking|reading)$"""
        )
        if (!isNarrativeOrQuestion && wordCount <= 5 && (
                lower in setOf(
                    "stop speaking", "stop tts", "tts off", "speak off", "speak bondho",
                    "speak bondho koro", "speak বন্ধ করো", "speak বন্ধ কর", "speak বন্ধ করুন",
                    "স্পিক বন্ধ করো", "স্পিক অফ করো", "পড়া বন্ধ করো", "বলা বন্ধ করো",
                    "কথা থামাও", "কথা থামান", "কথা বন্ধ করো", "kotha thamao", "kotha bondho koro",
                    "চুপ করো", "চুপ থাকো"
                ) || stopSpeakingRegex.matches(lower)
            )
        ) {
            return VoiceCommand.StopSpeaking
        }

        // 1b. Stop listening / close mic (EN + Bangla + Banglish mixed — strictly anchored, never substring in long dictation)
        val stopAnchoredRegex = Regex(
            """^(?:মাইক|ভ[য়ে]স|ভয়েস|voice|mic|listening)(?:টা)?\s+(?:বন্ধ|অফ|off|bondho)(?:\s+(?:করো|কর|করুন|করে\s+দাও|koro|kor|korun|kore\s+dao))?$|^শোনা\s+বন্ধ(?:\s+(?:করো|কর|করুন))?$|^আর\s+(?:শুনবে|শুনো)\s+না$|^শুনবে\s+না\s+আর$"""
        )
        if (lower in setOf(
                "stop", "stop now", "stop listening", "stop mic", "turn off mic", "turn off voice",
                "turn voice off", "voice off", "voice off koro", "voice off kor", "close voice",
                "cancel", "cancel voice", "mic off", "mic off koro", "mic bondho koro", "mic bondho",
                "voice bondho koro", "voice bondho", "listening bondho koro", "listening bondho",
                "stop voice", "end voice", "quiet",
                "থামো", "থামুন", "বাতিল", "বাতিল করো", "ক্যান্সেল", "বন্ধ করো", "বন্ধ কর", "বন্ধ করুন", "বন্ধ করে দাও",
                "ভয়েস বন্ধ করো", "ভয়েস বন্ধ কর", "ভয়েস বন্ধ", "ভয়েস অফ করো", "ভয়েস অফ", "ভয়েসটা বন্ধ কর", "ভয়েসটা বন্ধ করো",
                "মাইক বন্ধ করো", "মাইক অফ করো", "মাইক বন্ধ", "মাইকটা বন্ধ কর", "মাইকটা বন্ধ করো",
                "listening বন্ধ করো", "voice বন্ধ করো", "শোনা বন্ধ করো", "শোনা বন্ধ কর", "আর শুনবে না", "আর শুনো না"
            ) || (!isNarrativeOrQuestion && wordCount <= 4 && stopAnchoredRegex.matches(lower))
        ) {
            return VoiceCommand.StopListening
        }

        // 1c. Hindi Devanagari & Arabic script canonical voice commands
        if (!isNarrativeOrQuestion && wordCount <= 7) {
            val hiArMatch: VoiceCommand? = when {
                // Hindi StopListening / StopSpeaking
                trimmed in setOf(
                    "बोलना बंद करो", "सुनना बंद करो", "माइक बंद करो", "माइक बंद", "वॉइस बंद करो",
                    "आवा\u095B बंद करो", "आवाज बंद करो", "आवा\u095B रोको", "आवाज रोको", "आवा\u095B रोक दो", "आवाज रोक दो",
                    "रुक जाओ", "रुको", "बंद करो", "रद्द करो"
                ) -> VoiceCommand.StopListening
                trimmed in setOf("प\u095Dना बंद करो", "पढना बंद करो", "चुप रहो", "बोलना रोको", "टीटीएस बंद करो") -> VoiceCommand.StopSpeaking
                // Hindi Edit & Tools
                trimmed in setOf("सब मिटा दो", "सब साफ करो", "सब हटा दो", "क्लियर करो") -> VoiceCommand.ClearText
                trimmed in setOf("सब चुनो", "सब सेलेक्ट करो", "सब सिलेक्ट करो", "सारा टेक्स्ट चुनो") -> VoiceCommand.SelectAll
                trimmed in setOf("पिछला शब्द मिटाओ", "आखिरी शब्द मिटाओ", "एक शब्द मिटाओ") -> VoiceCommand.DeleteWord
                trimmed in setOf("कॉपी करो", "कॉपी") -> VoiceCommand.CopyText
                trimmed in setOf("कट करो", "कट") -> VoiceCommand.CutText
                trimmed in setOf("पेस्ट करो", "पेस्ट") -> VoiceCommand.PasteText
                trimmed in setOf("अनडू करो", "वापस जाओ") -> VoiceCommand.UndoAction
                trimmed in setOf("रीडू करो") -> VoiceCommand.RedoAction
                trimmed in setOf("नई लाइन", "अगली लाइन", "एंटर") -> VoiceCommand.NewLine
                trimmed in setOf("कीबोर्ड खोलो", "कीबोर्ड ओपन करो") -> VoiceCommand.OpenKeyboard
                trimmed in setOf("कीबोर्ड बंद करो", "कीबोर्ड छुपाओ") -> VoiceCommand.CloseKeyboard
                trimmed in setOf("माइक चालू करो", "वॉइस चालू करो", "सुनो") -> VoiceCommand.StartVoice
                trimmed in setOf("कैलकुलेटर खोलो", "कैलकुलेटर") -> VoiceCommand.OpenCalculator
                trimmed in setOf("क्लिपबोर्ड खोलो", "क्लिपबोर्ड") -> VoiceCommand.OpenClipboard
                trimmed in setOf("इमोजी खोलो", "इमोजी") -> VoiceCommand.OpenEmoji
                trimmed in setOf("मीटिंग मोड चालू करो", "मीटिंग मोड खोलो", "मीटिंग शुरू करो", "मीटिंग ट्रांसलेट करो", "मीटिंग mode चालू करो") -> VoiceCommand.OpenMeetingMode
                trimmed in setOf("मूवी मोड चालू करो", "मूवी ट्रांसलेट करो", "वीडियो ट्रांसलेट करो", "मूवी अनुवाद करो", "movie ट्रांसलेट करो", "मूवी mode चालू करो") -> VoiceCommand.OpenMovieMode
                trimmed in setOf("हिंदी में टाइप करो", "हिंदी कीबोर्ड चालू करो", "हिंदी कीबोर्ड करो", "हिंदी करो", "हिंदी keyboard चालू करो") -> VoiceCommand.SwitchHindi
                trimmed in setOf("अंग्रेजी में टाइप करो", "इंग्लिश में टाइप करो", "अंग्रेजी कीबोर्ड करो", "इंग्लिश करो") -> VoiceCommand.SwitchEnglish
                trimmed in setOf("बंगाली में टाइप करो", "बांग्ला में टाइप करो", "बांग्ला करो") -> VoiceCommand.SwitchBangla
                trimmed in setOf("अरबी में टाइप करो", "अरबी कीबोर्ड करो", "अरबी करो") -> VoiceCommand.SwitchArabic
                trimmed in setOf("ईमेल का जवाब लिखो", "ईमेल रिप्लाई लिखो") -> VoiceCommand.WriteEmailReply
                trimmed in setOf("रिप्लाई दो", "स्मार्ट रिप्लाई", "जवाब दो") -> VoiceCommand.SmartReply
                trimmed in setOf("अंग्रेजी में अनुवाद करो", "इंग्लिश में अनुवाद करो") -> VoiceCommand.TranslateText("English", "")
                trimmed in setOf("हिंदी में अनुवाद करो") -> VoiceCommand.TranslateText("Hindi", "")
                trimmed in setOf("बांग्ला में अनुवाद करो", "बंगाली में अनुवाद करो") -> VoiceCommand.TranslateText("Bangla", "")
                trimmed in setOf("अरबी में अनुवाद करो") -> VoiceCommand.TranslateText("Arabic", "")
                trimmed in setOf("प्रोफेशनल बनाओ", "फॉर्मल बनाओ") -> VoiceCommand.VoiceRewrite("Professional", "")
                trimmed in setOf("व्याकरण ठीक करो", "सही करो") -> VoiceCommand.VoiceRewrite("Grammar & Spelling", "")
                // Arabic StopListening / StopSpeaking
                trimmed in setOf(
                    "توقف عن الاستماع", "أوقف الميكروفون", "اوقف الميكروفون",
                    "أوقف الصوت", "اوقف الصوت", "وقف الصوت", "إيقاف الصوت", "ايقاف الصوت",
                    "أغلق الصوت", "اغلق الصوت", "توقف", "إلغاء", "الغاء"
                ) -> VoiceCommand.StopListening
                trimmed in setOf("توقف عن الكلام", "اسكت", "أوقف القراءة", "اوقف القراءة") -> VoiceCommand.StopSpeaking
                // Arabic Edit & Tools
                trimmed in setOf("امسح الكل", "احذف الكل", "مسح الكل") -> VoiceCommand.ClearText
                trimmed in setOf("حدد الكل", "تحديد الكل") -> VoiceCommand.SelectAll
                trimmed in setOf("احذف الكلمة", "احذف آخر كلمة", "امسح الكلمة") -> VoiceCommand.DeleteWord
                trimmed in setOf("انسخ", "نسخ") -> VoiceCommand.CopyText
                trimmed in setOf("قص") -> VoiceCommand.CutText
                trimmed in setOf("الصق", "لصق") -> VoiceCommand.PasteText
                trimmed in setOf("تراجع") -> VoiceCommand.UndoAction
                trimmed in setOf("إعادة", "اعادة") -> VoiceCommand.RedoAction
                trimmed in setOf("سطر جديد", "ادخل", "إنتر") -> VoiceCommand.NewLine
                trimmed in setOf("افتح لوحة المفاتيح", "افتح الكيبورد") -> VoiceCommand.OpenKeyboard
                trimmed in setOf("أغلق لوحة المفاتيح", "اغلق الكيبورد", "أخفِ لوحة المفاتيح") -> VoiceCommand.CloseKeyboard
                trimmed in setOf("شغل الميكروفون", "ابدأ الاستماع", "افتح الصوت") -> VoiceCommand.StartVoice
                trimmed in setOf("افتح الآلة الحاسبة", "الحاسبة") -> VoiceCommand.OpenCalculator
                trimmed in setOf("افتح الحافظة", "الحافظة") -> VoiceCommand.OpenClipboard
                trimmed in setOf("افتح الإيموجي", "ايموجي") -> VoiceCommand.OpenEmoji
                trimmed in setOf("افتح وضع الاجتماع", "شغل وضع الاجتماع", "ابدأ الاجتماع", "ترجم الاجتماع") -> VoiceCommand.OpenMeetingMode
                trimmed in setOf("افتح وضع الفيلم", "ترجم الفيلم", "ترجم الفيديو") -> VoiceCommand.OpenMovieMode
                trimmed in setOf("اكتب بالعربي", "اكتب بالعربية", "حول للعربي", "لوحة مفاتيح عربية") -> VoiceCommand.SwitchArabic
                trimmed in setOf("اكتب بالإنجليزي", "اكتب بالانجليزي", "حول للإنجليزي", "حول للانجليزي") -> VoiceCommand.SwitchEnglish
                trimmed in setOf("اكتب بالبنغالية", "حول للبنغالية") -> VoiceCommand.SwitchBangla
                trimmed in setOf("اكتب بالهندية", "حول للهندية") -> VoiceCommand.SwitchHindi
                trimmed in setOf("رد على الإيميل", "اكتب رد على الإيميل") -> VoiceCommand.WriteEmailReply
                trimmed in setOf("اقترح ردا", "رد ذكي", "اكتب ردا") -> VoiceCommand.SmartReply
                trimmed in setOf("ترجم للإنجليزية", "ترجم للانجليزية", "ترجم إلى الإنجليزية") -> VoiceCommand.TranslateText("English", "")
                trimmed in setOf("ترجم للعربية", "ترجم إلى العربية") -> VoiceCommand.TranslateText("Arabic", "")
                trimmed in setOf("ترجم للبنغالية", "ترجم إلى البنغالية") -> VoiceCommand.TranslateText("Bangla", "")
                trimmed in setOf("ترجم للهندية", "ترجم إلى الهندية") -> VoiceCommand.TranslateText("Hindi", "")
                trimmed in setOf("اجعله احترافيا", "صغه بشكل رسمي") -> VoiceCommand.VoiceRewrite("Professional", "")
                trimmed in setOf("صحح القواعد", "صحح الإملاء") -> VoiceCommand.VoiceRewrite("Grammar & Spelling", "")
                else -> null
            }
            if (hiArMatch != null) return hiArMatch
        }

        // Prevent accidental command firing inside normal dictation sentences
        val isTranslateOrRewriteNarrative = (lower.startsWith("translate ") || lower.startsWith("rewrite ")) &&
            Regex("""^(?:translate|rewrite)\s+(?:is|was|were|are|did|does|why|how|what|when|where|feature|mode|engine)\b""").containsMatchIn(lower)
        if (isNarrativeOrQuestion && !lower.startsWith("calculate ") && !lower.startsWith("calc ") &&
            !lower.startsWith("হিসাব ") && !lower.startsWith("hisab ") &&
            (isTranslateOrRewriteNarrative || (!lower.startsWith("translate ") && !lower.startsWith("rewrite ")))
        ) {
            return null
        }
        if (isTranslateOrRewriteNarrative || (rawNorm.endsWith("?") && (lower.startsWith("translate ") || lower.startsWith("rewrite ")))) {
            return null
        }

        // 2. Delete previous word / last word (MUST run BEFORE ClearText so "আগের শব্দটা মুছে দাও" never wipes all text!)
        val deleteWordExact = setOf(
            "delete", "del", "backspace", "delete word", "delete last word", "delete previous word",
            "delete the previous word", "delete the last word", "remove last word", "remove previous word",
            "ager word ta delete koro", "ager word delete koro", "ager word ta del koro",
            "ager shobdo muche dao", "ager kotha ta delete koro", "ager kotha muche dao",
            "last word delete koro", "last word del koro", "word delete koro", "ekta word delete koro",
            "আগের শব্দটা মুছে দাও", "আগের শব্দ মুছে দাও", "আগের শব্দ ডিলিট করো", "আগের শব্দটা ডিলিট করো",
            "শেষের কথাটা মুছে দাও", "শেষের শব্দটা মুছে দাও", "শেষ শব্দ মুছে দাও", "শেষের কথা মুছে দাও",
            "আগের কথাটা ডিলিট করো", "আগের কথাটা মুছে দাও", "আগের কথা মুছে দাও", "একটা শব্দ মুছে দাও"
        )
        if (lower in deleteWordExact ||
            (Regex("""^(?:delete|remove|del)\s+(?:the\s+)?(?:previous|last)\s+word$""").matches(lower)) ||
            (!isNarrativeOrQuestion && wordCount <= 5 && lower.length <= 42 &&
                Regex("""^(?:আগের\s+শব্দ(?:টা)?|শেষের\s+কথা(?:টা)?|শেষের\s+শব্দ(?:টা)?|শেষ\s+শব্দ|আগের\s+কথা(?:টা)?|একটা\s+শব্দ|ager\s+word(?:\s+ta)?|last\s+word(?:\s+ta)?)\s+(?:মুছে\s+দাও|মুছে\s+ফেলো|ডিলিট\s+করো|ডিলিট\s+কর|delete\s+koro|del\s+koro|muche\s+dao)$""").matches(lower))
        ) {
            return VoiceCommand.DeleteWord
        }

        // 3. Select All (EN + Bangla + Banglish)
        val selectAllExact = setOf(
            "select all", "silect all", "select everything", "select all text", "select the whole text",
            "sob select koro", "sob text select koro", "shob select koro", "shob text select koro",
            "sob silect koro", "sob text silect koro", "shob silect koro", "shob text silect koro",
            "sob lekha select koro", "shob lekha select koro", "sob lekha silect koro",
            "sob kichu select koro", "select all koro",
            "সব সিলেক্ট করো", "সব সিলেক্ট কর", "সব লেখা সিলেক্ট করো", "সবগুলো সিলেক্ট করো",
            "সবগুলো নির্বাচন করো", "সব নির্বাচন করো", "সব টেক্সট সিলেক্ট করো"
        )
        if (lower in selectAllExact ||
            (!isNarrativeOrQuestion && wordCount <= 5 && lower.length <= 40 && Regex("""^(?:sob|shob)\s+(?:text|lekha|kichu)?\s*(?:select|silect)\s*(?:koro|kor|korun|kore\s+dao)?$""").matches(lower)) ||
            (!isNarrativeOrQuestion && wordCount <= 5 && lower.length <= 40 && Regex("""^(?:সব|সবগুলো|সবকিছু)(?:\s+(?:লেখা|টেক্সট))?\s+(?:সিলেক্ট|নির্বাচন)\s+(?:করো|কর|করুন|করে\s+দাও)$""").matches(lower))
        ) {
            return VoiceCommand.SelectAll
        }

        // 4. Copy / Paste (EN + Bangla + Banglish — strict length/context to avoid dictation false hits)
        val copyExact = setOf(
            "copy", "kopi", "copy this", "copy it", "copy text", "copy that", "copy koro", "kopi koro",
            "copy kore dao", "kopi kore dao", "copy korun", "eta copy koro", "eta copy kore dao",
            "কপি", "কপি করো", "কপি কর", "কপি করুন", "কপি করে দাও", "এটা কপি করো", "এটা কপি করে দাও"
        )
        if (lower in copyExact) {
            return VoiceCommand.CopyText
        }
        val cutExact = setOf(
            "cut", "cut this", "cut it", "cut text", "cut that", "cut koro", "cut kore dao",
            "cut korun", "eta cut koro", "eta cut kore dao",
            "কাট", "কাট করো", "কাট কর", "কাট করুন", "কাট করে দাও", "এটা কাট করো"
        )
        if (lower in cutExact) {
            return VoiceCommand.CutText
        }
        val pasteExact = setOf(
            "paste", "pest", "paste it", "paste this", "paste here", "paste koro", "pest koro",
            "paste kore dao", "pest kore dao", "paste korun", "ekhane paste koro",
            "পেস্ট", "পেস্ট করো", "পেস্ট কর", "পেস্ট করুন", "পেস্ট করে দাও", "এখানে পেস্ট করো"
        )
        if (lower in pasteExact) {
            return VoiceCommand.PasteText
        }
        val undoExact = setOf(
            "undo", "undo that", "undo this", "undo last", "undo koro", "undo kore dao",
            "আন্ডু", "আন্ডু করো", "আন্ডু কর", "আগের অবস্থায় যাও", "আগের অবস্থায় ফেরত যাও"
        )
        if (lower in undoExact) {
            return VoiceCommand.UndoAction
        }
        val redoExact = setOf(
            "redo", "redo that", "redo this", "redo koro", "redo kore dao",
            "রিডু", "রিডু করো", "রিডু কর"
        )
        if (lower in redoExact) {
            return VoiceCommand.RedoAction
        }
        val spaceExact = setOf(
            "space", "space bar", "spacebar", "insert space", "add space", "space dao", "ekta space dao",
            "স্পেস", "স্পেস দাও", "একটা স্পেস দাও"
        )
        if (lower in spaceExact) {
            return VoiceCommand.InsertSpace
        }

        // 5. Enter / New Line & Cursor Navigation (EN + Bangla + Banglish)
        val newLineExact = setOf(
            "enter", "new line", "next line", "go to next line", "go to the next line",
            "line break", "new line dao", "next line dao", "enter dao", "enter koro", "new line koro",
            "notun line", "notun line e jao", "notun line dao",
            "এন্টার", "এন্টার দাও", "এন্টার করো", "নতুন লাইন", "নতুন লাইন দাও", "নতুন লাইনে যাও", "পরের লাইনে যাও"
        )
        if (lower in newLineExact) {
            return VoiceCommand.NewLine
        }
        val moveBackExact = setOf(
            "go back", "move left", "move back", "cursor left", "step back", "pichone jao", "bame jao",
            "পেছনে যাও", "পিছনে যাও", "বামে যাও", "কার্সার বামে"
        )
        if (lower in moveBackExact) {
            return VoiceCommand.MoveCursor(-1)
        }
        val moveForwardExact = setOf(
            "go forward", "move right", "move forward", "cursor right", "step forward", "samne jao", "dane jao",
            "সামনে যাও", "ডানে যাও", "কার্সার ডানে"
        )
        if (lower in moveForwardExact) {
            return VoiceCommand.MoveCursor(1)
        }

        // 6. Open Tools / Calculator / Clipboard / Emoji / Keyboard (EN + Bangla + Banglish mixed)
        val hasOpenVerb = Regex("""\b(open|show|launch|start|kholo|khulo|khulen|khule|koro|chalu)\b""").containsMatchIn(lower) ||
            lower.contains("খোলো") || lower.contains("খুলো") || lower.contains("খুলেন") ||
            lower.contains("খুলে") || lower.contains("চালু") ||
            lower.contains("দেখাও") || lower.contains("ওপেন")
        val hasNoPurchaseOrNarrativeWords = !Regex("""\b(dam|price|cost|buy|kena|kinbo|er\s+dam)\b""").containsMatchIn(lower) &&
            !lower.contains("দাম") && !lower.contains("কিনব")
        if ((lower.contains("calculator") || lower.contains("ক্যালকুলেটর") || lower.contains("হিসাব যন্ত্র")) &&
            hasNoPurchaseOrNarrativeWords &&
            (hasOpenVerb || lower == "calculator" || lower == "ক্যালকুলেটর") &&
            lower.length <= 45
        ) {
            return VoiceCommand.OpenCalculator
        }
        if ((lower.contains("clipboard") || lower.contains("ক্লিপবোর্ড")) &&
            hasNoPurchaseOrNarrativeWords &&
            (hasOpenVerb || lower == "clipboard" || lower == "ক্লিপবোর্ড") &&
            lower.length <= 45
        ) {
            return VoiceCommand.OpenClipboard
        }
        if ((lower.contains("emoji") || lower.contains("sticker") || lower.contains("ইমোজি")) &&
            hasNoPurchaseOrNarrativeWords &&
            (hasOpenVerb || lower == "emoji" || lower == "ইমোজি") &&
            lower.length <= 45
        ) {
            return VoiceCommand.OpenEmoji
        }
        if ((lower.contains("tools") || lower.contains("টুলস") || lower.contains("keyboard settings")) &&
            hasNoPurchaseOrNarrativeWords &&
            (hasOpenVerb || lower == "tools" || lower == "keyboard settings") &&
            lower.length <= 48
        ) {
            return VoiceCommand.OpenTools
        }
        if (lower in setOf(
                "open", "open keyboard", "keyboard open", "keyboard kholo", "keyboard khulo", "keyboard khulen",
                "keyboard ta kholo", "keyboard ta khulo", "keyboard ta khulen", "keyboard ta open koro",
                "কিবোর্ড খুলো", "কিবোর্ড খোলো", "কিবোর্ড খুলেন", "কিবোর্ড খুলে দাও", "কিবোর্ড ওপেন করো",
                "কিবোর্ডটা খোলো", "কিবোর্ডটা খুলো", "কিবোর্ডটা ওপেন করো", "খুলো", "খুলেন"
            )
        ) {
            return VoiceCommand.OpenKeyboard
        }
        if (lower in setOf(
                "close keyboard", "hide keyboard", "dismiss keyboard", "keyboard close", "keyboard hide",
                "keyboard bondho koro", "keyboard bondho", "keyboard ta bondho koro", "keyboard namaw",
                "কিবোর্ড বন্ধ করো", "কিবোর্ড বন্ধ", "কিবোর্ডটা বন্ধ করো", "কিবোর্ডটা বন্ধ কর",
                "কিবোর্ড লুকাও", "কিবোর্ড হাইড করো", "কিবোর্ড হাইড কর"
            )
        ) {
            return VoiceCommand.CloseKeyboard
        }
        if (lower in setOf(
                "voice on", "turn on voice", "turn voice on", "mic on", "turn on mic", "start voice",
                "start listening", "listen", "listen again", "voice chalu koro", "mic chalu koro",
                "mic chalu kor", "voice on koro", "voice on kor",
                "abar shuno", "abar shono", "আবার শুনো", "আবার শোনো", "আবার শোন",
                "ভয়েস চালু করো", "ভয়েসটা চালু করো", "ভয়েস অন করো", "ভয়েস অন কর",
                "মাইক চালু করো", "মাইক অন করো", "মাইক অন কর", "মাইকটা অন করো", "মাইকটা অন কর"
            )
        ) {
            return VoiceCommand.StartVoice
        }
        // Meeting mode launch (including compound "Meeting mode চালু করে English-এ translate করো")
        if (!isNarrativeOrQuestion && wordCount <= 10 && (
                lower in setOf(
                    "meeting mode", "open meeting mode", "start meeting mode", "start meeting",
                    "meeting mode on", "meeting on", "turn on meeting mode", "turn on the meeting mode",
                    "start the meeting mode", "meeting mode chalu koro", "meeting chalu koro",
                    "meeting translate", "meeting translate koro", "আমি meeting এ আছি", "আমি মিটিং এ আছি",
                    "meeting mode চালু করো", "meeting mode চালু কর", "meeting mode খোলো", "meeting mode অন করো", "meeting mode অন কর",
                    "meeting translate করো", "meeting translate কর", "meeting translation চালু করো",
                    "মিটিং মোড চালু করো", "মিটিং মোড চালু কর", "মিটিং মোড খোলো", "মিটিং মোড অন করো", "মিটিং মোড অন কর",
                    "মিটিং শুরু করো", "মিটিং শুরু কর", "মিটিং মোড শুরু করো",
                    "মিটিং ট্রান্সলেট করো", "মিটিং অনুবাদ করো", "মিটিং চালু করো", "মিটিং চালু কর",
                    "মিটিংটা চালু করো", "মিটিংটা চালু কর", "মিটিংটা অন কর", "মিটিংটা অন করো"
                ) ||
                Regex("""^(?:এই\s+)?(?:meeting|মিটিং)(?:টা)?(?:\s+(?:mode|মোড|translate|ট্রান্সলেট|translation|অনুবাদ))?\s+(?:চালু|শুরু|অন|ওপেন|খোলো|খুলো|করো|কর|করুন|chalu|on|open|start|koro|kor)(?:\s+(?:করো|কর|করুন|koro|kor))?$""").matches(lower) ||
                (Regex("""(?:meeting|মিটিং)\s+(?:mode|মোড)\s+(?:চালু\s+করে|অন\s+করে|start\s+kore|chalu\s+kore)""").containsMatchIn(lower) &&
                    (lower.contains("translate") || lower.contains("ট্রান্সলেট") || lower.contains("অনুবাদ"))) ||
                Regex("""^(?:আমি\s+)?(?:একটা\s+)?(?:meeting|মিটিং)\s*(?:এ|তে|e)\s+(?:আছি|যাব|বসলাম|achi)$""").matches(lower)
            )
        ) {
            return VoiceCommand.OpenMeetingMode
        }
        // Movie / Video mode launch & translate
        if (!isNarrativeOrQuestion && wordCount <= 9 && (
                lower in setOf(
                    "movie mode", "open movie mode", "start movie mode", "start the movie mode",
                    "video mode", "open video mode", "turn on movie mode", "turn on the movie mode",
                    "movie mode on", "movie mode chalu koro", "video mode chalu koro",
                    "movie translate", "movie translate koro", "video translate", "video translate koro",
                    "translate movie", "translate the movie", "translate this movie", "translate video", "translate the video",
                    "movie translation চালু করো", "movie mode চালু করো", "movie mode চালু কর", "movie mode খোলো", "movie mode অন করো",
                    "movie translate করো", "movie translate কর", "video translate করো", "video translate কর",
                    "video mode চালু করো", "মুভি মোড চালু করো", "মুভি মোড অন করো", "মুভি মোড খোলো",
                    "মুভি ট্রান্সলেট করো", "মুভি ট্রান্সলেট শুরু করো", "মুভি শুরু করো",
                    "মুভি অনুবাদ করো", "মুভিটা অনুবাদ করো", "ভিডিও মোড চালু করো", "ভিডিও মোড অন করো",
                    "ভিডিও মোড খোলো", "ভিডিও ট্রান্সলেট করো", "ভিডিও অনুবাদ করো", "ভিডিওটা অনুবাদ করো",
                    "এই মুভিটা বাংলা\u09DF করে দাও", "মুভিটা বাংলা\u09DF করে দাও", "এই মুভিটা অনুবাদ করো",
                    "এই মুভিটা ট্রান্সলেট করো", "এই ভিডিওটা বাংলা\u09DF করে দাও", "মুভিটা ট্রান্সলেট করো",
                    "ভিডিওর কথা বাংলা\u09DF বুঝিয়ে দাও", "ভিডিওর কথা বাংলা\u09DF বুঝিয়ে দাও",
                    "এই movieটা বাংলা\u09DF translate করো", "এই movieটা বাংলা\u09DF ট্রান্সলেট করো"
                ) || Regex("""^(?:এই\s+)?(?:movie|video|মুভি|ভিডিও)(?:টা|র\s+কথা)?(?:\s+(?:mode|মোড|translate|ট্রান্সলেট|translation|অনুবাদ|বাংলা\u09DF|বাংলাতে|ইংরেজিতে))+(?:\s+(?:চালু|শুরু|অন|ওপেন|খোলো|করে\s+দাও|বুঝিয়ে\s+দাও|বুঝিয়ে\s+দাও|করো|কর|করুন|chalu|on|open|start|koro|kor))*$""").matches(lower)
            )
        ) {
            return VoiceCommand.OpenMovieMode
        }
        // Email reply drafting (check BEFORE generic message SmartReply)
        if (!isNarrativeOrQuestion && wordCount <= 8 && lower.length <= 64 && (
                lower in setOf(
                    "email reply", "write email reply", "write an email reply", "reply to this email",
                    "reply to the email", "draft email reply", "reply email", "email er uttor likhe dao", "email er reply dao",
                    "ei email er uttor likhe dao", "ei email er reply dao", "ei email er reply likho", "ei mail er reply likho",
                    "এই email-এর উত্তর লিখে দাও", "এই email এর উত্তর লিখে দাও", "এই ইমেইলের উত্তর লিখে দাও",
                    "এই ইমেইলের রিপ্লাই দাও", "ইমেইলের উত্তর লিখে দাও", "ইমেইলের রিপ্লাই দাও",
                    "এই email-এর একটা reply দাও", "এই email-এর reply দাও", "এই email-এর reply লিখো",
                    "এই email-এর reply লেখো", "এই ইমেইলের রিপ্লাই লিখো",
                    "এই মেইলটার রিপ্লাই বানিয়ে দাও", "এই মেইলটার রিপ্লাই লিখে দাও", "এই মেইলটার রিপ্লাই লিখো"
                ) || Regex("""^(?:এই\s+)?(?:email|mail|ইমেইল|মেইল)(?:টা|টার|ের|-?এর|\s+এর)(?:\s+এর)?\s+(?:একটা\s+)?(?:উত্তর|রিপ্লাই|reply)\s+(?:লিখে\s+দাও|বানিয়ে\s+দাও|বানিয়ে\s+দাও|তৈরি\s+করো|তৈরি\s+কর|লিখো|লেখো|লিখ|লেখ|দাও)$""").matches(lower)
            )
        ) {
            return VoiceCommand.WriteEmailReply
        }
        // SMS / Message smart reply
        if (!isNarrativeOrQuestion && wordCount <= 8 && lower.length <= 64 && (
                lower in setOf(
                    "smart reply", "suggest reply", "reply to this message", "reply to the message", "reply message",
                    "message reply", "give me a reply", "suggest a reply",
                    "ei message er reply dao", "ei message er reply likho", "ei message er ekta reply dao",
                    "message er reply dao", "message er reply likho",
                    "এই message-এর একটা reply দাও", "এই message এর একটা reply দাও", "এই message-এর reply দাও",
                    "এই message-এর reply লিখো", "এই message-এর reply লেখো", "এই message এর reply লিখো",
                    "এই মেসেজের একটা রিপ্লাই দাও", "এই মেসেজের রিপ্লাই দাও", "এই মেসেজের রিপ্লাই লিখো",
                    "এই মেসেজটার একটা উত্তর লিখে দাও", "এই মেসেজটার রিপ্লাই লিখে দাও", "এই মেসেজটার রিপ্লাই দাও",
                    "এই মেসেজের উত্তর দাও", "মেসেজের রিপ্লাই দাও", "মেসেজের উত্তর দাও", "একটা রিপ্লাই দাও"
                ) || Regex("""^(?:এই\s+)?(?:message|msg|মেসেজ)(?:টা|টার|ের|-?এর|\s+এর)(?:\s+এর)?\s+(?:একটা\s+)?(?:উত্তর|রিপ্লাই|reply)\s+(?:লিখে\s+দাও|বানিয়ে\s+দাও|বানিয়ে\s+দাও|তৈরি\s+করো|তৈরি\s+কর|লিখো|লেখো|লিখ|লেখ|দাও)$""").matches(lower)
            )
        ) {
            return VoiceCommand.SmartReply
        }

        // 7. Clear ALL text (strict — never fires on "আগের শব্দটা মুছে দাও" or narrative dictation)
        val clearAllExact = setOf(
            "clear", "clear text", "clear all", "delete all", "clear everything", "erase all",
            "clear koro", "clear kore dao", "sob muche dao", "sob lekha muche dao", "sob text muche dao",
            "shob muche dao", "shob lekha muche dao",
            "সব মুছে দাও", "সব লেখা মুছে দাও", "সবকিছু মুছে দাও", "ক্লিয়ার করো", "ক্লিয়ার কর"
        )
        if (lower in clearAllExact ||
            (!isNarrativeOrQuestion && wordCount <= 5 && lower.length <= 36 && Regex("""^(?:sob|shob)\s+(?:text|lekha|kichu)?\s*(?:muche\s+dao|clear\s+koro)$""").matches(lower)) ||
            (!isNarrativeOrQuestion && wordCount <= 5 && lower.length <= 36 && Regex("""^(?:সব|সবগুলো|সবকিছু)(?:\s+(?:লেখা|টেক্সট))?\s+(?:মুছে\s+দাও|মুছে\s+ফেলো|ক্লিয়ার\s+করো|ক্লিয়ার\s+কর)$""").matches(lower))
        ) {
            return VoiceCommand.ClearText
        }

        // 8. Preferred Language explicit command (supports Bangla, Banglish, English, Hindi, Arabic)
        val preferredLangRegex = Regex(
            """^(?:set\s+)?preferred\s+language\s+(?:to\s+)?(bangla|bengali|banglish|english|hindi|arabic|বাংলা|বাংলিশ|ইংরেজি|হিন্দি|আরবি)(?:\s+(?:করো|কর|করুন|koro|kor|set\s+koro|set))?$""",
            RegexOption.IGNORE_CASE
        )
        preferredLangRegex.matchEntire(trimmed)?.let { m ->
            val code = when (m.groupValues[1].lowercase()) {
                "bangla", "bengali", "বাংলা" -> "bn"
                "banglish", "বাংলিশ" -> "bn-Latn"
                "english", "ইংরেজি" -> "en"
                "hindi", "হিন্দি" -> "hi"
                "arabic", "আরবি" -> "ar"
                else -> "bn"
            }
            return VoiceCommand.SetPreferredLanguage(code)
        }
        if (!isNarrativeOrQuestion && lower in setOf("banglish করো", "banglish koro", "বাংলিশ করো", "switch to banglish", "use banglish")) {
            return VoiceCommand.SetPreferredLanguage("bn-Latn")
        }
        // Explicit natural Bangla / English typing & keyboard switching phrases
        if (!isNarrativeOrQuestion && wordCount <= 6 && lower in setOf(
                "type in bangla", "switch to bangla", "switch to bengali", "bangla te type koro",
                "banglay type koro", "banglay type kor", "bangla kore dao", "bangla koro",
                "বাংলা\u09DF টাইপ করো", "বাংলা\u09DF টাইপ কর", "বাংলায় টাইপ করো", "বাংলায় টাইপ কর",
                "বাংলাতে টাইপ করো", "বাংলা টাইপ করো", "বাংলা করে দাও", "বাংলা করো", "বাংলা কর",
                "বাংলা\u09DF টাইপিং চালু কর", "বাংলা\u09DF টাইপিং চালু করো", "বাংলা টাইপিং চালু কর", "বাংলা টাইপিং চালু করো",
                "বাংলা\u09DF লিখতে চাই", "বাংলা\u09AF\u09BC লিখতে চাই", "বাংলাতে লিখতে চাই",
                "বাংলা\u09DF লিখব", "বাংলা\u09AF\u09BC লিখব", "বাংলাতে লিখব",
                "বাংলা\u09DF লিখবো", "বাংলা\u09AF\u09BC লিখবো", "বাংলাতে লিখবো",
                "বাংলা keyboard চালু করো", "বাংলা keyboard চালু কর", "কিবোর্ডটা বাংলা করে দাও",
                "বাংলা typing চালু করো", "বাংলা typing চালু কর"
            )
        ) {
            return VoiceCommand.SwitchBangla
        }
        if (!isNarrativeOrQuestion && wordCount <= 6 && lower in setOf(
                "type in english", "switch to english", "english e type koro", "keyboard english koro",
                "keyboard english করো", "english kore dao", "english koro", "make the keyboard english",
                "ইংরেজিতে টাইপ করো", "ইংরেজি কিবোর্ড করো", "কিবোর্ড ইংরেজি করো", "কিবোর্ড ইংরেজি কর",
                "ইংরেজি কিবোর্ডে যাও", "ইংরেজি করো", "ইংরেজি কর", "ইংরেজি করে দাও",
                "english keyboard করো", "english keyboard koro", "english keyboard চালু করো", "english keyboard চালু কর"
            )
        ) {
            return VoiceCommand.SwitchEnglish
        }

        // 8b. Language switch (English, Bangla, Banglish mixed phrases — exclude write/translate/narrative sentences)
        val hasTranslateOrWrite = isNarrativeOrQuestion ||
            lower.contains("translate") || lower.contains("ট্রান্সলেট") || lower.contains("অনুবাদ") ||
            Regex("""\b(likho|likhe|write|writing|paragraph|story|essay|article|about|bolo|bolun|kotha|message|msg|kaj|pochondo|learning|history|studying)\b""").containsMatchIn(lower) ||
            Regex("""\b(i am|i'm|im|we are|was|were|been)\s+typing\b""").containsMatchIn(lower) ||
            lower.contains("লিখ") || lower.contains("মেসেজ") || lower.contains("কথা") ||
            lower.contains("করছি") || lower.contains("করছে") || lower.contains("করেছি") || lower.contains("করেছে") ||
            lower.contains("করব") || lower.contains("করি ") || lower.endsWith("করি") || lower.contains("করার")
        val mentionsSwitchOrActivate = Regex("""\b(switch|change|use|set|koro|kor|korun|jao|chalu|activate|keyboard|typing)\b""").containsMatchIn(lower) ||
            lower.contains("চালু") || lower.contains("যাও") || lower.contains("সুইচ") || lower.contains("কিবোর্ড") || lower.contains("টাইপিং") ||
            Regex("""(?:^|\s)(?:করো|করুন|কর|করে\s+দাও)(?=\s|$)""").containsMatchIn(lower)
        val bnBoundaryNegationRegex = Regex("""^\S+(?:\s+(?:কিবোর্ড|কিবোর্ডটা|keyboard|ভাষা|language|টাইপিং|typing))?(?:\s+(?:চাই|লাগবে|দরকার|করব|করতে\s+চাই|chai|lagbe|dorkar|korbo))?\s+(?:na|not|noy|bad|skip|off|nei|nai|না|নয়|নয়|নেই|নাই|বাদ|চাইনি)(?=\s|$)""")
        if (!hasTranslateOrWrite && mentionsSwitchOrActivate && lower.length <= 56) {
            val langCandidates = listOf(
                VoiceCommand.SwitchBangla to listOf("bangla", "bengali", "বাংলা"),
                VoiceCommand.SwitchEnglish to listOf("english", "ইংরেজি"),
                VoiceCommand.SwitchHindi to listOf("hindi", "হিন্দি"),
                VoiceCommand.SwitchArabic to listOf("arabic", "আরবি")
            )
            val hits = langCandidates.mapNotNull { (cmd, keywords) ->
                val lastPos = keywords.maxOf { lower.lastIndexOf(it) }
                if (lastPos >= 0) {
                    val after = lower.substring(lastPos).take(28)
                    val isExplicitlyNegated = bnBoundaryNegationRegex.containsMatchIn(after)
                    Triple(cmd, lastPos, isExplicitlyNegated)
                } else null
            }
            val positiveHits = hits.filterNot { it.third }
            positiveHits.maxByOrNull { it.second }?.first?.let { return it }
        }
        // Also reject explicit bare negation such as "বাংলা না" / "ইংরেজি কিবোর্ড না" (already returns null when mentionsSwitchOrActivate is false).

        // 9. Incognito / Private mode (strict command intent — avoids narrative false hits)
        if (lower in setOf(
                "incognito", "enable incognito", "turn on incognito", "incognito mode",
                "incognito on koro", "incognito chalu koro", "incognito mode on koro",
                "private mode", "enable private mode", "turn on private mode",
                "private mode on koro", "private mode chalu koro",
                "প্রাইভেট মোড", "প্রাইভেট মোড চালু করো", "প্রাইভেট মোড অন করো", "ইনকগনিটো চালু করো"
            )
        ) {
            return VoiceCommand.EnableIncognito
        }

        // 10. Calculations (EN + Bangla/Banglish)
        when {
            lower.startsWith("calculate ") ->
                return VoiceCommand.Calculate(normalizeDigits(trimmed.drop("calculate ".length).trim()))
            lower.startsWith("calc ") ->
                return VoiceCommand.Calculate(normalizeDigits(trimmed.drop("calc ".length).trim()))
            lower.startsWith("hisab koro ") ->
                return VoiceCommand.Calculate(normalizeDigits(trimmed.drop("hisab koro ".length).trim()))
            lower.startsWith("hisab ") ->
                return VoiceCommand.Calculate(normalizeDigits(trimmed.drop("hisab ".length).trim()))
            lower.startsWith("হিসাব করো ") ->
                return VoiceCommand.Calculate(normalizeDigits(trimmed.drop("হিসাব করো ".length).trim()))
            lower.startsWith("হিসাব ") ->
                return VoiceCommand.Calculate(normalizeDigits(trimmed.drop("হিসাব ".length).trim()))
        }

        // 11. Rewrite / Tone / Grammar / Shorten / Expand / Summarize / Explain (EN + Bangla + Banglish)
        when {
            lower in setOf(
                "rewrite formal", "make formal", "make this formal", "make it formal",
                "make this email formal", "make this message formal",
                "formal koro", "formal kore dao", "eta formal kore dao", "ei message ta formal kore dao",
                "ফর্মাল করো", "ফর্মাল কর", "ইমেইলটা ফর্মাল করো", "মেসেজটা ফর্মাল করো",
                "এই মেসেজটা formal করে দাও", "এই লেখাটা formal করে দাও"
            ) -> return VoiceCommand.VoiceRewrite("Formal", "")
            lower in setOf(
                "rewrite professionally", "rewrite this professionally", "make professional",
                "make this professional", "make it professional", "make this email professional",
                "make this message professional", "professional koro", "professional kore dao",
                "eta professional koro", "eta professional kore dao", "ei message ta professional kore dao",
                "ei lekhata professional kore dao", "প্রফেশনাল করো", "প্রফেশনাল করে দাও",
                "এই লেখাটা প্রফেশনাল করে দাও", "এই মেসেজটা প্রফেশনাল করে দাও",
                "এই মেসেজটা professional করে দাও", "এই লেখাটা professional করে দাও",
                "মেসেজটা professional করে দাও", "এটা professional করে দাও"
            ) -> return VoiceCommand.VoiceRewrite("Professional", "")
            lower in setOf(
                "make polite", "make it polite", "make this polite", "make this message polite",
                "make this email polite", "polite koro", "polite kore dao",
                "এই মেসেজটা polite করে দাও", "এটা polite করে দাও", "ভদ্রভাবে লেখো"
            ) -> return VoiceCommand.VoiceRewrite("Polite", "")
            lower in setOf(
                "make friendly", "make it friendly", "make this friendly", "make this message friendly",
                "friendly koro", "friendly kore dao", "এই মেসেজটা friendly করে দাও", "এটা friendly করে দাও"
            ) -> return VoiceCommand.VoiceRewrite("Friendly", "")
            lower in setOf(
                "make shorter", "make it shorter", "make this shorter", "shorten", "shorten this",
                "short koro", "short kore dao", "eta short koro", "eta short kore dao",
                "ei message ta short kore dao", "এই মেসেজটা short করে দাও", "এই লেখাটা short করে দাও",
                "ছোট করো", "মেসেজটা ছোট করো", "লেখাটা ছোট করো", "সংক্ষেপে লেখো", "সংক্ষিপ্ত করো"
            ) -> return VoiceCommand.VoiceRewrite("Shorten", "")
            lower in setOf("expand", "expand this", "make it longer", "make this longer", "boro koro", "বড় করো", "বিস্তারিত লেখো") ->
                return VoiceCommand.VoiceRewrite("Expand", "")
            lower in setOf("summarize", "summarize this", "summary koro", "সারাংশ করো", "সারাংশ দাও") ->
                return VoiceCommand.VoiceRewrite("Summarize", "")
            lower in setOf("explain", "explain this", "ব্যাখ্যা করো", "বুঝিয়ে দাও") ->
                return VoiceCommand.VoiceRewrite("Explain", "")
            lower.startsWith("rewrite formal ") ->
                return VoiceCommand.VoiceRewrite("Formal", sanitizeOptionalPayload(trimmed.drop("rewrite formal ".length)))
            lower.startsWith("rewrite professionally ") ->
                return VoiceCommand.VoiceRewrite("Professional", sanitizeOptionalPayload(trimmed.drop("rewrite professionally ".length)))
            lower in setOf(
                "rewrite", "rewrite this", "rewrite it", "rewrite this text", "rewrite the text",
                "rewrite this message", "rewrite the message", "পুনরা\u09DF লেখো", "পুনরা\u09DF লেখ",
                "লেখাটা সুন্দর করো", "লেখাটা সুন্দর করে দাও", "সুন্দর করে লেখো"
            ) -> return VoiceCommand.VoiceRewrite("Rewrite", "")
            lower.startsWith("rewrite ") ->
                return VoiceCommand.VoiceRewrite("Rewrite", sanitizeOptionalPayload(trimmed.drop("rewrite ".length)))
            lower in setOf(
                "fix grammar", "grammar fix", "grammar check", "fix spelling", "fix my grammar",
                "fix this", "polish this", "polish kore dao", "eta polish kore dao",
                "এই মেসেজটা polish করে দাও", "এই লেখাটা polish করে দাও",
                "grammar thik koro", "thik kore dao", "eta thik kore dao",
                "eta thik koro", "banan thik koro", "বানান ঠিক করো", "বানান ঠিক কর",
                "বানানগুলো ঠিক করে দাও", "ভুলগুলো ঠিক করে দাও",
                "ঠিক করে দাও", "এই লেখাটা ঠিক করে দাও", "লেখাটা ঠিক করে দাও", "এটা ঠিক করে দাও"
            ) || (!isNarrativeOrQuestion && wordCount <= 5 && lower.length <= 36 &&
                Regex("""^(?:এটা|এই\s+লেখা(?:টা)?|এই\s+মেসেজ(?:টা)?|বানান(?:টা|গুলো)?|ভুল(?:গুলো)?|গ্রামার|grammar|spelling)\s+(?:ঠিক\s+করে\s+দাও|ঠিক\s+করো|thik\s+kore\s+dao)$""").matches(lower)) ->
                return VoiceCommand.VoiceRewrite("Grammar & Spelling", "")
        }

        // 12. Search Vault (guard against generic narrative "search is broken" / "search engines")
        when {
            lower.startsWith("search vault ") ->
                return VoiceCommand.VoiceSearch(trimmed.drop("search vault ".length).trim())
            lower.startsWith("search for ") ->
                return VoiceCommand.VoiceSearch(trimmed.drop("search for ".length).trim())
            lower.startsWith("vault e khojo ") ->
                return VoiceCommand.VoiceSearch(trimmed.drop("vault e khojo ".length).trim())
            lower.startsWith("note khojo ") ->
                return VoiceCommand.VoiceSearch(trimmed.drop("note khojo ".length).trim())
            lower.startsWith("নোট খোঁজো ") ->
                return VoiceCommand.VoiceSearch(trimmed.drop("নোট খোঁজো ".length).trim())
            lower.startsWith("search ") -> {
                val query = trimmed.drop("search ".length).trim()
                val ql = query.lowercase()
                if (query.isNotBlank() &&
                    !ql.startsWith("is ") && !ql.startsWith("was ") && !ql.startsWith("are ") &&
                    !ql.startsWith("engine") && !ql.startsWith("bar") && !ql.startsWith("result")
                ) {
                    return VoiceCommand.VoiceSearch(query)
                }
            }
        }

        // 13. Translate (supports EN "from X to Y" / "into" / "to", Banglish, and Bangla ট্রান্সলেট/অনুবাদ)
        val fromToTranslate = Regex("""^translate\s+(?:from\s+)?(?:bangla|bengali|english|hindi|arabic|banglish)\s+(?:to|into)\s+([a-z]+)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(trimmed)
        if (fromToTranslate != null) {
            val lang = fromToTranslate.groupValues[1].replaceFirstChar { it.uppercase() }
            val payload = sanitizeOptionalPayload(fromToTranslate.groupValues[2])
            return VoiceCommand.TranslateText(lang, payload)
        }
        val normalizedEnTranslate = Regex("""^translate\s+(?:(?:this|the|that)\s+(?:text|message|sentence|draft|paragraph|line|note)\s+|(?:this|it|that)\s+)?(?:to|into)\s+([a-z]+)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(trimmed)
        if (normalizedEnTranslate != null) {
            val lang = normalizedEnTranslate.groupValues[1].replaceFirstChar { it.uppercase() }
            val payload = sanitizeOptionalPayload(normalizedEnTranslate.groupValues[2])
            return VoiceCommand.TranslateText(lang, payload)
        }
        when {
            lower in setOf(
                "bangla te translate koro", "bangla te translate kore dao", "eta bangla te translate koro",
                "eta bangla te translate kore dao", "banglay translate koro", "banglay translate kore dao",
                "banglay onubad koro", "banglay likho", "bangla te likho",
                "bangla তে অনুবাদ করো", "bangla তে ট্রান্সলেট করো", "ইংরেজি থেকে বাংলা অনুবাদ করো",
                "ইংরেজি থেকে বাংলা\u09DF অনুবাদ করো", "বাংলা\u09DF ট্রান্সলেট করো", "বাংলাতে ট্রান্সলেট করো",
                "এটা বাংলা\u09DF ট্রান্সলেট করো", "এটা বাংলাতে ট্রান্সলেট করো"
            ) -> return VoiceCommand.TranslateText("Bangla", "")
            lower.startsWith("bangla te translate koro ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("bangla te translate koro ".length).trim())
            lower.startsWith("bangla te translate kore dao ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("bangla te translate kore dao ".length).trim())
            lower in setOf(
                "english e translate koro", "english e translate kore dao", "eta english e translate koro",
                "eta english e translate kore dao", "english translate koro", "english e onubad koro",
                "english এ অনুবাদ করো", "english এ ট্রান্সলেট করো", "বাংলা থেকে ইংরেজি অনুবাদ করো",
                "বাংলা থেকে ইংরেজিতে অনুবাদ করো", "ইংরেজিতে ট্রান্সলেট করো", "এটা ইংরেজিতে ট্রান্সলেট করো"
            ) -> return VoiceCommand.TranslateText("English", "")
            lower.startsWith("english e translate koro ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("english e translate koro ".length).trim())
            lower.startsWith("english e translate kore dao ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("english e translate kore dao ".length).trim())
            lower in setOf(
                "ইংরেজিতে অনুবাদ করো", "ইংরেজিতে অনুবাদ করে দাও", "এটা ইংরেজিতে অনুবাদ করো",
                "এই লেখাটা ইংরেজিতে অনুবাদ করো", "এই লেখাটা ইংরেজিতে অনুবাদ করে দাও",
                "লেখাটা ইংরেজিতে অনুবাদ করো", "এই টেক্সটটা ইংরেজিতে অনুবাদ করো",
                "এই মেসেজটা ইংরেজিতে অনুবাদ করো", "এই লেখা ইংরেজিতে অনুবাদ করো"
            ) -> return VoiceCommand.TranslateText("English", "")
            lower.startsWith("ইংরেজিতে অনুবাদ করো ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("ইংরেজিতে অনুবাদ করো ".length).trim())
            lower.startsWith("ইংরেজিতে অনুবাদ করে দাও ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("ইংরেজিতে অনুবাদ করে দাও ".length).trim())
            lower in setOf(
                "বাংলা\u09DF অনুবাদ করো", "বাংলা\u09DF অনুবাদ করে দাও", "এটা বাংলা\u09DF অনুবাদ করো",
                "এই লেখাটা বাংলা\u09DF অনুবাদ করো", "এই লেখাটা বাংলা\u09DF অনুবাদ করে দাও",
                "লেখাটা বাংলা\u09DF অনুবাদ করো", "এই টেক্সটটা বাংলা\u09DF অনুবাদ করো",
                "এই মেসেজটা বাংলা\u09DF অনুবাদ করো", "এই লেখা বাংলা\u09DF অনুবাদ করো",
                "বাংলাতে অনুবাদ করো", "বাংলাতে অনুবাদ করে দাও"
            ) -> return VoiceCommand.TranslateText("Bangla", "")
            lower.startsWith("বাংলা\u09DF অনুবাদ করো ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("বাংলা\u09DF অনুবাদ করো ".length).trim())
            lower.startsWith("বাংলা\u09DF অনুবাদ করে দাও ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("বাংলা\u09DF অনুবাদ করে দাও ".length).trim())
            lower in setOf(
                "banglish এ অনুবাদ করো", "বাংলিশে অনুবাদ করো", "এই লেখাটা বাংলিশে অনুবাদ করো",
                "এটা বাংলিশে অনুবাদ করো", "banglish e translate koro", "eta banglish e translate koro"
            ) -> return VoiceCommand.TranslateText("Banglish", "")
            lower in setOf("হিন্দিতে অনুবাদ করো", "হিন্দিতে অনুবাদ করে দাও", "এই লেখাটা হিন্দিতে অনুবাদ করো", "হিন্দিতে ট্রান্সলেট করো") ->
                return VoiceCommand.TranslateText("Hindi", "")
            lower in setOf("আরবিতে অনুবাদ করো", "আরবিতে অনুবাদ করে দাও", "এই লেখাটা আরবিতে অনুবাদ করো", "আরবিতে ট্রান্সলেট করো") ->
                return VoiceCommand.TranslateText("Arabic", "")
        }

        return null
    }

    fun applyVoicePunctuation(spoken: String): String {
        val norm = normalizeForMatch(spoken)
        return norm
            .replace(Regex("(?<=^|\\s)comma(?!\\s+(?:splice|separated|delimited|operator|in)\\b)\\b", RegexOption.IGNORE_CASE), ",")
            .replace(Regex("(?<=^|\\s)period(?!\\s+(?:of|is|was|in|for|from|after|before|between|time|table)\\b)\\b", RegexOption.IGNORE_CASE), ".")
            .replace(Regex("(?<=^|\\s)full\\s*stop\\b", RegexOption.IGNORE_CASE), ".")
            .replace(Regex("(?<=^|\\s)question\\s+mark\\b", RegexOption.IGNORE_CASE), "?")
            .replace(Regex("(?<=^|\\s)exclamation\\s+mark\\b", RegexOption.IGNORE_CASE), "!")
            .replace(Regex("(?<!brand\\s)\\s*\\bnew\\s+line\\b(?!\\s+(?:of|is|was|in|for|at|on)\\b)\\s*", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("(?<=^|\\s)কমা(?=\\s|\$)"), ",")
            .replace(Regex("(?<=^|\\s)দাঁ[ড়]ি(?=\\s|\$)"), "।")
            .replace(Regex("(?<=^|\\s)ফুল\\s*স্টপ(?=\\s|\$)"), ".")
            .replace(Regex("(?<=^|\\s)প্রশ্নবোধক\\s+চিহ্ন(?=\\s|\$)"), "?")
            .replace(Regex("(?<=^|\\s)আশ্চর্যবোধক\\s+চিহ্ন(?=\\s|\$)"), "!")
            .replace(Regex("\\s*নতুন\\s+লাইন\\s*"), "\n")
            .replace(Regex("\\s+([,.?!।])"), "$1")
            .replace(Regex(" *\\n *"), "\n")
            .trim()
    }

    private val isolatedFillerRegex = Regex(
        """(?i)(?:^|\s)(?:um+|uh+|uhm+|erm+|hmm+|আহ+|উম+|ই\u09DFে)(?=\s|$)"""
    )
    private val enImmediateStutterRegex = Regex(
        """\b(i|you|we|they|he|she|it|the|a|an|to|is|am|are|was|were|will|can|do|please|want|need|my|this)\s+\1\b""",
        RegexOption.IGNORE_CASE
    )
    private val bnPronounStutterRegex = Regex(
        """(?<=^|\s)(আমি|তুমি|আপনি|আমরা|সে|তিনি|এটা|ওটা|এই|ওই|মানে|তো|যে)(?:\s+\1)+(?=\s|$)"""
    )
    private val bengaliCharRegex = Regex("""[\u0980-\u09FF]""")

    /**
     * Deterministic, meaning-preserving cleanup for real imperfect speech:
     * removes pure isolated hesitation noises and accidental pronoun/function-word stutters
     * while preserving intentional reduplication (e.g., "ভালো ভালো", "ধীরে ধীরে", "বার বার").
     */
    fun cleanImperfectDictation(raw: String, preferBanglish: Boolean = false): String {
        val punctuated = applyVoicePunctuation(raw)
        if (punctuated.isBlank()) return ""
        var cleaned = punctuated
            .replace(isolatedFillerRegex, " ")
            .replace(enImmediateStutterRegex, "$1")
            .replace(bnPronounStutterRegex, "$1")
            .replace(multiSpaceRegex, " ")
            .trim()
        if (cleaned.isBlank()) cleaned = punctuated
        return if (preferBanglish && bengaliCharRegex.containsMatchIn(cleaned)) {
            com.example.core.language.BanglishTransliterator.toBanglish(cleaned)
        } else {
            cleaned
        }
    }

    /**
     * Returns true when real SpeechRecognizer N-best output benefits from fast
     * meaning-preserving Gemini disambiguation (multiple distinct candidates,
     * hesitation/stutter cues, Banglish transliteration, or multi-word utterances).
     */
    fun shouldRefineWithAi(candidates: List<String>, rawText: String, preferBanglish: Boolean): Boolean {
        val distinct = candidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (distinct.isEmpty()) return false
        if (preferBanglish) return true
        if (distinct.size > 1) return true
        if (isolatedFillerRegex.containsMatchIn(rawText) ||
            enImmediateStutterRegex.containsMatchIn(rawText) ||
            bnPronounStutterRegex.containsMatchIn(rawText)
        ) {
            return true
        }
        return false
    }
}

internal interface SpeechRecognizerClient {
    fun setRecognitionListener(listener: RecognitionListener)
    fun startListening(intent: Intent)
    fun cancel()
    fun destroy()
}

private class AndroidSpeechRecognizerClient(
    private val delegate: SpeechRecognizer
) : SpeechRecognizerClient {
    override fun setRecognitionListener(listener: RecognitionListener) = delegate.setRecognitionListener(listener)
    override fun startListening(intent: Intent) = delegate.startListening(intent)
    override fun cancel() = delegate.cancel()
    override fun destroy() = delegate.destroy()
}

class SpeechAndTtsManager(private val context: Context) {

    enum class AudioRouteKind { SPEAKER, WIRED, BLUETOOTH }

    private val _voiceState = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
    val voiceState: StateFlow<VoiceUiState> = _voiceState.asStateFlow()

    private val _isMicActive = MutableStateFlow(false)
    val isMicActive: StateFlow<Boolean> = _isMicActive.asStateFlow()

    private val _sessionPhase = MutableStateFlow(VoiceSessionPhase.IDLE)
    val sessionPhase: StateFlow<VoiceSessionPhase> = _sessionPhase.asStateFlow()

    private val _isTtsSpeaking = MutableStateFlow(false)
    val isTtsSpeaking: StateFlow<Boolean> = _isTtsSpeaking.asStateFlow()

    private val _ttsCompletionCounter = MutableStateFlow(0L)
    val ttsCompletionCounter: StateFlow<Long> = _ttsCompletionCounter.asStateFlow()

    private val _audioRouteState = MutableStateFlow(AudioRouteKind.SPEAKER)
    val audioRouteState: StateFlow<AudioRouteKind> = _audioRouteState.asStateFlow()

    private var speechRecognizer: SpeechRecognizerClient? = null
    private var tts: TextToSpeech? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager: AudioManager? = runCatching {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }.getOrNull()
    private val audioFocusLock = Any()
    private val ttsStateLock = Any()
    private var focusRequest: AudioFocusRequest? = null
    private var audioDeviceCallbackRegistered = false
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshAudioRouteState("added")
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshAudioRouteState("removed")
        }
    }

    init {
        registerAudioDeviceCallback()
    }

    @Volatile
    private var ttsReady = false
    @Volatile
    private var listenGeneration = 0L
    @Volatile
    private var ttsGeneration = 0L
    @Volatile
    private var activeUtteranceId: String? = null
    @Volatile
    private var pendingPreSpeechRetry: Boolean = false
    @Volatile
    private var stoppedByUser = false
    @Volatile
    private var lastRecognizedErrorCode: Int? = null
    @Volatile
    private var configuredLanguageTag: String = "en-US"
    @Volatile
    private var configuredSilenceTimeoutMs: Long = 5_000L
    @Volatile
    private var configuredAutoStopEnabled: Boolean = true
    @Volatile
    private var activeSilenceGeneration: Long = 0L
    @Volatile
    private var speechStarted: Boolean = false
    @Volatile
    private var silenceCountdownArmed: Boolean = false
    @Volatile
    private var receivedRmsEvent: Boolean = false
    @Volatile
    private var lastRmsAboveThreshold: Boolean = false
    @Volatile
    private var consecutiveHighRmsFrames: Int = 0
    @Volatile
    private var lastPartialTranscript: String = ""
    @Volatile
    private var preSpeechRetryCount: Int = 0
    @Volatile
    private var maxPreSpeechRetries: Int = 2
    @Volatile
    private var activeRetryGeneration: Long = 0L
    @Volatile
    private var activeProcessingGeneration: Long = 0L

    private fun runOnMain(block: () -> Unit) {
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                block()
            } else {
                mainHandler.post { runCatching(block) }
            }
        } catch (t: Throwable) {
            VoicePipelineLog.record("VOICE_MAIN_POST_ERR", t.javaClass.simpleName)
        }
    }

    // Testable hooks (default strictly to real Android SDK calls in production)
    private var recognizerFactory: (Context) -> SpeechRecognizerClient = { ctx ->
        AndroidSpeechRecognizerClient(SpeechRecognizer.createSpeechRecognizer(ctx))
    }
    private var recognitionAvailabilityChecker: (Context) -> Boolean = { SpeechRecognizer.isRecognitionAvailable(it) }
    private var micPermissionChecker: (Context) -> Boolean = {
        ContextCompat.checkSelfPermission(it, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    private var phoneCallChecker: () -> Boolean = {
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    }
    private var activeListenerForTest: RecognitionListener? = null

    internal fun configureTestHooks(
        recognizerFactory: ((Context) -> SpeechRecognizerClient)? = null,
        availabilityChecker: ((Context) -> Boolean)? = null,
        permissionChecker: ((Context) -> Boolean)? = null,
        phoneCallChecker: (() -> Boolean)? = null
    ) {
        if (recognizerFactory != null) this.recognizerFactory = recognizerFactory
        if (availabilityChecker != null) this.recognitionAvailabilityChecker = availabilityChecker
        if (permissionChecker != null) this.micPermissionChecker = permissionChecker
        if (phoneCallChecker != null) this.phoneCallChecker = phoneCallChecker
    }

    internal fun currentListenerForTest(): RecognitionListener? = activeListenerForTest

    val lastErrorCode: Int? get() = lastRecognizedErrorCode
    fun hasSpeechStarted(): Boolean = speechStarted

    private data class PendingSpeech(
        val text: String,
        val localeTag: String,
        val pitch: Float,
        val speechRate: Float,
        val voiceProfileName: String? = null
    )

    @Volatile
    private var pendingSpeak: PendingSpeech? = null

    private val silenceTimeoutRunnable = Runnable {
        val gen = activeSilenceGeneration
        // CRITICAL: Never stop listening via silence timeout BEFORE speech has actually been detected!
        if (!configuredAutoStopEnabled || !speechStarted || gen != listenGeneration || stoppedByUser) {
            return@Runnable
        }
        val state = _voiceState.value
        if (state is VoiceUiState.Listening || state is VoiceUiState.PartialResult) {
            silenceCountdownArmed = false
            val rescuedPartial = lastPartialTranscript.trim()
            cancelAllTimers()
            stoppedByUser = true
            listenGeneration++
            destroyRecognizer()
            _isMicActive.value = false
            VoicePipelineLog.record(
                "MIC_SILENCE_TIMEOUT",
                "Auto-stopped after ${configuredSilenceTimeoutMs}ms post-speech silence (partialLen=${rescuedPartial.length})"
            )
            if (rescuedPartial.isNotEmpty()) {
                _sessionPhase.value = VoiceSessionPhase.PROCESSING
                _voiceState.value = VoiceUiState.Processing
                deliverTranscript(listOf(rescuedPartial))
            } else {
                _sessionPhase.value = VoiceSessionPhase.IDLE
                _voiceState.value = VoiceUiState.Idle
            }
        }
    }

    private val preSpeechRetryRunnable = Runnable {
        pendingPreSpeechRetry = false
        val gen = activeRetryGeneration
        if (gen != listenGeneration || stoppedByUser || speechStarted) {
            return@Runnable
        }
        VoicePipelineLog.record("MIC_PRE_SPEECH_RETRY", "Restarting recognizer (attempt=$preSpeechRetryCount)")
        createAndStartRecognizer(
            gen = gen,
            languageTag = configuredLanguageTag,
            autoStopEnabled = configuredAutoStopEnabled
        )
    }

    private val processingWatchdogRunnable = Runnable {
        val gen = activeProcessingGeneration
        if (gen != listenGeneration || stoppedByUser) return@Runnable
        if (_voiceState.value !is VoiceUiState.Processing) return@Runnable
        val rescuedPartial = lastPartialTranscript.trim()
        stoppedByUser = true
        listenGeneration++
        destroyRecognizer()
        _isMicActive.value = false
        if (rescuedPartial.isNotEmpty()) {
            VoicePipelineLog.record("MIC_PROCESSING_RESCUE", "Delivered partial len=${rescuedPartial.length}")
            deliverTranscript(listOf(rescuedPartial))
        } else {
            _sessionPhase.value = VoiceSessionPhase.IDLE
            _voiceState.value = VoiceUiState.Idle
            VoicePipelineLog.record("MIC_PROCESSING_TIMEOUT", "Returned cleanly to Speak Now")
        }
    }

    private val readyWatchdogRunnable = Runnable {
        val gen = activeReadyGeneration
        if (gen != listenGeneration || stoppedByUser) return@Runnable
        if (_voiceState.value !is VoiceUiState.Starting) return@Runnable
        cancelAllTimers()
        stoppedByUser = true
        listenGeneration++
        destroyRecognizer()
        _isMicActive.value = false
        _sessionPhase.value = VoiceSessionPhase.IDLE
        VoicePipelineLog.record("MIC_READY_TIMEOUT", "onReadyForSpeech never arrived within ${READY_WATCHDOG_MS}ms")
        _voiceState.value = VoiceUiState.Error(
            "SPEECH_RECOGNIZER_UNAVAILABLE: Speech engine did not become ready. Check Google/Speech Services and retry."
        )
    }

    private val bargeInStartRunnable = Runnable {
        val gen = activeBargeInGeneration
        pendingBargeInStart = false
        if (gen != listenGeneration || stoppedByUser) return@Runnable
        createAndStartRecognizer(
            gen = gen,
            languageTag = configuredLanguageTag,
            autoStopEnabled = configuredAutoStopEnabled
        )
    }

    @Volatile
    private var activeReadyGeneration: Long = 0L
    @Volatile
    private var activeBargeInGeneration: Long = 0L
    @Volatile
    private var pendingBargeInStart: Boolean = false

    private fun armSilenceCountdown(gen: Long) {
        if (!configuredAutoStopEnabled || !speechStarted || gen != listenGeneration || stoppedByUser) return
        if (silenceCountdownArmed) return
        silenceCountdownArmed = true
        activeSilenceGeneration = gen
        _sessionPhase.value = VoiceSessionPhase.SILENCE_COUNTDOWN
        mainHandler.removeCallbacks(silenceTimeoutRunnable)
        mainHandler.postDelayed(silenceTimeoutRunnable, configuredSilenceTimeoutMs)
    }

    private fun restartSilenceCountdown(gen: Long) {
        if (!configuredAutoStopEnabled || !speechStarted || gen != listenGeneration || stoppedByUser) return
        silenceCountdownArmed = true
        activeSilenceGeneration = gen
        _sessionPhase.value = VoiceSessionPhase.SILENCE_COUNTDOWN
        mainHandler.removeCallbacks(silenceTimeoutRunnable)
        mainHandler.postDelayed(silenceTimeoutRunnable, configuredSilenceTimeoutMs)
    }

    private fun cancelSilenceTimer() {
        silenceCountdownArmed = false
        mainHandler.removeCallbacks(silenceTimeoutRunnable)
    }

    private fun cancelAllTimers() {
        cancelSilenceTimer()
        pendingBargeInStart = false
        pendingPreSpeechRetry = false
        mainHandler.removeCallbacks(bargeInStartRunnable)
        mainHandler.removeCallbacks(preSpeechRetryRunnable)
        mainHandler.removeCallbacks(processingWatchdogRunnable)
        mainHandler.removeCallbacks(readyWatchdogRunnable)
    }

    private fun destroyRecognizer() {
        activeListenerForTest = null
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (e: Throwable) {
            VoicePipelineLog.record("MIC_DESTROY_ERR", e.javaClass.simpleName)
        }
        speechRecognizer = null
    }

    private fun deliverTranscript(candidates: List<String>) {
        val cleanCandidates = candidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val strippedForCmd = cleanCandidates.map { VoiceCommandParser.stripTrailingSpokenPunctuation(it).ifBlank { it } }
        val (selectedCmdText, cmd) = VoiceCommandParser.parseBest(strippedForCmd)
        val selected = if (cmd != null) selectedCmdText else cleanCandidates.firstOrNull().orEmpty()
        if (selected.isBlank()) {
            VoicePipelineLog.record("MIC_EMPTY", "Empty transcript")
            _sessionPhase.value = VoiceSessionPhase.IDLE
            _voiceState.value = VoiceUiState.Error("No speech recognized.")
        } else {
            val rescued = cleanCandidates.firstOrNull() != selected
            val formatted = if (cmd == null) VoiceCommandParser.applyVoicePunctuation(selected) else selected
            VoicePipelineLog.record(
                "MIC_RESULT",
                "intent=${cmd?.let { it::class.simpleName } ?: "Dictation"} lang=$configuredLanguageTag cands=${cleanCandidates.size} len=${formatted.length} rescued=$rescued"
            )
            _sessionPhase.value = VoiceSessionPhase.IDLE
            _voiceState.value = VoiceUiState.FinalResult(formatted, cmd, rawCandidates = cleanCandidates)
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        // AudioFocus is held strictly for TTS playback. SpeechRecognizer manages its own audio focus
        // (and Google Speech Services itself requests AUDIOFOCUS_GAIN_TRANSIENT when starting!),
        // so transient focus loss MUST NOT cancel an active microphone session.
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            VoicePipelineLog.record("AUDIO_FOCUS_LOST", "Paused TTS only ($change)")
            if (Looper.myLooper() == Looper.getMainLooper()) {
                stopSpeaking()
            } else {
                mainHandler.post { stopSpeaking() }
            }
        }
    }

    fun isInPhoneCall(): Boolean = phoneCallChecker()

    private fun registerAudioDeviceCallback() {
        if (audioDeviceCallbackRegistered) return
        runCatching {
            val am = audioManager ?: return@runCatching
            am.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            audioDeviceCallbackRegistered = true
            refreshAudioRouteState("init")
        }
    }

    private fun unregisterAudioDeviceCallback() {
        if (!audioDeviceCallbackRegistered) return
        runCatching {
            audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
        }
        audioDeviceCallbackRegistered = false
    }

    private fun refreshAudioRouteState(reason: String) {
        val next = detectAudioRoute()
        val prev = _audioRouteState.value
        _audioRouteState.value = next
        if (prev != next) {
            VoicePipelineLog.record("BT_ROUTE_CHANGED", "$prev -> $next ($reason)")
        }
    }

    private fun detectAudioRoute(): AudioRouteKind {
        val am = audioManager ?: return AudioRouteKind.SPEAKER
        return runCatching {
            if (hasBluetoothAudioRoute()) {
                AudioRouteKind.BLUETOOTH
            } else {
                val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val hasWired = outputs.any {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                if (hasWired) AudioRouteKind.WIRED else AudioRouteKind.SPEAKER
            }
        }.getOrDefault(AudioRouteKind.SPEAKER)
    }

    fun hasBluetoothAudioRoute(): Boolean {
        val am = audioManager ?: return false
        return runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val isBtType: (AudioDeviceInfo) -> Boolean = { info ->
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (info.type == AudioDeviceInfo.TYPE_BLE_HEADSET || info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
            }
            val commDeviceBt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.communicationDevice?.let(isBtType) == true
            } else {
                false
            }
            @Suppress("DEPRECATION")
            am.isBluetoothScoOn || commDeviceBt || outputs.any(isBtType) || inputs.any(isBtType)
        }.getOrDefault(false)
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        return synchronized(audioFocusLock) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        synchronized(audioFocusLock) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusListener)
            }
        }
    }

    fun initTts() {
        if (tts != null) return
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (tts == null) return@TextToSpeech
                ttsReady = (status == TextToSpeech.SUCCESS)
                if (ttsReady) {
                    runCatching {
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        val accepted = synchronized(ttsStateLock) {
                            if (utteranceId == null || activeUtteranceId == null || utteranceId != activeUtteranceId) {
                                false
                            } else {
                                _isTtsSpeaking.value = true
                                true
                            }
                        }
                        if (!accepted) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onStart")
                            return
                        }
                        VoicePipelineLog.record("TTS_START", utteranceId.orEmpty())
                    }

                    override fun onDone(utteranceId: String?) {
                        val accepted = synchronized(ttsStateLock) {
                            if (utteranceId == null || activeUtteranceId == null || utteranceId != activeUtteranceId) {
                                false
                            } else {
                                activeUtteranceId = null
                                _isTtsSpeaking.value = false
                                _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
                                true
                            }
                        }
                        if (!accepted) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onDone")
                            return
                        }
                        if (!isListening()) abandonAudioFocus()
                        VoicePipelineLog.record("TTS_DONE", utteranceId.orEmpty())
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        val accepted = synchronized(ttsStateLock) {
                            if (utteranceId == null || activeUtteranceId == null || utteranceId != activeUtteranceId) {
                                false
                            } else {
                                activeUtteranceId = null
                                _isTtsSpeaking.value = false
                                _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
                                true
                            }
                        }
                        if (!accepted) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onError")
                            return
                        }
                        if (!isListening()) abandonAudioFocus()
                        VoicePipelineLog.record("TTS_ERROR", "utterance=${utteranceId.orEmpty()}")
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        val accepted = synchronized(ttsStateLock) {
                            if (utteranceId == null || activeUtteranceId == null || utteranceId != activeUtteranceId) {
                                false
                            } else {
                                activeUtteranceId = null
                                _isTtsSpeaking.value = false
                                _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
                                true
                            }
                        }
                        if (!accepted) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onErrorCode")
                            return
                        }
                        if (!isListening()) abandonAudioFocus()
                        VoicePipelineLog.record("TTS_ERROR", "code=$errorCode")
                    }
                })
                    }
                }
                val queued = pendingSpeak
                pendingSpeak = null
                if (ttsReady && queued != null) {
                    speakImmediate(queued.text, queued.localeTag, queued.pitch, queued.speechRate, queued.voiceProfileName)
                } else if (!ttsReady && queued != null) {
                    _isTtsSpeaking.value = false
                    VoicePipelineLog.record("TTS_ERROR", "Init failed (status=$status)")
                    _voiceState.value = VoiceUiState.Error("Text-to-Speech engine failed to initialize.")
                }
            }
        } catch (t: Throwable) {
            tts = null
            ttsReady = false
            pendingSpeak = null
            _isTtsSpeaking.value = false
            VoicePipelineLog.record("TTS_INIT_CRASH_PREVENTED", t.javaClass.simpleName)
        }
    }

    private fun selectPreferredVoice(engine: TextToSpeech, targetLocale: Locale, voiceProfileName: String?) {
        if (voiceProfileName.isNullOrBlank()) return
        val wantFemale = voiceProfileName.equals("NATURAL_FEMALE", ignoreCase = true) ||
            voiceProfileName.equals("SOFT", ignoreCase = true)
        val wantMale = voiceProfileName.equals("NATURAL_MALE", ignoreCase = true)
        if (!wantFemale && !wantMale) return
        val targetLang = targetLocale.language.lowercase(Locale.ROOT)
        val available = runCatching { engine.voices }.getOrNull()?.filter { voice ->
            voice.locale?.language?.lowercase(Locale.ROOT) == targetLang && !voice.isNetworkConnectionRequired
        }.orEmpty()
        if (available.isEmpty()) return
        val hints = if (wantFemale) listOf("female", "woman", "-f0", "_f0", "-f-", "_f-", "sfg", "tpd", "sfb")
        else listOf("male", "man", "-m0", "_m0", "-m-", "_m-", "tpf", "iom", "iob")
        val matched = available.firstOrNull { v ->
            val name = v.name.lowercase(Locale.ROOT)
            val feats = v.features.orEmpty().joinToString(" ").lowercase(Locale.ROOT)
            if (wantMale && (name.contains("female") || feats.contains("female") || name.contains("woman"))) {
                false
            } else {
                hints.any { h -> name.contains(h) || feats.contains(h) }
            }
        }
        if (matched != null) {
            runCatching {
                engine.voice = matched
                VoicePipelineLog.record("TTS_VOICE_SELECTED", "profile=$voiceProfileName voice=${matched.name}")
            }
        }
    }

    private fun speakImmediate(
        text: String,
        localeTag: String,
        pitch: Float = 1.0f,
        speechRate: Float = 1.0f,
        voiceProfileName: String? = null
    ) {
        if (isInPhoneCall()) {
            VoicePipelineLog.record("TTS_BLOCKED", "Active phone call")
            synchronized(ttsStateLock) { _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L }
            if (!isListening()) {
                _voiceState.value = VoiceUiState.Error("TTS paused during an active call.")
            }
            return
        }
        val engine = tts ?: return
        try {
            val normalizedTag = if (localeTag.equals("bn-Latn", ignoreCase = true)) "en-US" else localeTag
            val requested = Locale.forLanguageTag(normalizedTag)
            var res = engine.setLanguage(requested)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                val baseLang = Locale.forLanguageTag(requested.language)
                res = engine.setLanguage(baseLang)
            }
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                if (requested.language.equals("en", ignoreCase = true)) {
                    VoicePipelineLog.record("TTS_LOCALE_FALLBACK", "Requested=$normalizedTag unavailable, using en-US")
                    res = engine.setLanguage(Locale.US)
                } else {
                    VoicePipelineLog.record("TTS_ERROR", "Missing voice data for $normalizedTag")
                    synchronized(ttsStateLock) { _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L }
                    if (!isListening()) {
                        _voiceState.value = VoiceUiState.Error("TTS voice data not installed for $normalizedTag. Install speech data in Android settings.")
                    }
                    return
                }
            }
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                VoicePipelineLog.record("TTS_ERROR", "No usable TTS voice data")
                synchronized(ttsStateLock) { _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L }
                if (!isListening()) {
                    _voiceState.value = VoiceUiState.Error("TTS voice data unavailable for $normalizedTag.")
                }
                return
            }
            runCatching { selectPreferredVoice(engine, requested, voiceProfileName) }
            engine.setPitch(pitch.coerceIn(0.6f, 1.8f))
            engine.setSpeechRate(speechRate.coerceIn(0.6f, 2.0f))
            requestAudioFocus()
            val uttId = synchronized(ttsStateLock) {
                "sayan_tts_${++ttsGeneration}_${System.currentTimeMillis()}".also { activeUtteranceId = it }
            }
            VoicePipelineLog.record("TTS_SPEAK", "locale=$normalizedTag profile=${voiceProfileName ?: "default"} bt=${hasBluetoothAudioRoute()} len=${text.length}")
            val speakRes = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId)
            if (speakRes == TextToSpeech.SUCCESS) {
                synchronized(ttsStateLock) {
                    if (activeUtteranceId == uttId) _isTtsSpeaking.value = true
                }
            } else {
                synchronized(ttsStateLock) {
                    if (activeUtteranceId == uttId) activeUtteranceId = null
                    _isTtsSpeaking.value = false
                    _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
                }
                abandonAudioFocus()
                VoicePipelineLog.record("TTS_ERROR", "speak failed ($speakRes)")
            }
        } catch (t: Throwable) {
            synchronized(ttsStateLock) {
                activeUtteranceId = null
                _isTtsSpeaking.value = false
                _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
            }
            abandonAudioFocus()
            VoicePipelineLog.record("TTS_SPEAK_ERR", t.javaClass.simpleName)
        }
    }

    fun speak(
        text: String,
        localeTag: String = "en-US",
        pitch: Float = 1.0f,
        speechRate: Float = 1.0f,
        voiceProfileName: String? = null
    ) {
        if (text.isBlank()) return
        if (tts == null || !ttsReady) {
            pendingSpeak = PendingSpeech(text, localeTag, pitch, speechRate, voiceProfileName)
            initTts()
            return
        }
        speakImmediate(text, localeTag, pitch, speechRate, voiceProfileName)
    }

    fun stopSpeaking() {
        val wasSpeaking = synchronized(ttsStateLock) {
            val active = _isTtsSpeaking.value || pendingSpeak != null || activeUtteranceId != null
            ttsGeneration++
            activeUtteranceId = null
            pendingSpeak = null
            _isTtsSpeaking.value = false
            active
        }
        runCatching { tts?.stop() }
        if (!isListening()) abandonAudioFocus()
        if (wasSpeaking) {
            VoicePipelineLog.record("TTS_STOP", "Stopped")
        }
    }

    fun isListening(): Boolean =
        !stoppedByUser && (speechRecognizer != null || pendingBargeInStart || pendingPreSpeechRetry) && (
            _voiceState.value is VoiceUiState.Starting ||
                _voiceState.value is VoiceUiState.Listening ||
                _voiceState.value is VoiceUiState.PartialResult ||
                _voiceState.value is VoiceUiState.Processing
            )

    fun startListening(
        languageTag: String = "en-US",
        silenceTimeoutMs: Long = 5_000L,
        autoStopEnabled: Boolean = true
    ) {
        cancelAllTimers()
        stoppedByUser = false
        speechStarted = false
        receivedRmsEvent = false
        lastRmsAboveThreshold = false
        consecutiveHighRmsFrames = 0
        lastPartialTranscript = ""
        preSpeechRetryCount = 0
        lastRecognizedErrorCode = null
        configuredLanguageTag = languageTag
        configuredSilenceTimeoutMs = silenceTimeoutMs.coerceIn(200L, 30_000L)
        configuredAutoStopEnabled = autoStopEnabled
        val wasTtsActive = _isTtsSpeaking.value || activeUtteranceId != null
        stopSpeaking() // Clean barge-in if TTS was speaking (releases TTS audio focus)
        abandonAudioFocus() // Let SpeechRecognizer acquire its own audio focus without self-canceling!
        val gen = ++listenGeneration
        if (isInPhoneCall()) {
            destroyRecognizer()
            _isMicActive.value = false
            _sessionPhase.value = VoiceSessionPhase.IDLE
            VoicePipelineLog.record("MIC_BLOCKED", "In active call")
            _voiceState.value = VoiceUiState.Error("CALL_ACTIVE_MIC_BLOCKED: Microphone unavailable while a phone call is active.")
            return
        }
        if (!micPermissionChecker(context)) {
            destroyRecognizer()
            _isMicActive.value = false
            _sessionPhase.value = VoiceSessionPhase.IDLE
            VoicePipelineLog.record("MIC_DENIED", "RECORD_AUDIO not granted")
            _voiceState.value = VoiceUiState.Error("MIC_PERMISSION_DENIED: Grant Microphone permission in Sayan Keyboard.")
            return
        }
        if (!recognitionAvailabilityChecker(context)) {
            destroyRecognizer()
            _isMicActive.value = false
            _sessionPhase.value = VoiceSessionPhase.IDLE
            VoicePipelineLog.record("MIC_UNAVAILABLE", "SpeechRecognizer unavailable")
            _voiceState.value = VoiceUiState.Error("SPEECH_RECOGNIZER_UNAVAILABLE: Speech recognition service is not available on this device.")
            return
        }
        if (wasTtsActive) {
            // Allow Android TTS audio track to finish releasing before opening SpeechRecognizer mic
            pendingBargeInStart = true
            activeBargeInGeneration = gen
            _isMicActive.value = false
            _sessionPhase.value = VoiceSessionPhase.WAITING_FOR_SPEECH
            _voiceState.value = VoiceUiState.Starting
            VoicePipelineLog.record("MIC_BARGE_IN_WAIT", "Draining TTS audio for ${BARGE_IN_TTS_DRAIN_MS}ms")
            mainHandler.postDelayed(bargeInStartRunnable, BARGE_IN_TTS_DRAIN_MS)
        } else {
            runOnMain {
                createAndStartRecognizer(
                    gen = gen,
                    languageTag = languageTag,
                    autoStopEnabled = autoStopEnabled
                )
            }
        }
    }

    private fun createAndStartRecognizer(
        gen: Long,
        languageTag: String,
        autoStopEnabled: Boolean
    ) {
        if (gen != listenGeneration || stoppedByUser) return
        try {
            VoicePipelineLog.record(
                "MIC_START",
                "lang=$languageTag timeout=${configuredSilenceTimeoutMs}ms autoStop=$autoStopEnabled retry=$preSpeechRetryCount bt=${hasBluetoothAudioRoute()}"
            )
            destroyRecognizer()
            val recognizer = recognizerFactory(context)
            speechRecognizer = recognizer
            val listener = object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onReadyForSpeech")
                        return
                    }
                    mainHandler.removeCallbacks(readyWatchdogRunnable)
                    VoicePipelineLog.record("MIC_READY", "Ready for speech (waiting for user)")
                    _isMicActive.value = true
                    _voiceState.value = VoiceUiState.Listening
                    // Do NOT start silence timeout here — user has not spoken yet!
                    if (!speechStarted) {
                        _sessionPhase.value = VoiceSessionPhase.WAITING_FOR_SPEECH
                    }
                }
                override fun onBeginningOfSpeech() {
                    if (gen != listenGeneration || stoppedByUser) return
                    mainHandler.removeCallbacks(readyWatchdogRunnable)
                    speechStarted = true
                    _isMicActive.value = true
                    _sessionPhase.value = VoiceSessionPhase.SPEAKING_DETECTED
                    cancelSilenceTimer()
                    VoicePipelineLog.record("MIC_SPEECH_START", "Speech detected")
                }
                override fun onRmsChanged(rmsdB: Float) {
                    if (gen != listenGeneration || stoppedByUser) return
                    if (_voiceState.value is VoiceUiState.Processing) return
                    receivedRmsEvent = true
                    if (rmsdB >= VAD_RMS_THRESHOLD_DB) {
                        consecutiveHighRmsFrames++
                        // Require sustained voice energy so fan/AC pops never falsely arm silence timeout
                        if (speechStarted || consecutiveHighRmsFrames >= VAD_REQUIRED_CONSECUTIVE_FRAMES) {
                            lastRmsAboveThreshold = true
                            if (!speechStarted) {
                                speechStarted = true
                                VoicePipelineLog.record("MIC_VAD_START", "rms=$rmsdB frames=$consecutiveHighRmsFrames")
                            }
                            _sessionPhase.value = VoiceSessionPhase.SPEAKING_DETECTED
                            cancelSilenceTimer()
                        }
                    } else {
                        consecutiveHighRmsFrames = 0
                        lastRmsAboveThreshold = false
                        if (speechStarted && configuredAutoStopEnabled) {
                            // Silence AFTER speech started: arm countdown once (never reset by continuous silence)
                            armSilenceCountdown(gen)
                        }
                    }
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onEndOfSpeech")
                        return
                    }
                    cancelSilenceTimer()
                    mainHandler.removeCallbacks(preSpeechRetryRunnable)
                    _isMicActive.value = false
                    _sessionPhase.value = VoiceSessionPhase.PROCESSING
                    if (_voiceState.value is VoiceUiState.Listening || _voiceState.value is VoiceUiState.PartialResult) {
                        _voiceState.value = VoiceUiState.Processing
                    }
                    activeProcessingGeneration = gen
                    mainHandler.removeCallbacks(processingWatchdogRunnable)
                    mainHandler.postDelayed(processingWatchdogRunnable, 8_000L)
                    VoicePipelineLog.record("MIC_END_OF_SPEECH", "Processing stream")
                }
                override fun onError(error: Int) {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onError=$error")
                        return
                    }
                    cancelAllTimers()
                    val isPreSpeechEmpty = !speechStarted && (
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            error == SpeechRecognizer.ERROR_NO_MATCH
                        )
                    if (isPreSpeechEmpty && preSpeechRetryCount < maxPreSpeechRetries && !stoppedByUser) {
                        preSpeechRetryCount++
                        destroyRecognizer()
                        pendingPreSpeechRetry = true
                        _isMicActive.value = true
                        _sessionPhase.value = VoiceSessionPhase.WAITING_FOR_SPEECH
                        _voiceState.value = VoiceUiState.Listening
                        activeRetryGeneration = gen
                        VoicePipelineLog.record(
                            "MIC_WAIT_FOR_FIRST_SPEECH",
                            "Engine timed out before speech (code=$error); keeping session open retry=$preSpeechRetryCount/$maxPreSpeechRetries"
                        )
                        // Give real Android Speech Services breathing room to release audio before restarting
                        mainHandler.postDelayed(preSpeechRetryRunnable, PRE_SPEECH_RETRY_DELAY_MS)
                        return
                    }

                    // Rescue spoken partial transcript if recognizer emitted ERROR_NO_MATCH after speech started
                    val rescuedPartial = lastPartialTranscript.trim()
                    if (error == SpeechRecognizer.ERROR_NO_MATCH && rescuedPartial.isNotEmpty()) {
                        lastRecognizedErrorCode = null
                        destroyRecognizer()
                        _isMicActive.value = false
                        VoicePipelineLog.record("MIC_PARTIAL_RESCUE", "Rescued partial on NO_MATCH len=${rescuedPartial.length}")
                        deliverTranscript(listOf(rescuedPartial))
                        return
                    }

                    lastRecognizedErrorCode = error
                    destroyRecognizer()
                    _isMicActive.value = false
                    _sessionPhase.value = VoiceSessionPhase.IDLE
                    VoicePipelineLog.record("MIC_ERROR", "code=$error speechStarted=$speechStarted")
                    if (isPreSpeechEmpty) {
                        // Bounded pre-speech window exhausted — stop cleanly back to Speak Now (no endless background mic)
                        _voiceState.value = VoiceUiState.Idle
                        return
                    }
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "AUDIO_ERROR: Audio recording error."
                        SpeechRecognizer.ERROR_CLIENT -> "SPEECH_CLIENT_ERROR: Voice request canceled — tap Speak Now to retry."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "MIC_PERMISSION_DENIED: Microphone permission required."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_ERROR: Speech network error."
                        SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH: No speech recognized. Try again."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RECOGNIZER_BUSY: Recognizer is busy."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT: No speech heard. Tap Speak Now to retry."
                        10 -> "SPEECH_RATE_LIMITED: Voice service is busy — wait a moment and retry." // ERROR_TOO_MANY_REQUESTS (API 31+)
                        11 -> "SPEECH_RECOGNIZER_UNAVAILABLE: Voice service disconnected — tap Speak Now to retry." // ERROR_SERVER_DISCONNECTED (API 31+)
                        12 -> "LANGUAGE_NOT_SUPPORTED ($configuredLanguageTag): Selected voice language is not supported by this phone's speech engine." // ERROR_LANGUAGE_NOT_SUPPORTED (API 31+)
                        13 -> "LANGUAGE_PACK_MISSING ($configuredLanguageTag): Voice language pack not downloaded — install speech data in Android settings." // ERROR_LANGUAGE_UNAVAILABLE (API 31+)
                        else -> "SPEECH_ERROR_$error: Speech recognition error ($error)."
                    }
                    _voiceState.value = VoiceUiState.Error(msg)
                }
                override fun onResults(results: Bundle?) {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onResults")
                        return
                    }
                    cancelAllTimers()
                    lastRecognizedErrorCode = null
                    destroyRecognizer()
                    _isMicActive.value = false
                    val rawCandidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                    val rankedCandidates = if (scores != null && scores.size == rawCandidates.size && rawCandidates.size > 1) {
                        rawCandidates.indices
                            .sortedByDescending { idx -> if (scores[idx].isNaN()) -1f else scores[idx] }
                            .map { rawCandidates[it] }
                    } else {
                        rawCandidates
                    }
                    val fallback = lastPartialTranscript.trim()
                    val effective = if (rankedCandidates.any { it.isNotBlank() }) {
                        rankedCandidates
                    } else if (fallback.isNotEmpty()) {
                        listOf(fallback)
                    } else {
                        emptyList()
                    }
                    deliverTranscript(effective)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onPartialResults")
                        return
                    }
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (partial.isNotBlank()) {
                        speechStarted = true
                        lastPartialTranscript = partial
                        _isMicActive.value = true
                        _voiceState.value = VoiceUiState.PartialResult(partial)
                        if (receivedRmsEvent && lastRmsAboveThreshold) {
                            // User is still actively speaking: keep silence countdown canceled until silence begins
                            _sessionPhase.value = VoiceSessionPhase.SPEAKING_DETECTED
                            cancelSilenceTimer()
                        } else {
                            // Fallback when recognizer does not emit RMS or partial arrived after silence RMS
                            restartSilenceCountdown(gen)
                        }
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            }
            activeListenerForTest = listener
            recognizer.setRecognitionListener(listener)
            val possibleSilenceMs = (configuredSilenceTimeoutMs - 500L).coerceIn(
                configuredSilenceTimeoutMs.coerceAtMost(1_000L),
                configuredSilenceTimeoutMs
            )
            val minSpeechLengthMs = 3_000L.coerceAtMost(configuredSilenceTimeoutMs)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                // Do NOT force EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE=true: it triggers Error 12/13 on bn-BD/hi-IN/ar-SA
                // and prevents natural mixed Bangla-English dictation on real Android Speech Services.
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, configuredSilenceTimeoutMs)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, possibleSilenceMs)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, minSpeechLengthMs)
            }
            // Honest state: do NOT report _isMicActive=true or "Listening..." until onReadyForSpeech() fires!
            _isMicActive.value = false
            _sessionPhase.value = VoiceSessionPhase.WAITING_FOR_SPEECH
            _voiceState.value = VoiceUiState.Starting
            activeReadyGeneration = gen
            mainHandler.removeCallbacks(readyWatchdogRunnable)
            mainHandler.postDelayed(readyWatchdogRunnable, READY_WATCHDOG_MS)
            // CRITICAL: Do NOT call scheduleSilenceTimer() here — wait until speech is detected!
            recognizer.startListening(intent)
        } catch (e: Throwable) {
            if (gen == listenGeneration) {
                cancelAllTimers()
                destroyRecognizer()
                _isMicActive.value = false
                _sessionPhase.value = VoiceSessionPhase.IDLE
                VoicePipelineLog.record("MIC_EXCEPTION", e::class.simpleName ?: "Throwable")
                _voiceState.value = VoiceUiState.Error(e.localizedMessage ?: "Failed to start voice input.")
            }
        }
    }

    fun isStoppedByUser(): Boolean = stoppedByUser

    fun stopListening() {
        cancelAllTimers()
        stoppedByUser = true
        speechStarted = false
        receivedRmsEvent = false
        lastRmsAboveThreshold = false
        consecutiveHighRmsFrames = 0
        lastPartialTranscript = ""
        preSpeechRetryCount = 0
        listenGeneration++
        runOnMain { destroyRecognizer() }
        _isMicActive.value = false
        _sessionPhase.value = VoiceSessionPhase.IDLE
        abandonAudioFocus()
        if (_voiceState.value != VoiceUiState.Idle) {
            _voiceState.value = VoiceUiState.Idle
            VoicePipelineLog.record("MIC_STOP", "Stopped")
        }
    }

    fun cancelListening() {
        cancelAllTimers()
        stoppedByUser = true
        speechStarted = false
        receivedRmsEvent = false
        lastRmsAboveThreshold = false
        consecutiveHighRmsFrames = 0
        lastPartialTranscript = ""
        preSpeechRetryCount = 0
        listenGeneration++
        runOnMain { destroyRecognizer() }
        _isMicActive.value = false
        _sessionPhase.value = VoiceSessionPhase.IDLE
        abandonAudioFocus()
        if (_voiceState.value != VoiceUiState.Idle) {
            _voiceState.value = VoiceUiState.Idle
            VoicePipelineLog.record("MIC_CANCEL", "Canceled")
        }
    }

    fun resetVoiceState() {
        cancelAllTimers()
        speechStarted = false
        receivedRmsEvent = false
        lastRmsAboveThreshold = false
        consecutiveHighRmsFrames = 0
        lastPartialTranscript = ""
        _isMicActive.value = false
        _sessionPhase.value = VoiceSessionPhase.IDLE
        _voiceState.value = VoiceUiState.Idle
    }

    companion object {
        internal const val VAD_RMS_THRESHOLD_DB = 4.5f
        internal const val VAD_REQUIRED_CONSECUTIVE_FRAMES = 2
        internal const val PRE_SPEECH_RETRY_DELAY_MS = 350L
        internal const val BARGE_IN_TTS_DRAIN_MS = 150L
        internal const val READY_WATCHDOG_MS = 7_500L
    }

    fun release() {
        try {
            cancelAllTimers()
            stoppedByUser = true
            speechStarted = false
            receivedRmsEvent = false
            lastRmsAboveThreshold = false
            lastPartialTranscript = ""
            preSpeechRetryCount = 0
            listenGeneration++
            stopSpeaking()
            unregisterAudioDeviceCallback()
            runOnMain { destroyRecognizer() }
            abandonAudioFocus()
            _isMicActive.value = false
            _sessionPhase.value = VoiceSessionPhase.IDLE
            tts?.shutdown()
            tts = null
            ttsReady = false
            _voiceState.value = VoiceUiState.Idle
        } catch (e: Throwable) {
            VoicePipelineLog.record("VOICE_RELEASE_ERR", e.javaClass.simpleName)
        }
    }
}

data class DocumentLoadResult(
    val fileName: String,
    val pageImages: List<Bitmap>,
    val extractedText: String
)

object DocumentMediaLoader {

    fun loadBitmapFromUri(context: Context, uri: Uri, maxDim: Int = 1280): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            } ?: return null
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            var sampleSize = 1
            while (boundsOpts.outWidth / sampleSize > maxDim * 2 || boundsOpts.outHeight / sampleSize > maxDim * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = max(1, sampleSize)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val sampled = BitmapFactory.decodeStream(stream, null, decodeOpts) ?: return null
                val orientation = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { exifStream ->
                        android.media.ExifInterface(exifStream).getAttributeInt(
                            android.media.ExifInterface.TAG_ORIENTATION,
                            android.media.ExifInterface.ORIENTATION_NORMAL
                        )
                    } ?: android.media.ExifInterface.ORIENTATION_NORMAL
                }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
                val rotationDeg = when (orientation) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
                val oriented = if (rotationDeg == 0f) {
                    sampled
                } else {
                    val m = android.graphics.Matrix().apply { postRotate(rotationDeg) }
                    val r = Bitmap.createBitmap(sampled, 0, 0, sampled.width, sampled.height, m, true)
                    if (r !== sampled) sampled.recycle()
                    r
                }
                val scaled = scaleDown(oriented, maxDim)
                if (scaled !== oriented) oriented.recycle()
                scaled
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun loadDocument(context: Context, uri: Uri): DocumentLoadResult {
        val mime = context.contentResolver.getType(uri).orEmpty()
        val displayName = uri.lastPathSegment ?: "document"

        if (mime.contains("pdf") || displayName.endsWith(".pdf", ignoreCase = true)) {
            val pages = mutableListOf<Bitmap>()
            var pdfError: String? = null
            var totalPages = 0
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        totalPages = renderer.pageCount
                        val count = totalPages.coerceAtMost(4)
                        for (i in 0 until count) {
                            renderer.openPage(i).use { page ->
                                val width = (page.width * 1.5f).toInt().coerceIn(400, 1400)
                                val height = (page.height * 1.5f).toInt().coerceIn(400, 1800)
                                val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                pages.add(bmp)
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                pdfError = e.localizedMessage ?: e::class.simpleName ?: "Unreadable PDF"
            }
            val summary = when {
                pdfError != null -> "PDF load failed: $pdfError"
                totalPages > pages.size -> "PDF document loaded (${pages.size} of $totalPages page(s) rendered; preview capped at 4 pages)."
                else -> "PDF document loaded (${pages.size} rendered page(s) ready for vision OCR & understanding)."
            }
            return DocumentLoadResult(
                fileName = displayName,
                pageImages = pages,
                extractedText = summary
            )
        }

        // Plain text / markdown / CSV / JSON (UTF-8 explicit, bounded to 300 lines)
        val sb = StringBuilder()
        var truncated = false
        var readError: String? = null
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    var lines = 0
                    var line = reader.readLine()
                    while (line != null && lines < 300) {
                        sb.appendLine(line)
                        lines++
                        line = reader.readLine()
                    }
                    if (line != null) truncated = true
                }
            } ?: run { readError = "Could not open document stream." }
        } catch (e: Throwable) {
            readError = e.localizedMessage ?: e::class.simpleName ?: "Document read error"
        }

        val text = when {
            readError != null -> "Document load failed: $readError"
            truncated -> sb.toString().trim() + "\n\n[Preview truncated at 300 lines]"
            else -> sb.toString().trim()
        }
        return DocumentLoadResult(
            fileName = displayName,
            pageImages = emptyList(),
            extractedText = text
        )
    }

    private fun scaleDown(bmp: Bitmap, maxDim: Int): Bitmap {
        val longest = maxOf(bmp.width, bmp.height)
        if (longest <= maxDim) return bmp
        val ratio = maxDim.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            bmp,
            (bmp.width * ratio).toInt().coerceAtLeast(1),
            (bmp.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }
}
