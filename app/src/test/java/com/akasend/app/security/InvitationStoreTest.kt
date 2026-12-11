package com.akasend.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class InvitationStoreTest {
    private var now = 1_000_000L
    private val store = InvitationStore(clock = { now })

    @Test fun tokenHasAtLeast128Bits() {
        val a = store.issue()
        assertTrue(a.token.size * 8 >= 128)
        val b = store.issue()
        assertFalse(a.token.contentEquals(b.token))
    }

    @Test fun validTokenIsConsumedOnce() {
        val inv = store.issue()
        assertEquals(InvitationCheck.VALID, store.consume(inv.token.copyOf()))
        assertEquals(InvitationCheck.USED, store.consume(inv.token.copyOf()))
    }

    @Test fun wrongTokenRejected() {
        store.issue()
        assertEquals(InvitationCheck.INVALID, store.consume(ByteArray(24)))
    }

    @Test fun replacedTokenRejected() {
        val old = store.issue()
        store.issue()
        assertEquals(InvitationCheck.INVALID, store.consume(old.token))
    }

    @Test fun expiredTokenRejected() {
        val inv = store.issue()
        now += InvitationStore.DEFAULT_TTL_MS
        assertEquals(InvitationCheck.EXPIRED, store.consume(inv.token))
        // and cannot be used afterwards even if the clock went backwards
        now -= InvitationStore.DEFAULT_TTL_MS
        assertNotEquals(InvitationCheck.VALID, store.consume(inv.token))
    }

    @Test fun revokedTokenRejected() {
        val inv = store.issue()
        store.revoke()
        assertEquals(InvitationCheck.INVALID, store.consume(inv.token))
    }

    @Test fun locksAfterRepeatedFailures() {
        val inv = store.issue()
        repeat(InvitationStore.DEFAULT_MAX_FAILURES) { store.consume(ByteArray(24) { 9 }) }
        assertTrue(store.isLocked)
        assertEquals(InvitationCheck.LOCKED, store.consume(inv.token))
    }

    @Test fun concurrentConsumeSucceedsExactlyOnce() {
        val inv = store.issue()
        val ok = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        repeat(32) { pool.execute { if (store.consume(inv.token.copyOf()) == InvitationCheck.VALID) ok.incrementAndGet() } }
        pool.shutdown(); pool.awaitTermination(5, TimeUnit.SECONDS)
        assertEquals(1, ok.get())
    }
}
