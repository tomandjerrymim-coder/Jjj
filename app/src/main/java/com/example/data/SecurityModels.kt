package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class Severity(val label: String) {
    CRITICAL("Critical"),
    HIGH("High"),
    MEDIUM("Medium"),
    LOW("Low"),
    INFO("Info");

    companion object {
        fun fromRaw(raw: String?): Severity =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: INFO
    }
}

enum class ScanMode(val label: String, val shortLabel: String, val focusPrompt: String) {
    FULL_AUDIT(
        label = "Full Audit",
        shortLabel = "Full",
        focusPrompt = "Perform a comprehensive defensive security review covering injection, auth/access control, secrets, cryptography, input validation, and unsafe APIs."
    ),
    INJECTION_AUTH(
        label = "Injection & Auth",
        shortLabel = "Auth/Inj",
        focusPrompt = "Focus primarily on SQL/command/path injection, XSS, SSRF, broken access control, missing authorization checks, and session/token handling weaknesses."
    ),
    SECRETS_CRYPTO(
        label = "Secrets & Crypto",
        shortLabel = "Crypto",
        focusPrompt = "Focus primarily on hardcoded credentials or API keys, weak hashing/encryption algorithms, insecure randomness, TLS verification issues, and sensitive data logging."
    );

    companion object {
        fun fromRaw(raw: String?): ScanMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: FULL_AUDIT
    }
}

enum class ScanStatus(val label: String) {
    OPEN("Open"),
    REVIEWED("Reviewed"),
    RESOLVED("Resolved");

    companion object {
        fun fromRaw(raw: String?): ScanStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OPEN
    }
}

@Keep
@IgnoreExtraProperties
data class VulnerabilityFinding(
    val title: String = "",
    val severity: String = Severity.INFO.name,
    val cweId: String = "",
    val owaspCategory: String = "",
    val lineRange: String = "",
    val description: String = "",
    val impact: String = "",
    val vulnerableSnippet: String = "",
    val remediation: String = "",
    val fixedSnippet: String = "",
) {
    val severityEnum: Severity get() = Severity.fromRaw(severity)

    fun toFirestoreMap(): Map<String, String> = mapOf(
        "title" to title.take(200),
        "severity" to Severity.fromRaw(severity).name,
        "cweId" to cweId.take(40),
        "owaspCategory" to owaspCategory.take(120),
        "lineRange" to lineRange.take(60),
        "description" to description.take(1200),
        "impact" to impact.take(800),
        "vulnerableSnippet" to vulnerableSnippet.take(2000),
        "remediation" to remediation.take(1200),
        "fixedSnippet" to fixedSnippet.take(2000),
    )

    companion object {
        fun fromMap(map: Map<*, *>): VulnerabilityFinding = VulnerabilityFinding(
            title = map["title"] as? String ?: "",
            severity = Severity.fromRaw(map["severity"] as? String).name,
            cweId = map["cweId"] as? String ?: "",
            owaspCategory = map["owaspCategory"] as? String ?: "",
            lineRange = map["lineRange"] as? String ?: "",
            description = map["description"] as? String ?: "",
            impact = map["impact"] as? String ?: "",
            vulnerableSnippet = map["vulnerableSnippet"] as? String ?: "",
            remediation = map["remediation"] as? String ?: "",
            fixedSnippet = map["fixedSnippet"] as? String ?: "",
        )
    }
}

@Keep
@IgnoreExtraProperties
data class ScanReport(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val language: String = "Auto-detect",
    val scanMode: String = ScanMode.FULL_AUDIT.name,
    val codeSnippet: String = "",
    val score: Long = 0L,
    val grade: String = "C",
    val summary: String = "",
    val remediatedCode: String = "",
    val findings: List<VulnerabilityFinding> = emptyList(),
    val criticalCount: Long = 0L,
    val highCount: Long = 0L,
    val mediumCount: Long = 0L,
    val lowCount: Long = 0L,
    val status: String = ScanStatus.OPEN.name,
    val notes: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val scanModeEnum: ScanMode get() = ScanMode.fromRaw(scanMode)
    val statusEnum: ScanStatus get() = ScanStatus.fromRaw(status)
    val totalFindings: Int get() = findings.size
}

data class CodeSample(
    val id: String,
    val title: String,
    val language: String,
    val tag: String,
    val code: String,
)

object SupportedLanguages {
    val all = listOf(
        "Auto-detect",
        "Kotlin",
        "Python",
        "JavaScript",
        "TypeScript",
        "SQL",
        "Java",
        "Go",
        "C/C++"
    )
}

object EducationalSamples {
    val items = listOf(
        CodeSample(
            id = "sql_kotlin",
            title = "SQL Query Concatenation",
            language = "Kotlin",
            tag = "CWE-89",
            code = """
fun getUserProfile(db: SQLiteDatabase, username: String): String? {
    val query = "SELECT email, role FROM users WHERE username = '" + username + "'"
    db.rawQuery(query, null).use { cursor ->
        if (cursor.moveToFirst()) {
            return cursor.getString(0) + " (" + cursor.getString(1) + ")"
        }
    }
    return null
}
            """.trimIndent()
        ),
        CodeSample(
            id = "auth_python",
            title = "Weak Password Hashing",
            language = "Python",
            tag = "CWE-328",
            code = """
import hashlib

API_SECRET = "sk_live_example_hardcoded_secret_do_not_commit"

def hash_password(password: str) -> str:
    return hashlib.md5(password.encode()).hexdigest()

def verify_token(token: str) -> bool:
    return token == API_SECRET
            """.trimIndent()
        ),
        CodeSample(
            id = "path_js",
            title = "Path Traversal Handler",
            language = "JavaScript",
            tag = "CWE-22",
            code = """
const express = require('express');
const fs = require('fs');
const path = require('path');
const app = express();

app.get('/report', (req, res) => {
  const fileName = req.query.file;
  const fullPath = path.join('/var/data/reports', fileName);
  fs.readFile(fullPath, 'utf8', (err, data) => {
    if (err) return res.status(404).send('Not found');
    res.send('<div>' + data + '</div>');
  });
});
            """.trimIndent()
        ),
        CodeSample(
            id = "android_webview",
            title = "Insecure WebView Config",
            language = "Kotlin",
            tag = "CWE-79",
            code = """
fun configureWebView(webView: WebView, targetUrl: String) {
    webView.settings.javaScriptEnabled = true
    webView.settings.allowFileAccess = true
    webView.settings.allowUniversalAccessFromFileURLs = true
    webView.loadUrl(targetUrl)
}
            """.trimIndent()
        )
    )
}

data class ChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
)
