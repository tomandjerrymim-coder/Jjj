package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class ScanRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(expectedUserId: String? = null): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google to save and view audit history.")
        if (expectedUserId != null && uid != expectedUserId) {
            throw IllegalStateException("Signed-in account changed. Please retry.")
        }
        return uid
    }

    fun observeScans(userId: String): Flow<List<ScanReport>> = flow {
        require(userId.isNotBlank()) { "User ID must not be blank" }
        val path = "users/$userId/scans"
        emitAll(
            db.collection("users")
                .document(userId)
                .collection("scans")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc -> docToScanReport(doc) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    private fun docToScanReport(doc: DocumentSnapshot): ScanReport? {
        return try {
            val est = DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            val rawFindings = (doc.get("findings") as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                ?.map { VulnerabilityFinding.fromMap(it) }
                ?: emptyList()

            ScanReport(
                id = doc.id,
                userId = doc.getString("userId").orEmpty(),
                title = doc.getString("title").orEmpty(),
                language = doc.getString("language").orEmpty().ifBlank { "Auto-detect" },
                scanMode = ScanMode.fromRaw(doc.getString("scanMode")).name,
                codeSnippet = doc.getString("codeSnippet").orEmpty(),
                score = doc.getLong("score") ?: 0L,
                grade = doc.getString("grade").orEmpty().take(1).ifBlank { "C" },
                summary = doc.getString("summary").orEmpty(),
                remediatedCode = doc.getString("remediatedCode").orEmpty(),
                findings = rawFindings,
                criticalCount = doc.getLong("criticalCount") ?: 0L,
                highCount = doc.getLong("highCount") ?: 0L,
                mediumCount = doc.getLong("mediumCount") ?: 0L,
                lowCount = doc.getLong("lowCount") ?: 0L,
                status = ScanStatus.fromRaw(doc.getString("status")).name,
                notes = doc.getString("notes").orEmpty(),
                createdAt = doc.getTimestamp("createdAt", est),
                updatedAt = doc.getTimestamp("updatedAt", est),
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun saveScan(userId: String, report: ScanReport): Result<String> {
        var docPath = "users/$userId/scans"
        return try {
            val uid = requireUserId(userId)
            val docRef = db.collection("users").document(uid).collection("scans").document()
            docPath = docRef.path

            val safeTitle = report.title.trim().ifBlank { "${report.language} Security Audit" }.take(120)
            val safeLanguage = report.language.trim().ifBlank { "Auto-detect" }.take(40)
            val safeCode = report.codeSnippet.trim().take(25000)
            require(safeCode.isNotEmpty()) { "Code snippet must not be empty." }

            val boundedFindings = report.findings.take(25)
            val safeGrade = report.grade.uppercase().takeIf { it in VALID_GRADES } ?: computeGrade(report.score)

            val critical = boundedFindings.count { it.severityEnum == Severity.CRITICAL }.toLong().coerceIn(0, 25)
            val high = boundedFindings.count { it.severityEnum == Severity.HIGH }.toLong().coerceIn(0, 25)
            val medium = boundedFindings.count { it.severityEnum == Severity.MEDIUM }.toLong().coerceIn(0, 25)
            val low = boundedFindings.count {
                it.severityEnum == Severity.LOW || it.severityEnum == Severity.INFO
            }.toLong().coerceIn(0, 25)

            // Never include "id" key in payload when @DocumentId is declared on ScanReport
            val payload = hashMapOf<String, Any>(
                "userId" to uid,
                "title" to safeTitle,
                "language" to safeLanguage,
                "scanMode" to ScanMode.fromRaw(report.scanMode).name,
                "codeSnippet" to safeCode,
                "score" to report.score.coerceIn(0L, 100L),
                "grade" to safeGrade,
                "summary" to report.summary.trim().ifBlank { "Security scan completed." }.take(2000),
                "remediatedCode" to report.remediatedCode.take(25000),
                "findings" to boundedFindings.map { it.toFirestoreMap() },
                "criticalCount" to critical,
                "highCount" to high,
                "mediumCount" to medium,
                "lowCount" to low,
                "status" to ScanStatus.fromRaw(report.status).name,
                "notes" to report.notes.take(1000),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateScanMeta(
        userId: String,
        scanId: String,
        title: String,
        status: ScanStatus,
        notes: String,
    ): Result<Unit> {
        var docPath = "users/$userId/scans/$scanId"
        return try {
            val uid = requireUserId(userId)
            require(scanId.isNotBlank()) { "Scan ID must not be blank." }
            val safeTitle = title.trim()
            require(safeTitle.isNotEmpty() && safeTitle.length <= 120) { "Title must be 1-120 characters." }
            val safeNotes = notes.trim().take(1000)

            val docRef = db.collection("users").document(uid).collection("scans").document(scanId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "title" to safeTitle,
                    "status" to status.name,
                    "notes" to safeNotes,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteScan(userId: String, scanId: String): Result<Unit> {
        var docPath = "users/$userId/scans/$scanId"
        return try {
            val uid = requireUserId(userId)
            require(scanId.isNotBlank()) { "Scan ID must not be blank." }
            val docRef = db.collection("users").document(uid).collection("scans").document(scanId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    companion object {
        private val VALID_GRADES = setOf("A", "B", "C", "D", "F")

        fun computeGrade(score: Long): String = when {
            score >= 90 -> "A"
            score >= 80 -> "B"
            score >= 70 -> "C"
            score >= 55 -> "D"
            else -> "F"
        }
    }
}
