package com.example.core.language

data class LanguageDetectionResult(
    val primaryLanguage: String,
    val languageCode: String,
    val isMixedLanguage: Boolean,
    val detectedScripts: Set<ScriptFamily>,
    val confidence: Float
)

object LanguageDetector {

    private val banglishMarkers = setOf(
        "ami", "tumi", "apni", "kemon", "bhalo", "valo", "achho", "acho", "achhi", "achi",
        "dhonnobad", "ajke", "kothay", "keno", "korbo", "hobe", "lagbe", "tomar", "amar",
        "bangla", "banglay", "shuvo", "ekhon", "kichu", "onek", "jonno", "sathe", "theke", "kore",
        "parbo", "khub", "sundor", "ashbo", "jabo", "bhai", "vai", "apu",
        "ekta", "koro", "korun", "dao", "den", "likho", "likhe", "kholo", "khulo",
        "bondho", "ager", "sob", "shob", "thik", "notun", "pichone", "samne", "dekhao",
        "khojo", "hisab", "chalu", "kotha", "accha", "bolo", "bolun", "bujhi", "bujhlam",
        "muche", "sesh", "shesh", "shuru", "onubad", "lekha", "jao", "korchi", "pari",
        "proyojon", "projukti", "swadhinota", "sadhinota", "shikkha", "bebostha", "byabostha",
        "proshno", "bhalobasha", "valobasha", "desh", "bhasha", "amra", "tomra", "tara"
    )
    private val ambiguousBanglishTokens = setOf("mon", "eta")

    private val spanishMarkers = setOf(
        "el", "la", "los", "las", "de", "que", "en", "un", "una", "por", "para", "con", "del",
        "al", "es", "son", "no", "si", "sí", "antes", "necesitamos", "tengo", "estoy", "como",
        "cómo", "donde", "dónde", "cuando", "cuándo", "pero", "muy", "hola", "gracias", "buenos",
        "mañana", "aqui", "aquí", "porque", "también", "quiero", "puedo", "esta", "está", "todo"
    )
    private val frenchMarkers = setOf(
        "le", "la", "les", "de", "des", "du", "un", "une", "et", "est", "sont", "pas", "que",
        "qui", "dans", "pour", "sur", "avec", "nous", "vous", "ils", "elles", "mais", "bonjour",
        "merci", "oui", "non", "très", "être", "avoir", "avant", "après", "ce", "cette", "ces",
        "je", "tu", "il", "elle", "suis", "sommes", "demain", "aujourd'hui", "parce"
    )
    private val germanMarkers = setOf(
        "der", "die", "das", "den", "dem", "des", "und", "ist", "sind", "nicht", "ein", "eine",
        "einen", "einem", "mit", "von", "zu", "auf", "für", "wir", "ihr", "sie", "ich", "du",
        "es", "aber", "oder", "auch", "wie", "wo", "wann", "danke", "hallo", "guten", "morgen",
        "bevor", "nach", "sehr", "kann", "müssen", "haben", "werden", "bitte", "hier"
    )

    private fun countDistinctMatches(words: List<String>, markers: Set<String>): Int =
        words.asSequence().filter { it in markers }.distinct().count()

    private fun detectLatinEuropeanLanguage(rawText: String, lowerWords: List<String>): Pair<String, String>? {
        val esHits = countDistinctMatches(lowerWords, spanishMarkers) +
            (if (rawText.any { it in "¿¡ñÑ" }) 2 else 0)
        val frHits = countDistinctMatches(lowerWords, frenchMarkers) +
            (if (rawText.any { it in "œŒçÇêÊëËîÎïÏôÔûÛùÙàÀèÈ" }) 1 else 0)
        val deHits = countDistinctMatches(lowerWords, germanMarkers) +
            (if (rawText.any { it in "ßäÄöÖüÜ" }) 2 else 0)
        val best = listOf(
            Triple("Spanish", "es", esHits),
            Triple("French", "fr", frHits),
            Triple("German", "de", deHits)
        ).maxByOrNull { it.third } ?: return null
        // Require >= 2 distinct hits to avoid false positives on short English sentences
        return if (best.third >= 2) best.first to best.second else null
    }

    fun detect(text: String): LanguageDetectionResult {
        if (text.isBlank()) {
            return LanguageDetectionResult("English", "en", false, setOf(ScriptFamily.LATIN), 0.5f)
        }

        var banglaCount = 0
        var latinCount = 0
        var devanagariCount = 0
        var arabicCount = 0
        var cyrillicCount = 0
        var hanCount = 0
        var kanaCount = 0
        var hangulCount = 0
        var tamilCount = 0
        var teluguCount = 0
        var thaiCount = 0

        for (ch in text) {
            when (ch.code) {
                in 0x0980..0x09FF -> banglaCount++
                in 0x0041..0x007A, in 0x00C0..0x024F -> latinCount++
                in 0x0900..0x097F -> devanagariCount++
                in 0x0600..0x06FF,
                in 0x0750..0x077F,
                in 0x08A0..0x08FF,
                in 0xFB50..0xFDFF,
                in 0xFE70..0xFEFF -> arabicCount++
                in 0x0400..0x04FF -> cyrillicCount++
                in 0x3040..0x30FF -> kanaCount++
                in 0x4E00..0x9FFF -> hanCount++
                in 0xAC00..0xD7AF -> hangulCount++
                in 0x0B80..0x0BFF -> tamilCount++
                in 0x0C00..0x0C7F -> teluguCount++
                in 0x0E00..0x0E7F -> thaiCount++
            }
        }

        val scripts = buildSet {
            if (banglaCount > 0) add(ScriptFamily.BENGALI)
            if (latinCount > 0) add(ScriptFamily.LATIN)
            if (devanagariCount > 0) add(ScriptFamily.DEVANAGARI)
            if (arabicCount > 0) add(ScriptFamily.ARABIC)
            if (cyrillicCount > 0) add(ScriptFamily.CYRILLIC)
            if (hanCount > 0 || kanaCount > 0) add(ScriptFamily.CJK)
            if (hangulCount > 0) add(ScriptFamily.HANGUL)
        }

        val rawWords = text.split(Regex("[^\\p{L}\\p{N}']+"))
            .map { it.trim('\'') }
            .filter { it.isNotBlank() }
        val lowerWords = rawWords.map { it.lowercase() }
        val strongBanglishHits = lowerWords.count { it in banglishMarkers }
        val ambiguousHits = rawWords.count { w ->
            val lower = w.lowercase()
            lower in ambiguousBanglishTokens && !(w.length >= 2 && w.all { it.isUpperCase() })
        }
        val banglishHits = if (strongBanglishHits > 0) {
            strongBanglishHits + ambiguousHits
        } else if (ambiguousHits > 0 && !hasLikelyEnglishMeetingOrTimeCue(lowerWords)) {
            ambiguousHits
        } else {
            0
        }
        val hasSubstantiveEnglishWord = rawWords.any { w ->
            val isShortAcronym = w.length in 2..6 && w.all { it in 'A'..'Z' }
            !isShortAcronym && BanglishTransliterator.isLikelyEnglishWord(w)
        }

        val dominantNonLatin = listOf(
            "bn" to banglaCount,
            "hi" to devanagariCount,
            "ar" to arabicCount,
            "ru" to cyrillicCount,
            "zh" to hanCount,
            "ja" to kanaCount,
            "ko" to hangulCount,
            "ta" to tamilCount,
            "te" to teluguCount,
            "th" to thaiCount
        ).maxByOrNull { it.second } ?: ("en" to 0)
        val multiNonLatin = listOf(
            banglaCount > 0, devanagariCount > 0, arabicCount > 0,
            cyrillicCount > 0, (hanCount > 0 || kanaCount > 0), hangulCount > 0,
            tamilCount > 0, teluguCount > 0, thaiCount > 0
        ).count { it } >= 2

        return when {
            multiNonLatin && dominantNonLatin.first == "hi" -> LanguageDetectionResult(
                primaryLanguage = "Mixed (Hindi + Multilingual)",
                languageCode = "hi-mixed",
                isMixedLanguage = true,
                detectedScripts = scripts,
                confidence = 0.88f
            )
            multiNonLatin && dominantNonLatin.first == "ar" -> LanguageDetectionResult(
                primaryLanguage = "Mixed (Arabic + Multilingual)",
                languageCode = "ar-mixed",
                isMixedLanguage = true,
                detectedScripts = scripts,
                confidence = 0.88f
            )
            multiNonLatin && dominantNonLatin.first == "bn" -> LanguageDetectionResult(
                primaryLanguage = "Mixed (Bangla + Multilingual)",
                languageCode = "bn-mixed",
                isMixedLanguage = true,
                detectedScripts = scripts,
                confidence = 0.88f
            )
            banglaCount > 0 && latinCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Mixed (Bangla + English)",
                languageCode = "bn-en",
                isMixedLanguage = true,
                detectedScripts = scripts,
                confidence = 0.94f
            )
            banglaCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Bangla",
                languageCode = "bn",
                isMixedLanguage = false,
                detectedScripts = scripts,
                confidence = 0.98f
            )
            banglishHits >= 1 && hasSubstantiveEnglishWord -> LanguageDetectionResult(
                primaryLanguage = "Mixed (Banglish + English)",
                languageCode = "bn-Latn-en",
                isMixedLanguage = true,
                detectedScripts = scripts,
                confidence = 0.89f
            )
            banglishHits >= 1 -> LanguageDetectionResult(
                primaryLanguage = "Banglish (Romanized Bangla)",
                languageCode = "bn-Latn",
                isMixedLanguage = false,
                detectedScripts = scripts,
                confidence = 0.90f
            )
            devanagariCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Hindi",
                languageCode = "hi",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.92f
            )
            tamilCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Tamil",
                languageCode = "ta",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.92f
            )
            teluguCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Telugu",
                languageCode = "te",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.92f
            )
            thaiCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Thai",
                languageCode = "th",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.92f
            )
            arabicCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Arabic",
                languageCode = "ar",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.92f
            )
            cyrillicCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Russian",
                languageCode = "ru",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.90f
            )
            kanaCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Japanese",
                languageCode = "ja",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.91f
            )
            hanCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Chinese",
                languageCode = "zh",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.90f
            )
            hangulCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Korean",
                languageCode = "ko",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.88f
            )
            else -> {
                val euro = detectLatinEuropeanLanguage(text, lowerWords)
                if (euro != null) {
                    LanguageDetectionResult(
                        primaryLanguage = euro.first,
                        languageCode = euro.second,
                        isMixedLanguage = false,
                        detectedScripts = scripts,
                        confidence = 0.84f
                    )
                } else {
                    LanguageDetectionResult(
                        primaryLanguage = "English",
                        languageCode = "en",
                        isMixedLanguage = false,
                        detectedScripts = scripts,
                        confidence = 0.90f
                    )
                }
            }
        }
    }

    private fun hasLikelyEnglishMeetingOrTimeCue(lowerWords: List<String>): Boolean {
        val enCues = setOf(
            "meeting", "on", "at", "flight", "check", "arrival", "time", "schedule",
            "monday", "tue", "wed", "thu", "fri", "sat", "sun", "next", "this", "is", "the", "my", "our", "your"
        )
        return lowerWords.any { it in enCues }
    }
}
