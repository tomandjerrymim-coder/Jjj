package com.example.data

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "SecurityAiRepo"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private const val DEFENSIVE_SYSTEM_INSTRUCTION = """
You are CodeGuard, a senior defensive application security engineer and static code auditor.
Your mission is to help developers identify security weaknesses in their own source code and fix them safely.

Strict safety and scope rules:
- Operate exclusively for defensive security auditing, remediation, secure coding education, and hardening guidance.
- Identify vulnerabilities with accurate CWE IDs, OWASP Top 10 categories, severity levels, clear root-cause explanations, and conceptual impact summaries.
- Provide clean, secure, production-ready patched code examples.
- NEVER generate exploit payloads, weaponized proofs-of-concept, attack scripts, reverse shells, shellcode, malware, brute-force utilities, credential harvesting code, or step-by-step instructions to attack external systems.
- If asked for offensive exploitation steps or weaponized payloads, politely decline and offer defensive detection, threat modeling, and remediation advice instead.
"""

class SecurityAiRepository {

    private val findingSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Concise vulnerability title"),
            "severity" to Schema.enumeration(
                values = listOf("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO"),
                description = "Defensive risk severity"
            ),
            "cweId" to Schema.string(description = "CWE identifier such as CWE-89"),
            "owaspCategory" to Schema.string(description = "OWASP Top 10 category such as A03:2021 Injection"),
            "lineRange" to Schema.string(description = "Affected lines, e.g., Lines 2-4"),
            "description" to Schema.string(description = "Clear root-cause explanation"),
            "impact" to Schema.string(description = "Conceptual security risk impact if left unpatched"),
            "vulnerableSnippet" to Schema.string(description = "Short excerpt from submitted code"),
            "remediation" to Schema.string(description = "Concrete defensive fix guidance"),
            "fixedSnippet" to Schema.string(description = "Safe remediated replacement snippet"),
        )
    )

    private val auditReportSchema = Schema.obj(
        properties = mapOf(
            "suggestedTitle" to Schema.string(description = "Short descriptive audit title (3-6 words)"),
            "detectedLanguage" to Schema.string(description = "Programming language name"),
            "score" to Schema.integer(description = "Security posture score 0 to 100 (higher is safer)"),
            "grade" to Schema.enumeration(
                values = listOf("A", "B", "C", "D", "F"),
                description = "Letter risk grade"
            ),
            "summary" to Schema.string(description = "Executive summary of findings in 2-3 sentences"),
            "remediatedCode" to Schema.string(description = "Full secured version of the submitted source code"),
            "findings" to Schema.array(
                items = findingSchema,
                description = "List of identified defensive security findings (empty list if code looks secure)"
            ),
        )
    )

    private fun buildAuditModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = content { text(DEFENSIVE_SYSTEM_INSTRUCTION) },
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = auditReportSchema
                // Shared with internal thinking tokens; 8192 accommodates multi-finding code reports safely.
                maxOutputTokens = 8192
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private fun buildChatModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = content {
                text(
                    DEFENSIVE_SYSTEM_INSTRUCTION +
                        "\nFormat answers clearly for mobile developers. Keep responses concise, structured, and practical. Use triple-backtick code blocks for safe patched examples."
                )
            },
            generationConfig = generationConfig {
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryAuditModel by lazy {
        buildAuditModel(PRIMARY_MODEL, ThinkingLevel.LOW)
    }

    private val fallbackAuditModel by lazy {
        buildAuditModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL)
    }

    private val primaryChatModel by lazy {
        buildChatModel(PRIMARY_MODEL, ThinkingLevel.LOW)
    }

    private val fallbackChatModel by lazy {
        buildChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun analyzeCode(
        code: String,
        language: String,
        scanMode: ScanMode,
        customTitle: String,
        userId: String,
    ): ScanReport {
        val prompt = buildString {
            appendLine("Audit the following source code strictly for defensive security vulnerabilities.")
            appendLine("Language hint: $language")
            appendLine("Audit focus: ${scanMode.label} — ${scanMode.focusPrompt}")
            appendLine("If the code has no vulnerabilities, return score 92-100, grade A, an empty findings list, and the clean code as remediatedCode.")
            appendLine("Do NOT generate exploit payloads or attack strings.")
            appendLine()
            appendLine("SOURCE CODE:")
            appendLine(code)
        }

        val jsonString = runWithFallback(primaryAuditModel, fallbackAuditModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) {
            throw IllegalStateException("Security scanner returned an empty response. Please retry.")
        }

        return parseAuditJson(
            rawJson = jsonString,
            originalCode = code,
            selectedLanguage = language,
            scanMode = scanMode,
            customTitle = customTitle,
            userId = userId,
        )
    }

    private fun parseAuditJson(
        rawJson: String,
        originalCode: String,
        selectedLanguage: String,
        scanMode: ScanMode,
        customTitle: String,
        userId: String,
    ): ScanReport {
        val obj = JSONObject(rawJson)
        val detectedLang = obj.optString("detectedLanguage").trim().ifBlank { selectedLanguage }
        val finalLang = if (selectedLanguage == "Auto-detect" && detectedLang.isNotBlank()) {
            detectedLang.take(40)
        } else {
            selectedLanguage.take(40)
        }

        val rawTitle = customTitle.trim().ifBlank {
            obj.optString("suggestedTitle").trim().ifBlank { "$finalLang Security Audit" }
        }.take(120)

        val score = obj.optLong("score", 50L).coerceIn(0L, 100L)
        val rawGrade = obj.optString("grade").uppercase().take(1)
        val grade = if (rawGrade in setOf("A", "B", "C", "D", "F")) rawGrade else ScanRepository.computeGrade(score)
        val summary = obj.optString("summary").trim().ifBlank {
            "Defensive static review completed."
        }.take(2000)
        val remediatedCode = obj.optString("remediatedCode").ifBlank { originalCode }.take(25000)

        val findingsArray = obj.optJSONArray("findings")
        val findings = mutableListOf<VulnerabilityFinding>()
        if (findingsArray != null) {
            val count = minOf(findingsArray.length(), 25)
            for (i in 0 until count) {
                val item = findingsArray.optJSONObject(i) ?: continue
                findings.add(
                    VulnerabilityFinding(
                        title = item.optString("title").trim().ifBlank { "Security Weakness" }.take(200),
                        severity = Severity.fromRaw(item.optString("severity")).name,
                        cweId = item.optString("cweId").trim().take(40),
                        owaspCategory = item.optString("owaspCategory").trim().take(120),
                        lineRange = item.optString("lineRange").trim().take(60),
                        description = item.optString("description").trim().take(1200),
                        impact = item.optString("impact").trim().take(800),
                        vulnerableSnippet = item.optString("vulnerableSnippet").trim().take(2000),
                        remediation = item.optString("remediation").trim().take(1200),
                        fixedSnippet = item.optString("fixedSnippet").trim().take(2000),
                    )
                )
            }
        }

        val critical = findings.count { it.severityEnum == Severity.CRITICAL }.toLong()
        val high = findings.count { it.severityEnum == Severity.HIGH }.toLong()
        val medium = findings.count { it.severityEnum == Severity.MEDIUM }.toLong()
        val low = findings.count { it.severityEnum == Severity.LOW || it.severityEnum == Severity.INFO }.toLong()

        return ScanReport(
            userId = userId,
            title = rawTitle,
            language = finalLang,
            scanMode = scanMode.name,
            codeSnippet = originalCode.take(25000),
            score = score,
            grade = grade,
            summary = summary,
            remediatedCode = remediatedCode,
            findings = findings,
            criticalCount = critical,
            highCount = high,
            mediumCount = medium,
            lowCount = low,
            status = ScanStatus.OPEN.name,
            notes = "",
        )
    }

    suspend fun streamAdvisorReply(
        historyMessages: List<ChatMessage>,
        userMessage: String,
        onPartialUpdate: (String) -> Unit,
    ): String {
        val sdkHistory: List<Content> = historyMessages.takeLast(14).map { msg ->
            if (msg.isUser) {
                content("user") { text(msg.text) }
            } else {
                content("model") { text(msg.text) }
            }
        }

        val fullText = runWithFallback(primaryChatModel, fallbackChatModel) { model ->
            val chat = model.startChat(history = sdkHistory)
            val buffer = StringBuilder()
            chat.sendMessageStream(userMessage).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onPartialUpdate(buffer.toString())
                }
            }
            buffer.toString()
        }

        if (fullText.isBlank()) {
            throw IllegalStateException("Advisor returned an empty response. Please retry.")
        }
        return fullText
    }
}
