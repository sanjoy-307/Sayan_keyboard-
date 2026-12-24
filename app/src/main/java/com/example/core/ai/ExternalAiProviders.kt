package com.example.core.ai

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

object ProviderCredentialGuard {
    fun isValidKey(raw: String?): Boolean {
        val k = raw?.trim().orEmpty()
        if (k.length < 12) return false
        val upper = k.uppercase()
        return !upper.contains("DEFAULT_VALUE") &&
            !upper.contains("YOUR_") &&
            !upper.contains("REPLACE_") &&
            !upper.contains("PLACEHOLDER") &&
            !upper.contains("TODO")
    }

    private val numericOrHexLabelRegex = Regex("""^(?:0x[0-9a-f]+|\d+)$""")

    fun isSafeHttpsEndpoint(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return try {
            val url = URL(trimmed)
            if (!url.protocol.equals("https", ignoreCase = true)) return false
            val host = url.host.orEmpty().lowercase().trimEnd('.')
            if (host.isBlank() || !host.contains('.')) return false
            if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) return false
            if (host.startsWith("[")) return false
            val labels = host.split('.')
            if (labels.any { it.isBlank() } || labels.all { numericOrHexLabelRegex.matches(it) }) return false
            true
        } catch (_: Exception) {
            false
        }
    }
}

internal fun classifyHttpStatus(code: Int, message: String): AiFailureKind = when (code) {
    401, 403 -> AiFailureKind.INVALID_CREDENTIALS
    429 -> AiFailureKind.RATE_LIMITED
    400, 404, 413, 422 -> AiFailureKind.MALFORMED_REQUEST
    408 -> AiFailureKind.TIMEOUT
    500, 502, 503, 504 -> AiFailureKind.SERVER_UNAVAILABLE
    else -> {
        val lower = message.lowercase()
        when {
            lower.contains("safety") || lower.contains("policy") -> AiFailureKind.SAFETY_REFUSAL
            lower.contains("rate") || lower.contains("quota") -> AiFailureKind.RATE_LIMITED
            else -> AiFailureKind.TRANSIENT_ERROR
        }
    }
}

internal fun classifyThrowableFailure(error: Throwable): AiFailureKind {
    if (error is SayanAiException) return error.kind
    if (error is SocketTimeoutException || error is InterruptedIOException) return AiFailureKind.TIMEOUT
    val msg = error.message.orEmpty().lowercase()
    return when {
        msg.contains("401") || msg.contains("403") || msg.contains("unauthorized") || msg.contains("invalid api key") ->
            AiFailureKind.INVALID_CREDENTIALS
        msg.contains("429") || msg.contains("quota") || msg.contains("rate limit") || msg.contains("resource_exhausted") ->
            AiFailureKind.RATE_LIMITED
        msg.contains("timeout") || msg.contains("deadline exceeded") -> AiFailureKind.TIMEOUT
        msg.contains("safety") || msg.contains("blocked by safety") -> AiFailureKind.SAFETY_REFUSAL
        msg.contains("503") || msg.contains("502") || msg.contains("504") || msg.contains("unavailable") || msg.contains("overloaded") ->
            AiFailureKind.SERVER_UNAVAILABLE
        msg.contains("400") || msg.contains("malformed") -> AiFailureKind.MALFORMED_REQUEST
        else -> AiFailureKind.TRANSIENT_ERROR
    }
}

private fun bitmapToBase64Jpeg(bitmap: Bitmap): String {
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}

private fun executeHttpsPost(
    endpoint: String,
    headers: Map<String, String>,
    bodyJson: String,
    timeoutMs: Long
): String {
    val url = URL(endpoint)
    require(url.protocol.equals("https", ignoreCase = true)) { "Only HTTPS AI endpoints are allowed." }
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = timeoutMs.coerceIn(2_000L, 15_000L).toInt()
        readTimeout = timeoutMs.coerceIn(2_000L, 45_000L).toInt()
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    return try {
        conn.outputStream.use { os ->
            os.write(bodyJson.toByteArray(Charsets.UTF_8))
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val safeError = runCatching {
                JSONObject(text).optJSONObject("error")?.optString("message").orEmpty()
            }.getOrDefault("").ifBlank { "HTTP $code from provider" }
            throw SayanAiException(classifyHttpStatus(code, safeError), safeError.take(220))
        }
        text
    } finally {
        conn.disconnect()
    }
}

/**
 * Adapter for OpenAI-compatible chat-completion providers:
 * OpenAI, xAI Grok, DeepSeek.
 */
class OpenAiCompatibleProvider(
    override val id: String,
    override val displayName: String,
    override val modelId: String,
    override val priority: Int,
    override val capabilities: Set<SayanAiCapability>,
    override val supportedLanguages: Set<String> = emptySet(),
    override val costTier: CostTier = CostTier.MEDIUM,
    private val endpointUrl: String,
    private val apiKeySupplier: () -> String,
    private val authorizedFlag: Boolean = true,
    private val liveVerifiedFlag: Boolean = false
) : SayanAiProvider {

    override fun isAuthorized(): Boolean = authorizedFlag && ProviderCredentialGuard.isSafeHttpsEndpoint(endpointUrl)
    override fun isConfigured(): Boolean = ProviderCredentialGuard.isValidKey(apiKeySupplier())
    override fun isLiveVerified(): Boolean = liveVerifiedFlag

    override fun classifyFailure(error: Throwable): AiFailureKind = classifyThrowableFailure(error)

    override suspend fun execute(request: SayanAiRequest): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val key = apiKeySupplier().trim()
            if (!ProviderCredentialGuard.isValidKey(key)) {
                throw SayanAiException(AiFailureKind.INVALID_CREDENTIALS, "$displayName API key is not configured.")
            }
            val messages = JSONArray()
            if (request.systemInstruction.isNotBlank()) {
                messages.put(JSONObject().put("role", "system").put("content", request.systemInstruction))
            }
            val userContent: Any = if (request.images.isNotEmpty() && SayanAiCapability.VISION_OCR in capabilities) {
                JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", request.prompt))
                    request.images.take(4).forEach { bmp ->
                        put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${bitmapToBase64Jpeg(bmp)}"))
                        )
                    }
                }
            } else {
                request.prompt
            }
            messages.put(JSONObject().put("role", "user").put("content", userContent))

            val payload = JSONObject()
                .put("model", modelId)
                .put("messages", messages)
            if (request.expectedJsonMode) {
                payload.put("response_format", JSONObject().put("type", "json_object"))
            }

            val raw = executeHttpsPost(
                endpoint = endpointUrl,
                headers = mapOf("Authorization" to "Bearer $key"),
                bodyJson = payload.toString(),
                timeoutMs = request.timeoutOverrideMs ?: 20_000L
            )
            val content = JSONObject(raw)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                .orEmpty()
                .trim()
            if (content.isBlank()) {
                throw SayanAiException(AiFailureKind.TRANSIENT_ERROR, "$displayName returned empty text.")
            }
            content
        }
    }
}

/**
 * Adapter for Anthropic Claude Messages API (https://api.anthropic.com/v1/messages).
 */
class AnthropicClaudeProvider(
    override val id: String = "anthropic-claude",
    override val displayName: String = "Anthropic Claude",
    override val modelId: String = "claude-3-5-sonnet-latest",
    override val priority: Int = 40,
    private val apiKeySupplier: () -> String,
    override val supportedLanguages: Set<String> = emptySet(),
    override val costTier: CostTier = CostTier.HIGH,
    private val authorizedFlag: Boolean = true,
    private val liveVerifiedFlag: Boolean = false
) : SayanAiProvider {

    override val capabilities: Set<SayanAiCapability> = setOf(
        SayanAiCapability.TEXT,
        SayanAiCapability.TRANSLATION,
        SayanAiCapability.SMART_REPLY,
        SayanAiCapability.EMAIL_REPLY,
        SayanAiCapability.VISION_OCR,
        SayanAiCapability.REASONING,
        SayanAiCapability.CODING,
        SayanAiCapability.STRUCTURED_OUTPUT,
        SayanAiCapability.TOOL_CALLING
    )

    override fun isAuthorized(): Boolean = authorizedFlag
    override fun isConfigured(): Boolean = ProviderCredentialGuard.isValidKey(apiKeySupplier())
    override fun isLiveVerified(): Boolean = liveVerifiedFlag

    override fun classifyFailure(error: Throwable): AiFailureKind = classifyThrowableFailure(error)

    override suspend fun execute(request: SayanAiRequest): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val key = apiKeySupplier().trim()
            if (!ProviderCredentialGuard.isValidKey(key)) {
                throw SayanAiException(AiFailureKind.INVALID_CREDENTIALS, "$displayName API key is not configured.")
            }
            val contentArr = JSONArray()
            request.images.take(4).forEach { bmp ->
                contentArr.put(
                    JSONObject()
                        .put("type", "image")
                        .put(
                            "source",
                            JSONObject()
                                .put("type", "base64")
                                .put("media_type", "image/jpeg")
                                .put("data", bitmapToBase64Jpeg(bmp))
                        )
                )
            }
            contentArr.put(JSONObject().put("type", "text").put("text", request.prompt))

            val payload = JSONObject()
                .put("model", modelId)
                .put("max_tokens", 2048)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", contentArr)))
            if (request.systemInstruction.isNotBlank()) {
                payload.put("system", request.systemInstruction)
            }

            val raw = executeHttpsPost(
                endpoint = "https://api.anthropic.com/v1/messages",
                headers = mapOf(
                    "x-api-key" to key,
                    "anthropic-version" to "2023-06-01"
                ),
                bodyJson = payload.toString(),
                timeoutMs = request.timeoutOverrideMs ?: 20_000L
            )
            val arr = JSONObject(raw).optJSONArray("content")
            val text = buildString {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val block = arr.optJSONObject(i) ?: continue
                        if (block.optString("type") == "text") {
                            append(block.optString("text"))
                        }
                    }
                }
            }.trim()
            if (text.isBlank()) {
                throw SayanAiException(AiFailureKind.TRANSIENT_ERROR, "$displayName returned empty text.")
            }
            text
        }
    }
}
