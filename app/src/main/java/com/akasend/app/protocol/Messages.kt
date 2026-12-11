package com.akasend.app.protocol

/** One file in a transfer offer. All fields are sender-controlled and therefore untrusted. */
data class OfferedFile(
    val name: String,
    /** Declared size in bytes, or [Limits.UNKNOWN_SIZE]. */
    val size: Long,
    val mimeType: String,
) {
    val sizeKnown: Boolean get() = size >= 0
}

/** Reasons sent in CANCEL frames. */
enum class CancelReason(val code: Int) {
    USER(1), TIMEOUT(2), STORAGE_FULL(3), SOURCE_CHANGED(4), INTERNAL(5);

    companion object {
        fun from(code: Int): CancelReason = entries.firstOrNull { it.code == code } ?: INTERNAL
    }
}

/** Reasons sent in DECLINE frames. */
enum class DeclineReason(val code: Int) {
    USER(1), TIMEOUT(2), INSUFFICIENT_SPACE(3), BUSY(4);

    companion object {
        fun from(code: Int): DeclineReason = entries.firstOrNull { it.code == code } ?: USER
    }
}

/** Error codes sent in ERROR frames before the connection is closed. */
enum class ErrorCode(val code: Int) {
    PROTOCOL(1), UNSUPPORTED_VERSION(2), INVITATION_INVALID(3), INVITATION_EXPIRED(4),
    INVITATION_USED(5), RATE_LIMITED(6), INTERNAL(7);

    companion object {
        fun from(code: Int): ErrorCode = entries.firstOrNull { it.code == code } ?: PROTOCOL
    }
}

/** Per-file status reported by the receiver after verification and finalization. */
enum class FileStatus(val code: Int) {
    SAVED(0), DIGEST_MISMATCH(1), SIZE_MISMATCH(2), SAVE_FAILED(3), STORAGE_FULL(4), SKIPPED_BY_SENDER(5);

    companion object {
        fun from(code: Int): FileStatus? = entries.firstOrNull { it.code == code }
    }
}

sealed interface Message {
    /** Sender -> receiver, first message inside the verified TLS session. */
    class Hello(val version: Int, val token: ByteArray, val senderName: String) : Message {
        override fun toString() = "Hello(version=$version, token=<redacted>, senderName=$senderName)"
    }

    data class HelloOk(val version: Int, val receiverName: String) : Message
    data class Offer(val files: List<OfferedFile>) : Message
    data object Accept : Message
    data class Decline(val reason: DeclineReason) : Message
    data class FileStart(val index: Int) : Message

    /** Data view valid only until the next frame is read. */
    class Data(val buffer: ByteArray, val offset: Int, val length: Int) : Message {
        override fun toString() = "Data(length=$length)"
    }

    class FileEnd(val index: Int, val byteCount: Long, val sha256: ByteArray) : Message {
        override fun toString() = "FileEnd(index=$index, byteCount=$byteCount)"
    }

    data class FileSkip(val index: Int) : Message
    data class FileResult(val index: Int, val status: FileStatus, val savedName: String) : Message
    data object Done : Message
    data object DoneOk : Message
    data class Cancel(val reason: CancelReason) : Message
    data class Error(val code: ErrorCode) : Message
    data object KeepAlive : Message
}
