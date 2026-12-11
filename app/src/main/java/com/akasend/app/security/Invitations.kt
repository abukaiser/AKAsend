package com.akasend.app.security

import com.akasend.app.protocol.Limits
import java.security.MessageDigest
import java.security.SecureRandom

/** A one-time invitation for a single receive session. The token is a secret; never log it. */
class Invitation(val token: ByteArray, val expiresAtMillis: Long) {
    override fun toString() = "Invitation(token=<redacted>, expiresAt=$expiresAtMillis)"
}

enum class InvitationCheck { VALID, INVALID, EXPIRED, USED, LOCKED }

/**
 * Issues and atomically consumes invitation tokens.
 *
 * - Tokens are 192 bits from [SecureRandom] (requirement: >= 128 bits).
 * - Each token is valid once and only until it expires.
 * - After [maxFailures] failed presentations the store locks; receive mode must be reopened.
 */
class InvitationStore(
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    val ttlMillis: Long = DEFAULT_TTL_MS,
    private val maxFailures: Int = DEFAULT_MAX_FAILURES,
) {
    private var current: Invitation? = null
    private val usedDigests = ArrayDeque<ByteArray>()
    private var failures = 0

    @get:Synchronized
    val isLocked: Boolean get() = failures >= maxFailures

    @get:Synchronized
    val failedAttempts: Int get() = failures

    @Synchronized
    fun issue(): Invitation {
        check(!isLocked) { "Invitation store locked" }
        val token = ByteArray(Limits.TOKEN_BYTES).also(random::nextBytes)
        return Invitation(token, clock() + ttlMillis).also { current = it }
    }

    @Synchronized
    fun current(): Invitation? = current

    /** Revokes the current invitation without consuming it (receive mode closed or QR refreshed). */
    @Synchronized
    fun revoke() { current = null }

    /** Validates [presented] and, if valid, consumes it so it can never be used again. */
    @Synchronized
    fun consume(presented: ByteArray): InvitationCheck {
        if (isLocked) return InvitationCheck.LOCKED
        val digest = sha256(presented)
        val inv = current
        val result = when {
            usedDigests.any { MessageDigest.isEqual(it, digest) } -> InvitationCheck.USED
            inv == null -> InvitationCheck.INVALID
            presented.size != inv.token.size || !MessageDigest.isEqual(inv.token, presented) -> InvitationCheck.INVALID
            clock() >= inv.expiresAtMillis -> InvitationCheck.EXPIRED
            else -> InvitationCheck.VALID
        }
        if (result == InvitationCheck.VALID) {
            current = null
            usedDigests.addLast(digest)
            if (usedDigests.size > 32) usedDigests.removeFirst()
        } else {
            failures++
            if (result == InvitationCheck.EXPIRED) current = null
        }
        return result
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    companion object {
        const val DEFAULT_TTL_MS = 3 * 60 * 1000L
        const val DEFAULT_MAX_FAILURES = 5
    }
}
