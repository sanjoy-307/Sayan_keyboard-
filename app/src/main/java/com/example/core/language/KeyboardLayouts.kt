package com.example.core.language

/**
 * Key matrices and engineering/developer symbol catalogs for Sayan Keyboard.
 */
object KeyboardLayouts {

    val numberRow = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
    val banglaNumberRow = listOf("১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯", "০")

    fun numberRowForLayout(layout: KeyboardLayoutKind): List<Pair<String, String>> {
        val isBn = isBanglaLayout(layout)
        return numberRow.indices.map { idx ->
            val en = numberRow[idx]
            val bn = banglaNumberRow[idx]
            if (isBn) bn to en else en to bn
        }
    }

    val functionShortcutRow = listOf("(", ")", "=", "/", "+", "-", ":", "_", "\"", "৳")

    val englishRows = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    val banglaFixedRows = listOf(
        listOf("দ", "ূ", "ী", "র", "ট", "এ", "ু", "ি", "ও", "প"),
        listOf("া", "স", "ড", "ত", "গ", "হ", "জ", "ক", "ল"),
        listOf("য", "শ", "চ", "ভ", "ব", "ন", "ম")
    )

    val banglaFixedShiftedRows = listOf(
        listOf("ধ", "ঊ", "ঈ", "ড়", "ঠ", "ঐ", "উ", "ই", "ঔ", "ফ"),
        listOf("অ", "ষ", "ঢ", "থ", "ঘ", "ঃ", "ঝ", "খ", "ঙ"),
        listOf("৳", "।", "ছ", "ং", "ঁ", "ণ", "ৎ")
    )

    val banglaProvatRows = listOf(
        listOf("দ", "ূ", "ী", "র", "ট", "এ", "ু", "ি", "ও", "প"),
        listOf("া", "স", "ড", "ত", "গ", "হ", "জ", "ক", "ল"),
        listOf("য়", "শ", "চ", "ভ", "ব", "ন", "ম")
    )

    val banglaProvatShiftedRows = listOf(
        listOf("ধ", "ঊ", "ঈ", "ড়", "ঠ", "ঐ", "উ", "ই", "ঔ", "ফ"),
        listOf("অ", "ষ", "ঢ", "থ", "ঘ", "ঃ", "ঝ", "খ", "ঙ"),
        listOf("য", "ৎ", "ছ", "ঋ", "ঞ", "ণ", "ং")
    )

    val banglaNationalRows = listOf(
        listOf("ঙ", "য", "ড", "প", "ট", "চ", "জ", "হ", "গ", "ড়"),
        listOf("ৃ", "ু", "ি", "া", "্", "ব", "ক", "ত", "দ"),
        listOf("ো", "ে", "র", "ন", "স", "ম", "ল")
    )

    val banglaNationalShiftedRows = listOf(
        listOf("ং", "য়", "ঢ", "ফ", "ঠ", "ছ", "ঝ", "ঃ", "ঘ", "ঢ়"),
        listOf("ঋ", "ূ", "ী", "অ", "আ", "ভ", "খ", "থ", "ধ"),
        listOf("ৌ", "ৈ", "শ", "ণ", "ষ", "এ", "ও")
    )

    val hindiRows = listOf(
        listOf("ौ", "ै", "ा", "ी", "ू", "ब", "ह", "ग", "द", "ज"),
        listOf("ो", "े", "्", "ि", "ु", "प", "र", "क", "त"),
        listOf("ं", "म", "न", "व", "ल", "स", "य")
    )

    val hindiShiftedRows = listOf(
        listOf("औ", "ऐ", "आ", "ई", "ऊ", "भ", "ङ", "घ", "ध", "झ"),
        listOf("ओ", "ए", "अ", "इ", "उ", "फ", "ख", "थ", "छ"),
        listOf("ँ", "ट", "ठ", "ड", "ढ", "ण", "श", "ष")
    )

    val arabicRows = listOf(
        listOf("ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح"),
        listOf("ش", "س", "ي", "ب", "ل", "ا", "ت", "ن", "م"),
        listOf("ج", "د", "ر", "و", "ط", "ك", "ة")
    )

    val arabicShiftedRows = listOf(
        listOf("ذ", "ز", "ظ", "أ", "إ", "آ", "ؤ", "ئ", "ء", "ى"),
        listOf("لا", "لأ", "لإ", "لآ", "ـ", "َ", "ُ", "ِ", "ّ"),
        listOf("ْ", "ً", "ٌ", "ٍ", "؛", "،", "؟")
    )

    val symbolRows = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf("@", "#", "৳", "$", "%", "&", "-", "+", "(", ")"),
        listOf("*", "\"", "'", ":", ";", "!", "?", "/", "।")
    )

    fun parseCustomBanglaRows(csvRows: String): List<List<String>> {
        val parsed = csvRows.split("|").map { row ->
            row.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }.filter { it.size >= 5 }
        return if (parsed.size >= 3) parsed.take(3) else banglaFixedRows
    }

    /**
     * Dedicated Bangla matra, hasanta (হসন্ত), and fola (য-ফলা, র-ফলা, ব-ফলা, ম-ফলা) strip
     * so every core Bangla combining mark is always one tap away across all Bangla layouts.
     */
    val banglaDiacriticAndFolaStrip = listOf(
        "্", "্য", "্র", "্ব", "্ম",
        "া", "ি", "ী", "ু", "ূ", "ৃ", "ে", "ৈ", "ো", "ৌ",
        "ঁ", "ং", "ঃ", "ৎ", "।"
    )

    /**
     * Common Bangla conjuncts (যুক্তাক্ষর) for fast, accurate, clutter-free typing.
     */
    val banglaConjunctStrip = listOf(
        "ক্ত", "ক্ষ", "জ্ঞ", "ঞ্জ", "ত্ত", "ত্র", "ন্ত", "ন্ধ", "প্র", "ব্ধ",
        "ম্প", "স্ত", "স্থ", "হ্ণ", "হ্ম", "ন্ন", "ল্ল", "ক্ট", "ন্ড", "র্প"
    )

    fun isBanglaLayout(layout: KeyboardLayoutKind): Boolean = when (layout) {
        KeyboardLayoutKind.BANGLA_PHONETIC,
        KeyboardLayoutKind.BANGLA_FIXED,
        KeyboardLayoutKind.BANGLA_PROVAT,
        KeyboardLayoutKind.BANGLA_NATIONAL,
        KeyboardLayoutKind.BANGLA_CUSTOM -> true
        else -> false
    }

    private val latinSecondaryHints = mapOf(
        "q" to "1", "w" to "2", "e" to "3", "r" to "4", "t" to "5",
        "y" to "6", "u" to "7", "i" to "8", "o" to "9", "p" to "0",
        "a" to "@", "s" to "#", "d" to "$", "f" to "%", "g" to "&",
        "h" to "-", "j" to "+", "k" to "(", "l" to ")",
        "z" to "*", "x" to "\"", "c" to "'", "v" to ":", "b" to ";",
        "n" to "!", "m" to "?"
    )

    private val latinNumberRowSecondaryHints = mapOf(
        "q" to "৳", "w" to "%", "e" to "_", "r" to ";", "t" to "<",
        "y" to ">", "u" to "+", "i" to "=", "o" to "[", "p" to "]",
        "a" to "@", "s" to "#", "d" to "&", "f" to "*", "g" to "-",
        "h" to "!", "j" to "?", "k" to "(", "l" to ")",
        "z" to "\"", "x" to "~", "c" to "\\", "v" to "|", "b" to "`",
        "n" to "'", "m" to ":"
    )

    private val banglaFixedSecondaryHints = mapOf(
        "দ" to "ধ", "ূ" to "ঊ", "ী" to "ঈ", "র" to "্র", "ট" to "ঠ",
        "এ" to "ে", "ু" to "উ", "ি" to "ই", "ও" to "ো", "প" to "ফ",
        "া" to "আ", "স" to "ষ", "ড" to "ড়", "ত" to "থ", "গ" to "ঘ",
        "হ" to "ঃ", "জ" to "ঝ", "ক" to "খ", "ল" to "।",
        "য" to "্য", "শ" to "ছ", "চ" to "ঞ", "ভ" to "ঋ", "ব" to "্ব",
        "ন" to "ণ", "ম" to "্ম"
    )

    private val banglaProvatSecondaryHints = mapOf(
        "দ" to "ধ", "ূ" to "ঊ", "ী" to "ঈ", "র" to "্র", "ট" to "ঠ",
        "এ" to "ে", "ু" to "উ", "ি" to "ই", "ও" to "ো", "প" to "ফ",
        "া" to "আ", "স" to "ষ", "ড" to "ড়", "ত" to "থ", "গ" to "ঘ",
        "হ" to "ঃ", "জ" to "ঝ", "ক" to "খ", "ল" to "।",
        "য়" to "্য", "শ" to "ছ", "চ" to "ৎ", "ভ" to "ঋ", "ব" to "্ব",
        "ন" to "ণ", "ম" to "্ম"
    )

    private val banglaNationalSecondaryHints = mapOf(
        "ঙ" to "ং", "য" to "্য", "ড" to "ঢ", "প" to "ফ", "ট" to "ঠ",
        "চ" to "ছ", "জ" to "ঝ", "হ" to "ঃ", "গ" to "ঘ", "ড়" to "ঢ়",
        "ৃ" to "ঋ", "ু" to "ূ", "ি" to "ী", "া" to "আ", "্" to "্র",
        "ব" to "্ব", "ক" to "খ", "ত" to "থ", "দ" to "ধ",
        "ো" to "ৌ", "ে" to "ৈ", "র" to "্র", "ন" to "ণ", "স" to "শ",
        "ম" to "্ম", "ল" to "।"
    )

    private val hindiSecondaryHints = mapOf(
        "ौ" to "औ", "ै" to "ऐ", "ा" to "आ", "ी" to "ई", "ू" to "ऊ",
        "ब" to "भ", "ह" to "ङ", "ग" to "घ", "द" to "ध", "ज" to "झ",
        "ो" to "ओ", "े" to "ए", "्" to "अ", "ि" to "इ", "ु" to "उ",
        "प" to "फ", "र" to "ख", "क" to "थ", "त" to "छ",
        "ं" to "ँ", "म" to "ट", "न" to "ठ", "व" to "ड", "ल" to "ढ",
        "स" to "श", "य" to "ष"
    )

    private val arabicSecondaryHints = mapOf(
        "ض" to "ذ", "ص" to "ز", "ث" to "ظ", "ق" to "أ", "ف" to "إ",
        "غ" to "آ", "ع" to "ؤ", "ه" to "ئ", "خ" to "ء", "ح" to "ى",
        "ش" to "لا", "س" to "لأ", "ي" to "لإ", "ب" to "لآ", "ل" to "ـ",
        "ا" to "َ", "ت" to "ُ", "ن" to "ِ", "م" to "ّ",
        "ج" to "ْ", "د" to "ً", "ر" to "ٌ", "و" to "ٍ", "ط" to "؛",
        "ك" to "،", "ة" to "؟"
    )

    fun secondaryHintForKey(
        layout: KeyboardLayoutKind,
        keyChar: String,
        isShifted: Boolean,
        numberRowVisible: Boolean = false
    ): String? {
        if (isShifted) return null
        val lower = keyChar.lowercase()
        return when (layout) {
            KeyboardLayoutKind.ENGLISH_QWERTY,
            KeyboardLayoutKind.BANGLA_PHONETIC,
            KeyboardLayoutKind.BANGLISH_HYBRID ->
                if (numberRowVisible) latinNumberRowSecondaryHints[lower] else latinSecondaryHints[lower]
            KeyboardLayoutKind.BANGLA_FIXED -> banglaFixedSecondaryHints[keyChar]
            KeyboardLayoutKind.BANGLA_PROVAT -> banglaProvatSecondaryHints[keyChar]
            KeyboardLayoutKind.BANGLA_NATIONAL -> banglaNationalSecondaryHints[keyChar]
            KeyboardLayoutKind.BANGLA_CUSTOM -> null
            KeyboardLayoutKind.HINDI_DEVANAGARI -> hindiSecondaryHints[keyChar]
            KeyboardLayoutKind.ARABIC_STANDARD -> arabicSecondaryHints[keyChar]
        }
    }

    fun rowsForLayout(
        layout: KeyboardLayoutKind,
        isShifted: Boolean,
        customBanglaCsv: String
    ): List<List<String>> = when (layout) {
        KeyboardLayoutKind.ENGLISH_QWERTY,
        KeyboardLayoutKind.BANGLA_PHONETIC,
        KeyboardLayoutKind.BANGLISH_HYBRID -> englishRows
        KeyboardLayoutKind.BANGLA_FIXED -> if (isShifted) banglaFixedShiftedRows else banglaFixedRows
        KeyboardLayoutKind.BANGLA_PROVAT -> if (isShifted) banglaProvatShiftedRows else banglaProvatRows
        KeyboardLayoutKind.BANGLA_NATIONAL -> if (isShifted) banglaNationalShiftedRows else banglaNationalRows
        KeyboardLayoutKind.BANGLA_CUSTOM -> if (isShifted) banglaFixedShiftedRows else parseCustomBanglaRows(customBanglaCsv)
        KeyboardLayoutKind.HINDI_DEVANAGARI -> if (isShifted) hindiShiftedRows else hindiRows
        KeyboardLayoutKind.ARABIC_STANDARD -> if (isShifted) arabicShiftedRows else arabicRows
    }

    val electricalAndEngineeringSymbols = listOf(
        "Ω", "μF", "mH", "kW", "kWh", "kVA", "kVAR", "V", "A", "mA", "Hz", "kHz", "MHz",
        "°C", "°F", "±", "√", "Δ", "Φ", "λ", "π", "η", "∑", "∫", "≈", "≠", "≤", "≥", "∞", "→"
    )

    val mathScienceSymbols = listOf(
        "×", "÷", "√", "∛", "^", "π", "θ", "α", "β", "γ", "σ", "μ",
        "∑", "∏", "∂", "∇", "∈", "∉", "⊂", "∪", "∩", "∴", "∵", "°"
    )

    val currencySymbols = listOf(
        "৳", "$", "€", "£", "₹", "¥", "₩", "﷼", "AED", "USD", "BDT", "BTC"
    )

    val developerSnippets = listOf(
        "SQL" to "SELECT * FROM table_name WHERE id = 1;",
        "JSON" to "{\n  \"key\": \"value\"\n}",
        "Regex" to "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$",
        "Python" to "def solve(items: list):\n    return [x for x in items]",
        "Kotlin" to "val result = items.filter { it.isNotBlank() }",
        "Java" to "public static void main(String[] args) {\n}",
        "JS" to "const handler = async (req) => ({ ok: true });",
        "HTML" to "<div class=\"card\"></div>",
        "CSS" to "display: flex; align-items: center; gap: 12px;",
        "Linux" to "grep -rnI --exclude-dir=.git \"pattern\" .",
        "Git" to "git status && git add -A && git commit -m \"\""
    )

    val emojiItems = listOf(
        "😊", "😂", "❤️", "🙏", "👍", "🔥", "✨", "🎉",
        "🇧🇩", "🤝", "💡", "🚀", "⚡", "🔒", "🧠", "🎙️",
        "🤩", "😎", "🥳", "🙌", "💯", "📌", "📝", "🔍"
    )

    val kaomojiItems = listOf(
        "(◕‿◕)", "¯\\_(ツ)_/¯", "(╯°□°)╯︵ ┻━┻", "(•̀ᴗ•́)و",
        "(づ｡◕‿‿◕｡)づ", "★", "✓", "→"
    )

    val expressiveGifTemplates = listOf(
        "✨Celebration" to "🎉✨ দারুণ হয়েছে! ✨🎉",
        "🙏Gratitude" to "🙏 অসংখ্য ধন্যবাদ! ✨",
        "🚀Launch" to "🚀 Let's Ship It! ⚡🔥",
        "❤️Warmth" to "❤️ অনেক ভালোবাসা ও শুভকামনা 🌸",
        "😂Laugh" to "😂🤣 হাহাহা একদম জমে গেছে!",
        "💡Eureka" to "💡 দারুণ আইডিয়া! ⚡🧠"
    )
}
