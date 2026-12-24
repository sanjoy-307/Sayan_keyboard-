package com.example.core.security

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class PinHashRecord(
    val hash: String,
    val saltHex: String
)

data class FailedAttemptOutcome(
    val attempts: Int,
    val lockoutUntilMs: Long,
    val isLockedOut: Boolean,
    val remainingAttempts: Int,
    val lockoutUntilElapsedMs: Long = 0L,
    val lockoutBootCount: Int = -1
)

enum class BiometricStatus(val label: String) {
    AVAILABLE("Biometric hardware ready"),
    NOT_ENROLLED("No fingerprint or face enrolled on device"),
    NO_HARDWARE("Device has no biometric hardware"),
    UNAVAILABLE("Biometric authentication temporarily unavailable")
}

/**
 * Manages App Lock PIN hashing, constant-time verification, brute-force lockout,
 * and AndroidX BiometricPrompt hardware authentication (DEF-066).
 */
object AppLockManager {
    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 8
    const val PBKDF2_ITERATIONS = 100_000
    const val KEY_LENGTH_BITS = 256
    const val SALT_LENGTH_BYTES = 16
    const val MAX_FAILED_ATTEMPTS = 5
    const val LOCKOUT_DURATION_MS = 30_000L
    const val MAX_LOCKOUT_DURATION_MS = 300_000L

    private const val HASH_PREFIX_SHA256 = "v1\$sha256$"
    private const val HASH_PREFIX_SHA1 = "v1\$sha1$"
    private const val ALG_SHA256 = "PBKDF2WithHmacSHA256"
    private const val ALG_SHA1 = "PBKDF2WithHmacSHA1"

    // Strictly Class 3 hardware-backed biometrics only (no BIOMETRIC_WEAK spoofable sensors).
    private const val ALLOWED_AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_STRONG

    // Monotonic anchor to defeat wall-clock rollback bypass during an active process session.
    @Volatile
    private var lastObservedLockoutWallMs: Long = 0L
    @Volatile
    private var lastObservedLockoutRecordedWallMs: Long = 0L
    @Volatile
    private var lastObservedLockoutElapsedMs: Long = 0L

    private val secureRandom = SecureRandom()

    fun isValidPinFormat(pin: String): Boolean {
        if (pin.length !in MIN_PIN_LENGTH..MAX_PIN_LENGTH) return false
        return pin.all { it in '0'..'9' }
    }

    fun generateSaltHex(): String {
        val bytes = ByteArray(SALT_LENGTH_BYTES)
        secureRandom.nextBytes(bytes)
        return bytes.toHex()
    }

    fun hashPin(pin: String, saltHex: String = generateSaltHex()): PinHashRecord {
        require(isValidPinFormat(pin)) { "PIN must be $MIN_PIN_LENGTH–$MAX_PIN_LENGTH digits." }
        val salt = hexToBytes(saltHex)
        require(salt.size >= SALT_LENGTH_BYTES) { "Invalid salt length." }
        val useSha256 = Build.VERSION.SDK_INT == 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        val alg = if (useSha256) ALG_SHA256 else ALG_SHA1
        val prefix = if (useSha256) HASH_PREFIX_SHA256 else HASH_PREFIX_SHA1
        val derived = deriveKey(pin, salt, alg, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        val encoded = "$prefix$PBKDF2_ITERATIONS\$${derived.toHex()}"
        return PinHashRecord(hash = encoded, saltHex = saltHex)
    }

    fun verifyPin(pin: String, storedHash: String, storedSaltHex: String): Boolean {
        if (!isValidPinFormat(pin)) return false
        if (storedHash.isBlank() || storedSaltHex.isBlank()) return false

        val (alg, remainder) = when {
            storedHash.startsWith(HASH_PREFIX_SHA256) -> ALG_SHA256 to storedHash.removePrefix(HASH_PREFIX_SHA256)
            storedHash.startsWith(HASH_PREFIX_SHA1) -> ALG_SHA1 to storedHash.removePrefix(HASH_PREFIX_SHA1)
            else -> return false // Strictly reject plaintext or unknown legacy hash formats
        }

        val sepIdx = remainder.indexOf('$')
        if (sepIdx <= 0 || sepIdx >= remainder.lastIndex) return false
        val iterations = remainder.substring(0, sepIdx).toIntOrNull() ?: return false
        if (iterations < 10_000 || iterations > 1_000_000) return false
        val expectedHex = remainder.substring(sepIdx + 1)
        val expectedBytes = runCatching { hexToBytes(expectedHex) }.getOrNull() ?: return false
        if (expectedBytes.isEmpty()) return false
        val salt = runCatching { hexToBytes(storedSaltHex) }.getOrNull() ?: return false
        if (salt.size < SALT_LENGTH_BYTES) return false

        val actualBytes = runCatching {
            deriveKey(pin, salt, alg, iterations, expectedBytes.size * 8)
        }.getOrNull() ?: return false

        return MessageDigest.isEqual(expectedBytes, actualBytes)
    }

    fun currentElapsedMsOrZero(): Long =
        runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)

    fun currentBootCount(context: Context?): Int {
        if (context == null) return -1
        return runCatching {
            android.provider.Settings.Global.getInt(
                context.contentResolver,
                android.provider.Settings.Global.BOOT_COUNT,
                -1
            )
        }.getOrDefault(-1)
    }

    fun isLockedOut(
        lockoutUntilMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        lockoutUntilElapsedMs: Long = 0L,
        lockoutBootCount: Int = -1,
        currentElapsedMs: Long = currentElapsedMsOrZero(),
        currentBootCount: Int = -1
    ): Boolean {
        if (lockoutUntilMs <= 0L && lockoutUntilElapsedMs <= 0L) return false
        // Persistent boot-scoped monotonic deadline: defeats BOTH forward and backward
        // wall-clock tampering even after process death on the same boot.
        if (lockoutUntilElapsedMs > 0L && lockoutBootCount >= 0 && currentBootCount == lockoutBootCount) {
            return currentElapsedMs < lockoutUntilElapsedMs
        }
        // In-session fallback anchor for environments where BOOT_COUNT is unavailable.
        val clockRolledBack = lastObservedLockoutWallMs == lockoutUntilMs &&
            lastObservedLockoutElapsedMs > 0L &&
            lastObservedLockoutRecordedWallMs > 0L &&
            nowMs < lastObservedLockoutRecordedWallMs - 1_000L
        val monotonicUntilWall = clockRolledBack && currentElapsedMs < lastObservedLockoutElapsedMs
        return monotonicUntilWall || lockoutUntilMs > nowMs
    }

    fun remainingLockoutSeconds(
        lockoutUntilMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        lockoutUntilElapsedMs: Long = 0L,
        lockoutBootCount: Int = -1,
        currentElapsedMs: Long = currentElapsedMsOrZero(),
        currentBootCount: Int = -1
    ): Int {
        if (lockoutUntilMs <= 0L && lockoutUntilElapsedMs <= 0L) return 0
        if (lockoutUntilElapsedMs > 0L && lockoutBootCount >= 0 && currentBootCount == lockoutBootCount) {
            val bootMonoDiff = (lockoutUntilElapsedMs - currentElapsedMs).coerceAtMost(MAX_LOCKOUT_DURATION_MS)
            if (bootMonoDiff <= 0L) return 0
            return ((bootMonoDiff + 999L) / 1000L).toInt()
        }
        val wallDiff = (lockoutUntilMs - nowMs).coerceAtMost(MAX_LOCKOUT_DURATION_MS)
        val clockRolledBack = lastObservedLockoutWallMs == lockoutUntilMs &&
            lastObservedLockoutElapsedMs > 0L &&
            lastObservedLockoutRecordedWallMs > 0L &&
            nowMs < lastObservedLockoutRecordedWallMs - 1_000L
        val monoDiff = if (clockRolledBack) {
            (lastObservedLockoutElapsedMs - currentElapsedMs).coerceAtMost(MAX_LOCKOUT_DURATION_MS)
        } else {
            0L
        }
        val diff = maxOf(wallDiff, monoDiff)
        if (diff <= 0L) return 0
        return ((diff + 999L) / 1000L).toInt()
    }

    fun lockoutDurationForAttempt(totalFailedAttempts: Int): Long {
        if (totalFailedAttempts < MAX_FAILED_ATTEMPTS) return 0L
        val tier = (totalFailedAttempts - MAX_FAILED_ATTEMPTS).coerceIn(0, 4)
        val mult = 1L shl tier // 1x=30s, 2x=60s, 4x=120s, 8x=240s, 16x->capped 300s
        return (LOCKOUT_DURATION_MS * mult).coerceAtMost(MAX_LOCKOUT_DURATION_MS)
    }

    fun recordFailedAttempt(
        currentAttempts: Int,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = currentElapsedMsOrZero(),
        bootCount: Int = -1
    ): FailedAttemptOutcome {
        val nextAttempts = (currentAttempts.coerceAtLeast(0)) + 1
        return if (nextAttempts >= MAX_FAILED_ATTEMPTS) {
            val durationMs = lockoutDurationForAttempt(nextAttempts)
            val untilWall = nowMs + durationMs
            val untilElapsed = if (nowElapsedMs > 0L) nowElapsedMs + durationMs else 0L
            lastObservedLockoutWallMs = untilWall
            lastObservedLockoutRecordedWallMs = nowMs
            lastObservedLockoutElapsedMs = untilElapsed
            FailedAttemptOutcome(
                attempts = nextAttempts,
                lockoutUntilMs = untilWall,
                isLockedOut = true,
                remainingAttempts = 0,
                lockoutUntilElapsedMs = untilElapsed,
                lockoutBootCount = bootCount
            )
        } else {
            FailedAttemptOutcome(
                attempts = nextAttempts,
                lockoutUntilMs = 0L,
                isLockedOut = false,
                remainingAttempts = MAX_FAILED_ATTEMPTS - nextAttempts,
                lockoutUntilElapsedMs = 0L,
                lockoutBootCount = -1
            )
        }
    }

    fun resetMonotonicLockoutAnchor() {
        lastObservedLockoutWallMs = 0L
        lastObservedLockoutRecordedWallMs = 0L
        lastObservedLockoutElapsedMs = 0L
    }

    fun canAuthenticateBiometric(context: Context): BiometricStatus {
        return try {
            val bm = BiometricManager.from(context)
            when (bm.canAuthenticate(ALLOWED_AUTHENTICATORS)) {
                BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.AVAILABLE
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NOT_ENROLLED
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
                BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> BiometricStatus.NO_HARDWARE
                else -> BiometricStatus.UNAVAILABLE
            }
        } catch (_: Throwable) {
            BiometricStatus.UNAVAILABLE
        }
    }

    fun launchBiometricPrompt(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        negativeButtonText: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCancelled: () -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                when (errorCode) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_CANCELED -> onCancelled()
                    else -> onError(errString.toString().ifBlank { "Biometric verification failed." })
                }
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                onError("Biometric not recognized. Please try again.")
            }
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(negativeButtonText)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()

        runCatching {
            BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
        }.onFailure { err ->
            onError(err.message ?: "Unable to start biometric prompt.")
        }
    }

    private fun deriveKey(
        pin: String,
        salt: ByteArray,
        algorithm: String,
        iterations: Int,
        keyLengthBits: Int
    ): ByteArray {
        val chars = pin.toCharArray()
        return try {
            val spec = PBEKeySpec(chars, salt, iterations, keyLengthBits)
            SecretKeyFactory.getInstance(algorithm).generateSecret(spec).encoded
        } finally {
            chars.fill('\u0000')
        }
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (b in this@toHex) {
            val v = b.toInt() and 0xFF
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0F])
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.isNotEmpty() && hex.length % 2 == 0) { "Invalid hex encoding." }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hex[i * 2].digitToInt(16)
            val lo = hex[i * 2 + 1].digitToInt(16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
