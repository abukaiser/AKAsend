package com.akasend.app.protocol

import com.akasend.app.transport.SecureChannel
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Sender side of one AKAsend connection. The TLS handshake (with fingerprint pinning) has already
 * completed when this runs, so every byte below goes only to the verified receiver.
 *
 * A file counts as sent only after the receiver reports SAVED, i.e. it verified the exact byte
 * count and SHA-256 digest and finalized the file at its destination.
 */
class SenderSession(
    private val channel: SecureChannel,
    private val token: ByteArray,
    private val senderName: String,
    private val outgoing: List<OutgoingFile>,
    private val events: SessionEvents,
    private val timeouts: Timeouts = Timeouts(),
) {
    init {
        require(outgoing.size in 1..Limits.MAX_FILES) { "1..${Limits.MAX_FILES} files" }
        require(token.size == Limits.TOKEN_BYTES)
    }

    private val io = SessionIo(channel, timeouts, "akasend-tx")
    private var files: List<FileReport> = outgoing.mapIndexed { i, f -> FileReport(i, f.name, f.size) }
    private var peerName: String? = null
    @Volatile private var peerCanceled = false

    fun cancel() = io.cancelLocally()

    fun run(): SessionResult {
        io.start()
        var graceful = false
        try {
            val r = protocol()
            graceful = r.state != EndState.FAILED
            return r
        } catch (e: Throwable) {
            return failure(e)
        } finally {
            io.shutdown(graceful)
        }
    }

    private class SourceChanged : IOException("Source file changed while sending")
    private class PeerCanceled : IOException("Canceled by receiver")
    private class Rejected(val kind: FailureKind) : IOException("Rejected")

    private fun marked() = files.map {
        if (it.state == FileState.PENDING || it.state == FileState.IN_PROGRESS) it.copy(state = FileState.NOT_TRANSFERRED) else it
    }

    private fun failure(e: Throwable): SessionResult {
        if (io.canceledLocally.get()) return SessionResult(EndState.CANCELED_BY_ME, marked(), peerName = peerName)
        if (e is PeerCanceled || peerCanceled) return SessionResult(EndState.CANCELED_BY_PEER, marked(), peerName = peerName)
        if (e is IOException && e !is ProtocolException && e !is Rejected && e !is SourceChanged) {
            io.peerSentCancel()?.let { c ->
                return if (c.reason == CancelReason.STORAGE_FULL) {
                    SessionResult(EndState.FAILED, marked(), FailureKind.STORAGE_FULL, peerName = peerName)
                } else {
                    SessionResult(EndState.CANCELED_BY_PEER, marked(), peerName = peerName)
                }
            }
        }
        val kind = when (e) {
            is Rejected -> return SessionResult(EndState.REJECTED, marked(), e.kind, peerName = peerName)
            is SourceChanged -> FailureKind.SOURCE_CHANGED
            is StorageFullException -> FailureKind.STORAGE_FULL
            is ProtocolException -> FailureKind.PROTOCOL
            is SessionTimeoutException -> FailureKind.TIMEOUT
            is IOException -> if (io.writeTimedOut) FailureKind.TIMEOUT else FailureKind.DISCONNECTED
            else -> FailureKind.INTERNAL
        }
        if (kind == FailureKind.SOURCE_CHANGED) io.sendQuietly(Message.Cancel(CancelReason.SOURCE_CHANGED))
        return SessionResult(EndState.FAILED, marked(), kind, peerName = peerName)
    }

    private fun violation(): Nothing = throw ProtocolException("Unexpected message")

    /** Handles messages that can arrive at any point after HELLO_OK. */
    private fun common(m: Message): Nothing = when (m) {
        is Message.Cancel -> {
            peerCanceled = true
            if (m.reason == CancelReason.STORAGE_FULL) throw StorageFullException() else throw PeerCanceled()
        }
        is Message.Error -> throw ProtocolException("Receiver reported an error")
        else -> violation()
    }

    private fun protocol(): SessionResult {
        io.send(Message.Hello(Limits.PROTOCOL_VERSION, token, senderName))
        when (val m = io.next(timeouts.helloMs)) {
            is Message.HelloOk -> {
                if (m.version != Limits.PROTOCOL_VERSION) throw Rejected(FailureKind.UNSUPPORTED_VERSION)
                peerName = m.receiverName.ifBlank { "Receiver" }
            }
            is Message.Error -> throw Rejected(
                when (m.code) {
                    ErrorCode.INVITATION_EXPIRED -> FailureKind.INVITATION_EXPIRED
                    ErrorCode.INVITATION_USED -> FailureKind.INVITATION_USED
                    ErrorCode.RATE_LIMITED -> FailureKind.RATE_LIMITED
                    ErrorCode.UNSUPPORTED_VERSION -> FailureKind.UNSUPPORTED_VERSION
                    ErrorCode.INVITATION_INVALID -> FailureKind.INVITATION_INVALID
                    else -> FailureKind.PROTOCOL
                },
            )
            else -> violation()
        }
        events.onPeerAuthenticated(peerName!!)

        io.send(Message.Offer(outgoing.map { OfferedFile(it.name, it.size, it.mimeType) }))
        events.onWaitingForApproval()
        when (val m = io.next(timeouts.senderApprovalMs)) {
            Message.Accept -> events.onAccepted()
            is Message.Decline -> {
                val kind = if (m.reason == DeclineReason.INSUFFICIENT_SPACE) FailureKind.STORAGE_FULL else null
                return SessionResult(EndState.DECLINED, marked(), kind, m.reason, peerName)
            }
            else -> common(m)
        }

        var batch = 0L
        for ((i, f) in outgoing.withIndex()) {
            val input: InputStream? = try { f.open() } catch (e: IOException) { null } catch (e: SecurityException) { null }
            if (input == null) {
                io.send(Message.FileSkip(i))
                awaitResult(i)
                update(i) { it.copy(state = FileState.SKIPPED) }
                events.onFileFinished(files[i])
                continue
            }
            input.use { batch = sendFile(i, f, it, batch) }
        }
        io.send(Message.Done)
        when (val m = io.next(timeouts.idleMs)) {
            Message.DoneOk -> Unit
            else -> common(m)
        }
        val ok = files.all { it.state == FileState.SAVED }
        return SessionResult(if (ok) EndState.COMPLETED else EndState.PARTIAL, files, peerName = peerName)
    }

    private fun sendFile(i: Int, f: OutgoingFile, input: InputStream, batchStart: Long): Long {
        update(i) { it.copy(state = FileState.IN_PROGRESS) }
        events.onFileStarted(i)
        io.send(Message.FileStart(i))
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(Limits.SEND_CHUNK)
        var count = 0L
        var lastReport = 0L
        val limit = if (f.size >= 0) f.size else Limits.MAX_FILE_SIZE
        while (true) {
            // Never read more than we promised; an extra byte means the source changed.
            val want = minOf(buf.size.toLong(), limit - count + 1).toInt()
            val n = try { input.read(buf, 0, want) } catch (e: IOException) { throw SourceChanged() }
            if (n < 0) break
            if (n == 0) continue
            if (count + n > limit) throw SourceChanged()
            digest.update(buf, 0, n)
            io.send(Message.Data(buf, 0, n))
            count += n
            io.poll()?.let { common(it) } // receiver may cancel at any time
            if (count - lastReport >= 256 * 1024) {
                lastReport = count
                update(i) { it.copy(bytes = count) }
                events.onProgress(i, count, batchStart + count)
            }
        }
        update(i) { it.copy(bytes = count) }
        events.onProgress(i, count, batchStart + count)
        io.send(Message.FileEnd(i, count, digest.digest()))
        events.onSaving(i)
        val result = awaitResult(i)
        val state = when (result.status) {
            FileStatus.SAVED -> FileState.SAVED
            FileStatus.DIGEST_MISMATCH -> FileState.DIGEST_MISMATCH
            FileStatus.SIZE_MISMATCH -> FileState.SIZE_MISMATCH
            FileStatus.STORAGE_FULL -> FileState.STORAGE_FULL
            FileStatus.SKIPPED_BY_SENDER -> FileState.SKIPPED
            FileStatus.SAVE_FAILED -> FileState.SAVE_FAILED
        }
        update(i) { it.copy(state = state) }
        events.onFileFinished(files[i])
        return batchStart + count
    }

    private fun awaitResult(i: Int): Message.FileResult {
        val m = io.next(timeouts.idleMs)
        if (m is Message.FileResult) {
            if (m.index != i) violation()
            return m
        }
        common(m)
    }

    private fun update(index: Int, f: (FileReport) -> FileReport) {
        files = files.toMutableList().also { it[index] = f(it[index]) }
    }
}
