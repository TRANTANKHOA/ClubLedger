package com.plutusoft.clubledger.data.remote

import kotlinx.coroutines.flow.StateFlow

/**
 * Backend-neutral contract for the cloud sync relay.
 *
 * The ViewModel depends only on this interface; swapping Firebase for
 * Supabase, AWS AppSync, or a self-hosted backend means writing one new
 * implementation of this contract — no changes above the data layer.
 */
interface CloudSyncAdapter {
    val syncState: StateFlow<CloudSyncState>

    /** True when the backend SDK is initialized and usable on this device. */
    fun isBackendConfigured(): Boolean

    /**
     * Starts listening for remote changes and pushes the local snapshot.
     *
     * [joinCode] registers this Firebase user in clubs/{clubId}/members:
     * blank on a brand-new channel means "I am the founder, generate one";
     * blank on an EXISTING channel is an error (ask the treasurer for the
     * code). Cloud rules reject every tree operation without membership.
     */
    fun enableCloudSync(clubId: String, joinCode: String, clubUserId: Long, role: String)

    /** The persisted access code for a channel, if this device registered one. */
    fun joinCodeFor(clubId: String): String?

    /**
     * Resumes cloud sync on process start if this device previously enabled
     * it: re-joins the last active channel with its persisted join code
     * (idempotent; the registry doc's recorded identity wins). One attempt
     * per process — returns true when a rejoin was actually initiated.
     * [disableCloudSync] opts out persistently by clearing the channel.
     */
    fun autoReconnectIfJoined(clubUserId: Long, role: String): Boolean

    /** Detaches all remote listeners. */
    fun disableCloudSync()

    /**
     * Directed push to the currently active club (partitioned sync): admins
     * write treasury/ (money + master data + review results); members write
     * only their own still-pending records into submissions/.
     */
    suspend fun pushAllLocalToCloud()
}
