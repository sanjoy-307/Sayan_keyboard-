package com.example.core.language

import kotlin.math.min

/**
 * Ultra-fast on-device dictionary, autocorrect, N-gram & phrase prediction,
 * entity-aware suggestions, contextual emoji hints, and adaptive style learning (< 5ms/keystroke).
 */
class OfflineDictionaryEngine {

    private val englishCore = linkedMapOf(
        "the" to 1000, "to" to 950, "and" to 920, "you" to 900, "that" to 880,
        "for" to 860, "are" to 840, "with" to 830, "have" to 820, "this" to 810,
        "from" to 790, "they" to 780, "will" to 770, "what" to 760, "about" to 750,
        "hello" to 740, "thanks" to 735, "thank" to 730, "please" to 725, "good" to 720,
        "morning" to 710, "night" to 705, "today" to 700, "tomorrow" to 695,
        "meeting" to 680, "project" to 675, "message" to 670, "email" to 665,
        "keyboard" to 660, "android" to 655, "privacy" to 650, "security" to 645,
        "translate" to 640, "language" to 635, "important" to 630, "update" to 625,
        "schedule" to 620, "working" to 615, "ready" to 610, "awesome" to 605,
        "great" to 600, "happy" to 595, "sorry" to 590, "welcome" to 585,
        "quickly" to 580, "offline" to 575, "online" to 570, "assistant" to 565,
        "memory" to 560, "document" to 555, "summary" to 550, "reply" to 545,
        "send" to 540, "call" to 535, "home" to 530, "office" to 525, "time" to 520,
        "help" to 515, "need" to 510, "want" to 505, "make" to 500, "know" to 495,
        "think" to 490, "right" to 485, "there" to 480, "here" to 475, "where" to 470,
        "when" to 465, "would" to 460, "could" to 455, "should" to 450, "because" to 445,
        "sayan" to 690, "voltage" to 440, "current" to 438, "power" to 436, "circuit" to 434,
        "git" to 520, "api" to 510, "app" to 540, "bug" to 500, "dev" to 495,
        "ai" to 560, "ui" to 520, "db" to 480, "io" to 475, "id" to 530,
        "ip" to 490, "url" to 505, "ssh" to 470, "sql" to 515, "pdf" to 535,
        "ok" to 750, "hi" to 745, "json" to 510, "kotlin" to 525, "python" to 515,
        "calc" to 460, "rag" to 465, "tts" to 470, "ocr" to 475, "http" to 460,
        "https" to 465, "gmail" to 500, "wifi" to 510, "otp" to 490
    )

    private val banglaCore = linkedMapOf(
        "আমি" to 1000, "তুমি" to 960, "আপনি" to 940, "আমার" to 920, "তোমার" to 900,
        "বাংলা" to 890, "বাংলাদেশ" to 880, "ভালো" to 870, "কেমন" to 860, "আছো" to 850,
        "আছি" to 840, "ধন্যবাদ" to 830, "শুভ" to 820, "সকাল" to 810, "আজকে" to 800,
        "এখন" to 790, "কোথায়" to 780, "কেন" to 770, "করব" to 760, "হবে" to 750,
        "খুব" to 740, "সুন্দর" to 730, "কাজ" to 720, "সময়" to 710, "মানুষ" to 700,
        "কথা" to 690, "বন্ধু" to 680, "সাথে" to 670, "থেকে" to 660, "জন্য" to 650,
        "সবাই" to 640, "নতুন" to 630, "দিয়ে" to 620, "করে" to 610, "ভালোবাসা" to 600,
        "আসসালামু" to 685, "আলাইকুম" to 680, "শুরু" to 590, "শেষ" to 580, "অবশ্যই" to 575,
        "দয়া" to 570, "অফিস" to 565, "মিটিং" to 560, "রিপোর্ট" to 555,
        "স্বাধীনতা" to 550, "প্রযুক্তি" to 548, "কম্পিউটার" to 546, "শিক্ষা" to 544,
        "প্রয়োজন" to 542, "ব্যবস্থা" to 540, "প্রশ্ন" to 538, "যুক্তাক্ষর" to 536,
        "ভালোবাসি" to 534, "সায়ান" to 532, "পরিবার" to 530, "সমস্যা" to 528,
        "সমাধান" to 526, "সিদ্ধান্ত" to 524, "গুরুত্বপূর্ণ" to 522, "আগামীকাল" to 520,
        "অভিনন্দন" to 518, "শুভেচ্ছা" to 516, "অনুবাদ" to 514, "কিবোর্ড" to 512,
        "মোবাইল" to 510, "ইন্টারনেট" to 508, "সফল" to 506, "বাংলায়" to 504
    )

    private val banglishCore = linkedMapOf(
        "ami" to 1000, "tumi" to 960, "apni" to 940, "amar" to 920, "tomar" to 900,
        "bangla" to 890, "bhalo" to 870, "kemon" to 860, "achho" to 850, "achi" to 840,
        "dhonnobad" to 830, "shuvo" to 820, "sokale" to 810, "ajke" to 800, "ekhon" to 790,
        "kothay" to 780, "keno" to 770, "korbo" to 760, "hobe" to 750, "khub" to 740,
        "sundor" to 730, "kaj" to 720, "somoy" to 710, "kotha" to 690, "bondhu" to 680,
        "assalamu" to 670, "alaikum" to 665, "bhaloi" to 650, "korchi" to 645, "jabo" to 640
    )

    private val hindiCore = linkedMapOf(
        "नमस्ते" to 1000, "धन्यवाद" to 960, "कैसे" to 920, "मैं" to 910, "आप" to 900,
        "ठीक" to 890, "हूँ" to 880, "शुभ" to 860, "प्रभात" to 850, "आज" to 840,
        "काम" to 820, "समय" to 810, "कृपया" to 800, "हाँ" to 790, "नहीं" to 780
    )

    private val arabicCore = linkedMapOf(
        "مرحبا" to 1000, "شكرا" to 960, "السلام" to 940, "عليكم" to 930, "كيف" to 900,
        "حالك" to 890, "بخير" to 880, "صباح" to 860, "الخير" to 855, "مساء" to 840,
        "نعم" to 820, "لا" to 810, "من" to 800, "فضلك" to 795, "ان" to 780
    )

    private val banglishCorrectionMap = mapOf(
        "kmn" to "কেমন",
        "tmi" to "তুমি",
        "tmr" to "তোমার",
        "amr" to "আমার",
        "dhnybd" to "ধন্যবাদ",
        "thnx" to "thanks",
        "pls" to "please",
        "plz" to "please",
        "msg" to "message",
        "bhl" to "ভালো",
        "aso" to "আছো",
        "kno" to "কেন",
        "vlo" to "ভালো",
        "kortechi" to "করতেছি",
        "aschi" to "আসছি",
        "jacchi" to "যাচ্ছি",
        "sobai" to "সবাই"
    )

    private val bigrams = mutableMapOf(
        "good" to mutableListOf("morning", "night", "afternoon", "job"),
        "thank" to mutableListOf("you", "you!", "god"),
        "how" to mutableListOf("are", "about", "much"),
        "are" to mutableListOf("you", "we", "they"),
        "i" to mutableListOf("am", "will", "have", "think"),
        "please" to mutableListOf("send", "check", "update", "let"),
        "ami" to mutableListOf("bhalo", "ekhon", "korbo", "jabo"),
        "tumi" to mutableListOf("kemon", "kothay", "ki", "bhalo"),
        "kemon" to mutableListOf("achho", "achen", "lagche"),
        "আমি" to mutableListOf("ভালো", "এখন", "করব", "বলছি"),
        "তুমি" to mutableListOf("কেমন", "কোথায়", "কি", "ভালো"),
        "কেমন" to mutableListOf("আছো", "আছেন", "লাগছে"),
        "শুভ" to mutableListOf("সকাল", "রাত্রি", "জন্মদিন", "নববর্ষ"),
        "আসসালামু" to mutableListOf("আলাইকুম"),
        "আপনি" to mutableListOf("কেমন", "কোথায়", "কখন"),
        "नमस्ते" to mutableListOf("आप", "कैसे"),
        "السلام" to mutableListOf("عليكم")
    )

    private val phraseCompletions = listOf(
        "how are" to "you today?",
        "thank you" to "very much!",
        "please find" to "attached the report.",
        "ami bhalo" to "achhi, tumi kemon achho?",
        "আমি ভালো" to "আছি, আপনি কেমন আছেন?",
        "আসসালামু আলাইকুম" to "কেমন আছেন?"
    )

    private val personalWords = mutableMapOf<String, Int>()
    private val shortcuts = mutableMapOf<String, String>()

    private data class PoolEntry(val word: String, val lower: String, val freq: Int)

    private fun buildSortedPool(source: Map<String, Int>): List<PoolEntry> =
        source.entries
            .map { (w, f) -> PoolEntry(w, w.lowercase(), f) }
            .sortedByDescending { it.freq }

    // Pre-computed frequency-sorted static pools per layout to eliminate per-keystroke allocations/sorts
    private val sortedEnglishPool: List<PoolEntry> = buildSortedPool(englishCore)
    private val sortedBanglaPool: List<PoolEntry> = buildSortedPool(banglaCore)
    private val sortedHindiPool: List<PoolEntry> = buildSortedPool(hindiCore)
    private val sortedArabicPool: List<PoolEntry> = buildSortedPool(arabicCore)
    private val sortedBanglaPhoneticPool: List<PoolEntry> = buildSortedPool(
        LinkedHashMap<String, Int>(banglaCore.size + banglishCore.size).apply {
            putAll(banglaCore)
            putAll(banglishCore)
        }
    )
    private val sortedBanglishHybridPool: List<PoolEntry> = buildSortedPool(
        LinkedHashMap<String, Int>(banglishCore.size + englishCore.size).apply {
            putAll(banglishCore)
            putAll(englishCore)
        }
    )
    private val sortedPools: Map<KeyboardLayoutKind, List<PoolEntry>> = mapOf(
        KeyboardLayoutKind.ENGLISH_QWERTY to sortedEnglishPool,
        KeyboardLayoutKind.BANGLA_FIXED to sortedBanglaPool,
        KeyboardLayoutKind.BANGLA_PROVAT to sortedBanglaPool,
        KeyboardLayoutKind.BANGLA_NATIONAL to sortedBanglaPool,
        KeyboardLayoutKind.BANGLA_CUSTOM to sortedBanglaPool,
        KeyboardLayoutKind.BANGLA_PHONETIC to sortedBanglaPhoneticPool,
        KeyboardLayoutKind.BANGLISH_HYBRID to sortedBanglishHybridPool,
        KeyboardLayoutKind.HINDI_DEVANAGARI to sortedHindiPool,
        KeyboardLayoutKind.ARABIC_STANDARD to sortedArabicPool
    )
    private val exactLowerSets: Map<KeyboardLayoutKind, Set<String>> =
        sortedPools.mapValues { (_, list) -> list.mapTo(HashSet(list.size * 2)) { it.lower } }

    private fun isPersonalWordCompatible(word: String, layout: KeyboardLayoutKind): Boolean {
        if (word.isEmpty()) return false
        val first = word[0].code
        return when (layout) {
            KeyboardLayoutKind.ENGLISH_QWERTY -> first in 0x0020..0x024F
            KeyboardLayoutKind.BANGLA_FIXED,
            KeyboardLayoutKind.BANGLA_PROVAT,
            KeyboardLayoutKind.BANGLA_NATIONAL,
            KeyboardLayoutKind.BANGLA_CUSTOM -> first in 0x0980..0x09FF
            KeyboardLayoutKind.HINDI_DEVANAGARI -> first in 0x0900..0x097F
            KeyboardLayoutKind.ARABIC_STANDARD -> first in 0x0600..0x06FF ||
                first in 0x0750..0x077F ||
                first in 0x08A0..0x08FF ||
                first in 0xFB50..0xFDFF ||
                first in 0xFE70..0xFEFF
            KeyboardLayoutKind.BANGLA_PHONETIC -> first in 0x0980..0x09FF
            KeyboardLayoutKind.BANGLISH_HYBRID -> true
        }
    }

    @Synchronized
    fun setPersonalWords(words: List<Pair<String, Int>>, shortcutPairs: List<Pair<String, String>>) {
        personalWords.clear()
        words.forEach { (w, freq) -> personalWords[w] = freq }
        shortcuts.clear()
        shortcutPairs.forEach { (trigger, expansion) ->
            val key = trigger.trim().lowercase()
            if (key.isNotEmpty()) shortcuts[key] = expansion
        }
    }

    @Synchronized
    fun learnWord(word: String, previousWord: String? = null) {
        val clean = word.trim()
        if (clean.length < 2) return
        if (personalWords.size >= 1000 && !personalWords.containsKey(clean)) {
            val lowestKey = personalWords.entries.minByOrNull { it.value }?.key
            if (lowestKey != null) personalWords.remove(lowestKey)
        }
        personalWords[clean] = (personalWords[clean] ?: 500) + 25
        if (!previousWord.isNullOrBlank()) {
            val prevKey = previousWord.trim().lowercase()
            if (bigrams.size >= 500 && !bigrams.containsKey(prevKey)) {
                val iter = bigrams.iterator()
                if (iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
            val list = bigrams.getOrPut(prevKey) { mutableListOf() }
            list.remove(clean)
            list.add(0, clean)
            if (list.size > 6) list.removeAt(list.lastIndex)
        }
    }

    @Synchronized
    fun resolveShortcut(token: String): String? = shortcuts[token.lowercase()]

    @Synchronized
    fun predictNextWords(
        previousWord: String,
        layout: KeyboardLayoutKind,
        fullContextBeforeCursor: String = ""
    ): List<String> {
        val prev = previousWord.trim().lowercase()
        val fromBigram = bigrams[prev].orEmpty()
        if (fromBigram.isNotEmpty()) {
            val phraseHit = predictSentenceCompletion(fullContextBeforeCursor)
            return if (phraseHit != null) {
                (listOf(phraseHit) + fromBigram).distinct().take(3)
            } else {
                fromBigram.take(3)
            }
        }
        val phrase = predictSentenceCompletion(fullContextBeforeCursor)
        val defaults = when (layout) {
            KeyboardLayoutKind.BANGLA_FIXED,
            KeyboardLayoutKind.BANGLA_PHONETIC,
            KeyboardLayoutKind.BANGLA_PROVAT,
            KeyboardLayoutKind.BANGLA_NATIONAL,
            KeyboardLayoutKind.BANGLA_CUSTOM -> listOf("আমি", "ভালো", "ধন্যবাদ")
            KeyboardLayoutKind.BANGLISH_HYBRID -> listOf("ami", "bhalo", "thanks")
            KeyboardLayoutKind.HINDI_DEVANAGARI -> listOf("नमस्ते", "धन्यवाद", "कैसे")
            KeyboardLayoutKind.ARABIC_STANDARD -> listOf("مرحبا", "شكرا", "السلام")
            KeyboardLayoutKind.ENGLISH_QWERTY -> listOf("the", "thanks", "please")
        }
        return if (phrase != null) (listOf(phrase) + defaults).distinct().take(3) else defaults
    }

    fun predictSentenceCompletion(contextBeforeCursor: String): String? {
        val lower = contextBeforeCursor.trim().lowercase()
        if (lower.length < 4) return null
        return phraseCompletions.firstOrNull { (trigger, _) -> lower.endsWith(trigger) }?.second
    }

    fun suggestContextualEmojis(text: String): List<String> {
        val lower = text.lowercase()
        return buildList {
            if (lower.contains("thank") || lower.contains("ধন্যবাদ") || lower.contains("dhonnobad") || lower.contains("شكرا")) addAll(listOf("🙏", "✨", "🤝"))
            if (lower.contains("happy") || lower.contains("great") || lower.contains("awesome") || lower.contains("শুভ")) addAll(listOf("🎉", "😊", "🔥"))
            if (lower.contains("love") || lower.contains("ভালোবাসা")) addAll(listOf("❤️", "🥰", "💐"))
            if (lower.contains("meeting") || lower.contains("office") || lower.contains("project")) addAll(listOf("📅", "💼", "📌"))
            if (lower.contains("code") || lower.contains("bug") || lower.contains("android") || lower.contains("sql")) addAll(listOf("💻", "⚡", "🚀"))
            if (lower.contains("bangla") || lower.contains("dhaka") || lower.contains("বাংলা")) add("🇧🇩")
            if (isEmpty()) addAll(listOf("😊", "👍", "✨", "🙏", "❤️", "🚀"))
        }.distinct().take(8)
    }

    @Synchronized
    fun suggestForPrefix(
        prefix: String,
        layout: KeyboardLayoutKind,
        limit: Int = 3,
        allowFuzzy: Boolean = true
    ): List<String> {
        val q = prefix.trim()
        if (q.isEmpty() || limit <= 0) return emptyList()
        val qLower = q.lowercase()

        // Shortcut expansion comes first!
        shortcuts[qLower]?.let { expanded ->
            return listOf(expanded)
        }

        val results = linkedSetOf<String>()

        if (layout != KeyboardLayoutKind.ENGLISH_QWERTY &&
            layout != KeyboardLayoutKind.HINDI_DEVANAGARI &&
            layout != KeyboardLayoutKind.ARABIC_STANDARD
        ) {
            banglishCorrectionMap[qLower]?.let { corrected ->
                results.add(corrected)
            }
        }

        // In Bangla Phonetic, include smart Banglish -> Bangla conversion.
        // Keep BANGLISH_HYBRID suggestions in Latin script so Romanized typing stays consistent.
        if (layout == KeyboardLayoutKind.BANGLA_PHONETIC) {
            val transliterated = BanglishTransliterator.transliterateWord(q)
            if (transliterated.isNotBlank() && transliterated != q) {
                results.add(transliterated)
            }
        }
        if (results.size >= limit) return results.take(limit)

        // Check personal words first (usually small, high user priority)
        if (personalWords.isNotEmpty()) {
            val personalHits = ArrayList<Pair<String, Int>>(4)
            for ((word, freq) in personalWords) {
                if (word.startsWith(q, ignoreCase = true) && isPersonalWordCompatible(word, layout)) {
                    personalHits.add(word to freq)
                }
            }
            if (personalHits.size > 1) {
                personalHits.sortByDescending { it.second }
            }
            for ((word, _) in personalHits) {
                results.add(word)
                if (results.size >= limit) return results.toList()
            }
        }

        // Base pool is already sorted by frequency descending with pre-lowercased keys -> O(N) single pass, zero sort!
        val sortedPool = sortedPools[layout] ?: sortedEnglishPool
        if (layout == KeyboardLayoutKind.BANGLA_PHONETIC) {
            // Prioritize Bangla-script words matching either the transliterated prefix or raw prefix.
            val bnPrefix = BanglishTransliterator.transliterateWord(q)
            if (bnPrefix.isNotBlank() && bnPrefix.any { it.code in 0x0980..0x09FF }) {
                for (i in sortedBanglaPool.indices) {
                    val entry = sortedBanglaPool[i]
                    if (entry.word.startsWith(bnPrefix)) {
                        results.add(entry.word)
                        if (results.size >= limit) return results.toList()
                    }
                }
            }
            // Transliterate matching Banglish prefix entries into Bangla script so Avro suggestions stay Bangla-only.
            for (i in sortedPool.indices) {
                val entry = sortedPool[i]
                if (entry.lower.startsWith(qLower)) {
                    val candidate = if (entry.word.any { it.code in 0x0980..0x09FF }) {
                        entry.word
                    } else {
                        BanglishTransliterator.transliterateWord(entry.word)
                    }
                    if (candidate.isNotBlank() && candidate.any { it.code in 0x0980..0x09FF }) {
                        results.add(candidate)
                        if (results.size >= limit) return results.toList()
                    }
                }
            }
        } else {
            for (i in sortedPool.indices) {
                val entry = sortedPool[i]
                if (entry.lower.startsWith(qLower)) {
                    results.add(entry.word)
                    if (results.size >= limit) return results.toList()
                }
            }
        }

        if (allowFuzzy && results.size < limit && qLower.length >= 3) {
            val fuzzyHits = ArrayList<Triple<String, Int, Int>>(6)
            val qLen = qLower.length
            val maxScan = sortedPool.size.coerceAtMost(140)
            for (i in 0 until maxScan) {
                val entry = sortedPool[i]
                if (kotlin.math.abs(entry.lower.length - qLen) > 2) continue
                val dist = levenshtein(qLower, entry.lower)
                if (dist in 1..2) fuzzyHits.add(Triple(entry.word, dist, entry.freq))
            }
            if (personalWords.isNotEmpty()) {
                var scanned = 0
                for ((word, freq) in personalWords) {
                    if (++scanned > 60) break
                    if (!isPersonalWordCompatible(word, layout)) continue
                    if (kotlin.math.abs(word.length - qLen) > 2) continue
                    val dist = levenshtein(qLower, word.lowercase())
                    if (dist in 1..2) fuzzyHits.add(Triple(word, dist, freq))
                }
            }
            if (fuzzyHits.size > 1) {
                fuzzyHits.sortWith(compareBy<Triple<String, Int, Int>> { it.second }.thenByDescending { it.third })
            }
            for ((word, _, _) in fuzzyHits) {
                if (layout == KeyboardLayoutKind.BANGLA_PHONETIC) {
                    val candidate = if (word.any { it.code in 0x0980..0x09FF }) {
                        word
                    } else {
                        BanglishTransliterator.transliterateWord(word)
                    }
                    if (candidate.isNotBlank() && candidate.any { it.code in 0x0980..0x09FF }) {
                        results.add(candidate)
                    }
                } else {
                    results.add(word)
                }
                if (results.size >= limit) break
            }
        }

        return results.toList()
    }

    @Synchronized
    fun autocorrectWord(word: String, layout: KeyboardLayoutKind): String {
        val clean = word.trim()
        if (clean.length < 2) return word
        // Never autocorrect URLs, emails, paths, code tokens, handles, hashtags, digits, or acronyms
        if (clean.any { it.isDigit() } ||
            clean.contains('@') ||
            clean.contains('/') ||
            clean.contains('\\') ||
            clean.contains('_') ||
            clean.contains('.') ||
            clean.contains('^') ||
            clean.contains(':') ||
            clean.startsWith('#') ||
            clean.startsWith(';') ||
            (clean.length <= 5 && clean.all { it.isUpperCase() })
        ) {
            return word
        }
        val cleanLower = clean.lowercase()
        banglishCorrectionMap[cleanLower]?.let { mapped ->
            if (layout != KeyboardLayoutKind.ENGLISH_QWERTY &&
                layout != KeyboardLayoutKind.HINDI_DEVANAGARI &&
                layout != KeyboardLayoutKind.ARABIC_STANDARD
            ) {
                return mapped
            }
        }
        if (layout == KeyboardLayoutKind.BANGLA_PHONETIC) {
            return BanglishTransliterator.transliterateWord(clean)
        }
        if (layout == KeyboardLayoutKind.BANGLISH_HYBRID && BanglishTransliterator.isLikelyEnglishWord(clean)) {
            return word
        }
        val exactSet = exactLowerSets[layout] ?: emptySet()
        if (cleanLower in exactSet ||
            personalWords.keys.any { it.equals(clean, ignoreCase = true) }
        ) {
            return word
        }
        // Avoid over-aggressive edits on very short (< 3 char) Latin tokens
        if (clean.length < 3 && clean.all { it in 'A'..'Z' || it in 'a'..'z' }) {
            return word
        }
        val sortedPool = sortedPools[layout] ?: sortedEnglishPool
        val cleanLen = cleanLower.length
        var bestWord: String? = null
        for (i in sortedPool.indices) {
            val entry = sortedPool[i]
            if (kotlin.math.abs(entry.lower.length - cleanLen) > 1) continue
            if (damerauDistance(cleanLower, entry.lower) == 1) {
                bestWord = entry.word
                break // sortedPool is pre-sorted descending by frequency, first hit is highest frequency!
            }
        }
        val best = bestWord ?: return word

        return when {
            clean.length >= 2 && clean.filter { it.isLetter() }.let { it.isNotEmpty() && it.all(Char::isUpperCase) } ->
                best.uppercase()
            clean.first().isUpperCase() && best.first().isLowerCase() ->
                best.replaceFirstChar { it.uppercaseChar() }
            else -> best
        }
    }

    @Synchronized
    fun allKnownWords(layout: KeyboardLayoutKind): List<String> = when (layout) {
        KeyboardLayoutKind.ENGLISH_QWERTY -> (personalWords.keys + englishCore.keys).distinct()
        KeyboardLayoutKind.BANGLA_FIXED,
        KeyboardLayoutKind.BANGLA_PROVAT,
        KeyboardLayoutKind.BANGLA_NATIONAL,
        KeyboardLayoutKind.BANGLA_CUSTOM -> (personalWords.keys + banglaCore.keys + banglishCore.keys).distinct()
        KeyboardLayoutKind.BANGLA_PHONETIC -> (personalWords.keys + banglishCore.keys + banglaCore.keys).distinct()
        KeyboardLayoutKind.BANGLISH_HYBRID -> (personalWords.keys + banglishCore.keys + englishCore.keys).distinct()
        KeyboardLayoutKind.HINDI_DEVANAGARI -> (personalWords.keys + hindiCore.keys).distinct()
        KeyboardLayoutKind.ARABIC_STANDARD -> (personalWords.keys + arabicCore.keys).distinct()
    }

    companion object {
        fun levenshtein(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            val dp = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                var prev = i - 1
                dp[0] = i
                for (j in 1..b.length) {
                    val temp = dp[j]
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prev + cost)
                    prev = temp
                }
            }
            return dp[b.length]
        }

        fun damerauDistance(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            val dp = Array(a.length + 1) { IntArray(b.length + 1) }
            for (i in 0..a.length) dp[i][0] = i
            for (j in 0..b.length) dp[0][j] = j
            for (i in 1..a.length) {
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    var best = min(
                        min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                        dp[i - 1][j - 1] + cost
                    )
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                        best = min(best, dp[i - 2][j - 2] + 1)
                    }
                    dp[i][j] = best
                }
            }
            return dp[a.length][b.length]
        }
    }
}
