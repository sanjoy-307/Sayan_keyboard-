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
    data object Listening : VoiceUiState
    data object Processing : VoiceUiState
    data class PartialResult(val text: String) : VoiceUiState
    data class FinalResult(val text: String, val detectedCommand: VoiceCommand?) : VoiceUiState
    data class Error(val message: String) : VoiceUiState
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
    data object StopListening : VoiceCommand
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

object VoiceCommandParser {

    private val fillerPrefixRegex = Regex(
        """^(?:hey\s+sayan|hi\s+sayan|ok\s+sayan|okay\s+sayan|অ্যাই\s+সা\u09DFান|হেই\s+সা\u09DFান|সা\u09DFান|um+|uh+|erm|please|plz|pls|প্লিজ|প্লিস|can\s+you|could\s+you|দ\u09DFা\s+করে|একটু|অনুগ্রহ\s+করে|আমার|আমি|এখন|আচ্ছা|ওকে|ভাই|মানে|ই\u09DFে)\s+""",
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
        """(?:\b(?:i\s+want\s+to|i\s+need\s+to|i\s+will|i\s+used|i\s+tried|he\s+told|she\s+told|they\s+asked|told\s+me\s+to|asked\s+me\s+to|how\s+to|what\s+is|why\s+is|when\s+to|where\s+is|of\s+the\s+products|later|yesterday|tomorrow\s+morning|for\s+my\s+report)\b|আমি\s+চাই|কীভাবে|কিভাবে|কেন|বলেছিল)""",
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

    /**
     * Normalizes Android STT Unicode inconsistencies:
     * - Standardizes decomposed Bengali nukta letters (য়/ড়/ঢ়) to precomposed (য়/ড়/ঢ়)
     * - Strips invisible ZWJ/ZWNJ inside command matching
     * - Collapses duplicate spaces
     */
    fun normalizeForMatch(raw: String): String {
        return raw
            .replace("\u09AF\u09BC", "\u09DF") // য় -> য়
            .replace("\u09A1\u09BC", "\u09DC") // ড় -> ড়
            .replace("\u09A2\u09BC", "\u09DD") // ঢ় -> ঢ়
            .replace("\u200C", "")
            .replace("\u200D", "")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    private fun stripFillers(raw: String): String {
        var cur = raw.trim()
        repeat(4) {
            val next = cur.replaceFirst(fillerPrefixRegex, "").trim()
            if (next == cur) return cur
            cur = next
        }
        return cur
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

        val fillerStripped = stripFillers(rawNorm)
        if (fillerStripped.isEmpty()) return null
        val trimmed = collapseImmediateCommandStutter(stripTrailingPunctuation(fillerStripped))
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        val isNarrativeOrQuestion = rawNorm.endsWith("?") ||
            narrativeSentenceGuardRegex.containsMatchIn(lower)

        // 1. Stop listening / close mic (EN + Bangla + Banglish mixed)
        if (lower in setOf(
                "stop", "stop now", "stop listening", "stop mic", "turn off mic", "turn off voice",
                "turn voice off", "voice off", "voice off koro", "voice off kor", "close voice",
                "cancel voice", "mic off", "mic off koro", "mic bondho koro", "mic bondho",
                "voice bondho koro", "voice bondho", "listening bondho koro", "listening bondho",
                "stop voice", "end voice", "quiet",
                "থামো", "থামুন", "বন্ধ করো", "বন্ধ কর", "বন্ধ করুন", "বন্ধ করে দাও",
                "ভয়েস বন্ধ করো", "ভয়েস বন্ধ কর", "ভয়েস বন্ধ", "ভয়েস অফ করো", "ভয়েস অফ",
                "মাইক বন্ধ করো", "মাইক অফ করো", "মাইক বন্ধ",
                "listening বন্ধ করো", "voice বন্ধ করো", "আর শুনবে না", "আর শুনো না"
            ) || (!isNarrativeOrQuestion && (
                lower.contains("মাইক বন্ধ") || lower.contains("শোনা বন্ধ") ||
                lower.contains("listening বন্ধ") || lower.contains("ভয়েস বন্ধ") ||
                lower.contains("ভয়েস অফ") || lower.contains("voice বন্ধ") ||
                lower.contains("voice bondho") || lower.contains("mic bondho") ||
                lower.contains("voice off koro") || lower.contains("turn voice off") ||
                lower.contains("turn off voice") || lower.contains("listening bondho") ||
                lower.contains("আর শুনবে না") || lower.contains("আর শুনো না") ||
                lower.contains("শুনবে না আর")
            ))
        ) {
            return VoiceCommand.StopListening
        }

        // Prevent accidental command firing inside normal dictation sentences
        if (isNarrativeOrQuestion && !lower.startsWith("calculate ") && !lower.startsWith("calc ") &&
            !lower.startsWith("হিসাব ") && !lower.startsWith("hisab ") &&
            !lower.startsWith("translate ") && !lower.startsWith("rewrite ")
        ) {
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
            (lower.length <= 42 && (lower.contains("আগের শব্দ") || lower.contains("শেষের কথা") ||
                lower.contains("শেষের শব্দ") || lower.contains("আগের কথা") ||
                lower.contains("ager word") || lower.contains("last word")) &&
                (lower.contains("মুছে") || lower.contains("ডিলিট") || lower.contains("delete") || lower.contains("del")))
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
            (lower.length <= 40 && Regex("""^(?:sob|shob)\s+(?:text|lekha|kichu)?\s*(?:select|silect)\s*(?:koro|kor|korun|kore\s+dao)?$""").matches(lower)) ||
            (lower.length <= 40 && (lower.contains("সব") && (lower.contains("সিলেক্ট") || lower.contains("নির্বাচন"))))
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
            (hasOpenVerb || lower == "clipboard" || lower == "ক্লিপবোর্ড") &&
            lower.length <= 45
        ) {
            return VoiceCommand.OpenClipboard
        }
        if ((lower.contains("emoji") || lower.contains("sticker") || lower.contains("ইমোজি")) &&
            (hasOpenVerb || lower == "emoji" || lower == "ইমোজি") &&
            lower.length <= 45
        ) {
            return VoiceCommand.OpenEmoji
        }
        if ((lower.contains("tools") || lower.contains("টুলস") || lower.contains("keyboard settings")) &&
            (hasOpenVerb || lower == "tools" || lower == "keyboard settings") &&
            lower.length <= 48
        ) {
            return VoiceCommand.OpenTools
        }
        if (lower in setOf(
                "open", "open keyboard", "keyboard open", "keyboard kholo", "keyboard khulo", "keyboard khulen",
                "keyboard ta kholo", "keyboard ta khulo", "keyboard ta khulen", "keyboard ta open koro",
                "কিবোর্ড খুলো", "কিবোর্ড খোলো", "কিবোর্ড খুলেন", "কিবোর্ড খুলে দাও", "কিবোর্ড ওপেন করো", "খুলো", "খুলেন"
            )
        ) {
            return VoiceCommand.OpenKeyboard
        }
        if (lower in setOf(
                "close keyboard", "hide keyboard", "dismiss keyboard", "keyboard close", "keyboard hide",
                "keyboard bondho koro", "keyboard bondho", "keyboard ta bondho koro", "keyboard namaw",
                "কিবোর্ড বন্ধ করো", "কিবোর্ড বন্ধ", "কিবোর্ড লুকাও", "কিবোর্ড হাইড করো"
            )
        ) {
            return VoiceCommand.CloseKeyboard
        }
        if (lower in setOf(
                "voice on", "turn on voice", "turn voice on", "mic on", "turn on mic", "start voice",
                "start listening", "voice chalu koro", "mic chalu koro", "voice on koro",
                "ভয়েস চালু করো", "ভয়েস অন করো", "মাইক চালু করো", "মাইক অন করো"
            )
        ) {
            return VoiceCommand.StartVoice
        }

        // 7. Clear ALL text (strict — never fires on "আগের শব্দটা মুছে দাও" or narrative dictation)
        val clearAllExact = setOf(
            "clear", "clear text", "clear all", "delete all", "clear everything", "erase all",
            "clear koro", "clear kore dao", "sob muche dao", "sob lekha muche dao", "sob text muche dao",
            "shob muche dao", "shob lekha muche dao",
            "সব মুছে দাও", "সব লেখা মুছে দাও", "সবকিছু মুছে দাও", "ক্লিয়ার করো", "ক্লিয়ার কর", "মুছে দাও"
        )
        if (lower in clearAllExact ||
            (lower.length <= 36 && Regex("""^(?:sob|shob)\s+(?:text|lekha|kichu)?\s*(?:muche\s+dao|clear\s+koro)$""").matches(lower)) ||
            (lower.length <= 36 && lower.contains("সব") && (lower.contains("মুছে") || lower.contains("ক্লিয়ার")))
        ) {
            return VoiceCommand.ClearText
        }

        // 8. Language switch (English, Bangla, Banglish mixed phrases — exclude write/translate sentences)
        val hasTranslateOrWrite = lower.contains("translate") || lower.contains("অনুবাদ") ||
            Regex("""\b(likho|likhe|write|bolo|bolun|kotha|message|msg)\b""").containsMatchIn(lower) ||
            lower.contains("লিখ") || lower.contains("মেসেজ") || lower.contains("কথা")
        val mentionsSwitchOrActivate = Regex("""\b(switch|change|use|set|koro|korun|jao|chalu|activate|keyboard)\b""").containsMatchIn(lower) ||
            lower.contains("চালু") || lower.contains("যাও") || lower.contains("করো") ||
            lower.contains("করুন") || lower.contains("সুইচ") || lower.contains("কিবোর্ড")
        if (!hasTranslateOrWrite && mentionsSwitchOrActivate && lower.length <= 48) {
            if (lower.contains("bangla") || lower.contains("bengali") || lower.contains("বাংলা")) {
                return VoiceCommand.SwitchBangla
            }
            if (lower.contains("english") || lower.contains("ইংরেজি")) {
                return VoiceCommand.SwitchEnglish
            }
            if (lower.contains("hindi") || lower.contains("হিন্দি")) {
                return VoiceCommand.SwitchHindi
            }
            if (lower.contains("arabic") || lower.contains("আরবি")) {
                return VoiceCommand.SwitchArabic
            }
        }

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
                "formal koro", "formal kore dao", "eta formal kore dao", "ei message ta formal kore dao",
                "ফর্মাল করো", "ফর্মাল কর", "এই মেসেজটা formal করে দাও", "এই লেখাটা formal করে দাও"
            ) -> return VoiceCommand.VoiceRewrite("Formal", "")
            lower in setOf(
                "rewrite professionally", "rewrite this professionally", "make professional",
                "make this professional", "make it professional", "professional koro", "professional kore dao",
                "eta professional koro", "eta professional kore dao", "ei message ta professional kore dao",
                "ei lekhata professional kore dao", "প্রফেশনাল করো", "প্রফেশনাল করে দাও",
                "এই মেসেজটা professional করে দাও", "এই লেখাটা professional করে দাও",
                "মেসেজটা professional করে দাও", "এটা professional করে দাও"
            ) -> return VoiceCommand.VoiceRewrite("Professional", "")
            lower in setOf(
                "make polite", "make it polite", "make this polite", "polite koro", "polite kore dao",
                "এই মেসেজটা polite করে দাও", "এটা polite করে দাও"
            ) -> return VoiceCommand.VoiceRewrite("Polite", "")
            lower in setOf(
                "make friendly", "make it friendly", "make this friendly", "friendly koro", "friendly kore dao",
                "এই মেসেজটা friendly করে দাও", "এটা friendly করে দাও"
            ) -> return VoiceCommand.VoiceRewrite("Friendly", "")
            lower in setOf(
                "make shorter", "make it shorter", "make this shorter", "shorten", "shorten this",
                "short koro", "short kore dao", "eta short koro", "eta short kore dao",
                "ei message ta short kore dao", "এই মেসেজটা short করে দাও", "এই লেখাটা short করে দাও",
                "ছোট করো", "সংক্ষেপে লেখো", "সংক্ষিপ্ত করো"
            ) -> return VoiceCommand.VoiceRewrite("Shorten", "")
            lower in setOf("expand", "expand this", "make it longer", "make this longer", "boro koro", "বড় করো", "বিস্তারিত লেখো") ->
                return VoiceCommand.VoiceRewrite("Expand", "")
            lower in setOf("summarize", "summarize this", "summary koro", "সারাংশ করো", "সারাংশ দাও") ->
                return VoiceCommand.VoiceRewrite("Summarize", "")
            lower in setOf("explain", "explain this", "ব্যাখ্যা করো", "বুঝিয়ে দাও") ->
                return VoiceCommand.VoiceRewrite("Explain", "")
            lower.startsWith("rewrite formal ") ->
                return VoiceCommand.VoiceRewrite("Formal", trimmed.drop("rewrite formal ".length).trim())
            lower.startsWith("rewrite professionally ") ->
                return VoiceCommand.VoiceRewrite("Professional", trimmed.drop("rewrite professionally ".length).trim())
            lower in setOf("rewrite", "rewrite this", "rewrite it", "পুনরা\u09DF লেখো", "পুনরা\u09DF লেখ") ->
                return VoiceCommand.VoiceRewrite("Rewrite", "")
            lower.startsWith("rewrite ") ->
                return VoiceCommand.VoiceRewrite("Rewrite", trimmed.drop("rewrite ".length).trim())
            lower in setOf(
                "fix grammar", "grammar fix", "grammar check", "fix spelling", "fix my grammar",
                "fix this", "polish this", "polish kore dao", "eta polish kore dao",
                "এই মেসেজটা polish করে দাও", "এই লেখাটা polish করে দাও",
                "grammar thik koro", "thik kore dao", "eta thik kore dao",
                "eta thik koro", "banan thik koro", "বানান ঠিক করো", "বানান ঠিক কর",
                "ঠিক করে দাও", "এই লেখাটা ঠিক করে দাও", "লেখাটা ঠিক করে দাও", "এটা ঠিক করে দাও"
            ) || (lower.length <= 42 && (lower.contains("ঠিক করে দাও") || lower.contains("বানান ঠিক") || lower.contains("thik kore dao"))) ->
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

        // 13. Translate (supports EN "into"/"to", Banglish "eta ... e translate kore dao", and Bangla nukta-normalized)
        val normalizedEnTranslate = Regex("""^translate\s+(?:this\s+|it\s+)?(?:to|into)\s+([a-z]+)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(trimmed)
        if (normalizedEnTranslate != null) {
            val lang = normalizedEnTranslate.groupValues[1].replaceFirstChar { it.uppercase() }
            val payload = normalizedEnTranslate.groupValues[2].trim()
            return VoiceCommand.TranslateText(lang, payload)
        }
        when {
            lower in setOf(
                "bangla te translate koro", "bangla te translate kore dao", "eta bangla te translate koro",
                "eta bangla te translate kore dao", "banglay translate koro", "banglay translate kore dao",
                "banglay onubad koro", "banglay likho", "bangla te likho"
            ) -> return VoiceCommand.TranslateText("Bangla", "")
            lower.startsWith("bangla te translate koro ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("bangla te translate koro ".length).trim())
            lower.startsWith("bangla te translate kore dao ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("bangla te translate kore dao ".length).trim())
            lower in setOf(
                "english e translate koro", "english e translate kore dao", "eta english e translate koro",
                "eta english e translate kore dao", "english translate koro", "english e onubad koro"
            ) -> return VoiceCommand.TranslateText("English", "")
            lower.startsWith("english e translate koro ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("english e translate koro ".length).trim())
            lower.startsWith("english e translate kore dao ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("english e translate kore dao ".length).trim())
            lower in setOf("ইংরেজিতে অনুবাদ করো", "ইংরেজিতে অনুবাদ করে দাও", "এটা ইংরেজিতে অনুবাদ করো") ->
                return VoiceCommand.TranslateText("English", "")
            lower.startsWith("ইংরেজিতে অনুবাদ করো ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("ইংরেজিতে অনুবাদ করো ".length).trim())
            lower.startsWith("ইংরেজিতে অনুবাদ করে দাও ") ->
                return VoiceCommand.TranslateText("English", trimmed.drop("ইংরেজিতে অনুবাদ করে দাও ".length).trim())
            lower in setOf("বাংলায় অনুবাদ করো", "বাংলায় অনুবাদ করে দাও", "এটা বাংলায় অনুবাদ করো") ->
                return VoiceCommand.TranslateText("Bangla", "")
            lower.startsWith("বাংলায় অনুবাদ করো ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("বাংলায় অনুবাদ করো ".length).trim())
            lower.startsWith("বাংলায় অনুবাদ করে দাও ") ->
                return VoiceCommand.TranslateText("Bangla", trimmed.drop("বাংলায় অনুবাদ করে দাও ".length).trim())
            lower in setOf("হিন্দিতে অনুবাদ করো", "হিন্দিতে অনুবাদ করে দাও") ->
                return VoiceCommand.TranslateText("Hindi", "")
            lower in setOf("আরবিতে অনুবাদ করো", "আরবিতে অনুবাদ করে দাও") ->
                return VoiceCommand.TranslateText("Arabic", "")
        }

        return null
    }

    fun applyVoicePunctuation(spoken: String): String {
        val norm = normalizeForMatch(spoken)
        return norm
            .replace(Regex("\\s+comma\\b", RegexOption.IGNORE_CASE), ",")
            .replace(Regex("\\s+period\\b", RegexOption.IGNORE_CASE), ".")
            .replace(Regex("\\s+full\\s*stop\\b", RegexOption.IGNORE_CASE), ".")
            .replace(Regex("\\s+question\\s+mark\\b", RegexOption.IGNORE_CASE), "?")
            .replace(Regex("\\s+exclamation\\s+mark\\b", RegexOption.IGNORE_CASE), "!")
            .replace(Regex("\\s*new\\s+line\\s*", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("(?<=^|\\s)কমা(?=\\s|\$)"), ",")
            .replace(Regex("(?<=^|\\s)দাঁ[ড়]ি(?=\\s|\$)"), "।")
            .replace(Regex("(?<=^|\\s)দা[ড়]ি(?=\\s|\$)"), "।")
            .replace(Regex("(?<=^|\\s)ফুল\\s*স্টপ(?=\\s|\$)"), ".")
            .replace(Regex("(?<=^|\\s)প্রশ্নবোধক\\s+চিহ্ন(?=\\s|\$)"), "?")
            .replace(Regex("(?<=^|\\s)আশ্চর্যবোধক\\s+চিহ্ন(?=\\s|\$)"), "!")
            .replace(Regex("\\s*নতুন\\s+লাইন\\s*"), "\n")
            .replace(Regex("\\s+([,.?!।])"), "$1")
            .replace(Regex(" *\\n *"), "\n")
            .trim()
    }
}

class SpeechAndTtsManager(private val context: Context) {

    private val _voiceState = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
    val voiceState: StateFlow<VoiceUiState> = _voiceState.asStateFlow()

    private val _isTtsSpeaking = MutableStateFlow(false)
    val isTtsSpeaking: StateFlow<Boolean> = _isTtsSpeaking.asStateFlow()

    private val _ttsCompletionCounter = MutableStateFlow(0L)
    val ttsCompletionCounter: StateFlow<Long> = _ttsCompletionCounter.asStateFlow()

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var ttsReady = false
    @Volatile
    private var listenGeneration = 0L
    @Volatile
    private var ttsGeneration = 0L
    @Volatile
    private var activeUtteranceId: String? = null
    @Volatile
    private var stoppedByUser = false
    @Volatile
    private var lastRecognizedErrorCode: Int? = null

    val lastErrorCode: Int? get() = lastRecognizedErrorCode

    private data class PendingSpeech(
        val text: String,
        val localeTag: String,
        val pitch: Float,
        val speechRate: Float
    )

    @Volatile
    private var pendingSpeak: PendingSpeech? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            VoicePipelineLog.record("AUDIO_FOCUS_LOST", "Paused TTS & Mic ($change)")
            if (Looper.myLooper() == Looper.getMainLooper()) {
                stopSpeaking()
                cancelListening()
            } else {
                mainHandler.post {
                    stopSpeaking()
                    cancelListening()
                }
            }
        }
    }

    fun isInPhoneCall(): Boolean {
        val mode = audioManager?.mode ?: return false
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    }

    fun hasBluetoothAudioRoute(): Boolean {
        val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: return false
        return devices.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        }
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusListener)
        }
    }

    fun initTts() {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            if (tts == null) return@TextToSpeech
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onStart")
                            return
                        }
                        _isTtsSpeaking.value = true
                        VoicePipelineLog.record("TTS_START", utteranceId.orEmpty())
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onDone")
                            return
                        }
                        activeUtteranceId = null
                        _isTtsSpeaking.value = false
                        _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
                        if (!isListening()) abandonAudioFocus()
                        VoicePipelineLog.record("TTS_DONE", utteranceId.orEmpty())
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onError")
                            return
                        }
                        activeUtteranceId = null
                        _isTtsSpeaking.value = false
                        _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
                        if (!isListening()) abandonAudioFocus()
                        VoicePipelineLog.record("TTS_ERROR", "utterance=${utteranceId.orEmpty()}")
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) {
                            VoicePipelineLog.record("STALE_TTS_IGNORED", "onErrorCode")
                            return
                        }
                        activeUtteranceId = null
                        _isTtsSpeaking.value = false
                        _ttsCompletionCounter.value = _ttsCompletionCounter.value + 1L
                        if (!isListening()) abandonAudioFocus()
                        VoicePipelineLog.record("TTS_ERROR", "code=$errorCode")
                    }
                })
            }
            val queued = pendingSpeak
            pendingSpeak = null
            if (ttsReady && queued != null) {
                speakImmediate(queued.text, queued.localeTag, queued.pitch, queued.speechRate)
            } else if (!ttsReady && queued != null) {
                _isTtsSpeaking.value = false
                VoicePipelineLog.record("TTS_ERROR", "Init failed (status=$status)")
                _voiceState.value = VoiceUiState.Error("Text-to-Speech engine failed to initialize.")
            }
        }
    }

    private fun speakImmediate(text: String, localeTag: String, pitch: Float = 1.0f, speechRate: Float = 1.0f) {
        if (isInPhoneCall()) {
            VoicePipelineLog.record("TTS_BLOCKED", "Active phone call")
            _voiceState.value = VoiceUiState.Error("TTS paused during an active call.")
            return
        }
        val engine = tts ?: return
        val requested = Locale.forLanguageTag(localeTag)
        var res = engine.setLanguage(requested)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            val baseLang = Locale.forLanguageTag(requested.language)
            res = engine.setLanguage(baseLang)
        }
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            VoicePipelineLog.record("TTS_LOCALE_FALLBACK", "Requested=$localeTag unavailable, using en-US")
            res = engine.setLanguage(Locale.US)
        }
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            VoicePipelineLog.record("TTS_ERROR", "No usable TTS voice data")
            _voiceState.value = VoiceUiState.Error("TTS voice data unavailable for $localeTag.")
            return
        }
        engine.setPitch(pitch.coerceIn(0.6f, 1.8f))
        engine.setSpeechRate(speechRate.coerceIn(0.6f, 2.0f))
        requestAudioFocus()
        val uttId = "sayan_tts_${++ttsGeneration}_${System.currentTimeMillis()}"
        activeUtteranceId = uttId
        VoicePipelineLog.record("TTS_SPEAK", "locale=$localeTag len=${text.length}")
        val speakRes = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId)
        if (speakRes == TextToSpeech.SUCCESS) {
            _isTtsSpeaking.value = true
        } else {
            activeUtteranceId = null
            _isTtsSpeaking.value = false
            abandonAudioFocus()
            VoicePipelineLog.record("TTS_ERROR", "speak failed ($speakRes)")
        }
    }

    fun speak(
        text: String,
        localeTag: String = "en-US",
        pitch: Float = 1.0f,
        speechRate: Float = 1.0f
    ) {
        if (text.isBlank()) return
        if (tts == null || !ttsReady) {
            pendingSpeak = PendingSpeech(text, localeTag, pitch, speechRate)
            initTts()
            return
        }
        speakImmediate(text, localeTag, pitch, speechRate)
    }

    fun stopSpeaking() {
        val wasSpeaking = _isTtsSpeaking.value || pendingSpeak != null || activeUtteranceId != null
        ttsGeneration++
        activeUtteranceId = null
        pendingSpeak = null
        _isTtsSpeaking.value = false
        tts?.stop()
        if (!isListening()) abandonAudioFocus()
        if (wasSpeaking) {
            VoicePipelineLog.record("TTS_STOP", "Stopped")
        }
    }

    fun isListening(): Boolean =
        _voiceState.value is VoiceUiState.Listening ||
            _voiceState.value is VoiceUiState.PartialResult ||
            _voiceState.value is VoiceUiState.Processing

    fun startListening(languageTag: String = "en-US") {
        stoppedByUser = false
        lastRecognizedErrorCode = null
        stopSpeaking() // Clean barge-in if TTS was speaking
        val gen = ++listenGeneration
        if (isInPhoneCall()) {
            VoicePipelineLog.record("MIC_BLOCKED", "In active call")
            _voiceState.value = VoiceUiState.Error("Microphone unavailable while a phone call is active.")
            return
        }
        val permGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!permGranted) {
            VoicePipelineLog.record("MIC_DENIED", "RECORD_AUDIO not granted")
            _voiceState.value = VoiceUiState.Error("Microphone permission required — grant Mic access in Sayan Keyboard.")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            VoicePipelineLog.record("MIC_UNAVAILABLE", "SpeechRecognizer unavailable")
            _voiceState.value = VoiceUiState.Error("Speech recognition service is not available on this device.")
            return
        }
        try {
            val focusOk = requestAudioFocus()
            VoicePipelineLog.record("MIC_START", "lang=$languageTag focus=$focusOk bt=${hasBluetoothAudioRoute()}")
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (gen != listenGeneration) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onReadyForSpeech")
                        return
                    }
                    VoicePipelineLog.record("MIC_READY", "Ready for speech")
                    _voiceState.value = VoiceUiState.Listening
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (gen != listenGeneration) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onEndOfSpeech")
                        return
                    }
                    if (_voiceState.value is VoiceUiState.Listening || _voiceState.value is VoiceUiState.PartialResult) {
                        _voiceState.value = VoiceUiState.Processing
                    }
                    VoicePipelineLog.record("MIC_END_OF_SPEECH", "Processing stream")
                }
                override fun onError(error: Int) {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onError=$error")
                        return
                    }
                    lastRecognizedErrorCode = error
                    try {
                        speechRecognizer?.destroy()
                        speechRecognizer = null
                    } catch (_: Throwable) {}
                    abandonAudioFocus()
                    VoicePipelineLog.record("MIC_ERROR", "code=$error")
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                        SpeechRecognizer.ERROR_CLIENT -> "Voice request canceled — tap Voice to retry."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech network error."
                        SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized. Try again."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer is busy."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard before timeout."
                        10 -> "Voice service is busy — wait a moment and retry." // ERROR_TOO_MANY_REQUESTS (API 31+)
                        11 -> "Voice service disconnected — tap Voice to retry." // ERROR_SERVER_DISCONNECTED (API 31+)
                        12 -> "Selected voice language is not supported by this phone's speech engine." // ERROR_LANGUAGE_NOT_SUPPORTED (API 31+)
                        13 -> "Voice language pack not downloaded — install speech data in Android settings." // ERROR_LANGUAGE_UNAVAILABLE (API 31+)
                        else -> "Speech recognition error ($error)."
                    }
                    _voiceState.value = VoiceUiState.Error(msg)
                }
                override fun onResults(results: Bundle?) {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onResults")
                        return
                    }
                    lastRecognizedErrorCode = null
                    try {
                        speechRecognizer?.destroy()
                        speechRecognizer = null
                    } catch (_: Throwable) {}
                    abandonAudioFocus()
                    val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val (selected, cmd) = VoiceCommandParser.parseBest(candidates)
                    if (selected.isBlank()) {
                        VoicePipelineLog.record("MIC_EMPTY", "Empty transcript")
                        _voiceState.value = VoiceUiState.Error("No speech recognized.")
                    } else {
                        val rescued = candidates.firstOrNull()?.trim() != selected
                        val formatted = if (cmd == null) VoiceCommandParser.applyVoicePunctuation(selected) else selected
                        VoicePipelineLog.record(
                            "MIC_RESULT",
                            "intent=${cmd?.let { it::class.simpleName } ?: "Dictation"} len=${formatted.length} rescued=$rescued"
                        )
                        _voiceState.value = VoiceUiState.FinalResult(formatted, cmd)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    if (gen != listenGeneration || stoppedByUser) {
                        VoicePipelineLog.record("STALE_CALLBACK_IGNORED", "onPartialResults")
                        return
                    }
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (partial.isNotBlank()) {
                        _voiceState.value = VoiceUiState.PartialResult(partial)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
            }
            _voiceState.value = VoiceUiState.Listening
            recognizer.startListening(intent)
        } catch (e: Exception) {
            if (gen == listenGeneration) {
                try {
                    speechRecognizer?.destroy()
                    speechRecognizer = null
                } catch (_: Throwable) {}
                abandonAudioFocus()
                VoicePipelineLog.record("MIC_EXCEPTION", e::class.simpleName ?: "Exception")
                _voiceState.value = VoiceUiState.Error(e.localizedMessage ?: "Failed to start voice input.")
            }
        }
    }

    fun isStoppedByUser(): Boolean = stoppedByUser

    fun stopListening() {
        stoppedByUser = true
        listenGeneration++
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Throwable) {}
        abandonAudioFocus()
        if (_voiceState.value != VoiceUiState.Idle) {
            _voiceState.value = VoiceUiState.Idle
            VoicePipelineLog.record("MIC_STOP", "Stopped")
        }
    }

    fun cancelListening() {
        stoppedByUser = true
        listenGeneration++
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Throwable) {}
        abandonAudioFocus()
        if (_voiceState.value != VoiceUiState.Idle) {
            _voiceState.value = VoiceUiState.Idle
            VoicePipelineLog.record("MIC_CANCEL", "Canceled")
        }
    }

    fun resetVoiceState() {
        _voiceState.value = VoiceUiState.Idle
    }

    fun release() {
        try {
            listenGeneration++
            stopSpeaking()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
            tts?.shutdown()
            tts = null
            ttsReady = false
            _voiceState.value = VoiceUiState.Idle
        } catch (_: Throwable) {}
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
                val scaled = scaleDown(sampled, maxDim)
                if (scaled !== sampled) sampled.recycle()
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
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val count = renderer.pageCount.coerceAtMost(4)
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
            } catch (_: Throwable) {}
            return DocumentLoadResult(
                fileName = displayName,
                pageImages = pages,
                extractedText = "PDF document loaded (${pages.size} rendered page(s) ready for vision OCR & understanding)."
            )
        }

        // Plain text / markdown / CSV / JSON
        val sb = StringBuilder()
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream)).use { reader ->
                    var lines = 0
                    var line = reader.readLine()
                    while (line != null && lines < 300) {
                        sb.appendLine(line)
                        lines++
                        line = reader.readLine()
                    }
                }
            }
        } catch (_: Throwable) {}

        return DocumentLoadResult(
            fileName = displayName,
            pageImages = emptyList(),
            extractedText = sb.toString().trim()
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
