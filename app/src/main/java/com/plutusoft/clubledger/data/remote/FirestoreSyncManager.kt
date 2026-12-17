package com.plutusoft.clubledger.data.remote

import android.content.Context
import android.util.Log
import com.plutusoft.clubledger.data.dao.ClubDao
import com.plutusoft.clubledger.data.entity.*
import com.plutusoft.clubledger.util.SecurityDefenseHelper
import java.security.SecureRandom
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

sealed class CloudSyncState {
    object Disabled : CloudSyncState()
    object Connecting : CloudSyncState()
    data class Active(val clubId: String, val lastSyncTime: Long) : CloudSyncState()
    data class Syncing(val message: String) : CloudSyncState()
    data class Error(val message: String) : CloudSyncState()
}

class FirestoreSyncManager(
    private val context: Context,
    private val dao: ClubDao,
    private val scope: CoroutineScope
) : CloudSyncAdapter {
    private val TAG = "FirestoreSyncManager"

    private val _syncState = MutableStateFlow<CloudSyncState>(CloudSyncState.Disabled)
    override val syncState: StateFlow<CloudSyncState> = _syncState.asStateFlow()

    private var firestore: FirebaseFirestore? = null
    private var auth: FirebaseAuth? = null

    // Written by enableCloudSync (main thread) and read by the push methods on
    // IO dispatchers; volatile guarantees every push sees the latest club id.
    @Volatile
    private var activeClubId: String = "sports-club-demo"
    private val listeners = mutableListOf<ListenerRegistration>()

    /**
     * Denial-of-Wallet guard: refuses to push documents whose serialized payload
     * exceeds the safe byte cap, protecting cloud storage from bloat floods.
     */
    private fun isDocumentSafe(payload: Any): Boolean {
        val safe = SecurityDefenseHelper.isPayloadSizeSafe(payload.toString())
        if (!safe) {
            Log.w(TAG, "Blocked cloud push of oversized payload (${payload::class.simpleName}) exceeding Denial-of-Wallet byte cap")
        }
        return safe
    }

    init {
        checkFirebaseAvailability()
    }

    override fun isBackendConfigured(): Boolean {
        return try {
            FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null
        } catch (e: Exception) {
            false
        }
    }

    private fun checkFirebaseAvailability() {
        try {
            if (isBackendConfigured()) {
                val db = FirebaseFirestore.getInstance()
                val firebaseAuth = FirebaseAuth.getInstance()
                if (com.plutusoft.clubledger.BuildConfig.FIRESTORE_EMULATOR) {
                    // Local verification loop (gradle -PfirestoreEmulator=true):
                    // 10.0.2.2 is the host loopback as seen from the Android emulator.
                    db.useEmulator("10.0.2.2", 8080)
                    firebaseAuth.useEmulator("10.0.2.2", 9099)
                }
                firestore = db
                auth = firebaseAuth
            } else {
                Log.d(TAG, "Firebase is not configured with google-services.json yet.")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Firebase initialization error: ${e.message}")
        }
    }

    private fun prefs() = context.getSharedPreferences("cloud_sync", Context.MODE_PRIVATE)

    override fun joinCodeFor(clubId: String): String? =
        prefs().getString("join_code_${clubId.trim().ifEmpty { "sports-club-demo" }}", null)

    /**
     * Generates a human-shareable access code: 8 chars, unambiguous alphabet
     * (no 0/O or 1/I) — same readability constraints as team invite codes.
     */
    private fun generateJoinCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..8).map { alphabet[SecureRandom().nextInt(alphabet.length)] }.joinToString("")
    }

    /**
     * Registers the signed-in user in clubs/{clubId}/members/{uid} (CL-06 fix).
     *
     * Rules arbitrate — the client never needs (or has) read access to the
     * club doc before joining: a members write with the correct join code
     * succeeds; a blank code on a brand-new channel takes the founder path
     * (create the club doc with a generated code, then self-register).
     * Returns the effective join code, or null with syncState set to Error.
     */
    private suspend fun registerMembership(
        db: FirebaseFirestore,
        uid: String,
        joinCode: String,
        clubUserId: Long,
        role: String
    ): String? {
        val clubId = activeClubId
        val clubRef = db.collection("clubs").document(clubId)
        val membersRef = clubRef.collection("members").document(uid)
        val code = joinCode.trim().uppercase()

        suspend fun writeMember(vouched: String) {
            membersRef.set(
                mapOf(
                    "clubUserId" to clubUserId,
                    "role" to role,
                    "vouchedJoinCode" to vouched,
                    "joinedAt" to System.currentTimeMillis()
                )
            ).await()
        }

        // 1. Member path (also the founder path when a code was typed).
        if (code.isNotBlank()) {
            try {
                // Members can always read their own registry doc — if this
                // device already joined with the same code, re-registration
                // is a no-op (a role change since joining would otherwise be
                // denied by the role-immutability rule).
                val mine = membersRef.get().await()
                if (mine.exists() && mine.getString("vouchedJoinCode") == code) {
                    return code
                }
                writeMember(code)
                prefs().edit().putString("join_code_$clubId", code).apply()
                return code
            } catch (e: Exception) {
                _syncState.value = CloudSyncState.Error(
                    "Channel access code rejected for '${clubId}'. Check the code with the treasurer."
                )
                return null
            }
        }

        // 2. Founder path: blank code — create the channel with a generated code.
        val generated = generateJoinCode()
        return try {
            // set+merge on a missing doc evaluates the CREATE rule (ownerUid
            // must be ours); on an existing doc the UPDATE rule's immutability
            // checks deny foreign re-founds. Android SDK has no create().
            clubRef.set(
                mapOf(
                    "clubId" to clubId,
                    "ownerUid" to uid,
                    "joinCode" to generated,
                    "lastSyncedAt" to System.currentTimeMillis()
                ),
                SetOptions.merge()
            ).await()
            writeMember(generated)
            prefs().edit().putString("join_code_$clubId", generated).apply()
            generated
        } catch (e: Exception) {
            // Either the channel exists (someone else founded it — a code is
            // required to join) or the write was denied for another reason.
            _syncState.value = CloudSyncState.Error(
                "Channel '${clubId}' already exists (or access was denied). " +
                    "Ask the treasurer for its access code and enter it above."
            )
            null
        }
    }

    override fun enableCloudSync(clubId: String, joinCode: String, clubUserId: Long, role: String) {
        activeClubId = clubId.trim().ifEmpty { "sports-club-demo" }
        _syncState.value = CloudSyncState.Connecting

        scope.launch(Dispatchers.IO) {
            try {
                if (firestore == null) {
                    checkFirebaseAvailability()
                }

                val db = firestore
                val currentAuth = auth
                if (db == null || currentAuth == null) {
                    _syncState.value = CloudSyncState.Error(
                        "Firebase not initialized on device. Add google-services.json to sync across live devices."
                    )
                    return@launch
                }

                if (com.plutusoft.clubledger.BuildConfig.FIRESTORE_EMULATOR && currentAuth.currentUser == null) {
                    // Debug-only anonymous identity for the local emulator loop.
                    currentAuth.signInAnonymously().await()
                }

                val uid = currentAuth.currentUser?.uid
                if (uid.isNullOrBlank()) {
                    _syncState.value = CloudSyncState.Error(
                        "Sign in with Cloud Account Authentication (below) before enabling sync."
                    )
                    return@launch
                }

                val registered = registerMembership(db, uid, joinCode, clubUserId, role)
                    ?: return@launch

                // Attach real-time listeners for multi-user remote updates
                attachRemoteListeners(db, activeClubId)

                // Push initial local state to cloud & update status
                pushAllLocalToCloud()
                _syncState.value = CloudSyncState.Active(activeClubId, System.currentTimeMillis())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to enable cloud sync", e)
                _syncState.value = CloudSyncState.Error(e.localizedMessage ?: "Sync connection failed")
            }
        }
    }

    override fun disableCloudSync() {
        listeners.forEach { it.remove() }
        listeners.clear()
        _syncState.value = CloudSyncState.Disabled
    }

    private fun attachRemoteListeners(db: FirebaseFirestore, clubId: String) {
        listeners.forEach { it.remove() }
        listeners.clear()

        // 1. Listen for new/updated Attendances from remote members
        val attendanceListener = db.collection("clubs").document(clubId)
            .collection("attendances")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Attendance listener error", error)
                    return@addSnapshotListener
                }
                if (snapshot != null && !snapshot.isEmpty) {
                    scope.launch(Dispatchers.IO) {
                        for (doc in snapshot.documents) {
                            try {
                                val id = doc.getLong("id") ?: continue
                                val userId = doc.getLong("userId") ?: continue
                                val teamId = doc.getLong("teamId") ?: continue
                                val sessionDate = doc.getLong("sessionDate") ?: System.currentTimeMillis()
                                val sessionType = doc.getString("sessionType") ?: "TRAINING"
                                val status = doc.getString("status") ?: "PENDING"
                                val reviewNotes = doc.getString("reviewNotes")
                                val notes = doc.getString("notes") ?: ""
                                val submittedAt = doc.getLong("submittedAt") ?: System.currentTimeMillis()
                                // Audit fields: dropping them would sync an approval without
                                // its who/when on the receiving device.
                                val reviewedAt = doc.getLong("reviewedAt")
                                val reviewedByUserId = doc.getLong("reviewedByUserId")

                                val att = Attendance(
                                    id = id,
                                    userId = userId,
                                    teamId = teamId,
                                    sessionDate = sessionDate,
                                    sessionType = sessionType,
                                    status = status,
                                    reviewNotes = reviewNotes,
                                    notes = notes,
                                    submittedAt = submittedAt,
                                    reviewedAt = reviewedAt,
                                    reviewedByUserId = reviewedByUserId
                                )
                                dao.insertAttendance(att)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error parsing remote attendance", e)
                            }
                        }
                    }
                }
            }
        listeners.add(attendanceListener)

        // 2. Listen for Payments from remote members / treasurers
        val paymentListener = db.collection("clubs").document(clubId)
            .collection("payments")
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                if (snapshot != null && !snapshot.isEmpty) {
                    scope.launch(Dispatchers.IO) {
                        for (doc in snapshot.documents) {
                            try {
                                val id = doc.getLong("id") ?: continue
                                val userId = doc.getLong("userId") ?: continue
                                val amount = doc.getDouble("amount") ?: continue
                                val paymentDate = doc.getLong("paymentDate") ?: System.currentTimeMillis()
                                val paymentMethod = doc.getString("paymentMethod") ?: "CASH"
                                val referenceNote = doc.getString("referenceNote") ?: ""
                                val receiptNote = doc.getString("receiptNote")
                                val status = doc.getString("status") ?: "PENDING"
                                val submittedAt = doc.getLong("submittedAt") ?: System.currentTimeMillis()
                                val reviewedAt = doc.getLong("reviewedAt")
                                val reviewedByUserId = doc.getLong("reviewedByUserId")
                                val reviewNotes = doc.getString("reviewNotes")

                                val p = Payment(
                                    id = id,
                                    userId = userId,
                                    amount = amount,
                                    paymentDate = paymentDate,
                                    paymentMethod = paymentMethod,
                                    referenceNote = referenceNote,
                                    receiptNote = receiptNote,
                                    status = status,
                                    submittedAt = submittedAt,
                                    reviewedAt = reviewedAt,
                                    reviewedByUserId = reviewedByUserId,
                                    reviewNotes = reviewNotes
                                )
                                dao.insertPayment(p)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error parsing remote payment", e)
                            }
                        }
                    }
                }
            }
        listeners.add(paymentListener)
    }

    override suspend fun pushAllLocalToCloud() {
        val clubId = activeClubId
        val db = firestore ?: return
        _syncState.value = CloudSyncState.Syncing("Pushing local data to cloud...")

        try {
            val users = dao.getAllUsersOnce()
            val teams = dao.getAllTeamsOnce()
            val attendances = dao.getAllAttendancesOnce()
            val payments = dao.getAllPaymentsOnce()
            val budgets = dao.getAllBudgetsOnce()
            val ledgerEntries = dao.getAllLedgerEntriesOnce()

            val clubDoc = db.collection("clubs").document(clubId)
            clubDoc.set(mapOf("lastSyncedAt" to System.currentTimeMillis(), "clubId" to clubId), SetOptions.merge())

            // Sync users
            for (u in users) {
                if (!isDocumentSafe(u)) continue
                clubDoc.collection("users").document(u.id.toString()).set(u).await()
            }
            // Sync teams
            for (t in teams) {
                if (!isDocumentSafe(t)) continue
                clubDoc.collection("teams").document(t.id.toString()).set(t).await()
            }
            // Sync attendances with deterministic idempotency compound key
            for (a in attendances) {
                if (!isDocumentSafe(a)) continue
                val docId = SecurityDefenseHelper.createIdempotentAttendanceKey(
                    userId = a.userId,
                    teamId = a.teamId,
                    sessionDate = a.sessionDate,
                    sessionType = a.sessionType
                )
                clubDoc.collection("attendances").document(docId).set(a).await()
            }
            // Sync payments with deterministic idempotency compound key
            for (p in payments) {
                if (!isDocumentSafe(p)) continue
                val docId = SecurityDefenseHelper.createIdempotentPaymentKey(
                    userId = p.userId,
                    amount = p.amount,
                    paymentDate = p.paymentDate,
                    paymentMethod = p.paymentMethod
                )
                clubDoc.collection("payments").document(docId).set(p).await()
            }
            // Sync budgets
            for (b in budgets) {
                if (!isDocumentSafe(b)) continue
                clubDoc.collection("budgets").document(b.id.toString()).set(b).await()
            }
            // Sync ledger
            for (l in ledgerEntries) {
                if (!isDocumentSafe(l)) continue
                clubDoc.collection("ledger").document(l.id.toString()).set(l).await()
            }

            _syncState.value = CloudSyncState.Active(clubId, System.currentTimeMillis())
        } catch (e: Exception) {
            Log.e(TAG, "Error pushing to cloud", e)
            _syncState.value = CloudSyncState.Error("Sync push failed: ${e.message}")
        }
    }

    override suspend fun pushAttendanceToCloud(attendance: Attendance) {
        val db = firestore ?: return
        if (!isDocumentSafe(attendance)) return
        try {
            val docId = SecurityDefenseHelper.createIdempotentAttendanceKey(
                userId = attendance.userId,
                teamId = attendance.teamId,
                sessionDate = attendance.sessionDate,
                sessionType = attendance.sessionType
            )
            db.collection("clubs").document(activeClubId)
                .collection("attendances").document(docId)
                .set(attendance).await()
        } catch (e: Exception) {
            Log.e(TAG, "Error pushing attendance to cloud", e)
        }
    }

    override suspend fun pushPaymentToCloud(payment: Payment) {
        val db = firestore ?: return
        if (!isDocumentSafe(payment)) return
        try {
            val docId = SecurityDefenseHelper.createIdempotentPaymentKey(
                userId = payment.userId,
                amount = payment.amount,
                paymentDate = payment.paymentDate,
                paymentMethod = payment.paymentMethod
            )
            db.collection("clubs").document(activeClubId)
                .collection("payments").document(docId)
                .set(payment).await()
        } catch (e: Exception) {
            Log.e(TAG, "Error pushing payment to cloud", e)
        }
    }

    override suspend fun pushLedgerEntryToCloud(entry: BalanceLedger) {
        val db = firestore ?: return
        if (!isDocumentSafe(entry)) return
        try {
            db.collection("clubs").document(activeClubId)
                .collection("ledger").document(entry.id.toString())
                .set(entry).await()
        } catch (e: Exception) {
            Log.e(TAG, "Error pushing ledger to cloud", e)
        }
    }
}
