package com.akasend.app.transfer

import com.akasend.app.protocol.EndState
import com.akasend.app.protocol.FailureKind
import com.akasend.app.protocol.FileReport
import com.akasend.app.protocol.OfferedFile

enum class Role { SEND, RECEIVE }

enum class Transport(val label: String) { WIFI("Wi-Fi"), BLUETOOTH("Bluetooth") }

data class Progress(
    val fileIndex: Int,
    val fileCount: Int,
    val fileName: String,
    val fileBytes: Long,
    /** null if unknown */
    val fileSize: Long?,
    val batchBytes: Long,
    /** null if any file size is unknown */
    val batchSize: Long?,
    val bytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
)

/** An incoming request shown to the receiving user. All labels come from the sender and are untrusted. */
data class IncomingOffer(
    val senderName: String,
    val files: List<OfferedFile>,
    val knownTotal: Long,
    val unknownCount: Int,
    val hasExecutable: Boolean,
)

/** Problems that block starting a transfer, each with a specific user action. */
enum class Problem { WIFI_NOT_CONNECTED, WIFI_LOST, BLUETOOTH_UNSUPPORTED, BLUETOOTH_OFF, BLUETOOTH_PERMISSION, LISTENER_FAILED, RECEIVE_EXPIRED }

data class Outcome(
    val role: Role,
    val transport: Transport,
    val state: EndState,
    val title: String,
    val message: String,
    val files: List<FileReport>,
    val failure: FailureKind? = null,
    val problem: Problem? = null,
    val retryable: Boolean = false,
    val peerName: String? = null,
)

sealed interface Phase {
    data object Idle : Phase
    /** Receiver: opening the listener. */
    data object Starting : Phase
    /** Receiver: waiting for a sender to scan the code. */
    data class Ready(val qr: String, val expiresAtMillis: Long, val shortCode: String) : Phase
    /** Sender: opening the connection. */
    data object Connecting : Phase
    /** Both: TLS handshake / invitation check in progress. */
    data object Verifying : Phase
    /** Receiver: waiting for the user to accept or decline. */
    data class Incoming(val offer: IncomingOffer) : Phase
    /** Sender: verified, waiting for the receiver to accept. */
    data object AwaitingAcceptance : Phase
    data class Transferring(val progress: Progress) : Phase
    data class Saving(val progress: Progress) : Phase
    data class Finished(val outcome: Outcome) : Phase
}

data class TransferUiState(
    val role: Role? = null,
    val transport: Transport? = null,
    val phase: Phase = Phase.Idle,
    val peerName: String? = null,
    /** Short form of the verified receiver fingerprint, shown on both phones. */
    val verifiedCode: String? = null,
    val files: List<FileReport> = emptyList(),
) {
    val isActive: Boolean get() = role != null && phase !is Phase.Finished && phase !is Phase.Idle
}
