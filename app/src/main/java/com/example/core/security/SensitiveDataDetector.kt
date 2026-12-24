package com.example.core.security

enum class SensitiveCategory(val label: String) {
    CREDIT_CARD("Payment Card"),
    API_KEY_OR_TOKEN("API Key / Secret Token"),
    OTP_OR_PASSWORD("OTP / Password"),
    EMAIL("Email Address"),
    PHONE("Phone Number"),
    GOVERNMENT_ID("National ID / SSN")
}

data class PrivacyAssessment(
    val hasSensitiveData: Boolean,
    val categories: List<SensitiveCategory>,
    val maskedText: String,
    val shouldBlockCloudUpload: Boolean
)

/**
 * On-device zero-latency sensitive data detector (Luhn card validation,
 * secret token signatures, OTP/password markers, PII patterns).
 */
object SensitiveDataDetector {

    private val cardCandidateRegex = Regex("\\b(?:\\d[ -\\u00A0]*?){13,19}\\b")
    private val apiKeyRegex = Regex("(AIza[0-9A-Za-z_-]{20,}|sk-[A-Za-z0-9_-]{16,}|xai-[A-Za-z0-9_-]{16,}|hf_[A-Za-z0-9]{16,}|AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{20,}|eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,})")
    // Match explicit credential assignments (spaced OTP digits like "OTP: 1 2 3 4 5 6", digits/mixed-secret tokens),
    // while ignoring benign prose like "password reset" or "secret meeting".
    private val otpPasswordRegex = Regex(
        "(?i)(?:\\b(?:otp|pin|passcode|password|verification\\s+code|cvv|secret)(?:\\s+(?:ta|number|no|code|holo|hocche|is)\\b)*\\s*(?:[:=\\-ঃ]\\s*(?:(?:[0-9০-৯०-९٠-٩]\\s+){3,7}[0-9০-৯०-९٠-٩]|[A-Za-z0-9০-৯०-९٠-٩!@#\$%^&*]{4,24})|\\s+(?:(?:[0-9০-৯०-९٠-٩]\\s+){3,7}[0-9০-৯०-९٠-٩]|(?=\\S*[0-9০-৯०-९٠-٩!@#\$%^&*])[A-Za-z0-9০-৯०-९٠-٩!@#\$%^&*]{4,24}))|(?:ওটিপি|পিন|পাসওয়ার্ড|পাসওয়ার্ড)(?:\\s*(?:কোড|নম্বর|টা|হলো|হচ্ছে)?\\s*[:=\\-ঃ]?\\s*(?:(?:[0-9০-৯]\\s+){3,7}[0-9০-৯]|[0-9০-৯A-Za-z!@#\$%^&*]{4,24}))|(?:ओटीपी|पिन|पासवर्ड)(?:\\s*(?:कोड|नंबर|नम्बर|है)?\\s*[:=\\-ঃ]?\\s*(?:(?:[0-9०-९]\\s+){3,7}[0-9०-९]|[0-9०-९A-Za-z!@#\$%^&*]{4,24}))|(?:كلمة\\s+المرور|رمز\\s+التحقق|رقم\\s+سري)(?:\\s*(?:هو|هي)?\\s*[:=\\-]?\\s*(?:(?:[0-9٠-٩]\\s+){3,7}[0-9٠-٩]|[0-9٠-٩A-Za-z!@#\$%^&*]{4,24})))"
    )
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val phoneRegex = Regex("(?<!\\d)(?:\\+?8801\\d{9}|01[3-9]\\d{8}|\\+\\d{1,3}[ -]?\\(?\\d{3}\\)?[ -]?\\d{3}[ -]?\\d{4}|\\d{1,3}[ -]\\(?\\d{3}\\)?[ -]?\\d{3}[ -]?\\d{4}|\\(?\\d{3}\\)?[ -]?\\d{3}[ -]?\\d{4})(?!\\d)")
    private val ssnRegex = Regex("\\b\\d{3}-\\d{2}-\\d{4}\\b")
    private val contextualNidRegex = Regex("(?i)(?:(?:\\b(?:nid|national\\s+id|ssn|passport|voter\\s+id)|(?<![\\p{L}\\p{N}])(?:আইডি|এনআইডি))\\s*(?:no|number|num|id|নম্বর|নং)?\\s*[:=\\-ঃ]?\\s*)([\\d০-৯]{10}|[\\d০-৯]{13}|[\\d০-৯]{17})(?![\\d০-৯])")

    fun inspect(text: String): PrivacyAssessment {
        if (text.isBlank()) {
            return PrivacyAssessment(false, emptyList(), text, false)
        }
        val categories = linkedSetOf<SensitiveCategory>()
        var masked = text
        val matchedCardDigits = mutableSetOf<String>()

        // 1. Payment cards (verify with Luhn checksum)
        cardCandidateRegex.findAll(text).forEach { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhn(digits)) {
                categories.add(SensitiveCategory.CREDIT_CARD)
                matchedCardDigits.add(digits)
                masked = masked.replace(match.value, "••••-••••-••••-${digits.takeLast(4)}")
            }
        }

        // 2. API Keys / JWT Tokens
        if (apiKeyRegex.containsMatchIn(text)) {
            categories.add(SensitiveCategory.API_KEY_OR_TOKEN)
            masked = apiKeyRegex.replace(masked) { "[REDACTED_SECRET]" }
        }

        // 3. OTP / Password literals
        if (otpPasswordRegex.containsMatchIn(text)) {
            categories.add(SensitiveCategory.OTP_OR_PASSWORD)
            masked = otpPasswordRegex.replace(masked) { "[REDACTED_CREDENTIAL]" }
        }

        // 4. National ID / SSN (always check independently of CREDIT_CARD, avoiding double-masking same card digits)
        var foundGovId = false
        if (ssnRegex.containsMatchIn(masked)) {
            foundGovId = true
            masked = ssnRegex.replace(masked) { "[REDACTED_ID]" }
        }
        if (contextualNidRegex.containsMatchIn(masked)) {
            masked = contextualNidRegex.replace(masked) { m ->
                val digits = m.groupValues[1]
                if (digits in matchedCardDigits) m.value else {
                    foundGovId = true
                    m.value.replace(digits, "[REDACTED_ID]")
                }
            }
        }
        if (foundGovId) {
            categories.add(SensitiveCategory.GOVERNMENT_ID)
        }

        // 5. Email & Phone (PII)
        if (emailRegex.containsMatchIn(text)) {
            categories.add(SensitiveCategory.EMAIL)
            masked = emailRegex.replace(masked) { "[REDACTED_EMAIL]" }
        }
        if (phoneRegex.containsMatchIn(text)) {
            categories.add(SensitiveCategory.PHONE)
            masked = phoneRegex.replace(masked) { "[REDACTED_PHONE]" }
        }

        val highRisk = categories.any {
            it == SensitiveCategory.CREDIT_CARD ||
                it == SensitiveCategory.API_KEY_OR_TOKEN ||
                it == SensitiveCategory.OTP_OR_PASSWORD ||
                it == SensitiveCategory.GOVERNMENT_ID
        }

        return PrivacyAssessment(
            hasSensitiveData = categories.isNotEmpty(),
            categories = categories.toList(),
            maskedText = masked,
            shouldBlockCloudUpload = highRisk
        )
    }

    fun passesLuhn(digits: String): Boolean {
        if (digits.length < 13 || !digits.all { it.isDigit() }) return false
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }

    /**
     * Evaluates whether clipboard text is permitted to enter Smart Reply context.
     * Enforces password-field isolation, incognito/private mode blocking, OS sensitive-clip
     * marker blocking, and high-risk secret/OTP/card/NID blocking.
     */
    fun evaluateSmartReplyClipboard(
        rawText: String?,
        isPasswordField: Boolean,
        isIncognitoOrPrivate: Boolean,
        isMarkedSensitiveByOs: Boolean,
        autoBlockSensitiveData: Boolean
    ): ClipboardPrivacyDecision {
        if (isPasswordField) {
            return ClipboardPrivacyDecision.Blocked("Blocked: Smart Reply cannot read clipboard in password fields.")
        }
        if (isIncognitoOrPrivate) {
            return ClipboardPrivacyDecision.Blocked("Blocked: Clipboard auto-read is disabled in Incognito / Private mode.")
        }
        if (isMarkedSensitiveByOs) {
            return ClipboardPrivacyDecision.Blocked("Blocked: Clipboard item is marked sensitive by Android.")
        }
        val cleaned = rawText?.trim().orEmpty()
        if (cleaned.isEmpty()) {
            return ClipboardPrivacyDecision.Empty
        }
        if (autoBlockSensitiveData) {
            val assessment = inspect(cleaned)
            if (assessment.shouldBlockCloudUpload) {
                val labels = assessment.categories.joinToString { it.label }
                return ClipboardPrivacyDecision.Blocked("Blocked: Sensitive data detected in clipboard ($labels).")
            }
        }
        return ClipboardPrivacyDecision.Allowed(cleaned)
    }
}

sealed interface ClipboardPrivacyDecision {
    data class Allowed(val text: String) : ClipboardPrivacyDecision
    data class Blocked(val reason: String) : ClipboardPrivacyDecision
    data object Empty : ClipboardPrivacyDecision
}
