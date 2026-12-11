package com.akasend.app.protocol

import java.io.IOException
import java.io.InputStream

/** How a transfer ended, from the local phone's point of view. */
enum class EndState { COMPLETED, PARTIAL, DECLINED, CANCELED_BY_ME, CANCELED_BY_PEER, FAILED, REJECTED }

/** Why a transfer failed or was rejected. Contains no secrets. */
enum class FailureKind {
    TIMEOUT, DISCONNECTED, PROTOCOL, STORAGE_FULL, SOURCE_CHANGED, SOURCE_UNREADABLE,
    INVITATION_INVALID, INVITATION_EXPIRED, INVITATION_USED, RATE_LIMITED, UNSUPPORTED_VERSION,
    PEER_NOT_VERIFIED, NETWORK, INTERNAL,
}

/** Per-file outcome. A file is "done" only when the receiver verified and finalized it. */
enum class FileState { PENDING, IN_PROGRESS, SAVED, DIGEST_MISMATCH, SIZE_MISMATCH, SAVE_FAILED, STORAGE_FULL, SKIPPED, NOT_TRANSFERRED }

data class SavedLocation(
    /** Final display name after sanitizing and de-duplication. */
    val displayName: String,
    /** content:// or file-provider URI string for Open/Share. */
    val uri: String,
    /** User-facing description of the destination, e.g. "AKAsend storage". */
    val destinationLabel: String,
    val mimeType: String,
)

data class FileReport(
    val index: Int,
    val name: String,
    val size: Long,
    val bytes: Long = 0,
    val state: FileState = FileState.PENDING,
    val saved: SavedLocation? = null,
)

data class SessionResult(
    val state: EndState,
    val files: List<FileReport>,
    val failure: FailureKind? = null,
    val declineReason: DeclineReason? = null,
    val peerName: String? = null,
)

/** Receives progress callbacks on the session thread. Implementations must be fast and non-blocking. */
interface SessionEvents {
    fun onPeerAuthenticated(peerName: String) {}
    fun onOffer(files: List<OfferedFile>) {}
    fun onOfferWithdrawn() {}
    fun onWaitingForApproval() {}
    fun onAccepted() {}
    fun onFileStarted(index: Int) {}
    fun onProgress(index: Int, fileBytes: Long, batchBytes: Long) {}
    fun onSaving(index: Int) {}
    fun onFileFinished(report: FileReport) {}
}

/** A file the sender offers. [size] is [Limits.UNKNOWN_SIZE] when the provider does not report it. */
interface OutgoingFile {
    val name: String
    val size: Long
    val mimeType: String
    @Throws(IOException::class) fun open(): InputStream
}

class StorageFullException(message: String = "Not enough storage space") : IOException(message)

/** Receiver-side storage abstraction: private staging plus verified finalization. */
interface IncomingSink {
    /** Returns false if the offer cannot fit (known sizes plus a safety reserve). */
    fun hasSpaceFor(files: List<OfferedFile>): Boolean

    @Throws(IOException::class)
    fun begin(index: Int, file: OfferedFile): IncomingFile
}

interface IncomingFile {
    /** Appends to the private staging file. Throws [StorageFullException] when space runs low. */
    @Throws(IOException::class) fun write(buffer: ByteArray, offset: Int, length: Int)

    /** Called only after byte count and SHA-256 were verified. Exposes the file at its destination. */
    @Throws(IOException::class) fun commit(): SavedLocation

    /** Deletes all staged and partially exported data. Safe to call more than once. */
    fun discard()
}

/** Asynchronous approval decision made by the receiving user. */
fun interface Approver {
    fun request(files: List<OfferedFile>, senderName: String): java.util.concurrent.Future<Boolean>
}

data class Timeouts(
    val helloMs: Long = 20_000,
    val offerMs: Long = 30_000,
    /** Receiver auto-declines after this long without a decision. */
    val approvalMs: Long = 90_000,
    /** Sender gives up waiting for the receiver's decision after this long. */
    val senderApprovalMs: Long = 120_000,
    /** Max silence while data is expected. Receivers send keep-alives while saving. */
    val idleMs: Long = 30_000,
    /** Max duration of a single blocked write. */
    val writeMs: Long = 30_000,
    val keepAliveMs: Long = 5_000,
    /** Delay applied after a failed invitation to slow down guessing. */
    val failureDelayMs: Long = 1_000,
)
