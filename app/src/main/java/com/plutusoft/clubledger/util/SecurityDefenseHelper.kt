package com.plutusoft.clubledger.util

import android.content.Context
import android.util.Log
import com.plutusoft.clubledger.R
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Security & Defense utilities for ClubLedger:
 * - Layer 1: Sliding-Window Rate Limiter for invite code lookups & API spam prevention
 * - Layer 2: Deterministic Idempotency Key generator for payments, ledger entries, and attendances
 * - Layer 3: Input sanitization for team invite codes
 * - Layer 4: Device Attestation (Firebase App Check with the reCAPTCHA provider)
 */
object SecurityDefenseHelper {

    private const val TAG = "SecurityDefense"

    // Sliding window lookup tracker (Key: actionKey, Value: list of epoch millis)
    private val actionTimestamps = ConcurrentHashMap<String, MutableList<Long>>()
    const val DEFAULT_MAX_REQUESTS_PER_WINDOW = 10
    const val DEFAULT_WINDOW_MS = 60_000L // 1 minute

    /**
     * Checks if an action is permitted under a sliding-window rate limit.
     * Prevents brute-force attacks against team invite codes and repeated rapid submissions.
     */
    @Synchronized
    fun checkRateLimit(
        actionKey: String = "join_team_code",
        maxRequests: Int = DEFAULT_MAX_REQUESTS_PER_WINDOW,
        windowMs: Long = DEFAULT_WINDOW_MS
    ): RateLimitResult {
        val now = System.currentTimeMillis()
        val timestamps = actionTimestamps.getOrPut(actionKey) { mutableListOf() }

        // Evict timestamps older than the sliding window
        timestamps.removeAll { now - it > windowMs }

        return if (timestamps.size < maxRequests) {
            timestamps.add(now)
            RateLimitResult.Allowed(remainingAttempts = maxRequests - timestamps.size)
        } else {
            val oldestTimestamp = timestamps.firstOrNull() ?: now
            val waitSeconds = (((oldestTimestamp + windowMs) - now) / 1000).coerceAtLeast(1)
            RateLimitResult.Throttled(retryAfterSeconds = waitSeconds)
        }
    }

    /**
     * Resets rate limiter tracking (primarily for testing or session resets).
     */
    fun resetRateLimits() {
        actionTimestamps.clear()
    }

    /**
     * Creates a deterministic, collision-free compound idempotency key for financial payments.
     * Format: `pay_${userId}_${amount}_${paymentDate}_${method}`
     * Guarantees that duplicate network submissions or rapid double-taps do not duplicate ledger records.
     */
    fun createIdempotentPaymentKey(
        userId: Long,
        amount: Double,
        paymentDate: Long,
        paymentMethod: String
    ): String {
        val cleanMethod = paymentMethod.trim().uppercase()
        return "pay_${userId}_${amount}_${paymentDate}_$cleanMethod"
    }

    /**
     * Creates a deterministic compound idempotency key for session attendance submissions.
     * Format: `att_${userId}_${teamId}_${sessionDate}_${sessionType}`
     */
    fun createIdempotentAttendanceKey(
        userId: Long,
        teamId: Long,
        sessionDate: Long,
        sessionType: String
    ): String {
        val cleanType = sessionType.trim().uppercase()
        return "att_${userId}_${teamId}_${sessionDate}_$cleanType"
    }

    /**
     * Sanitizes team invite codes: removes whitespace, strips invalid characters, and forces uppercase.
     */
    fun sanitizeInviteCode(rawCode: String): String {
        return rawCode.trim().uppercase().replace(Regex("[^A-Z0-9_-]"), "")
    }

    /**
     * Sanitizes general user text (names, messages, dispute titles, descriptions)
     * Strips control characters, dangerous script tags, and bounds length to prevent bot payload bloat.
     */
    fun sanitizeInputText(rawText: String, maxLength: Int = 1000): String {
        return rawText.trim()
            .replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]"), "") // Strip non-printable ASCII control chars
            .replace(Regex("<[^>]*>"), "") // Strip HTML/script tags
            .take(maxLength)
    }

    /**
     * Validates that an incoming payload string does not exceed safe maximum bytes,
     * protecting against cloud storage bloat and Denial-of-Wallet payload floods.
     */
    fun isPayloadSizeSafe(payload: String, maxBytes: Int = 64 * 1024): Boolean {
        return payload.toByteArray(Charsets.UTF_8).size <= maxBytes
    }

    /**
     * Installs the Firebase App Check provider (reCAPTCHA — the artifact declared
     * in the build) so Firestore requests carry an attestation token that
     * App-Check-enabled security rules can require. Installs only when a
     * reCAPTCHA site key is configured in the
     * [R.string.firebase_appcheck_recaptcha_site_key] resource; otherwise the
     * app keeps running without attestation.
     */
    fun initDeviceAttestation(context: Context) {
        try {
            if (FirebaseApp.getApps(context).isNotEmpty()) {
                val siteKey = context.getString(R.string.firebase_appcheck_recaptcha_site_key)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance()
                        .installAppCheckProviderFactory(RecaptchaAppCheckProviderFactory.getInstance(siteKey))
                    Log.d(TAG, "Firebase App Check installed with the reCAPTCHA provider.")
                } else {
                    Log.d(TAG, "App Check reCAPTCHA site key not configured; skipping install.")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Device attestation initialization skipped: ${e.message}")
        }
    }
}

sealed class RateLimitResult {
    data class Allowed(val remainingAttempts: Int) : RateLimitResult()
    data class Throttled(val retryAfterSeconds: Long) : RateLimitResult()
}
