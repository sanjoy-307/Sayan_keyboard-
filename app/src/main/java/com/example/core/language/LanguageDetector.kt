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
        "parbo", "khub", "sundor", "ashbo", "jabo", "mon", "bhai", "vai", "apu",
        "eta", "ekta", "koro", "korun", "dao", "den", "likho", "likhe", "kholo", "khulo",
        "bondho", "ager", "sob", "shob", "thik", "notun", "pichone", "samne", "dekhao",
        "khojo", "hisab", "chalu", "kotha", "accha", "bolo", "bolun", "bujhi", "bujhlam",
        "muche", "sesh", "shesh", "shuru", "onubad", "lekha", "jao", "korchi", "pari"
    )

    fun detect(text: String): LanguageDetectionResult {
        if (text.isBlank()) {
            return LanguageDetectionResult("English", "en", false, setOf(ScriptFamily.LATIN), 0.5f)
        }

        var banglaCount = 0
        var latinCount = 0
        var devanagariCount = 0
        var arabicCount = 0
        var cyrillicCount = 0
        var cjkCount = 0
        var hangulCount = 0

        for (ch in text) {
            when (ch.code) {
                in 0x0980..0x09FF -> banglaCount++
                in 0x0041..0x007A, in 0x00C0..0x024F -> latinCount++
                in 0x0900..0x097F -> devanagariCount++
                in 0x0600..0x06FF -> arabicCount++
                in 0x0400..0x04FF -> cyrillicCount++
                in 0x4E00..0x9FFF, in 0x3040..0x30FF -> cjkCount++
                in 0xAC00..0xD7AF -> hangulCount++
            }
        }

        val scripts = buildSet {
            if (banglaCount > 0) add(ScriptFamily.BENGALI)
            if (latinCount > 0) add(ScriptFamily.LATIN)
            if (devanagariCount > 0) add(ScriptFamily.DEVANAGARI)
            if (arabicCount > 0) add(ScriptFamily.ARABIC)
            if (cyrillicCount > 0) add(ScriptFamily.CYRILLIC)
            if (cjkCount > 0) add(ScriptFamily.CJK)
            if (hangulCount > 0) add(ScriptFamily.HANGUL)
        }

        val words = text.lowercase().split(Regex("\\W+")).filter { it.isNotBlank() }
        val banglishHits = words.count { it in banglishMarkers }

        return when {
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
            banglishHits >= 1 && words.any { BanglishTransliterator.isLikelyEnglishWord(it) } -> LanguageDetectionResult(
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
            cjkCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Chinese / Japanese",
                languageCode = "zh-ja",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.88f
            )
            hangulCount > 0 -> LanguageDetectionResult(
                primaryLanguage = "Korean",
                languageCode = "ko",
                isMixedLanguage = latinCount > 0,
                detectedScripts = scripts,
                confidence = 0.88f
            )
            else -> LanguageDetectionResult(
                primaryLanguage = "English",
                languageCode = "en",
                isMixedLanguage = false,
                detectedScripts = scripts,
                confidence = 0.90f
            )
        }
    }
}
