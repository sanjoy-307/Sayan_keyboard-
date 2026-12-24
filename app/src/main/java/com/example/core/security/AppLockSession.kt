package com.example.core.security

import android.text.InputType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide single source of truth for App Lock unlock state so both MainActivity
 * and LipiInputMethodService consistently gate Vault, Clipboard History, VoiceSearch,
 * and Smart Reply clipboard/shared-text pathways when App Lock is enabled (DEF-003, DEF-028).
 */
object AppLockSession {
    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    fun setUnlocked(value: Boolean) {
        _unlocked.value = value
    }

    fun lock() {
        _unlocked.value = false
    }

    fun isCurrentlyLocked(isAppLockConfigured: Boolean): Boolean =
        isAppLockConfigured && !_unlocked.value
}

/**
 * Accurate EditorInfo input-type classification that checks BOTH InputType class and variation
 * so TYPE_TEXT_VARIATION_URI (0x10 under CLASS_TEXT) is never misclassified as
 * TYPE_NUMBER_VARIATION_PASSWORD (0x10 under CLASS_NUMBER) and vice versa (DEF-001, NEW-004).
 */
object EditorInputClassifier {
    data class Classification(
        val isPassword: Boolean,
        val isEmail: Boolean,
        val isNumeric: Boolean,
        val isUri: Boolean
    )

    fun classify(inputType: Int): Classification {
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val isPassword = when (inputClass) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
        val isEmail = inputClass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
        val isNumeric = inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        val isUri = inputClass == InputType.TYPE_CLASS_TEXT &&
            variation == InputType.TYPE_TEXT_VARIATION_URI
        return Classification(
            isPassword = isPassword,
            isEmail = isEmail,
            isNumeric = isNumeric,
            isUri = isUri
        )
    }

    fun isPasswordField(inputType: Int): Boolean = classify(inputType).isPassword
}
