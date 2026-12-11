package com.akasend.app.protocol

import com.akasend.app.security.InvitationCheck
import com.akasend.app.security.InvitationStore
import com.akasend.app.transport.SecureChannel
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Receiver side of one AKAsend connection. Runs on a background thread ([run] blocks).
 *
 * Order of operations (nothing later can happen before everything earlier succeeded):
 * 1. TLS handshake (done by the transport, the receiver presents its pinned certificate).
 * 2. HELLO: protocol version + invitation token, validated and atomically consumed.
 * 3. OFFER: names, count and known sizes, validated against [Limits] and free space.
 * 4. The user accepts or declines. Any frame other than CANCEL/KEEPALIVE in this phase is a violation.
 * 5. For each file: stream into private staging while hashing, verify exact byte count and SHA-256,
 *    then commit to the destination and report the result over the authenticated channel.
 */
class ReceiverSession(
    private val channel: SecureChannel,
    private val invitations: InvitationStore,
    private val receiverName: String,
    private val sink: IncomingSink,
    private val approver: Approver,
    private val events: SessionEvents,
    private val timeouts: Timeouts = Timeouts(),
) {
    private val io = SessionIo(channel, timeouts, "akasend-rx")
    private var files: List<FileReport> = emptyList()
    private var peerName: String? = null
    private var current: IncomingFile? = null
    @Volatile private var pendingApproval: Future<Boolean>? = null

    fun cancel() {
        pendingApproval?.cancel(true)
        io.cancelLocally()
    }

    fun run(): SessionResult {
        io.start()
        var graceful = false
        try {
            val result = protocol()
            graceful = result.state == EndState.COMPLETED || result.state == EndState.PARTIAL || result.state == EndState.DECLINED
            return result
        } catch (e: Throwable) {
            return failureResult(e)
        } finally {
            current?.discard()
            current = null
            io.shutdown(graceful)
        }
    }

    private fun failureResult(e: Throwable): SessionResult {
        val marked = files.map { if (it.state == FileState.PENDING || it.state == FileState.IN_PROGRESS) it.copy(state = FileState.NOT_TRANSFERRED) else it }
        if (io.canceledLocally.get()) return SessionResult(EndState.CANCELED_BY_ME, marked, peerName = peerName)
        if (e is PeerCanceled) return SessionResult(EndState.CANCELED_BY_PEER, marked, peerName = peerName)
        if (e is PeerClosedException && io.peerSentCancel() != null) {
            return SessionResult(EndState.CANCELED_BY_PEER, marked, peerName = peerName)
        }
        val kind = when (e) {
            is StorageFullException -> FailureKind.STORAGE_FULL
            is ProtocolException -> FailureKind.PROTOCOL
            is SessionTimeoutException -> FailureKind.TIMEOUT
            is IOException -> if (io.writeTimedOut) FailureKind.TIMEOUT else FailureKind.DISCONNECTED
            else -> FailureKind.INTERNAL
        }
        if (kind == FailureKind.STORAGE_FULL) {
            io.sendQuietly(Message.Cancel(CancelReason.STORAGE_FULL))
            files = marked.map { if (it.state == FileState.NOT_TRANSFERRED && it.bytes > 0) it.copy(state = FileState.STORAGE_FULL) else it }
            return SessionResult(EndState.FAILED, files, kind, peerName = peerName)
        }
        if (kind == FailureKind.PROTOCOL) io.sendQuietly(Message.Error(ErrorCode.PROTOCOL))
        return SessionResult(EndState.FAILED, marked, kind, peerName = peerName)
    }

    private fun violation(): Nothing = throw ProtocolException("Unexpected message")

    private fun protocol(): SessionResult {
        // --- 1. HELLO + invitation --------------------------------------------------------------
        val hello = io.next(timeouts.helloMs) as? Message.Hello ?: violation()
        if (hello.version != Limits.PROTOCOL_VERSION) {
            io.send(Message.Error(ErrorCode.UNSUPPORTED_VERSION))
            return SessionResult(EndState.REJECTED, emptyList(), FailureKind.UNSUPPORTED_VERSION)
        }
        val check = invitations.consume(hello.token)
        hello.token.fill(0)
        if (check != InvitationCheck.VALID) {
            Thread.sleep(timeouts.failureDelayMs)
            val (code, kind) = when (check) {
                InvitationCheck.EXPIRED -> ErrorCode.INVITATION_EXPIRED to FailureKind.INVITATION_EXPIRED
                InvitationCheck.USED -> ErrorCode.INVITATION_USED to FailureKind.INVITATION_USED
                InvitationCheck.LOCKED -> ErrorCode.RATE_LIMITED to FailureKind.RATE_LIMITED
                else -> ErrorCode.INVITATION_INVALID to FailureKind.INVITATION_INVALID
            }
            io.send(Message.Error(code))
            return SessionResult(EndState.REJECTED, emptyList(), kind)
        }
        peerName = hello.senderName.ifBlank { "Unknown device" }
        io.send(Message.HelloOk(Limits.PROTOCOL_VERSION, receiverName))
        events.onPeerAuthenticated(peerName!!)

        // --- 2. OFFER ---------------------------------------------------------------------------
        val offer = when (val m = io.next(timeouts.offerMs)) {
            is Message.Offer -> m
            is Message.Cancel -> return SessionResult(EndState.CANCELED_BY_PEER, emptyList(), peerName = peerName)
            else -> violation()
        }
        files = offer.files.mapIndexed { i, f -> FileReport(i, f.name, f.size) }
        if (!sink.hasSpaceFor(offer.files)) {
            io.send(Message.Decline(DeclineReason.INSUFFICIENT_SPACE))
            return SessionResult(EndState.DECLINED, notTransferred(), FailureKind.STORAGE_FULL, DeclineReason.INSUFFICIENT_SPACE, peerName)
        }
        events.onOffer(offer.files)

        // --- 3. Approval (no payload may arrive before ACCEPT) ----------------------------------
        val decision = awaitDecision(offer.files)
        if (decision == Decision.WITHDRAWN) return SessionResult(EndState.CANCELED_BY_PEER, notTransferred(), peerName = peerName)
        if (decision != Decision.ACCEPT) {
            val reason = if (decision == Decision.TIMEOUT) DeclineReason.TIMEOUT else DeclineReason.USER
            io.send(Message.Decline(reason))
            return SessionResult(EndState.DECLINED, notTransferred(), declineReason = reason, peerName = peerName)
        }
        io.send(Message.Accept)
        events.onAccepted()

        // --- 4. Files ---------------------------------------------------------------------------
        var batchBytes = 0L
        var index = 0
        while (index < offer.files.size) {
            when (val m = io.next(timeouts.idleMs)) {
                is Message.FileStart -> {
                    if (m.index != index) violation()
                    batchBytes = receiveFile(index, offer.files[index], batchBytes)
                }
                is Message.FileSkip -> {
                    if (m.index != index) violation()
                    update(index) { it.copy(state = FileState.SKIPPED) }
                    events.onFileFinished(files[index])
                    io.send(Message.FileResult(index, FileStatus.SKIPPED_BY_SENDER, ""))
                }
                is Message.Cancel -> return SessionResult(EndState.CANCELED_BY_PEER, notTransferred(), peerName = peerName)
                else -> violation()
            }
            index++
        }
        when (val m = io.next(timeouts.idleMs)) {
            Message.Done -> io.send(Message.DoneOk)
            is Message.Cancel -> return SessionResult(EndState.CANCELED_BY_PEER, notTransferred(), peerName = peerName)
            else -> violation()
        }
        val allSaved = files.all { it.state == FileState.SAVED }
        return SessionResult(if (allSaved) EndState.COMPLETED else EndState.PARTIAL, files, peerName = peerName)
    }

    private enum class Decision { ACCEPT, DECLINE, TIMEOUT, WITHDRAWN }

    private fun awaitDecision(offered: List<OfferedFile>): Decision {
        val future = approver.request(offered, peerName ?: "")
        pendingApproval = future
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeouts.approvalMs)
        try {
            while (true) {
                // A payload or any non-control frame before ACCEPT is rejected immediately.
                when (val m = io.poll()) {
                    null, Message.KeepAlive -> Unit
                    is Message.Cancel -> { future.cancel(true); events.onOfferWithdrawn(); return Decision.WITHDRAWN }
                    else -> { future.cancel(true); events.onOfferWithdrawn(); violation() }
                }
                if (System.nanoTime() > deadline) { future.cancel(true); events.onOfferWithdrawn(); return Decision.TIMEOUT }
                try {
                    return if (future.get(150, TimeUnit.MILLISECONDS) == true) Decision.ACCEPT else Decision.DECLINE
                } catch (_: TimeoutException) {
                } catch (_: java.util.concurrent.CancellationException) {
                    return Decision.DECLINE
                } catch (_: ExecutionException) {
                    return Decision.DECLINE
                }
            }
        } finally {
            pendingApproval = null
        }
    }

    private fun receiveFile(index: Int, offered: OfferedFile, batchStart: Long): Long {
        update(index) { it.copy(state = FileState.IN_PROGRESS) }
        events.onFileStarted(index)
        val incoming = sink.begin(index, offered)
        current = incoming
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        val limit = if (offered.sizeKnown) offered.size else Limits.MAX_FILE_SIZE
        var lastReport = 0L
        val end: Message.FileEnd
        while (true) {
            when (val m = io.next(timeouts.idleMs)) {
                is Message.Data -> {
                    count += m.length
                    if (count > limit) throw ProtocolException("More data than declared")
                    incoming.write(m.buffer, m.offset, m.length)
                    digest.update(m.buffer, m.offset, m.length)
                    if (count - lastReport >= 256 * 1024 || count == limit) {
                        lastReport = count
                        update(index) { it.copy(bytes = count) }
                        events.onProgress(index, count, batchStart + count)
                    }
                }
                is Message.FileEnd -> { if (m.index != index) violation(); end = m; break }
                is Message.Cancel -> throw PeerCanceled()
                else -> violation()
            }
        }
        update(index) { it.copy(bytes = count) }
        events.onProgress(index, count, batchStart + count)

        val actual = digest.digest()
        val status: FileStatus
        var saved: SavedLocation? = null
        if (end.byteCount != count || (offered.sizeKnown && count != offered.size)) {
            status = FileStatus.SIZE_MISMATCH
        } else if (!MessageDigest.isEqual(actual, end.sha256)) {
            status = FileStatus.DIGEST_MISMATCH
        } else {
            events.onSaving(index)
            status = try {
                saved = withKeepAlive { incoming.commit() }
                FileStatus.SAVED
            } catch (e: StorageFullException) {
                FileStatus.STORAGE_FULL
            } catch (e: IOException) {
                FileStatus.SAVE_FAILED
            }
        }
        if (status != FileStatus.SAVED) incoming.discard()
        current = null
        val state = when (status) {
            FileStatus.SAVED -> FileState.SAVED
            FileStatus.DIGEST_MISMATCH -> FileState.DIGEST_MISMATCH
            FileStatus.SIZE_MISMATCH -> FileState.SIZE_MISMATCH
            FileStatus.STORAGE_FULL -> FileState.STORAGE_FULL
            else -> FileState.SAVE_FAILED
        }
        update(index) { it.copy(state = state, saved = saved) }
        events.onFileFinished(files[index])
        io.send(Message.FileResult(index, status, saved?.displayName ?: ""))
        return batchStart + count
    }

    private class PeerCanceled : IOException("Canceled by sender")

    /** Keeps the sender's idle timer alive while a large file is being exported. */
    private fun <T> withKeepAlive(block: () -> T): T {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val t = Thread({
            try {
                while (!done.get()) { Thread.sleep(timeouts.keepAliveMs); if (!done.get()) io.send(Message.KeepAlive) }
            } catch (_: Exception) {
            }
        }, "akasend-keepalive").apply { isDaemon = true; start() }
        try {
            return block()
        } finally {
            done.set(true)
            t.interrupt()
        }
    }

    private fun update(index: Int, f: (FileReport) -> FileReport) {
        files = files.toMutableList().also { it[index] = f(it[index]) }
    }

    private fun notTransferred() = files.map {
        if (it.state == FileState.PENDING || it.state == FileState.IN_PROGRESS) it.copy(state = FileState.NOT_TRANSFERRED) else it
    }
}
