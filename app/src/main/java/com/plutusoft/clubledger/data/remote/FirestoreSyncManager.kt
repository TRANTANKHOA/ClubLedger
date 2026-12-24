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
    // Directed-sync identity (partitioned sync): what THIS device may push.
    private var activeClubUserId: Long = 0L
    private var activeRole: String = "MEMBER"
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
                    db.useEmulator("10.0.2.2", 8288)
                    firebaseAuth.useEmulator("10.0.2.2", 9288)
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
                    // The registry is the authority for this device's cloud
                    // identity: resume the clubUserId/role recorded at the
                    // original join. Without this, a process restart
                    // re-joins with whatever local account the app starts
                    // on, and every directed push is rejected as a forgery.
                    mine.getLong("clubUserId")?.let { activeClubUserId = it }
                    mine.getString("role")?.let { activeRole = it }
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
        activeClubUserId = clubUserId
        activeRole = role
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

                // Remember the channel so a process restart can resume sync
                // (PSX-9) — only after registration actually succeeded, and
                // clear any earlier deliberate opt-out.
                prefs().edit()
                    .putString("active_club_id", activeClubId)
                    .putBoolean("sync_opt_out", false)
                    .apply()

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

    // One auto-reconnect attempt per process: a failure must not become a
    // retry loop against an unreachable backend.
    private var reconnectAttempted = false

    override fun autoReconnectIfJoined(clubUserId: Long, role: String): Boolean {
        if (reconnectAttempted) return false
        reconnectAttempted = true
        if (_syncState.value != CloudSyncState.Disabled) return false
        // A deliberate disable (or sign-out) opts out persistently: the
        // join code itself survives in prefs (it is shown for sharing), so
        // the legacy fallback must not mistake it for a resume request.
        if (prefs().getBoolean("sync_opt_out", false)) return false
        val clubId = prefs().getString("active_club_id", null)
            ?: soleLegacyChannel()
            ?: return false
        val code = prefs().getString("join_code_$clubId", null) ?: return false
        Log.i(TAG, "Auto-reconnecting to channel '$clubId' from the persisted join code")
        enableCloudSync(clubId, code, clubUserId, role)
        return true
    }

    /**
     * Devices that enabled sync before the active-channel marker existed
     * (pre-PSX-9) carry their join code under join_code_{clubId}; exactly
     * one such key is unambiguous — several are not (the user picks in
     * Reports). Adopts and persists the marker when found.
     */
    private fun soleLegacyChannel(): String? {
        val keys = prefs().all.keys.filter { it.startsWith("join_code_") }
        if (keys.size != 1) return null
        val clubId = keys.first().removePrefix("join_code_")
        prefs().edit().putString("active_club_id", clubId).apply()
        return clubId
    }

    override fun disableCloudSync() {
        listeners.forEach { it.remove() }
        listeners.clear()
        // A deliberate disable opts out across restarts, not just this
        // process (sign-out flows through here too). The opt-out flag
        // blocks auto-reconnect; the join code itself stays persisted for
        // sharing and easy manual re-enable.
        prefs().edit()
            .remove("active_club_id")
            .putBoolean("sync_opt_out", true)
            .apply()
        _syncState.value = CloudSyncState.Disabled
    }

    private fun attachRemoteListeners(db: FirebaseFirestore, clubId: String) {
        listeners.forEach { it.remove() }
        listeners.clear()

        val clubRef = db.collection("clubs").document(clubId)

        // Partitioned sync (DESIGN_PARTITIONED_SYNC): members originate
        // still-pending records in submissions/; the treasurer's review
        // results, ledger, and master data land in treasury/. Both streams
        // route into the same Room tables by the doc's kind field.
        val submissionsListener = clubRef.collection("submissions")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Submissions listener error", error)
                    return@addSnapshotListener
                }
                if (snapshot != null && !snapshot.isEmpty) {
                    scope.launch(Dispatchers.IO) { ingestDocs(snapshot.documents) }
                }
            }
        listeners.add(submissionsListener)

        val treasuryListener = clubRef.collection("treasury")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Treasury listener error", error)
                    return@addSnapshotListener
                }
                if (snapshot != null && !snapshot.isEmpty) {
                    scope.launch(Dispatchers.IO) { ingestDocs(snapshot.documents) }
                }
            }
        listeners.add(treasuryListener)
    }

    /**
     * A review decision is never un-made by a stale echo: an incoming
     * still-pending submission cannot regress a locally reviewed row
     * (the member's cloud doc may lag the treasurer's decision until the
     * review mirror updates it). Live-caught in the T020 loop.
     */
    private fun regressesReview(incoming: String, existing: String?): Boolean {
        if (existing == null) return false
        val incomingPending = incoming == "PENDING" || incoming == "OPEN"
        val existingReviewed = existing !in setOf("PENDING", "OPEN")
        return incomingPending && existingReviewed
    }

    /** Parse submission/treasury docs into Room rows, routed by their kind. */
    private suspend fun ingestDocs(documents: List<com.google.firebase.firestore.DocumentSnapshot>) {
        for (doc in documents) {
            try {
                when (doc.getString("kind")) {
                    "attendance" -> {
                        val id = doc.getLong("id") ?: continue
                        if (regressesReview(doc.getString("status") ?: "PENDING",
                                dao.getAttendanceById(id)?.status)) continue
                        dao.insertAttendance(
                            Attendance(
                                id = id,
                                userId = doc.getLong("userId") ?: continue,
                                teamId = doc.getLong("teamId") ?: continue,
                                sessionDate = doc.getLong("sessionDate") ?: System.currentTimeMillis(),
                                sessionType = doc.getString("sessionType") ?: "TRAINING",
                                status = doc.getString("status") ?: "PENDING",
                                reviewNotes = doc.getString("reviewNotes"),
                                notes = doc.getString("notes") ?: "",
                                submittedAt = doc.getLong("submittedAt") ?: System.currentTimeMillis(),
                                reviewedAt = doc.getLong("reviewedAt"),
                                reviewedByUserId = doc.getLong("reviewedByUserId")
                            )
                        )
                    }
                    "payment" -> {
                        val id = doc.getLong("id") ?: continue
                        if (regressesReview(doc.getString("status") ?: "PENDING",
                                dao.getPaymentById(id)?.status)) continue
                        dao.insertPayment(
                            Payment(
                                id = id,
                                userId = doc.getLong("userId") ?: continue,
                                amount = doc.getDouble("amount") ?: continue,
                                paymentDate = doc.getLong("paymentDate") ?: System.currentTimeMillis(),
                                paymentMethod = doc.getString("paymentMethod") ?: "CASH",
                                referenceNote = doc.getString("referenceNote") ?: "",
                                receiptNote = doc.getString("receiptNote"),
                                status = doc.getString("status") ?: "PENDING",
                                submittedAt = doc.getLong("submittedAt") ?: System.currentTimeMillis(),
                                reviewedAt = doc.getLong("reviewedAt"),
                                reviewedByUserId = doc.getLong("reviewedByUserId"),
                                reviewNotes = doc.getString("reviewNotes")
                            )
                        )
                    }
                    "dispute" -> {
                        val id = doc.getLong("id") ?: continue
                        if (regressesReview(doc.getString("status") ?: "OPEN",
                                dao.getDisputeById(id)?.status)) continue
                        dao.insertDispute(
                            Dispute(
                                id = id,
                                userId = doc.getLong("userId") ?: continue,
                                category = doc.getString("category") ?: "GENERAL",
                                referenceType = doc.getString("referenceType") ?: "OTHER",
                                referenceId = doc.getLong("referenceId") ?: 0L,
                                title = doc.getString("title") ?: "",
                                description = doc.getString("description") ?: "",
                                requestedAdjustmentAmount = doc.getDouble("requestedAdjustmentAmount") ?: 0.0,
                                status = doc.getString("status") ?: "OPEN",
                                createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                resolvedAt = doc.getLong("resolvedAt"),
                                resolvedByUserId = doc.getLong("resolvedByUserId"),
                                resolutionNotes = doc.getString("resolutionNotes")
                            )
                        )
                    }
                    // Master data + ledger kinds arrive for completeness; the
                    // local-first Room store already owns those tables and the
                    // demo loop re-seeds them — ingest intentionally skipped.
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing remote doc ${doc.id}", e)
            }
        }
    }

    /**
     * Flatten an entity into doc fields (reflection is safe here: entities
     * are plain vals of primitives/strings) and stamp the partitioning keys
     * the rules require — kind + the writer's clubUserId.
     */
    private fun entityDoc(entity: Any, kind: String, clubUserId: Long): Map<String, Any?> {
        val fields = HashMap<String, Any?>()
        for (f in entity.javaClass.declaredFields) {
            f.isAccessible = true
            fields[f.name] = f.get(entity)
        }
        fields["kind"] = kind
        fields["clubUserId"] = clubUserId
        return fields
    }

    /**
     * Directed push (partitioned sync): who this device is decides what it
     * may write. Admins own the money — budgets, ledger, master data, and
     * every review result — into treasury/. Members push ONLY their own
     * still-pending submissions; the rules independently enforce both the
     * clubUserId mapping and the PENDING/OPEN status, so a stolen member
     * credential cannot forge approvals or history.
     */
    override suspend fun pushAllLocalToCloud() {
        val clubId = activeClubId
        val db = firestore ?: return
        _syncState.value = CloudSyncState.Syncing("Pushing local data to cloud...")

        try {
            val clubRef = db.collection("clubs").document(clubId)
            clubRef.set(
                mapOf("lastSyncedAt" to System.currentTimeMillis(), "clubId" to clubId),
                SetOptions.merge()
            )

            val isAdmin = activeRole == "ADMIN"
            if (isAdmin) {
                // Treasury writes: everything whose originating authority is
                // the treasurer.
                val treasury = clubRef.collection("treasury")
                for (u in dao.getAllUsersOnce()) {
                    if (isDocumentSafe(u)) treasury.document("user-${u.id}").set(entityDoc(u, "user", activeClubUserId)).await()
                }
                for (t in dao.getAllTeamsOnce()) {
                    if (isDocumentSafe(t)) treasury.document("team-${t.id}").set(entityDoc(t, "team", activeClubUserId)).await()
                }
                for (b in dao.getAllBudgetsOnce()) {
                    if (isDocumentSafe(b)) treasury.document("budget-${b.id}").set(entityDoc(b, "budget", activeClubUserId)).await()
                }
                for (l in dao.getAllLedgerEntriesOnce()) {
                    if (isDocumentSafe(l)) treasury.document("ledger-${l.id}").set(entityDoc(l, "ledger", activeClubUserId)).await()
                }
                for (a in dao.getAllAttendancesOnce()) {
                    if (isDocumentSafe(a)) {
                        val docId = "attendance-" + SecurityDefenseHelper.createIdempotentAttendanceKey(
                            userId = a.userId, teamId = a.teamId,
                            sessionDate = a.sessionDate, sessionType = a.sessionType
                        )
                        treasury.document(docId).set(entityDoc(a, "attendance", a.userId)).await()
                        // Mirror the review result onto the member's submission
                        // doc: otherwise every device's submissions listener
                        // keeps re-ingesting the stale PENDING state and
                        // clobbers the local APPROVED row (live-caught in the
                        // T020 loop). Update-ONLY: members hold create-only
                        // rights, so a doc that never came through
                        // submissions (historical/seeded records) is skipped,
                        // never created by the admin.
                        if (a.status != "PENDING") {
                            val sub = clubRef.collection("submissions").document(docId)
                            if (sub.get().await().exists()) {
                                sub.set(entityDoc(a, "attendance", a.userId)).await()
                            }
                        }
                    }
                }
                for (p in dao.getAllPaymentsOnce()) {
                    if (isDocumentSafe(p)) {
                        val docId = "payment-" + SecurityDefenseHelper.createIdempotentPaymentKey(
                            userId = p.userId, amount = p.amount,
                            paymentDate = p.paymentDate, paymentMethod = p.paymentMethod
                        )
                        treasury.document(docId).set(entityDoc(p, "payment", p.userId)).await()
                        if (p.status != "PENDING") {
                            val sub = clubRef.collection("submissions").document(docId)
                            if (sub.get().await().exists()) {
                                sub.set(entityDoc(p, "payment", p.userId)).await()
                            }
                        }
                    }
                }
                for (d in dao.getAllDisputesOnce()) {
                    if (isDocumentSafe(d)) treasury.document("dispute-${d.id}").set(entityDoc(d, "dispute", d.userId)).await()
                }
            } else {
                // Member writes: own, still-pending submissions only.
                val submissions = clubRef.collection("submissions")
                for (a in dao.getAllAttendancesOnce()) {
                    if (!isDocumentSafe(a)) continue
                    if (a.userId != activeClubUserId || a.status != "PENDING") continue
                    val docId = "attendance-" + SecurityDefenseHelper.createIdempotentAttendanceKey(
                        userId = a.userId, teamId = a.teamId,
                        sessionDate = a.sessionDate, sessionType = a.sessionType
                    )
                    submissions.document(docId).set(entityDoc(a, "attendance", a.userId)).await()
                }
                for (p in dao.getAllPaymentsOnce()) {
                    if (!isDocumentSafe(p)) continue
                    if (p.userId != activeClubUserId || p.status != "PENDING") continue
                    val docId = "payment-" + SecurityDefenseHelper.createIdempotentPaymentKey(
                        userId = p.userId, amount = p.amount,
                        paymentDate = p.paymentDate, paymentMethod = p.paymentMethod
                    )
                    submissions.document(docId).set(entityDoc(p, "payment", p.userId)).await()
                }
                for (d in dao.getAllDisputesOnce()) {
                    if (!isDocumentSafe(d)) continue
                    if (d.userId != activeClubUserId || d.status != "OPEN") continue
                    submissions.document("dispute-${d.id}").set(entityDoc(d, "dispute", d.userId)).await()
                }
            }

            _syncState.value = CloudSyncState.Active(clubId, System.currentTimeMillis())
        } catch (e: Exception) {
            Log.e(TAG, "Error pushing to cloud", e)
            _syncState.value = CloudSyncState.Error("Sync push failed: ${e.message}")
        }
    }
}
