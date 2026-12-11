package com.akasend.app.protocol

import com.akasend.app.TestSupport
import com.akasend.app.security.InvitationStore
import com.akasend.app.storage.DirectoryCommitter
import com.akasend.app.storage.StagingSink
import com.akasend.app.transport.SecureChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** End-to-end protocol tests over real TLS, for both the SSLSocket (Wi-Fi) and SSLEngine (Bluetooth) paths. */
@RunWith(Parameterized::class)
class SessionTest(private val engine: Boolean) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "sslEngine={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val tmp = TemporaryFolder()

    private val identity = TestSupport.identity
    private val timeouts = Timeouts(helloMs = 5_000, offerMs = 5_000, approvalMs = 5_000, senderApprovalMs = 10_000, idleMs = 5_000, writeMs = 5_000, keepAliveMs = 500, failureDelayMs = 10)
    private var now = 10_000L
    private val invitations = InvitationStore(clock = { now })

    private lateinit var staging: File
    private lateinit var dest: File
    private val beganFiles = AtomicInteger()

    private fun sink(space: Long = Long.MAX_VALUE / 4): IncomingSink {
        staging = tmp.newFolder("staging"); dest = tmp.newFolder("dest")
        val base = StagingSink(staging, { space }, DirectoryCommitter(dest, "test") { it.toURI().toString() }, false, { "application/octet-stream" }, reserveBytes = 1024)
        return object : IncomingSink by base {
            override fun begin(index: Int, file: OfferedFile): IncomingFile { beganFiles.incrementAndGet(); return base.begin(index, file) }
        }
    }

    class Mem(override val name: String, val bytes: ByteArray, override val size: Long = bytes.size.toLong(), override val mimeType: String = "application/octet-stream") : OutgoingFile {
        override fun open(): InputStream = ByteArrayInputStream(bytes)
    }

    private fun approver(accept: Boolean?, seen: AtomicBoolean = AtomicBoolean()) = Approver { _, _ ->
        seen.set(true)
        if (accept == null) CompletableFuture() else CompletableFuture.completedFuture(accept)
    }

    private fun pair(): Pair<SecureChannel, SecureChannel> = TestSupport.tlsPair(identity, identity.fingerprint, engine)

    private data class Run(val rx: SessionResult, val tx: SessionResult)

    private fun run(
        files: List<OutgoingFile>,
        token: ByteArray = invitations.issue().token,
        accept: Boolean? = true,
        sink: IncomingSink = sink(),
        events: SessionEvents = object : SessionEvents {},
        txEvents: SessionEvents = object : SessionEvents {},
        onStart: (ReceiverSession, SenderSession) -> Unit = { _, _ -> },
    ): Run {
        val (s, c) = pair()
        val rx = ReceiverSession(s, invitations, "Receiver", sink, approver(accept), events, timeouts)
        val tx = SenderSession(c, token, "Sender", files, txEvents, timeouts)
        onStart(rx, tx)
        val rf = TestSupport.async { rx.run() }
        val txr = tx.run()
        return Run(rf.get(20, TimeUnit.SECONDS), txr)
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun stagingEmpty() = staging.listFiles().isNullOrEmpty()

    @Test fun transfersMultipleFilesExactly() {
        val big = ByteArray(5 * 1024 * 1024 + 17).also { Random(1).nextBytes(it) }
        val unknown = ByteArray(300_000).also { Random(2).nextBytes(it) }
        val files = listOf(
            Mem("video.mp4", big),
            Mem("data.unknownext", unknown, size = Limits.UNKNOWN_SIZE),
            Mem("empty.txt", ByteArray(0)),
            Mem("../../app.apk", byteArrayOf(0x50, 0x4B, 3, 4)),
            Mem("video.mp4", byteArrayOf(1, 2, 3)), // duplicate name
        )
        val r = run(files)
        assertEquals(EndState.COMPLETED, r.tx.state)
        assertEquals(EndState.COMPLETED, r.rx.state)
        assertTrue(r.tx.files.all { it.state == FileState.SAVED })
        val saved = dest.listFiles()!!.associateBy { it.name }
        assertEquals(setOf("video.mp4", "data.unknownext", "empty.txt", "app.apk", "video (1).mp4"), saved.keys)
        assertArrayEquals(sha(big), sha(saved.getValue("video.mp4").readBytes()))
        assertArrayEquals(sha(unknown), sha(saved.getValue("data.unknownext").readBytes()))
        assertEquals(0, saved.getValue("empty.txt").length())
        assertEquals(unknown.size.toLong(), r.rx.files[1].bytes)
        assertTrue(stagingEmpty())
    }

    @Test fun declineClosesWithoutPayload() {
        val r = run(listOf(Mem("a.txt", ByteArray(10))), accept = false)
        assertEquals(EndState.DECLINED, r.tx.state)
        assertEquals(EndState.DECLINED, r.rx.state)
        assertEquals(DeclineReason.USER, r.tx.declineReason)
        assertEquals(0, beganFiles.get())
        assertTrue(dest.listFiles()!!.isEmpty())
    }

    @Test fun approvalTimeoutDeclines() {
        val t = timeouts.copy(approvalMs = 300)
        val (s, c) = pair()
        val rx = ReceiverSession(s, invitations, "R", sink(), approver(null), object : SessionEvents {}, t)
        val tx = SenderSession(c, invitations.issue().token, "S", listOf(Mem("a", ByteArray(1))), object : SessionEvents {}, t)
        val f = TestSupport.async { rx.run() }
        val txr = tx.run()
        assertEquals(EndState.DECLINED, txr.state)
        assertEquals(DeclineReason.TIMEOUT, txr.declineReason)
        assertEquals(EndState.DECLINED, f.get().state)
    }

    @Test fun insufficientSpaceDeclinesBeforeAsking() {
        val seen = AtomicBoolean()
        val (s, c) = pair()
        val rx = ReceiverSession(s, invitations, "R", sink(space = 2000), approver(true, seen), object : SessionEvents {}, timeouts)
        val tx = SenderSession(c, invitations.issue().token, "S", listOf(Mem("a", ByteArray(5000))), object : SessionEvents {}, timeouts)
        val f = TestSupport.async { rx.run() }
        val txr = tx.run()
        assertEquals(EndState.DECLINED, txr.state)
        assertEquals(DeclineReason.INSUFFICIENT_SPACE, txr.declineReason)
        assertEquals(EndState.DECLINED, f.get().state)
        assertFalse(seen.get())
    }

    @Test fun invalidInvitationRejected() {
        invitations.issue()
        val r = run(listOf(Mem("a", ByteArray(1))), token = ByteArray(Limits.TOKEN_BYTES) { 1 })
        assertEquals(EndState.REJECTED, r.tx.state)
        assertEquals(FailureKind.INVITATION_INVALID, r.tx.failure)
        assertEquals(0, beganFiles.get())
    }

    @Test fun reusedInvitationRejected() {
        val token = invitations.issue().token
        assertEquals(EndState.COMPLETED, run(listOf(Mem("a", ByteArray(1))), token = token.copyOf()).tx.state)
        invitations.issue() // receiver is ready again with a new code
        tmp.delete(); tmp.create()
        val second = run(listOf(Mem("b", ByteArray(1))), token = token.copyOf())
        assertEquals(EndState.REJECTED, second.tx.state)
        assertEquals(FailureKind.INVITATION_USED, second.tx.failure)
    }

    @Test fun expiredInvitationRejected() {
        val token = invitations.issue().token
        now += InvitationStore.DEFAULT_TTL_MS + 1
        val r = run(listOf(Mem("a", ByteArray(1))), token = token)
        assertEquals(FailureKind.INVITATION_EXPIRED, r.tx.failure)
    }

    @Test fun repeatedFailuresAreRateLimited() {
        val good = invitations.issue().token
        repeat(InvitationStore.DEFAULT_MAX_FAILURES) {
            tmp.delete(); tmp.create()
            run(listOf(Mem("a", ByteArray(1))), token = ByteArray(Limits.TOKEN_BYTES) { 7 })
        }
        tmp.delete(); tmp.create()
        val r = run(listOf(Mem("a", ByteArray(1))), token = good)
        assertEquals(FailureKind.RATE_LIMITED, r.tx.failure)
    }

    /** Talks raw protocol to the receiver to send things an honest sender never would. */
    private fun malicious(accept: Boolean? = true, script: (FrameWriter, FrameReader) -> Unit): SessionResult {
        val token = invitations.issue().token
        val (s, c) = pair()
        val rx = ReceiverSession(s, invitations, "R", sink(), approver(accept), object : SessionEvents {}, timeouts)
        val f = TestSupport.async { rx.run() }
        val w = FrameWriter(c.output); val r = FrameReader(c.input)
        w.write(Message.Hello(1, token, "Mallory"))
        assertTrue(r.read() is Message.HelloOk)
        try { script(w, r) } catch (_: IOException) { }
        val result = f.get(10, TimeUnit.SECONDS)
        c.abort()
        return result
    }

    @Test fun payloadBeforeAcceptanceRejected() {
        val result = malicious(accept = null) { w, _ ->
            w.write(Message.Offer(listOf(OfferedFile("a", 3, ""))))
            w.write(Message.FileStart(0))
            w.write(Message.Data(byteArrayOf(1, 2, 3), 0, 3))
        }
        assertEquals(EndState.FAILED, result.state)
        assertEquals(FailureKind.PROTOCOL, result.failure)
        assertEquals(0, beganFiles.get())
        assertTrue(dest.listFiles()!!.isEmpty())
    }

    @Test fun offerBeforeHelloIsRejected() {
        val (s, c) = pair()
        val rx = ReceiverSession(s, invitations, "R", sink(), approver(true), object : SessionEvents {}, timeouts)
        invitations.issue()
        val f = TestSupport.async { rx.run() }
        FrameWriter(c.output).write(Message.Offer(listOf(OfferedFile("a", 1, ""))))
        assertEquals(FailureKind.PROTOCOL, f.get(10, TimeUnit.SECONDS).failure)
        c.abort()
    }

    @Test fun garbageBytesAreRejected() {
        val (s, c) = pair()
        val rx = ReceiverSession(s, invitations, "R", sink(), approver(true), object : SessionEvents {}, timeouts)
        invitations.issue()
        val f = TestSupport.async { rx.run() }
        c.output.write(byteArrayOf(0x55, 0x7F, 0x7F, 0x7F, 0x7F)); c.output.flush()
        assertEquals(FailureKind.PROTOCOL, f.get(10, TimeUnit.SECONDS).failure)
        c.abort()
    }

    @Test fun corruptedFileIsNotFinalized() {
        val data = ByteArray(100_000).also { Random(3).nextBytes(it) }
        val result = malicious { w, r ->
            w.write(Message.Offer(listOf(OfferedFile("a.bin", data.size.toLong(), ""))))
            assertEquals(Message.Accept, r.read())
            w.write(Message.FileStart(0))
            data.toList().chunked(30_000).forEach { w.write(Message.Data(it.toByteArray(), 0, it.size)) }
            val wrong = sha(data).also { it[0] = (it[0] + 1).toByte() }
            w.write(Message.FileEnd(0, data.size.toLong(), wrong))
            assertEquals(FileStatus.DIGEST_MISMATCH, (r.read() as Message.FileResult).status)
            w.write(Message.Done)
            r.read()
        }
        assertEquals(EndState.PARTIAL, result.state)
        assertEquals(FileState.DIGEST_MISMATCH, result.files[0].state)
        assertTrue(dest.listFiles()!!.isEmpty())
        assertTrue(stagingEmpty())
    }

    @Test fun wrongByteCountIsNotFinalized() {
        val result = malicious { w, r ->
            w.write(Message.Offer(listOf(OfferedFile("a.bin", 10, ""))))
            r.read()
            w.write(Message.FileStart(0))
            w.write(Message.Data(ByteArray(5), 0, 5))
            w.write(Message.FileEnd(0, 5, sha(ByteArray(5))))
            assertEquals(FileStatus.SIZE_MISMATCH, (r.read() as Message.FileResult).status)
            w.write(Message.Done); r.read()
        }
        assertEquals(FileState.SIZE_MISMATCH, result.files[0].state)
        assertTrue(dest.listFiles()!!.isEmpty())
    }

    @Test fun moreDataThanDeclaredAborts() {
        val result = malicious { w, r ->
            w.write(Message.Offer(listOf(OfferedFile("a.bin", 4, ""))))
            r.read()
            w.write(Message.FileStart(0))
            w.write(Message.Data(ByteArray(5), 0, 5))
            r.read()
        }
        assertEquals(FailureKind.PROTOCOL, result.failure)
        assertTrue(dest.listFiles()!!.isEmpty())
        assertTrue(stagingEmpty())
    }

    @Test fun interruptedStreamLeavesNothingBehind() {
        val token = invitations.issue().token
        val (s, c) = pair()
        val rx = ReceiverSession(s, invitations, "R", sink(), approver(true), object : SessionEvents {}, timeouts)
        val f = TestSupport.async { rx.run() }
        val w = FrameWriter(c.output); val r = FrameReader(c.input)
        w.write(Message.Hello(1, token, "S")); r.read()
        w.write(Message.Offer(listOf(OfferedFile("a.bin", 1_000_000, "")))); r.read()
        w.write(Message.FileStart(0))
        w.write(Message.Data(ByteArray(50_000), 0, 50_000))
        Thread.sleep(200)
        c.abort() // connection drops mid-file
        val result = f.get(10, TimeUnit.SECONDS)
        assertEquals(EndState.FAILED, result.state)
        assertEquals(FailureKind.DISCONNECTED, result.failure)
        assertEquals(FileState.NOT_TRANSFERRED, result.files[0].state)
        assertTrue(dest.listFiles()!!.isEmpty())
        assertTrue(stagingEmpty())
    }

    /** A source that produces data slowly so cancellation happens mid-transfer. */
    private class Slow(override val name: String = "slow.bin", override val size: Long = 50_000_000) : OutgoingFile {
        override val mimeType = ""
        override fun open() = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int { Thread.sleep(5); return minOf(len, 4096) }
        }
    }

    @Test fun receiverCancelsMidTransfer() {
        var rxSession: ReceiverSession? = null
        val events = object : SessionEvents {
            override fun onProgress(index: Int, fileBytes: Long, batchBytes: Long) { if (fileBytes > 200_000) rxSession?.cancel() }
        }
        val r = run(listOf(Slow()), events = events, onStart = { rx, _ -> rxSession = rx })
        assertEquals(EndState.CANCELED_BY_ME, r.rx.state)
        assertEquals(EndState.CANCELED_BY_PEER, r.tx.state)
        assertTrue(dest.listFiles()!!.isEmpty())
        assertTrue(stagingEmpty())
    }

    @Test fun senderCancelsMidTransfer() {
        var txSession: SenderSession? = null
        val events = object : SessionEvents {
            override fun onProgress(index: Int, fileBytes: Long, batchBytes: Long) { if (fileBytes > 200_000) txSession?.cancel() }
        }
        val r = run(listOf(Slow()), txEvents = events, onStart = { _, tx -> txSession = tx })
        assertEquals(EndState.CANCELED_BY_ME, r.tx.state)
        assertEquals(EndState.CANCELED_BY_PEER, r.rx.state)
        assertTrue(dest.listFiles()!!.isEmpty())
        assertTrue(stagingEmpty())
    }

    @Test fun sourceLongerThanDeclaredIsDetected() {
        val r = run(listOf(Mem("grow.bin", ByteArray(1000), size = 500)))
        assertEquals(EndState.FAILED, r.tx.state)
        assertEquals(FailureKind.SOURCE_CHANGED, r.tx.failure)
        assertTrue(dest.listFiles()!!.isEmpty())
    }

    @Test fun unreadableSourceIsSkipped() {
        val gone = object : OutgoingFile {
            override val name = "revoked.pdf"; override val size = 10L; override val mimeType = "application/pdf"
            override fun open(): InputStream = throw SecurityException("permission revoked")
        }
        val r = run(listOf(gone, Mem("ok.txt", "hi".toByteArray())))
        assertEquals(EndState.PARTIAL, r.tx.state)
        assertEquals(FileState.SKIPPED, r.tx.files[0].state)
        assertEquals(FileState.SAVED, r.tx.files[1].state)
        assertEquals(listOf("ok.txt"), dest.listFiles()!!.map { it.name })
    }

    @Test fun senderNeverReportsSentBeforeReceiverConfirms() {
        val finished = mutableListOf<FileState>()
        val txEvents = object : SessionEvents {
            override fun onFileFinished(report: FileReport) { finished += report.state }
        }
        val r = run(listOf(Mem("a", ByteArray(10)), Mem("b", ByteArray(10))), txEvents = txEvents)
        assertEquals(listOf(FileState.SAVED, FileState.SAVED), finished)
        assertEquals(EndState.COMPLETED, r.tx.state)
    }
}
