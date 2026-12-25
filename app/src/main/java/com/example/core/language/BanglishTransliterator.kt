package com.example.core.language

/**
 * Deterministic, ultra-fast offline Avro-style Banglish <-> Bangla transliteration engine.
 * Supports:
 * 1. Curated high-frequency Bangla words for exact natural spelling
 * 2. Phonetic syllable state-machine for arbitrary unseen Banglish words
 * 3. Reverse Bangla -> Banglish romanization
 * 4. Mixed Banglish + English sentence smart conversion
 */
object BanglishTransliterator {

    private val curatedWordMap = mapOf(
        "ami" to "আমি",
        "tumi" to "তুমি",
        "apni" to "আপনি",
        "amra" to "আমরা",
        "tomra" to "তোমরা",
        "tara" to "তারা",
        "amar" to "আমার",
        "tomar" to "তোমার",
        "apnar" to "আপনার",
        "amader" to "আমাদের",
        "bangla" to "বাংলা",
        "bangladesh" to "বাংলাদেশ",
        "dhaka" to "ঢাকা",
        "kolkata" to "কলকাতা",
        "bhalo" to "ভালো",
        "valo" to "ভালো",
        "kemon" to "কেমন",
        "achho" to "আছো",
        "acho" to "আছো",
        "achhi" to "আছি",
        "achi" to "আছি",
        "achen" to "আছেন",
        "achhen" to "আছেন",
        "dhonnobad" to "ধন্যবাদ",
        "shuvo" to "শুভ",
        "shuveccha" to "শুভেচ্ছা",
        "sokal" to "সকাল",
        "sokale" to "সকালে",
        "bikal" to "বিকাল",
        "rat" to "রাত",
        "ratri" to "রাত্রি",
        "ajke" to "আজকে",
        "aj" to "আজ",
        "kal" to "কাল",
        "ekhon" to "এখন",
        "kothay" to "কোথায়",
        "kothai" to "কোথায়",
        "keno" to "কেন",
        "ki" to "কি",
        "kee" to "কী",
        "kivabe" to "কিভাবে",
        "kibhabe" to "কীভাবে",
        "kokhon" to "কখন",
        "khub" to "খুব",
        "sundor" to "সুন্দর",
        "shundor" to "সুন্দর",
        "hobe" to "হবে",
        "hoyeche" to "হয়েছে",
        "hoyechhe" to "হয়েছে",
        "korbo" to "করব",
        "korchi" to "করছি",
        "korchhi" to "করছি",
        "koro" to "করো",
        "korun" to "করুন",
        "pari" to "পারি",
        "parbo" to "পারব",
        "lagbe" to "লাগবে",
        "chai" to "চাই",
        "jao" to "যাও",
        "jabo" to "যাব",
        "asho" to "আসো",
        "ashbo" to "আসব",
        "dekha" to "দেখা",
        "kotha" to "কথা",
        "bondhu" to "বন্ধু",
        "bhai" to "ভাই",
        "vai" to "ভাই",
        "apu" to "আপু",
        "ma" to "মা",
        "baba" to "বাবা",
        "ghor" to "ঘর",
        "bari" to "বাড়ি",
        "kaj" to "কাজ",
        "somoy" to "সময়",
        "shomoy" to "সময়",
        "din" to "দিন",
        "bosor" to "বছর",
        "bochor" to "বছর",
        "manush" to "মানুষ",
        "desh" to "দেশ",
        "bhasha" to "ভাষা",
        "vasa" to "ভাষা",
        "mon" to "মন",
        "prem" to "প্রেম",
        "bhalobasha" to "ভালোবাসা",
        "valobasha" to "ভালোবাসা",
        "obostha" to "অবস্থা",
        "khabar" to "খাবার",
        "pani" to "পানি",
        "jol" to "জল",
        "cha" to "চা",
        "boi" to "বই",
        "lekha" to "লেখা",
        "pora" to "পড়া",
        "shona" to "শোনা",
        "jana" to "জানা",
        "jani" to "জানি",
        "janina" to "জানিনা",
        "na" to "না",
        "ha" to "হ্যাঁ",
        "hya" to "হ্যাঁ",
        "ji" to "জ্বী",
        "to" to "তো",
        "ebong" to "এবং",
        "ar" to "আর",
        "kintu" to "কিন্তু",
        "tobe" to "তবে",
        "jodi" to "যদি",
        "tahole" to "তাহলে",
        "jonno" to "জন্য",
        "sathe" to "সাথে",
        "shathe" to "সাথে",
        "theke" to "থেকে",
        "diye" to "দিয়ে",
        "niye" to "নিয়ে",
        "kore" to "করে",
        "bole" to "বলে",
        "chilo" to "ছিল",
        "chhilo" to "ছিল",
        "ekta" to "একটা",
        "akta" to "একটা",
        "onek" to "অনেক",
        "sob" to "সব",
        "shob" to "সব",
        "kichu" to "কিছু",
        "kichhu" to "কিছু",
        "notun" to "নতুন",
        "puraton" to "পুরাতন",
        "boro" to "বড়",
        "choto" to "ছোট",
        "chhoto" to "ছোট",
        "koto" to "কত",
        "du:kho" to "দুঃখ",
        "ni:shwas" to "নিঃশ্বাস",
        "joto" to "যত",
        "moto" to "মত",
        "hoto" to "হত",
        "gelo" to "গেল",
        "elo" to "এলো",
        "hocche" to "হচ্ছে",
        "hochhe" to "হচ্ছে",
        "hoye" to "হয়ে",
        "korlam" to "করলাম",
        "bollam" to "বললাম",
        "dilam" to "দিলাম",
        "nilam" to "নিলাম",
        "bujhlam" to "বুঝলাম",
        "thake" to "থাকে",
        "thakbo" to "থাকব",
        "tader" to "তাদের",
        "amake" to "আমাকে",
        "tomake" to "তোমাকে",
        "apnake" to "আপনাকে",
        "parina" to "পারিনা",
        "ashchi" to "আসছি",
        "aschi" to "আসছি",
        "jacchi" to "যাচ্ছি",
        "khacchi" to "খাচ্ছি",
        "kortechi" to "করতেছি",
        "kortesi" to "করতেছি",
        "bolchi" to "বলছি",
        "boltesi" to "বলতেছি",
        "parchi" to "পারছি",
        "bujhchi" to "বুঝছি",
        "amr" to "আমার",
        "kmn" to "কেমন",
        "kno" to "কেন",
        "vlo" to "ভালো",
        "sobai" to "সবাই",
        "shobai" to "সবাই",
        "korte" to "করতে",
        "kortam" to "করতাম",
        "kortei" to "করতেই",
        "porte" to "পড়তে",
        "morte" to "মরতে",
        "sotyo" to "সত্য",
        "bishwo" to "বিশ্ব",
        "swadhinota" to "স্বাধীনতা",
        "sadhinota" to "স্বাধীনতা",
        "projukti" to "প্রযুক্তি",
        "computer" to "কম্পিউটার",
        "kompiutar" to "কম্পিউটার",
        "komputar" to "কম্পিউটার",
        "shikkha" to "শিক্ষা",
        "sikkha" to "শিক্ষা",
        "proyojon" to "প্রয়োজন",
        "proyjon" to "প্রয়োজন",
        "byabostha" to "ব্যবস্থা",
        "bebostha" to "ব্যবস্থা",
        "proshno" to "প্রশ্ন",
        "prosno" to "প্রশ্ন",
        "juktakkhor" to "যুক্তাক্ষর",
        "juktakhor" to "যুক্তাক্ষর",
        "valobashi" to "ভালোবাসি",
        "bhalobashi" to "ভালোবাসি",
        "sayan" to "সায়ান",
        "poribar" to "পরিবার",
        "agamikal" to "আগামীকাল",
        "siddhanto" to "সিদ্ধান্ত",
        "guruttopurno" to "গুরুত্বপূর্ণ",
        "somossa" to "সমস্যা",
        "shomossa" to "সমস্যা",
        "somadhan" to "সমাধান",
        "shomadhan" to "সমাধান",
        "oboshshoi" to "অবশ্যই",
        "obosshoi" to "অবশ্যই",
        "ovinnondon" to "অভিনন্দন",
        "obhinondon" to "অভিনন্দন",
        "banglay" to "বাংলায়",
        "likhchi" to "লিখছি",
        "likhte" to "লিখতে",
        "shobdo" to "শব্দ",
        "onubad" to "অনুবাদ",
        "kibord" to "কিবোর্ড",
        "shofol" to "সফল"
    )

    private val consonants = listOf(
        "chh" to "ছ", "kh" to "খ", "gh" to "ঘ", "ng" to "ঙ",
        "ch" to "চ", "jh" to "ঝ", "th" to "থ", "dh" to "ধ",
        "ph" to "ফ", "bh" to "ভ", "sh" to "শ", "Sh" to "ষ",
        "Th" to "ঠ", "Dh" to "ঢ", "Rh" to "ঢ়", "NG" to "ঞ",
        "k" to "ক", "g" to "গ", "c" to "চ", "j" to "জ",
        "T" to "ট", "D" to "ড", "N" to "ণ", "t" to "ত",
        "d" to "দ", "n" to "ন", "p" to "প", "f" to "ফ",
        "b" to "ব", "v" to "ভ", "m" to "ম", "z" to "য",
        "y" to "য়", "r" to "র", "l" to "ল", "s" to "স",
        "h" to "হ", "R" to "ড়", "w" to "ও"
    )

    private val independentVowels = listOf(
        "ou" to "ঔ", "oi" to "ঐ", "aa" to "আ", "ee" to "ঈ",
        "oo" to "ঊ", "ri" to "ঋ", "a" to "অ", "A" to "আ",
        "i" to "ই", "I" to "ঈ", "u" to "উ", "U" to "ঊ",
        "e" to "এ", "E" to "এ", "o" to "ও", "O" to "ও"
    )

    private val vowelKars = listOf(
        "ou" to "ৌ", "oi" to "ৈ", "aa" to "া", "ee" to "ী",
        "oo" to "ূ", "ri" to "ৃ", "a" to "া", "A" to "া",
        "i" to "ি", "I" to "ী", "u" to "ু", "U" to "ূ",
        "e" to "ে", "E" to "ে", "o" to "ো", "O" to "ো"
    )

    private val banglaDigits = mapOf(
        '0' to '০', '1' to '১', '2' to '২', '3' to '৩', '4' to '৪',
        '5' to '৫', '6' to '৬', '7' to '৭', '8' to '৮', '9' to '৯'
    )

    private val commonEnglishWords = setOf(
        "the", "is", "are", "was", "were", "and", "or", "but", "for", "with",
        "office", "meeting", "project", "email", "message", "please", "thank",
        "thanks", "sorry", "hello", "hi", "bye", "ok", "okay", "yes", "no",
        "good", "morning", "night", "today", "tomorrow", "file", "send",
        "call", "phone", "app", "android", "keyboard", "smart", "important",
        "update", "check", "report", "system", "code", "test", "work", "home",
        "data", "center", "centre", "transformer", "generator", "breaker",
        "switchgear", "server", "network", "router", "voltage", "current",
        "power", "factor", "load", "phase", "panel", "cable", "battery",
        "inverter", "cooling", "rack", "alarm", "fault", "maintenance",
        "backup", "status", "engineer", "client", "manager", "team",
        "submit", "review", "yesterday", "document", "image", "camera",
        "video", "audio", "movie", "speaker", "subtitle", "translate",
        "translation", "language", "voice", "bluetooth", "settings",
        "privacy", "security", "password", "calculator", "clipboard",
        "go", "will", "my", "in", "on", "you", "this", "that", "note",
        "have", "has", "had", "do", "does", "did", "can", "could", "would", "should",
        "be", "been", "it", "we", "he", "she", "they", "me", "us", "him", "her", "them",
        "not", "if", "so", "at", "by", "of", "from", "as", "all", "new", "now",
        "get", "make", "know", "like", "time", "just", "more", "only", "very", "also",
        "after", "before", "need", "want", "help", "see", "use", "come", "take", "give",
        "look", "day", "year", "dr", "mr", "mrs", "ms", "etc", "vs"
    )

    private val abbreviationRegex = Regex("""^(?:dr|mr|mrs|ms|prof|st|jr|sr|etc|vs|e\.g|i\.e)\.$""", RegexOption.IGNORE_CASE)
    private val conjunctSeconds = setOf(
        "r", "l", "t", "d", "k", "p", "m", "n", "s", "b", "g", "j",
        "T", "D", "N", "sh", "Sh", "th", "dh", "kh", "gh", "ph", "bh"
    )

    private val acronymRegex = Regex("^[A-Z]{2,6}$")

    fun isLikelyEnglishWord(word: String): Boolean =
        word.lowercase() in commonEnglishWords || acronymRegex.matches(word)

    fun transliterateWord(word: String): String {
        if (word.isBlank()) return word
        val trimmed = word.trim()
        val lower = trimmed.lowercase()
        curatedWordMap[lower]?.let { return it }

        val sb = StringBuilder()
        var idx = 0
        var prevWasConsonant = false

        while (idx < trimmed.length) {
            val ch = trimmed[idx]

            // Digits
            banglaDigits[ch]?.let {
                sb.append(it)
                idx++
                prevWasConsonant = false
                continue
            }

            // Preserve decimal point when followed by a digit (e.g. 3.14 -> ৩.১৪, .5 -> .৫),
            // while trailing sentence periods (e.g. 2026.) still convert to Bangla dari ।
            if (ch == '.') {
                val nextDigit = idx + 1 < trimmed.length && trimmed[idx + 1].isDigit()
                sb.append(if (nextDigit) '.' else '।')
                idx++
                prevWasConsonant = false
                continue
            }
            // Special nasal / visarga markers (MUST run before !ch.isLetter(), otherwise unreachable dead keys)
            if (ch == '^') {
                sb.append('ঁ')
                idx++
                prevWasConsonant = false
                continue
            }
            if (ch == ':' && sb.isNotEmpty() && (prevWasConsonant || sb.last() in '\u0985'..'\u09CD')) {
                sb.append('ঃ')
                idx++
                prevWasConsonant = false
                continue
            }

            if (!ch.isLetter()) {
                sb.append(ch)
                idx++
                prevWasConsonant = false
                continue
            }

            // Match consonant first
            val matchedConsonant = consonants.firstOrNull { (roman, _) ->
                trimmed.regionMatches(idx, roman, 0, roman.length, ignoreCase = false)
            } ?: consonants.firstOrNull { (roman, _) ->
                trimmed.regionMatches(idx, roman, 0, roman.length, ignoreCase = true)
            }

            if (matchedConsonant != null) {
                val (roman, bangla) = matchedConsonant
                // Check for conjuncts (consonant immediately following consonant without vowel)
                if (prevWasConsonant && sb.isNotEmpty()) {
                    val lastChar = sb.last()
                    if (lastChar in '\u0995'..'\u09B9') {
                        when {
                            roman == "y" -> {
                                sb.append('্').append('য')
                                idx += roman.length
                                prevWasConsonant = true
                                continue
                            }
                            roman == "w" -> {
                                sb.append('্').append('ব')
                                idx += roman.length
                                prevWasConsonant = true
                                continue
                            }
                            idx + roman.length < trimmed.length && roman in conjunctSeconds -> {
                                sb.append('্')
                            }
                        }
                    }
                }
                sb.append(bangla)
                idx += roman.length
                prevWasConsonant = true
                continue
            }

            // Match vowel
            val vowelList = if (prevWasConsonant) vowelKars else independentVowels
            val matchedVowel = vowelList.firstOrNull { (roman, _) ->
                trimmed.regionMatches(idx, roman, 0, roman.length, ignoreCase = false)
            } ?: vowelList.firstOrNull { (roman, _) ->
                trimmed.regionMatches(idx, roman, 0, roman.length, ignoreCase = true)
            }

            if (matchedVowel != null) {
                val (roman, bangla) = matchedVowel
                sb.append(bangla)
                idx += roman.length
                prevWasConsonant = false
                continue
            }

            sb.append(ch)
            idx++
            prevWasConsonant = false
        }
        return sb.toString()
    }

    private val urlOrEmailRegex = Regex("""^(https?://\S+|www\.\S+|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,})$""", RegexOption.IGNORE_CASE)
    private val ipOrTechTokenRegex = Regex("""^(\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?|[@#][A-Za-z0-9._-]+)$""")

    /**
     * Converts a mixed Banglish sentence while preserving emails, URLs, IP addresses, paths, handles, code tokens, decimals, and known English words.
     */
    fun transliterateSentence(sentence: String, preserveEnglishWords: Boolean = true): String {
        if (sentence.isBlank()) return sentence
        val parts = Regex("""(\s+|\S+)""").findAll(sentence)
        val out = StringBuilder()
        for (partMatch in parts) {
            val chunk = partMatch.value
            if (chunk.isBlank() ||
                urlOrEmailRegex.matches(chunk) ||
                ipOrTechTokenRegex.matches(chunk) ||
                abbreviationRegex.matches(chunk) ||
                '/' in chunk ||
                '\\' in chunk ||
                '_' in chunk
            ) {
                out.append(chunk)
                continue
            }
            val subTokens = Regex("([A-Za-z0-9^:]+(?:\\.[0-9]+)*|[^A-Za-z0-9^:]+)").findAll(chunk)
            for (match in subTokens) {
                val token = match.value
                if (token.first().isLetter()) {
                    val trimmedColon = token.trimEnd(':')
                    val trailingColons = token.substring(trimmedColon.length)
                    val colonIdx = token.indexOf(':')
                    val beforeFirstColon = if (colonIdx > 0) token.substring(0, colonIdx) else ""
                    val afterFirstColon = if (colonIdx in 1 until token.lastIndex) token.substring(colonIdx + 1) else ""
                    if (preserveEnglishWords && isLikelyEnglishWord(token)) {
                        out.append(token)
                    } else if (preserveEnglishWords && trailingColons.isNotEmpty() && isLikelyEnglishWord(trimmedColon)) {
                        out.append(trimmedColon).append(trailingColons)
                    } else if (preserveEnglishWords &&
                        beforeFirstColon.isNotEmpty() &&
                        afterFirstColon.isNotEmpty() &&
                        isLikelyEnglishWord(beforeFirstColon) &&
                        !afterFirstColon.contains(':')
                    ) {
                        out.append(beforeFirstColon).append(':').append(
                            if (isLikelyEnglishWord(afterFirstColon)) afterFirstColon else transliterateWord(afterFirstColon)
                        )
                    } else {
                        out.append(transliterateWord(token))
                    }
                } else if (token.any { it.isDigit() } && '.' in token) {
                    out.append(token) // Preserve decimals like 3.14 cleanly
                } else if (token == "." && out.isNotEmpty() && out.last() in '\u0980'..'\u09FF') {
                    out.append('।')
                } else {
                    out.append(token)
                }
            }
        }
        return out.toString()
    }

    private val reverseMap = mapOf(
        "অ" to "o", "আ" to "a", "ই" to "i", "ঈ" to "ee", "উ" to "u", "ঊ" to "oo",
        "ঋ" to "ri", "এ" to "e", "ঐ" to "oi", "ও" to "o", "ঔ" to "ou",
        "া" to "a", "ি" to "i", "ী" to "ee", "ু" to "u", "ূ" to "oo",
        "ৃ" to "ri", "ে" to "e", "ৈ" to "oi", "ো" to "o", "ৌ" to "ou",
        "ক" to "k", "খ" to "kh", "গ" to "g", "ঘ" to "gh", "ঙ" to "ng",
        "চ" to "ch", "ছ" to "chh", "জ" to "j", "ঝ" to "jh", "ঞ" to "n",
        "ট" to "t", "ঠ" to "th", "ড" to "d", "ঢ" to "dh", "ণ" to "n",
        "ত" to "t", "থ" to "th", "দ" to "d", "ধ" to "dh", "ন" to "n",
        "প" to "p", "ফ" to "ph", "ব" to "b", "ভ" to "bh", "ম" to "m",
        "য" to "j", "র" to "r", "ল" to "l", "শ" to "sh", "ষ" to "sh",
        "স" to "s", "হ" to "h", "ড়" to "r", "ঢ়" to "rh", "য়" to "y",
        "\u09DC" to "r", "\u09DD" to "rh", "\u09DF" to "y",
        "ৎ" to "t", "ং" to "ng", "ঃ" to "h", "ঁ" to "", "্" to "",
        "০" to "0", "১" to "1", "২" to "2", "৩" to "3", "৪" to "4",
        "৫" to "5", "৬" to "6", "৭" to "7", "৮" to "8", "৯" to "9",
        "।" to ".",
        "ৗ" to "ou"
    )

    fun toBanglish(banglaText: String): String {
        if (banglaText.isBlank()) return banglaText
        val sb = StringBuilder()
        var i = 0
        while (i < banglaText.length) {
            if (i + 3 <= banglaText.length) {
                val threeChar = banglaText.substring(i, i + 3)
                val threeMapped = when (threeChar) {
                    "ক্ষ" -> "ksh"
                    "জ্ঞ" -> "gy"
                    else -> null
                }
                if (threeMapped != null) {
                    sb.append(threeMapped)
                    i += 3
                    continue
                }
            }
            val twoChar = if (i + 2 <= banglaText.length) banglaText.substring(i, i + 2) else ""
            val twoMapped = when (twoChar) {
                "্য" -> "y"
                "্র" -> "r"
                "্ব" -> "w"
                else -> if (twoChar.isNotEmpty()) reverseMap[twoChar] else null
            }
            if (twoMapped != null) {
                sb.append(twoMapped)
                i += 2
                continue
            }
            val ch = banglaText[i]
            val mapped = reverseMap[ch.toString()]
            if (mapped != null) {
                sb.append(mapped)
                // Insert inherent 'o' if consonant is followed by another consonant (not hasanta/kar)
                if (ch in '\u0995'..'\u09B9' && i + 1 < banglaText.length) {
                    val next = banglaText[i + 1]
                    if (next in '\u0995'..'\u09B9') {
                        sb.append('o')
                    }
                }
            } else {
                sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }
}
