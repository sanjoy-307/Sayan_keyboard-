package com.example.core.language

/**
 * Key matrices and engineering/developer symbol catalogs for Sayan Keyboard.
 */
object KeyboardLayouts {

    val numberRow = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")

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

    val banglaProvatRows = listOf(
        listOf("দ", "ূ", "ী", "র", "ট", "এ", "ু", "ি", "ও", "প"),
        listOf("া", "স", "ড", "ত", "গ", "হ", "জ", "ক", "ল"),
        listOf("য়", "শ", "চ", "ভ", "ব", "ন", "ম")
    )

    val banglaProvatShiftedRows = listOf(
        listOf("ধ", "ঊ", "ঈ", "ড়", "ঠ", "ঐ", "উ", "ই", "ঔ", "ফ"),
        listOf("অ", "ষ", "ঢ", "থ", "ঘ", "ঃ", "ঝ", "খ", "ঙ"),
        listOf("য", "শ্", "ছ", "ঋ", "ঞ", "ণ", "ং")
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

    val arabicRows = listOf(
        listOf("ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح"),
        listOf("ش", "س", "ي", "ب", "ل", "ا", "ت", "ن", "م"),
        listOf("ئ", "ء", "ؤ", "ر", "ى", "ة", "و")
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

    fun rowsForLayout(
        layout: KeyboardLayoutKind,
        isShifted: Boolean,
        customBanglaCsv: String
    ): List<List<String>> = when (layout) {
        KeyboardLayoutKind.ENGLISH_QWERTY,
        KeyboardLayoutKind.BANGLA_PHONETIC,
        KeyboardLayoutKind.BANGLISH_HYBRID -> englishRows
        KeyboardLayoutKind.BANGLA_FIXED -> banglaFixedRows
        KeyboardLayoutKind.BANGLA_PROVAT -> if (isShifted) banglaProvatShiftedRows else banglaProvatRows
        KeyboardLayoutKind.BANGLA_NATIONAL -> if (isShifted) banglaNationalShiftedRows else banglaNationalRows
        KeyboardLayoutKind.BANGLA_CUSTOM -> parseCustomBanglaRows(customBanglaCsv)
        KeyboardLayoutKind.HINDI_DEVANAGARI -> hindiRows
        KeyboardLayoutKind.ARABIC_STANDARD -> arabicRows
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
