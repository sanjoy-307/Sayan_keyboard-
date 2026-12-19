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

    private val cardCandidateRegex = Regex("\\b(?:\\d[ -]*?){13,19}\\b")
    private val apiKeyRegex = Regex("(AIza[0-9A-Za-z_-]{20,}|sk-[A-Za-z0-9]{16,}|ghp_[A-Za-z0-9]{20,}|eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,})")
    private val otpPasswordRegex = Regex("(?i)(?:\\b(?:otp|pin|passcode|password|verification\\s+code|cvv|secret)(?:\\s+(?:ta|number|no|code|holo|hocche|is)\\b)*\\s*[:=\\-]?\\s*[A-Za-z0-9০-৯!@#\$%^&*]{4,24}\\b|(?:ওটিপি|পিন|পাসওয়ার্ড|পাসওয়ার্ড)(?:\\s*(?:কোড|নম্বর|টা|হলো|হচ্ছে)?\\s*[:=\\-]?\\s*)[A-Za-z0-9০-৯]{4,24})")
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val phoneRegex = Regex("(?:\\+?8801\\d{9}|\\+?\\d{1,3}[ -]?\\(?\\d{3}\\)?[ -]?\\d{3}[ -]?\\d{4})")
    private val nidSsnRegex = Regex("\\b(?:\\d{3}-\\d{2}-\\d{4}|\\d{10}|\\d{13}|\\d{17})\\b")

    fun inspect(text: String): PrivacyAssessment {
        if (text.isBlank()) {
            return PrivacyAssessment(false, emptyList(), text, false)
        }
        val categories = linkedSetOf<SensitiveCategory>()
        var masked = text

        // 1. Payment cards (verify with Luhn checksum)
        cardCandidateRegex.findAll(text).forEach { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhn(digits)) {
                categories.add(SensitiveCategory.CREDIT_CARD)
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

        // 4. National ID / SSN
        if (nidSsnRegex.containsMatchIn(text) && SensitiveCategory.CREDIT_CARD !in categories) {
            categories.add(SensitiveCategory.GOVERNMENT_ID)
            masked = nidSsnRegex.replace(masked) { "[REDACTED_ID]" }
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
}
