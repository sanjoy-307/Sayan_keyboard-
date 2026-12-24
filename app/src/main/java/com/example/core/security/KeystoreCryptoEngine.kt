package com.example.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM encryption engine backed by AndroidKeyStore on real Android devices,
 * with an isolated ephemeral AES-256 fallback key for JVM/Robolectric unit tests.
 */
object KeystoreCryptoEngine {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "lipiai_vault_aes_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LENGTH_BYTES = 12
    private const val PREFIX = "ENC1:"

    private val testEphemeralKey: SecretKey by lazy {
        val raw = ByteArray(32)
        java.security.SecureRandom().nextBytes(raw)
        SecretKeySpec(raw, "AES")
    }

    @Volatile
    private var usingHardwareKeystore: Boolean = false

    private fun isJvmOrRobolectricTest(): Boolean {
        val fp = runCatching { android.os.Build.FINGERPRINT }.getOrNull()
        if (fp == null || fp.equals("robolectric", ignoreCase = true)) return true
        val runtime = System.getProperty("java.runtime.name").orEmpty()
        return !runtime.contains("Android", ignoreCase = true)
    }

    fun isHardwareKeystoreActive(): Boolean {
        return runCatching {
            getOrCreateKey()
            usingHardwareKeystore
        }.getOrDefault(false)
    }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) {
                usingHardwareKeystore = true
                return existing
            }
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            usingHardwareKeystore = true
            keyGenerator.generateKey()
        } catch (t: Throwable) {
            usingHardwareKeystore = false
            if (isJvmOrRobolectricTest()) {
                testEphemeralKey
            } else {
                throw SecurityException("AndroidKeyStore unavailable; refusing static key fallback", t)
            }
        }
    }

    fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return PREFIX + encodeBase64(combined)
    }

    const val UNAVAILABLE_PLACEHOLDER = "[Encrypted payload unavailable]"
    private const val MIN_COMBINED_BYTES = IV_LENGTH_BYTES + (GCM_TAG_BITS / 8) + 1

    fun isValidEncryptedFormat(payload: String): Boolean {
        if (!payload.startsWith(PREFIX)) return false
        val encoded = payload.removePrefix(PREFIX)
        return runCatching {
            val raw = decodeBase64Strict(encoded)
            raw.size >= MIN_COMBINED_BYTES
        }.getOrDefault(false)
    }

    fun decryptStrict(payload: String): Result<String> {
        if (payload.isEmpty()) return Result.success("")
        if (!payload.startsWith(PREFIX)) {
            return Result.failure(SecurityException("Rejected unencrypted or legacy-downgraded vault payload"))
        }
        return runCatching {
            val raw = decodeBase64Strict(payload.removePrefix(PREFIX))
            if (raw.size < MIN_COMBINED_BYTES) {
                throw SecurityException("Encrypted payload truncated or missing authentication tag")
            }
            val iv = raw.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = raw.copyOfRange(IV_LENGTH_BYTES, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }
    }

    fun decrypt(payload: String): String {
        if (payload.isEmpty()) return ""
        return decryptStrict(payload).getOrDefault(UNAVAILABLE_PLACEHOLDER)
    }

    private const val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private fun encodeBase64(bytes: ByteArray): String {
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
            out.append(B64_CHARS[b0 shr 2])
            out.append(B64_CHARS[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
            out.append(if (b1 >= 0) B64_CHARS[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)] else '=')
            out.append(if (b2 >= 0) B64_CHARS[b2 and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    private fun decodeBase64Strict(str: String): ByteArray {
        val clean = str.trim()
        if (clean.isEmpty()) throw IllegalArgumentException("Empty Base64 payload")
        if (clean.length % 4 != 0) throw IllegalArgumentException("Malformed Base64 length")
        val firstPad = clean.indexOf('=')
        if (firstPad >= 0) {
            val padCount = clean.length - firstPad
            if (padCount > 2) throw IllegalArgumentException("Malformed Base64 padding count")
            for (p in firstPad until clean.length) {
                if (clean[p] != '=') throw IllegalArgumentException("Malformed mid-string Base64 padding")
            }
        }
        val lut = IntArray(128) { -1 }
        B64_CHARS.forEachIndexed { idx, c -> lut[c.code] = idx }
        val padding = if (firstPad >= 0) clean.length - firstPad else 0
        val outLen = (clean.length * 3) / 4 - padding
        if (outLen <= 0) throw IllegalArgumentException("Malformed Base64 padding")
        val out = ByteArray(outLen)
        var outIdx = 0
        var i = 0
        while (i < clean.length) {
            fun charVal(ch: Char): Int {
                val code = ch.code
                val v = if (code in 0..127) lut[code] else -1
                if (v < 0) throw IllegalArgumentException("Invalid Base64 character")
                return v
            }
            val c0 = charVal(clean[i])
            val c1 = charVal(clean[i + 1])
            val c2 = if (clean[i + 2] == '=') 0 else charVal(clean[i + 2])
            val c3 = if (clean[i + 3] == '=') 0 else charVal(clean[i + 3])
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            if (outIdx < out.size) out[outIdx++] = ((triple shr 16) and 0xFF).toByte()
            if (outIdx < out.size) out[outIdx++] = ((triple shr 8) and 0xFF).toByte()
            if (outIdx < out.size) out[outIdx++] = (triple and 0xFF).toByte()
            i += 4
        }
        return out
    }
}
