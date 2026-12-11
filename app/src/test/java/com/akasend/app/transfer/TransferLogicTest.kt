package com.akasend.app.transfer

import com.akasend.app.protocol.DeclineReason
import com.akasend.app.protocol.EndState
import com.akasend.app.protocol.FailureKind
import com.akasend.app.protocol.FileReport
import com.akasend.app.protocol.FileState
import com.akasend.app.protocol.SessionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferLogicTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun speedNeedsEnoughDataBeforeEstimating() {
        var now = 0L
        val s = SpeedEstimator(clock = { now })
        s.add(0); now = 500; s.add(10_000_000)
        assertNull("too early", s.bytesPerSecond())
        now = 2_000; s.add(20_000_000)
        assertEquals(10_000_000L, s.bytesPerSecond())
        assertEquals(3L, s.etaSeconds(25_000_000))
        assertNull("unknown total -> no ETA", s.etaSeconds(null))
    }

    @Test fun speedIgnoresTinyTransfers() {
        var now = 0L
        val s = SpeedEstimator(clock = { now })
        s.add(0); now = 3_000; s.add(1000)
        assertNull(s.bytesPerSecond())
    }

    @Test fun outcomesExplainNextSteps() {
        val files = listOf(FileReport(0, "a", 1, 1, FileState.SAVED), FileReport(1, "b", 1, 0, FileState.NOT_TRANSFERRED))
        val partial = Messages.outcome(Role.SEND, Transport.WIFI, SessionResult(EndState.PARTIAL, files))
        assertTrue(partial.retryable)
        val done = Messages.outcome(Role.SEND, Transport.WIFI, SessionResult(EndState.COMPLETED, files.take(1)))
        assertFalse(done.retryable)
        val expired = Messages.outcome(Role.SEND, Transport.BLUETOOTH, SessionResult(EndState.REJECTED, emptyList(), FailureKind.INVITATION_EXPIRED))
        assertTrue(expired.message.contains("new code"))
        val space = Messages.outcome(Role.SEND, Transport.WIFI, SessionResult(EndState.DECLINED, emptyList(), declineReason = DeclineReason.INSUFFICIENT_SPACE))
        assertEquals("Not enough space", space.title)
        val guest = Messages.outcome(Role.SEND, Transport.WIFI, SessionResult(EndState.FAILED, emptyList(), FailureKind.NETWORK), Messages.ConnectFailure.UNREACHABLE)
        assertTrue(guest.message.contains("Guest"))
    }

    @Test fun formatsBytesWith64BitCounts() {
        assertEquals("512 B", Messages.bytes(512))
        assertEquals("1.5 KB", Messages.bytes(1536))
        assertEquals("4.0 GB", Messages.bytes(4L shl 30))
        assertEquals("1.0 TB", Messages.bytes(1L shl 40))
    }

    @Test fun flagsExecutableNames() {
        assertTrue(Messages.isExecutableName("game.APK"))
        assertFalse(Messages.isExecutableName("photo.jpg"))
    }

    @Test fun historyMarksInterruptedTransfersAndClears() {
        val store = HistoryStore(tmp.root)
        store.upsert(HistoryEntry("1", 1, Direction.RECEIVED, "Wi-Fi", HistoryStatus.IN_PROGRESS, files = listOf(
            HistoryFile("a", 10, 10, "SAVED"), HistoryFile("b", 10, 3, "IN_PROGRESS"))))
        val reopened = HistoryStore(tmp.root) // simulates a new process
        reopened.markInterrupted()
        val e = reopened.entries.value.single()
        assertEquals(HistoryStatus.INTERRUPTED, e.status)
        assertEquals(listOf("SAVED", "NOT_TRANSFERRED"), e.files.map { it.state })
        reopened.clear()
        assertTrue(HistoryStore(tmp.root).entries.value.isEmpty())
    }

    @Test fun historyNeverContainsSecrets() {
        val store = HistoryStore(tmp.root)
        store.upsert(HistoryEntry("1", 1, Direction.SENT, "Wi-Fi", HistoryStatus.COMPLETED, "Pixel", files = listOf(HistoryFile("a.txt", 1, 1, "SAVED"))))
        val raw = tmp.root.resolve("history.json").readText()
        assertFalse(raw.contains("akasend1;"))
        assertFalse(raw.contains("token"))
    }
}
