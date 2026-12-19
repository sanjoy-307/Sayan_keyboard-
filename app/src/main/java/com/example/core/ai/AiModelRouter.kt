package com.example.core.ai

enum class AiTaskKind {
    AUTOCOMPLETE_PREDICTION,
    TRANSLITERATION,
    QUICK_GRAMMAR_FIX,
    TONE_REWRITE,
    LONG_FORM_WRITER,
    REPLY_AND_INTENT,
    TRANSLATION,
    MULTIMODAL_VISION_OCR,
    DOCUMENT_PDF_QA,
    RAG_SYNTHESIS,
    AGENT_WORKFLOW,
    FACT_VERIFICATION,
    IMAGE_GENERATION
}

enum class ModelRoute(val modelId: String, val displayName: String) {
    ON_DEVICE_FAST("on-device-engine", "On-Device Edge Engine (<5ms)"),
    GEMINI_FLASH_LITE("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite (Fast)"),
    GEMINI_HYDROGEN("gemini-4-hydrogen", "Gemini 4 Hydrogen (Flagship)"),
    GEMINI_NANO_BANANA("gemini-nano-banana-2.1", "Gemini Nano Banana 2.1 (Image)")
}

data class RoutingDecision(
    val route: ModelRoute,
    val fallbackRoute: ModelRoute?,
    val reason: String
)

/**
 * Mixture-of-Experts (MoE) inspired task router balancing privacy,
 * offline availability, latency budget, and task reasoning complexity.
 */
object AiModelRouter {

    fun route(
        task: AiTaskKind,
        isOnline: Boolean,
        allowCloudAi: Boolean,
        incognitoMode: Boolean
    ): RoutingDecision {
        if (task == AiTaskKind.TRANSLITERATION || task == AiTaskKind.AUTOCOMPLETE_PREDICTION) {
            return RoutingDecision(
                route = ModelRoute.ON_DEVICE_FAST,
                fallbackRoute = null,
                reason = "Ultra-low-latency keystroke pipeline stays on-device."
            )
        }

        if (incognitoMode) {
            return RoutingDecision(
                route = ModelRoute.ON_DEVICE_FAST,
                fallbackRoute = null,
                reason = "Incognito mode active: all cloud models blocked."
            )
        }

        if (!allowCloudAi || !isOnline) {
            return RoutingDecision(
                route = ModelRoute.ON_DEVICE_FAST,
                fallbackRoute = null,
                reason = if (!isOnline) "Device offline: routed to local engine." else "Cloud AI disabled by user."
            )
        }

        return when (task) {
            AiTaskKind.IMAGE_GENERATION -> RoutingDecision(
                route = ModelRoute.GEMINI_NANO_BANANA,
                fallbackRoute = null,
                reason = "Visual synthesis routed to Nano Banana 2.1."
            )
            AiTaskKind.QUICK_GRAMMAR_FIX,
            AiTaskKind.TONE_REWRITE -> RoutingDecision(
                route = ModelRoute.GEMINI_FLASH_LITE,
                fallbackRoute = ModelRoute.GEMINI_HYDROGEN,
                reason = "Low-latency interactive rewrite routed to Flash-Lite."
            )
            AiTaskKind.LONG_FORM_WRITER,
            AiTaskKind.REPLY_AND_INTENT,
            AiTaskKind.TRANSLATION,
            AiTaskKind.MULTIMODAL_VISION_OCR,
            AiTaskKind.DOCUMENT_PDF_QA,
            AiTaskKind.RAG_SYNTHESIS,
            AiTaskKind.AGENT_WORKFLOW,
            AiTaskKind.FACT_VERIFICATION -> RoutingDecision(
                route = ModelRoute.GEMINI_HYDROGEN,
                fallbackRoute = ModelRoute.GEMINI_FLASH_LITE,
                reason = "Complex reasoning / multimodal task routed to Gemini 4 Hydrogen with Flash-Lite failover."
            )
            AiTaskKind.TRANSLITERATION,
            AiTaskKind.AUTOCOMPLETE_PREDICTION -> RoutingDecision(
                route = ModelRoute.ON_DEVICE_FAST,
                fallbackRoute = null,
                reason = "On-device fast path."
            )
        }
    }
}
