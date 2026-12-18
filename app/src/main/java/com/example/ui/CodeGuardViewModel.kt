package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ChatMessage
import com.example.data.CodeSample
import com.example.data.ScanMode
import com.example.data.ScanReport
import com.example.data.ScanRepository
import com.example.data.ScanStatus
import com.example.data.SecurityAiRepository
import com.example.data.Severity
import com.example.data.VulnerabilityFinding
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "CodeGuardVM"
private const val STOP_TIMEOUT_MS = 5000L

sealed interface ScanUiState {
    data object Idle : ScanUiState
    data object Scanning : ScanUiState
    data class Error(val message: String) : ScanUiState
}

sealed interface HistoryUiState {
    data object Loading : HistoryUiState
    data class Success(val scans: List<ScanReport>) : HistoryUiState
    data class Error(val message: String) : HistoryUiState
}

enum class AppTab(val label: String) {
    SCAN("Scan"),
    ADVISOR("Advisor"),
    HISTORY("History"),
}

data class CodeGuardUiData(
    val selectedTab: AppTab = AppTab.SCAN,
    val codeInput: String = "",
    val titleInput: String = "",
    val selectedLanguage: String = "Auto-detect",
    val selectedScanMode: ScanMode = ScanMode.FULL_AUDIT,
    val scanUiState: ScanUiState = ScanUiState.Idle,
    val activeReport: ScanReport? = null,
    val isActiveReportSaved: Boolean = false,
    val isSavingReport: Boolean = false,
    val searchQuery: String = "",
    val historyFilter: String = "ALL",
    val chatMessages: List<ChatMessage> = listOf(
        ChatMessage(
            id = "welcome",
            isUser = false,
            text = "I'm CodeGuard Advisor. Share a security question, paste a tricky snippet, or tap \"Ask Advisor\" on any finding to walk through safe remediation."
        )
    ),
    val streamingReply: String? = null,
    val isAdvisorBusy: Boolean = false,
    val advisorError: String? = null,
    val userMessage: String? = null,
    val showAccountSheet: Boolean = false,
)

class CodeGuardViewModel(
    private val scanRepository: ScanRepository,
    private val aiRepository: SecurityAiRepository,
    private val currentUserId: String,
) : ViewModel() {

    private val _uiData = MutableStateFlow(CodeGuardUiData())
    val uiData: StateFlow<CodeGuardUiData> = _uiData.asStateFlow()

    val historyState: StateFlow<HistoryUiState> = scanRepository.observeScans(currentUserId)
        .map<List<ScanReport>, HistoryUiState> { HistoryUiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing scan history", rootError)
            emit(HistoryUiState.Error(rootError.message ?: "Unable to load audit history."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = HistoryUiState.Loading,
        )

    fun selectTab(tab: AppTab) {
        _uiData.update { it.copy(selectedTab = tab) }
    }

    fun updateCodeInput(value: String) {
        _uiData.update {
            it.copy(
                codeInput = value,
                scanUiState = if (it.scanUiState is ScanUiState.Error) ScanUiState.Idle else it.scanUiState
            )
        }
    }

    fun updateTitleInput(value: String) {
        _uiData.update { it.copy(titleInput = value.take(120)) }
    }

    fun selectLanguage(language: String) {
        _uiData.update { it.copy(selectedLanguage = language) }
    }

    fun selectScanMode(mode: ScanMode) {
        _uiData.update { it.copy(selectedScanMode = mode) }
    }

    fun loadSample(sample: CodeSample) {
        _uiData.update {
            it.copy(
                titleInput = sample.title,
                selectedLanguage = sample.language,
                codeInput = sample.code,
                scanUiState = ScanUiState.Idle,
                userMessage = "Loaded sample: ${sample.title} (${sample.tag})"
            )
        }
    }

    fun clearEditor() {
        _uiData.update {
            it.copy(
                codeInput = "",
                titleInput = "",
                scanUiState = ScanUiState.Idle
            )
        }
    }

    fun updateSearchQuery(query: String) {
        _uiData.update { it.copy(searchQuery = query) }
    }

    fun selectHistoryFilter(filter: String) {
        _uiData.update { it.copy(historyFilter = filter) }
    }

    fun setAccountSheetVisible(visible: Boolean) {
        _uiData.update { it.copy(showAccountSheet = visible) }
    }

    fun clearMessage() {
        _uiData.update { it.copy(userMessage = null) }
    }

    fun openSavedReport(report: ScanReport) {
        _uiData.update {
            it.copy(
                activeReport = report,
                isActiveReportSaved = true,
            )
        }
    }

    fun closeReportDetail() {
        _uiData.update {
            it.copy(
                activeReport = null,
                isActiveReportSaved = false,
            )
        }
    }

    fun runSecurityScan() {
        val snapshot = _uiData.value
        val code = snapshot.codeInput.trim()
        if (code.isEmpty()) {
            _uiData.update {
                it.copy(scanUiState = ScanUiState.Error("Paste or load a source code snippet before scanning."))
            }
            return
        }
        if (code.length > 25000) {
            _uiData.update {
                it.copy(scanUiState = ScanUiState.Error("Snippet exceeds 25,000 characters. Trim it to scan faster."))
            }
            return
        }

        _uiData.update { it.copy(scanUiState = ScanUiState.Scanning) }

        viewModelScope.launch {
            try {
                val report = aiRepository.analyzeCode(
                    code = code,
                    language = snapshot.selectedLanguage,
                    scanMode = snapshot.selectedScanMode,
                    customTitle = snapshot.titleInput,
                    userId = currentUserId,
                )
                _uiData.update {
                    it.copy(
                        scanUiState = ScanUiState.Idle,
                        activeReport = report,
                        isActiveReportSaved = false,
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Security scan timed out", e)
                _uiData.update {
                    it.copy(scanUiState = ScanUiState.Error("The security scan timed out. Try a shorter snippet or retry."))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Security scan failed", e)
                _uiData.update {
                    it.copy(
                        scanUiState = ScanUiState.Error(
                            e.localizedMessage ?: "Security analysis failed. Please try again."
                        )
                    )
                }
            }
        }
    }

    fun saveActiveReportToVault() {
        val report = _uiData.value.activeReport ?: return
        if (_uiData.value.isSavingReport || _uiData.value.isActiveReportSaved) return

        _uiData.update { it.copy(isSavingReport = true) }

        viewModelScope.launch {
            val result = scanRepository.saveScan(currentUserId, report)
            result.onSuccess { newDocId ->
                _uiData.update {
                    it.copy(
                        isSavingReport = false,
                        isActiveReportSaved = true,
                        activeReport = report.copy(id = newDocId),
                        userMessage = "Report saved to your secure vault."
                    )
                }
            }.onFailure { error ->
                _uiData.update {
                    it.copy(
                        isSavingReport = false,
                        userMessage = error.localizedMessage ?: "Could not save report."
                    )
                }
            }
        }
    }

    fun updateActiveReportMeta(title: String, status: ScanStatus, notes: String) {
        val report = _uiData.value.activeReport ?: return
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            _uiData.update { it.copy(userMessage = "Title cannot be empty.") }
            return
        }
        if (!_uiData.value.isActiveReportSaved || report.id.isBlank()) {
            _uiData.update {
                it.copy(
                    activeReport = report.copy(title = cleanTitle.take(120), status = status.name, notes = notes.take(1000)),
                    userMessage = "Updated draft report. Save to Vault to persist."
                )
            }
            return
        }

        viewModelScope.launch {
            val result = scanRepository.updateScanMeta(
                userId = currentUserId,
                scanId = report.id,
                title = cleanTitle,
                status = status,
                notes = notes,
            )
            result.onSuccess {
                _uiData.update {
                    it.copy(
                        activeReport = report.copy(
                            title = cleanTitle.take(120),
                            status = status.name,
                            notes = notes.trim().take(1000),
                        ),
                        userMessage = "Report updated."
                    )
                }
            }.onFailure { error ->
                _uiData.update {
                    it.copy(userMessage = error.localizedMessage ?: "Failed to update report.")
                }
            }
        }
    }

    fun deleteActiveReport() {
        val report = _uiData.value.activeReport ?: return
        if (!_uiData.value.isActiveReportSaved || report.id.isBlank()) {
            closeReportDetail()
            return
        }

        viewModelScope.launch {
            val result = scanRepository.deleteScan(currentUserId, report.id)
            result.onSuccess {
                _uiData.update {
                    it.copy(
                        activeReport = null,
                        isActiveReportSaved = false,
                        userMessage = "Audit report deleted."
                    )
                }
            }.onFailure { error ->
                _uiData.update {
                    it.copy(userMessage = error.localizedMessage ?: "Failed to delete report.")
                }
            }
        }
    }

    fun askAdvisorAboutFinding(finding: VulnerabilityFinding, language: String) {
        val prompt = buildString {
            append("Help me defensively fix this finding in $language: ")
            append(finding.title)
            if (finding.cweId.isNotBlank()) append(" (${finding.cweId})")
            append(". ")
            if (finding.description.isNotBlank()) append(finding.description)
            append(" What are the best practices and edge cases I should verify when patching it?")
        }
        _uiData.update {
            it.copy(
                activeReport = null,
                isActiveReportSaved = false,
                selectedTab = AppTab.ADVISOR,
            )
        }
        sendAdvisorMessage(prompt)
    }

    fun sendAdvisorMessage(rawText: String) {
        val messageText = rawText.trim()
        if (messageText.isEmpty() || _uiData.value.isAdvisorBusy) return

        val priorHistory = _uiData.value.chatMessages.filter { it.id != "welcome" }
        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            isUser = true,
            text = messageText,
        )

        _uiData.update {
            it.copy(
                chatMessages = it.chatMessages + userMsg,
                isAdvisorBusy = true,
                streamingReply = "",
                advisorError = null,
            )
        }

        viewModelScope.launch {
            try {
                val reply = aiRepository.streamAdvisorReply(
                    historyMessages = priorHistory,
                    userMessage = messageText,
                    onPartialUpdate = { partial ->
                        _uiData.update { it.copy(streamingReply = partial) }
                    }
                )
                val assistantMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    isUser = false,
                    text = reply,
                )
                _uiData.update {
                    it.copy(
                        chatMessages = it.chatMessages + assistantMsg,
                        streamingReply = null,
                        isAdvisorBusy = false,
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Advisor response timed out", e)
                _uiData.update {
                    it.copy(
                        streamingReply = null,
                        isAdvisorBusy = false,
                        advisorError = "Response timed out. Please try again."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Advisor chat failed", e)
                _uiData.update {
                    it.copy(
                        streamingReply = null,
                        isAdvisorBusy = false,
                        advisorError = e.localizedMessage ?: "Could not reach security advisor."
                    )
                }
            }
        }
    }

    fun clearAdvisorError() {
        _uiData.update { it.copy(advisorError = null) }
    }

    fun resetChat() {
        _uiData.update {
            it.copy(
                chatMessages = listOf(
                    ChatMessage(
                        id = "welcome",
                        isUser = false,
                        text = "Started a fresh defensive security session. Ask me about hardening code, crypto choices, OWASP mitigation, or code review checklists."
                    )
                ),
                streamingReply = null,
                advisorError = null,
            )
        }
    }

    fun matchesHistoryFilter(report: ScanReport, query: String, filter: String): Boolean {
        val q = query.trim().lowercase()
        val matchesQuery = q.isEmpty() ||
            report.title.lowercase().contains(q) ||
            report.language.lowercase().contains(q) ||
            report.summary.lowercase().contains(q) ||
            report.findings.any { it.cweId.lowercase().contains(q) || it.title.lowercase().contains(q) }

        val matchesSeverity = when (filter) {
            "CRITICAL" -> report.criticalCount > 0L
            "HIGH" -> report.highCount > 0L
            "MEDIUM" -> report.mediumCount > 0L
            "SECURE" -> report.score >= 85L || report.findings.isEmpty()
            "OPEN" -> report.statusEnum == ScanStatus.OPEN
            "RESOLVED" -> report.statusEnum == ScanStatus.RESOLVED
            else -> true
        }
        return matchesQuery && matchesSeverity
    }
}

fun Severity.hasHighPriority(): Boolean = this == Severity.CRITICAL || this == Severity.HIGH
