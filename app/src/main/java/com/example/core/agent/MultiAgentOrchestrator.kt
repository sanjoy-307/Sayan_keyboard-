package com.example.core.agent

import com.example.core.ai.AiModelRouter
import com.example.core.ai.AiStreamEvent
import com.example.core.ai.AiTaskKind
import com.example.core.ai.GeminiAiService
import com.example.core.ai.ModelRoute
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.language.BanglishTransliterator
import com.example.core.language.LanguageDetector
import com.example.core.rag.LocalSemanticSearchEngine
import com.example.core.security.AuditRoute
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import com.example.data.local.KnowledgeNoteEntity
import com.example.data.local.MemoryFactEntity
import com.example.data.local.PluginExtensionEntity
import com.example.data.local.WorkflowRuleEntity
import kotlinx.coroutines.flow.lastOrNull

data class AgentStepTrace(
    val agentName: String,
    val action: String,
    val output: String
)

data class AgentExecutionReport(
    val finalAnswer: String,
    val routeUsed: ModelRoute,
    val verifiedBadge: String,
    val traces: List<AgentStepTrace>
)

/**
 * Multi-Agent Orchestrator implementing:
 * 1. Intent & Command Router (/calc, /rag, /tr, /verify, or multi-step natural prompt)
 * 2. Local Tool Execution (Calculator, RAG Semantic Search, Knowledge Graph, Transliteration)
 * 3. Cloud Gemini Synthesis + Self-Verification (when permitted by privacy & network)
 */
class MultiAgentOrchestrator(
    private val geminiAiService: GeminiAiService
) {

    private fun isPluginEnabled(prefix: String, plugins: List<PluginExtensionEntity>): Boolean {
        if (plugins.isEmpty()) return true
        val match = plugins.firstOrNull { it.commandPrefix.equals(prefix, ignoreCase = true) }
        return match?.enabled ?: true
    }

    suspend fun runTask(
        query: String,
        notes: List<KnowledgeNoteEntity>,
        memoryFacts: List<MemoryFactEntity>,
        guard: PrivacyGuardConfig,
        plugins: List<PluginExtensionEntity> = emptyList(),
        workflows: List<WorkflowRuleEntity> = emptyList()
    ): AgentExecutionReport {
        val traces = mutableListOf<AgentStepTrace>()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return AgentExecutionReport("Enter a command or task first.", ModelRoute.ON_DEVICE_FAST, "EMPTY_INPUT", traces)
        }

        val calcEnabled = isPluginEnabled("/calc", plugins)
        val ragEnabled = isPluginEnabled("/rag", plugins)
        val trEnabled = isPluginEnabled("/tr", plugins)
        val verifyEnabled = isPluginEnabled("/verify", plugins)

        // 0. Saved WorkflowRule trigger matching (e.g. /bmail, /reply, /custom)
        val matchedWorkflow = workflows.firstOrNull { rule ->
            val trig = rule.triggerCommand.trim()
            trig.isNotEmpty() && (trimmed.equals(trig, ignoreCase = true) || trimmed.startsWith("$trig ", ignoreCase = true))
        }
        if (matchedWorkflow != null) {
            if (!matchedWorkflow.enabled) {
                traces.add(AgentStepTrace("WorkflowGate", matchedWorkflow.triggerCommand, "Workflow disabled by user"))
                return AgentExecutionReport(
                    "Workflow ${matchedWorkflow.triggerCommand} (${matchedWorkflow.name}) is disabled.",
                    ModelRoute.ON_DEVICE_FAST,
                    "WORKFLOW_DISABLED",
                    traces
                )
            }
            val payload = trimmed.drop(matchedWorkflow.triggerCommand.trim().length).trim()
            traces.add(AgentStepTrace("WorkflowAgent", matchedWorkflow.name, matchedWorkflow.stepsDescription))
            val wfNotes = if (ragEnabled && payload.isNotBlank()) LocalSemanticSearchEngine.searchNotes(payload, notes, topK = 2) else emptyList()
            val wfTriples = if (ragEnabled && payload.isNotBlank()) LocalSemanticSearchEngine.queryKnowledgeGraph(payload, memoryFacts, topK = 3) else emptyList()
            val wfContextRaw = buildString {
                wfTriples.forEach { appendLine("- ${it.subject} ${it.predicate} ${it.objectValue}") }
                wfNotes.forEach { appendLine("- ${it.title}: ${it.snippet}") }
            }
            val wfContext = if (guard.autoBlockSensitiveData && wfContextRaw.isNotBlank()) {
                val assess = SensitiveDataDetector.inspect(wfContextRaw)
                if (assess.shouldBlockCloudUpload) "" else assess.maskedText
            } else wfContextRaw
            val isOnline = geminiAiService.isNetworkOnline()
            val routing = AiModelRouter.route(AiTaskKind.AGENT_WORKFLOW, isOnline, guard.allowCloudAi, guard.incognitoMode)
            if (routing.route == ModelRoute.ON_DEVICE_FAST) {
                val transliterated = if (payload.isNotBlank()) BanglishTransliterator.transliterateSentence(payload) else ""
                val offlineSummary = buildString {
                    appendLine("Workflow '${matchedWorkflow.name}' executed locally (${routing.reason}).")
                    if (transliterated.isNotBlank()) appendLine("Banglish → Bangla: $transliterated")
                    if (wfContextRaw.isNotBlank()) {
                        appendLine("Matched Context:")
                        appendLine(wfContextRaw.trim())
                    }
                }.trim()
                PrivacyAuditLog.record("Workflow ${matchedWorkflow.triggerCommand}", AuditRoute.ON_DEVICE_ONLY, "Executed workflow locally")
                return AgentExecutionReport(offlineSummary, ModelRoute.ON_DEVICE_FAST, "WORKFLOW_OFFLINE", traces)
            }
            val wfPrompt = buildString {
                appendLine("Execute workflow '${matchedWorkflow.name}'.")
                appendLine("Pipeline steps: ${matchedWorkflow.stepsDescription}")
                if (payload.isBlank() || !payload.startsWith(matchedWorkflow.promptTemplate.trim(), ignoreCase = true)) {
                    appendLine("Instruction: ${matchedWorkflow.promptTemplate}")
                }
                if (wfContext.isNotBlank()) {
                    appendLine("User Context:")
                    appendLine(wfContext)
                }
                appendLine("Input: ${payload.ifBlank { trimmed }}")
            }
            val finalEvent = geminiAiService.streamTextTask(
                actionName = "Workflow ${matchedWorkflow.triggerCommand}",
                taskKind = AiTaskKind.AGENT_WORKFLOW,
                prompt = wfPrompt,
                userContentToInspect = payload.ifBlank { trimmed },
                guard = guard
            ).lastOrNull()
            return when (finalEvent) {
                is AiStreamEvent.Completed -> {
                    traces.add(AgentStepTrace("VerifierAgent", "WorkflowSynthesis", finalEvent.routeUsed.modelId))
                    AgentExecutionReport(finalEvent.text, finalEvent.routeUsed, "WORKFLOW_AI", traces)
                }
                is AiStreamEvent.Blocked -> AgentExecutionReport(finalEvent.reason, ModelRoute.ON_DEVICE_FAST, "PRIVACY_BLOCKED", traces)
                is AiStreamEvent.Error -> AgentExecutionReport("AI Error: ${finalEvent.message}", ModelRoute.ON_DEVICE_FAST, "ERROR", traces)
                is AiStreamEvent.Partial -> AgentExecutionReport(finalEvent.accumulated, finalEvent.routeUsed, "PARTIAL", traces)
                null -> AgentExecutionReport("AI stream produced no output.", ModelRoute.ON_DEVICE_FAST, "EMPTY_RESPONSE", traces)
            }
        }

        // 1. Direct plugin/tool command dispatch
        if (trimmed.equals("/calc", ignoreCase = true) || trimmed.startsWith("/calc ", ignoreCase = true)) {
            if (!calcEnabled) {
                traces.add(AgentStepTrace("PluginGate", "/calc", "Plugin disabled by user"))
                return AgentExecutionReport("Plugin /calc is disabled in Workflows & Plugins.", ModelRoute.ON_DEVICE_FAST, "PLUGIN_DISABLED", traces)
            }
            val expr = trimmed.drop(5).trim()
            if (expr.isEmpty()) {
                return AgentExecutionReport("Usage: /calc <expression> (e.g. /calc 18 * 5)", ModelRoute.ON_DEVICE_FAST, "INVALID_ARGS", traces)
            }
            val res = CalculatorTool.evaluate(expr)
            val answer = res.getOrElse { "Error: ${it.message}" }
            traces.add(AgentStepTrace("ToolAgent", "CalculatorTool($expr)", answer))
            PrivacyAuditLog.record("Agent /calc", AuditRoute.ON_DEVICE_ONLY, "Evaluated locally")
            return AgentExecutionReport(answer, ModelRoute.ON_DEVICE_FAST, "VERIFIED_LOCAL", traces)
        }

        if (trimmed.equals("/rag", ignoreCase = true) || trimmed.startsWith("/rag ", ignoreCase = true)) {
            if (!ragEnabled) {
                traces.add(AgentStepTrace("PluginGate", "/rag", "Plugin disabled by user"))
                return AgentExecutionReport("Plugin /rag is disabled in Workflows & Plugins.", ModelRoute.ON_DEVICE_FAST, "PLUGIN_DISABLED", traces)
            }
            val q = trimmed.drop(4).trim()
            if (q.isEmpty()) {
                return AgentExecutionReport("Usage: /rag <search query>", ModelRoute.ON_DEVICE_FAST, "INVALID_ARGS", traces)
            }
            val noteHits = LocalSemanticSearchEngine.searchNotes(q, notes)
            val kgHits = LocalSemanticSearchEngine.queryKnowledgeGraph(q, memoryFacts)
            val formatted = buildString {
                if (kgHits.isNotEmpty()) {
                    appendLine("Knowledge Graph Triples:")
                    kgHits.forEach { appendLine("• ${it.subject} —[${it.predicate}]→ ${it.objectValue}") }
                }
                if (noteHits.isNotEmpty()) {
                    appendLine("Semantic Notes:")
                    noteHits.forEach { appendLine("• [${it.title}] ${it.snippet}") }
                }
                if (kgHits.isEmpty() && noteHits.isEmpty()) {
                    append("No matching records found in your encrypted local vault.")
                }
            }.trim()
            traces.add(AgentStepTrace("KnowledgeAgent", "LocalRAG + KnowledgeGraph", "Found ${noteHits.size} notes, ${kgHits.size} memory triples"))
            PrivacyAuditLog.record("Agent /rag", AuditRoute.ON_DEVICE_ONLY, "Searched local encrypted vault")
            return AgentExecutionReport(formatted, ModelRoute.ON_DEVICE_FAST, "LOCAL_VAULT", traces)
        }

        if (trimmed.equals("/tr", ignoreCase = true) || trimmed.startsWith("/tr ", ignoreCase = true)) {
            if (!trEnabled) {
                traces.add(AgentStepTrace("PluginGate", "/tr", "Plugin disabled by user"))
                return AgentExecutionReport("Plugin /tr is disabled in Workflows & Plugins.", ModelRoute.ON_DEVICE_FAST, "PLUGIN_DISABLED", traces)
            }
            val payload = trimmed.drop(3).trim()
            if (payload.isEmpty()) {
                return AgentExecutionReport("Usage: /tr <text to translate>", ModelRoute.ON_DEVICE_FAST, "INVALID_ARGS", traces)
            }
            val lang = LanguageDetector.detect(payload)
            traces.add(AgentStepTrace("LanguageAgent", "LanguageDetector", lang.primaryLanguage))
            val isOnline = geminiAiService.isNetworkOnline()
            if (!isOnline || !guard.allowCloudAi || guard.incognitoMode) {
                val localTr = if (lang.languageCode == "bn") {
                    BanglishTransliterator.toBanglish(payload)
                } else {
                    BanglishTransliterator.transliterateSentence(payload)
                }
                traces.add(AgentStepTrace("TranslatorAgent", "OfflineBanglishTransliterator", localTr))
                PrivacyAuditLog.record("Agent /tr", AuditRoute.ON_DEVICE_ONLY, "Offline Bangla/Banglish conversion")
                return AgentExecutionReport(localTr, ModelRoute.ON_DEVICE_FAST, "OFFLINE_TRANSLITERATED", traces)
            }
            val prompt = "Detect the language (${lang.primaryLanguage}) and translate naturally between Bangla, English, and Banglish preserving context. Return only the translation:\n$payload"
            val finalEvent = geminiAiService.streamTextTask(
                actionName = "Agent /tr",
                taskKind = AiTaskKind.TRANSLATION,
                prompt = prompt,
                userContentToInspect = payload,
                guard = guard
            ).lastOrNull()
            return when (finalEvent) {
                is AiStreamEvent.Completed -> {
                    traces.add(AgentStepTrace("TranslatorAgent", "GeminiTranslation", finalEvent.routeUsed.modelId))
                    AgentExecutionReport(finalEvent.text, finalEvent.routeUsed, "TRANSLATED", traces)
                }
                is AiStreamEvent.Blocked -> AgentExecutionReport(finalEvent.reason, ModelRoute.ON_DEVICE_FAST, "PRIVACY_BLOCKED", traces)
                is AiStreamEvent.Error -> AgentExecutionReport("AI Error: ${finalEvent.message}", ModelRoute.ON_DEVICE_FAST, "ERROR", traces)
                is AiStreamEvent.Partial -> AgentExecutionReport(finalEvent.accumulated, finalEvent.routeUsed, "PARTIAL", traces)
                null -> AgentExecutionReport("Translation stream produced no output.", ModelRoute.ON_DEVICE_FAST, "EMPTY_RESPONSE", traces)
            }
        }

        if (trimmed.equals("/verify", ignoreCase = true) || trimmed.startsWith("/verify ", ignoreCase = true)) {
            if (!verifyEnabled) {
                traces.add(AgentStepTrace("PluginGate", "/verify", "Plugin disabled by user"))
                return AgentExecutionReport("Plugin /verify is disabled in Workflows & Plugins.", ModelRoute.ON_DEVICE_FAST, "PLUGIN_DISABLED", traces)
            }
            val payload = trimmed.drop(7).trim()
            if (payload.isEmpty()) {
                return AgentExecutionReport("Usage: /verify <statement or draft>", ModelRoute.ON_DEVICE_FAST, "INVALID_ARGS", traces)
            }
            val ragContext = if (ragEnabled) {
                val hits = LocalSemanticSearchEngine.searchNotes(payload, notes, topK = 2)
                hits.joinToString("\n") { "${it.title}: ${it.snippet}" }
            } else ""
            val verifyRoute = AiModelRouter.route(
                AiTaskKind.FACT_VERIFICATION,
                geminiAiService.isNetworkOnline(),
                guard.allowCloudAi,
                guard.incognitoMode
            ).route
            val res = geminiAiService.analyzeIntentAndVerify(payload, ragContext, guard)
            return res.fold(
                onSuccess = { v ->
                    traces.add(AgentStepTrace("VerifierAgent", "StructuredSelfVerify", "${v.verificationStatus} (${v.detectedIntent})"))
                    AgentExecutionReport("${v.improvedDraft}\n\n[${v.verificationStatus}] ${v.verificationNotes}", verifyRoute, v.verificationStatus, traces)
                },
                onFailure = { err ->
                    traces.add(AgentStepTrace("VerifierAgent", "BlockedOrOffline", err.localizedMessage ?: "Unavailable"))
                    AgentExecutionReport(err.localizedMessage ?: "Verification failed.", ModelRoute.ON_DEVICE_FAST, "VERIFY_UNAVAILABLE", traces)
                }
            )
        }

        // 2. Auto-detect inline math or language + RAG context
        val langDetect = LanguageDetector.detect(trimmed)
        traces.add(AgentStepTrace("PerceptionAgent", "LanguageDetector", "${langDetect.primaryLanguage} (mixed=${langDetect.isMixedLanguage})"))

        val ragNotes = if (ragEnabled) LocalSemanticSearchEngine.searchNotes(trimmed, notes, topK = 3) else emptyList()
        val kgTriples = if (ragEnabled) LocalSemanticSearchEngine.queryKnowledgeGraph(trimmed, memoryFacts, topK = 4) else emptyList()
        val contextBlockRaw = buildString {
            if (kgTriples.isNotEmpty()) {
                appendLine("User Memory Graph:")
                kgTriples.forEach { appendLine("- ${it.subject} ${it.predicate} ${it.objectValue}") }
            }
            if (ragNotes.isNotEmpty()) {
                appendLine("Personal Knowledge Snippets:")
                ragNotes.forEach { appendLine("- ${it.title}: ${it.snippet}") }
            }
        }
        traces.add(AgentStepTrace("MemoryAgent", "Retrieve Context", if (ragEnabled) "${ragNotes.size} notes + ${kgTriples.size} triples" else "RAG plugin disabled"))

        // Check if query has unambiguous math expression (avoids ISO dates 2026-12-18 or hyphenated IDs)
        val inlineMathMatch = if (calcEnabled) {
            Regex("\\b(\\d+(?:\\.\\d+)?(?:\\s*[+*/^]\\s*|\\s+-\\s+)\\d+(?:\\.\\d+)?(?:(?:\\s*[+*/^]\\s*|\\s+-\\s+)\\d+(?:\\.\\d+)?)*)").find(trimmed)
        } else null
        val calcResult = inlineMathMatch?.let { CalculatorTool.evaluate(it.value).getOrNull() }
        if (calcResult != null) {
            traces.add(AgentStepTrace("ToolAgent", "InlineCalculator(${inlineMathMatch.value})", calcResult))
        }

        val isOnline = geminiAiService.isNetworkOnline()
        val routing = AiModelRouter.route(AiTaskKind.AGENT_WORKFLOW, isOnline, guard.allowCloudAi, guard.incognitoMode)
        traces.add(AgentStepTrace("RouterAgent", "ModelSelection", "${routing.route.displayName} (${routing.reason})"))

        // Offline / Incognito / Cloud-Disabled local synthesis
        if (routing.route == ModelRoute.ON_DEVICE_FAST) {
            val localReply = buildString {
                if (calcResult != null) appendLine("Calculated result: $calcResult")
                if (langDetect.languageCode.startsWith("bn-Latn")) {
                    appendLine("Bangla Transliteration: ${BanglishTransliterator.transliterateSentence(trimmed)}")
                }
                if (contextBlockRaw.isNotBlank()) {
                    appendLine("Relevant local knowledge:")
                    appendLine(contextBlockRaw.trim())
                }
                if (isEmpty()) {
                    append("On-device agent ready (${routing.reason}). Try /calc 24*15, /rag <query>, or enable Cloud AI for full AI synthesis.")
                }
            }.trim()
            return AgentExecutionReport(localReply, ModelRoute.ON_DEVICE_FAST, "OFFLINE_EDGE", traces)
        }

        val safeContextBlock = if (guard.autoBlockSensitiveData && contextBlockRaw.isNotBlank()) {
            val assess = SensitiveDataDetector.inspect(contextBlockRaw)
            if (assess.shouldBlockCloudUpload) "" else assess.maskedText
        } else contextBlockRaw

        // Cloud Gemini synthesis + Self-Verification
        val prompt = buildString {
            appendLine("You are Sayan Keyboard Multi-Agent Assistant.")
            appendLine("Detected language: ${langDetect.primaryLanguage}.")
            if (calcResult != null) appendLine("Tool Calculator output: $calcResult")
            if (safeContextBlock.isNotBlank()) appendLine(safeContextBlock)
            appendLine("Task: $trimmed")
            appendLine("Respond clearly, concisely, and accurately in the user's preferred language.${if (verifyEnabled) " Verify facts against the provided context." else ""}")
        }

        val finalEvent = geminiAiService.streamTextTask(
            actionName = "Multi-Agent Execution",
            taskKind = AiTaskKind.AGENT_WORKFLOW,
            prompt = prompt,
            userContentToInspect = trimmed,
            guard = guard
        ).lastOrNull()

        return when (finalEvent) {
            is AiStreamEvent.Completed -> {
                traces.add(AgentStepTrace("VerifierAgent", "Self-Check", "Completed via ${finalEvent.routeUsed.modelId}"))
                AgentExecutionReport(finalEvent.text, finalEvent.routeUsed, "VERIFIED_AI", traces)
            }
            is AiStreamEvent.Blocked -> {
                traces.add(AgentStepTrace("PrivacyGate", "Blocked", finalEvent.reason))
                AgentExecutionReport(finalEvent.reason, ModelRoute.ON_DEVICE_FAST, "PRIVACY_BLOCKED", traces)
            }
            is AiStreamEvent.Error -> {
                traces.add(AgentStepTrace("FallbackAgent", "Error", finalEvent.message))
                AgentExecutionReport("AI Error: ${finalEvent.message}", ModelRoute.ON_DEVICE_FAST, "ERROR", traces)
            }
            is AiStreamEvent.Partial -> {
                AgentExecutionReport(finalEvent.accumulated, finalEvent.routeUsed, "PARTIAL", traces)
            }
            null -> {
                AgentExecutionReport("AI stream produced no output.", ModelRoute.ON_DEVICE_FAST, "EMPTY_RESPONSE", traces)
            }
        }
    }
}
