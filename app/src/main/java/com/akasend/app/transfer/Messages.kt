package com.akasend.app.transfer

import com.akasend.app.protocol.DeclineReason
import com.akasend.app.protocol.EndState
import com.akasend.app.protocol.FailureKind
import com.akasend.app.protocol.FileState
import com.akasend.app.protocol.SessionResult
import java.util.Locale

/** User-facing wording. Every failure says what happened and what to do next. */
object Messages {
    fun outcome(role: Role, transport: Transport, r: SessionResult, connectFailure: ConnectFailure? = null): Outcome {
        val savedCount = r.files.count { it.state == FileState.SAVED }
        val (title, message) = when (r.state) {
            EndState.COMPLETED -> "Transfer complete" to when (role) {
                Role.SEND -> "${plural(savedCount, "file")} delivered and verified by ${r.peerName ?: "the receiver"}."
                Role.RECEIVE -> "${plural(savedCount, "file")} received and verified."
            }
            EndState.PARTIAL -> "Some files didn't transfer" to "$savedCount of ${r.files.size} files were verified and saved. Check the list below."
            EndState.DECLINED -> when {
                r.declineReason == DeclineReason.INSUFFICIENT_SPACE -> "Not enough space" to
                    if (role == Role.SEND) "The receiving phone doesn't have enough free storage for these files." else
                        "This phone doesn't have enough free storage for these files. Free up space and try again."
                r.declineReason == DeclineReason.TIMEOUT -> "Request expired" to
                    if (role == Role.SEND) "The receiver didn't respond in time." else "The request was declined because it wasn't answered in time."
                role == Role.SEND -> "Declined" to "${r.peerName ?: "The receiver"} declined the files."
                else -> "Declined" to "You declined the files. Nothing was received."
            }
            EndState.CANCELED_BY_ME -> "Canceled" to "You canceled the transfer." + kept(role, savedCount)
            EndState.CANCELED_BY_PEER -> "Canceled" to (if (role == Role.SEND) "The receiver canceled the transfer." else "The sender canceled the transfer.") + kept(role, savedCount)
            EndState.REJECTED, EndState.FAILED -> failureText(role, transport, r.failure, connectFailure)
        }
        val retryable = role == Role.SEND && r.state != EndState.COMPLETED
        return Outcome(role, transport, r.state, title, message, r.files, r.failure, retryable = retryable, peerName = r.peerName)
    }

    private fun kept(role: Role, saved: Int) =
        if (saved > 0 && role == Role.RECEIVE) " ${plural(saved, "file")} finished before canceling and were kept." else ""

    enum class ConnectFailure { REFUSED, UNREACHABLE, NOT_VERIFIED, TLS, BLUETOOTH_CONNECT, TIMEOUT }

    private fun failureText(role: Role, transport: Transport, kind: FailureKind?, connect: ConnectFailure?): Pair<String, String> {
        connect?.let {
            return when (it) {
                ConnectFailure.REFUSED -> "Receiver isn't listening" to
                    "On the other phone, open AKAsend → Receive → Wi-Fi again, then scan the new code."
                ConnectFailure.UNREACHABLE -> "Couldn't reach the receiver" to
                    "Make sure both phones are on the same Wi-Fi network. Guest and public networks often block phone-to-phone connections; try a home network or turn on a hotspot on one phone and connect the other to it."
                ConnectFailure.NOT_VERIFIED -> "Receiver not verified" to
                    "The phone that answered is not the one whose code you scanned. Nothing was sent. Scan the code on the receiving phone again."
                ConnectFailure.TLS -> "Secure connection failed" to
                    "A secure connection couldn't be set up, so nothing was sent. Reopen receive mode on the other phone and scan the new code."
                ConnectFailure.BLUETOOTH_CONNECT -> "Couldn't connect over Bluetooth" to
                    "Make sure the phones are paired in Android Bluetooth settings, are close together, and the other phone shows AKAsend → Receive → Bluetooth."
                ConnectFailure.TIMEOUT -> "Connection timed out" to
                    "The receiver didn't respond. Keep the phones close (Bluetooth) or on the same Wi-Fi, reopen receive mode and try again."
            }
        }
        val other = if (role == Role.SEND) "receiving phone" else "sending phone"
        return when (kind) {
            FailureKind.INVITATION_EXPIRED -> "Code expired" to "Scan the new code shown on the receiving phone."
            FailureKind.INVITATION_USED -> "Code already used" to "Each code works once. Scan the new code on the receiving phone."
            FailureKind.INVITATION_INVALID -> "Code didn't match" to "Scan the current code on the receiving phone."
            FailureKind.RATE_LIMITED -> "Too many attempts" to
                if (role == Role.SEND) "The receiver stopped accepting connections. Reopen receive mode on the receiving phone." else
                    "Receive mode closed after several failed connection attempts. Open it again to get a new code."
            FailureKind.UNSUPPORTED_VERSION -> "Incompatible version" to "Install the same AKAsend version on both phones."
            FailureKind.STORAGE_FULL -> "Storage full" to
                if (role == Role.SEND) "The receiving phone ran out of storage space." else "This phone ran out of storage space. Free up space and try again."
            FailureKind.SOURCE_CHANGED -> "File changed" to "A file changed while it was being sent. Try again."
            FailureKind.SOURCE_UNREADABLE -> "File unavailable" to "A selected file can no longer be read. Choose it again."
            FailureKind.TIMEOUT -> "Connection timed out" to
                "The $other stopped responding." + if (transport == Transport.BLUETOOTH) " Keep the phones close together." else " Check that both phones are still on the same Wi-Fi."
            FailureKind.DISCONNECTED, FailureKind.NETWORK -> "Connection lost" to
                "The connection to the $other was lost." + if (transport == Transport.BLUETOOTH) " The phones may be out of range." else " Wi-Fi may have changed or disconnected."
            FailureKind.PROTOCOL -> "Transfer stopped" to "The other phone sent unexpected data, so the transfer was stopped for safety."
            FailureKind.PEER_NOT_VERIFIED -> "Receiver not verified" to "Nothing was sent. Scan the code on the receiving phone again."
            FailureKind.INTERNAL, null -> "Transfer failed" to "Something went wrong. Try again."
        }
    }

    fun plural(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"

    fun bytes(b: Long): String {
        if (b < 1024) return "$b B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = b / 1024.0
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return String.format(Locale.US, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
    }

    fun duration(seconds: Long): String = when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    }

    fun fileState(state: FileState, role: Role): String = when (state) {
        FileState.SAVED -> if (role == Role.SEND) "Delivered and verified" else "Saved and verified"
        FileState.DIGEST_MISMATCH -> "Failed: data was corrupted (checksum mismatch)"
        FileState.SIZE_MISMATCH -> "Failed: incomplete file"
        FileState.SAVE_FAILED -> "Failed: couldn't save"
        FileState.STORAGE_FULL -> "Failed: storage full"
        FileState.SKIPPED -> "Skipped: file couldn't be read on the sending phone"
        FileState.NOT_TRANSFERRED -> "Not transferred"
        FileState.IN_PROGRESS -> "Transferring"
        FileState.PENDING -> "Waiting"
    }

    private val EXECUTABLE = setOf("apk", "apks", "xapk", "aab", "exe", "msi", "bat", "cmd", "sh", "jar", "dex", "so", "js", "vbs", "ps1", "com", "scr", "app", "dmg", "pkg", "deb", "rpm")
    fun isExecutableName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in EXECUTABLE
}
