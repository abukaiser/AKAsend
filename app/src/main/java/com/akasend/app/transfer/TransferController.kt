package com.akasend.app.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.akasend.app.protocol.EndState
import com.akasend.app.protocol.FailureKind
import com.akasend.app.protocol.FileReport
import com.akasend.app.protocol.FileState
import com.akasend.app.protocol.OfferedFile
import com.akasend.app.protocol.ReceiverSession
import com.akasend.app.protocol.SenderSession
import com.akasend.app.protocol.SessionEvents
import com.akasend.app.protocol.SessionResult
import com.akasend.app.security.Fingerprint
import com.akasend.app.security.FingerprintMismatchException
import com.akasend.app.security.IdentityProvider
import com.akasend.app.security.InvitationStore
import com.akasend.app.security.QrPayload
import com.akasend.app.storage.AndroidStorage
import com.akasend.app.storage.SelectedFile
import com.akasend.app.storage.SourceFiles
import com.akasend.app.transport.BluetoothConnector
import com.akasend.app.transport.BluetoothListener
import com.akasend.app.transport.BluetoothSupport
import com.akasend.app.transport.HandshakeTimeoutException
import com.akasend.app.transport.SecureChannel
import com.akasend.app.transport.WifiConnector
import com.akasend.app.transport.WifiListener
import com.akasend.app.transport.WifiNetworks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

/** What the sender asked for; kept in memory so a failed send can be retried. */
data class SendRequest(val transport: Transport, val files: List<SelectedFile>, val bluetoothAddress: String?)

/**
 * Owns the single active transfer. Lives in the Application (not the Activity), so rotation or
 * leaving the app does not interrupt a transfer; the foreground service observes [state].
 */
class TransferController(
    private val context: Context,
    private val identities: IdentityProvider,
    private val storage: AndroidStorage,
    private val settings: SettingsStore,
    private val history: HistoryStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(TransferUiState())
    val state: StateFlow<TransferUiState> = _state.asStateFlow()

    private val generation = AtomicInteger()
    @Volatile private var receiver: ReceiverSession? = null
    @Volatile private var sender: SenderSession? = null
    @Volatile private var listener: Closeable? = null
    @Volatile private var approval: CompletableFuture<Boolean>? = null
    @Volatile private var historyId: String? = null

    var lastSend: SendRequest? = null
        private set

    private fun set(gen: Int, f: (TransferUiState) -> TransferUiState) {
        if (gen == generation.get()) _state.update(f)
    }

    // ---------------------------------------------------------------------------------- Receive

    fun startReceive(transport: Transport): Boolean {
        if (_state.value.isActive) return false
        val gen = generation.incrementAndGet()
        historyId = null
        _state.value = TransferUiState(role = Role.RECEIVE, transport = transport, phase = Phase.Starting)
        scope.launch { runReceive(gen, transport) }
        return true
    }

    private fun problemOutcome(transport: Transport, role: Role, problem: Problem): Outcome {
        val (title, msg) = when (problem) {
            Problem.WIFI_NOT_CONNECTED -> "Wi-Fi not connected" to "Connect this phone to Wi-Fi (internet isn't needed), or turn on its hotspot, then try again."
            Problem.WIFI_LOST -> "Wi-Fi changed" to "This phone left the Wi-Fi network, so receive mode closed. Reconnect and open Receive again."
            Problem.BLUETOOTH_UNSUPPORTED -> "Bluetooth not available" to "This phone has no Bluetooth. Use Wi-Fi instead."
            Problem.BLUETOOTH_OFF -> "Bluetooth is off" to "Turn on Bluetooth and try again."
            Problem.BLUETOOTH_PERMISSION -> "Bluetooth permission needed" to "Allow AKAsend to connect to nearby devices, then try again."
            Problem.LISTENER_FAILED -> "Couldn't start receive mode" to "Try again. If it keeps failing, turn the connection off and on."
            Problem.RECEIVE_EXPIRED -> "Receive mode closed" to "Receive mode closes after 10 minutes without a transfer. Open it again when you're ready."
        }
        return Outcome(role, transport, EndState.FAILED, title, msg, emptyList(), problem = problem)
    }

    private fun runReceive(gen: Int, transport: Transport) {
        val identity = try { identities.get() } catch (e: Exception) {
            finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.LISTENER_FAILED)); return
        }
        val invitations = InvitationStore()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wifi = if (transport == Transport.WIFI) WifiNetworks.find(cm) else null

        val opened: Closeable = try {
            when (transport) {
                Transport.WIFI -> {
                    if (wifi == null) { finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.WIFI_NOT_CONNECTED)); return }
                    WifiListener(identity, wifi)
                }
                Transport.BLUETOOTH -> {
                    val adapter = BluetoothSupport.adapter(context)
                    when {
                        adapter == null -> { finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.BLUETOOTH_UNSUPPORTED)); return }
                        !BluetoothSupport.hasPermission(context) -> { finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.BLUETOOTH_PERMISSION)); return }
                        !BluetoothSupport.isEnabled(context) -> { finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.BLUETOOTH_OFF)); return }
                    }
                    BluetoothListener(identity, adapter!!)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "listener failed: ${e.javaClass.simpleName}")
            finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.LISTENER_FAILED)); return
        }
        listener = opened
        val sessionEnds = System.currentTimeMillis() + RECEIVE_SESSION_MS
        try {
            while (gen == generation.get()) {
                if (System.currentTimeMillis() > sessionEnds) {
                    finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.RECEIVE_EXPIRED)); return
                }
                if (transport == Transport.WIFI) {
                    val now = WifiNetworks.find(cm)
                    if (now == null || now.address != wifi!!.address) {
                        finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.WIFI_LOST)); return
                    }
                } else if (!BluetoothSupport.isEnabled(context)) {
                    finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.BLUETOOTH_OFF)); return
                }
                if (invitations.isLocked) {
                    finish(gen, Messages.outcome(Role.RECEIVE, transport, SessionResult(EndState.REJECTED, emptyList(), FailureKind.RATE_LIMITED))); return
                }
                val inv = invitations.current()?.takeIf { it.expiresAtMillis > System.currentTimeMillis() + 1_000 } ?: invitations.issue()
                val payload = when (opened) {
                    is WifiListener -> QrPayload.Wifi(opened.host, opened.port, inv.token, identity.fingerprint)
                    else -> QrPayload.Bluetooth(inv.token, identity.fingerprint)
                }
                set(gen) { it.copy(phase = Phase.Ready(payload.encode(), inv.expiresAtMillis, Fingerprint.shortCode(identity.fingerprint)), peerName = null, files = emptyList()) }

                val channel: SecureChannel = try {
                    val onConnected = { set(gen) { it.copy(phase = Phase.Verifying) } }
                    when (opened) {
                        is WifiListener -> opened.accept(1_000, onConnected)
                        is BluetoothListener -> opened.accept(1_000, onConnected)
                        else -> null
                    }
                } catch (e: IOException) {
                    if (gen != generation.get()) return
                    // A failed TLS handshake (e.g. a stray connection) does not end receive mode.
                    if (e is SSLException || e is SocketTimeoutException || e is HandshakeTimeoutException) continue
                    if (transport == Transport.BLUETOOTH && !BluetoothSupport.isEnabled(context)) {
                        finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.BLUETOOTH_OFF)); return
                    }
                    finish(gen, problemOutcome(transport, Role.RECEIVE, Problem.LISTENER_FAILED)); return
                } ?: continue

                val result = receiveOn(gen, transport, channel, invitations)
                if (result.state == EndState.REJECTED && result.failure != FailureKind.RATE_LIMITED) continue // keep waiting
                // One transfer per receive session: stop listening before reporting.
                opened.close()
                finish(gen, Messages.outcome(Role.RECEIVE, transport, result))
                return
            }
        } finally {
            opened.close()
            invitations.revoke()
            if (listener === opened) listener = null
        }
    }

    private fun receiveOn(gen: Int, transport: Transport, channel: SecureChannel, invitations: InvitationStore): SessionResult {
        val s = settings.state.value
        val events = Tracker(gen, Role.RECEIVE, transport)
        val session = ReceiverSession(
            channel, invitations, s.deviceName, storage.sink(s.destination),
            approver = { files, senderName ->
                CompletableFuture<Boolean>().also { f ->
                    approval = f
                    val known = files.filter { it.sizeKnown }.sumOf { it.size }
                    set(gen) {
                        it.copy(
                            phase = Phase.Incoming(IncomingOffer(senderName, files, known, files.count { !it.sizeKnown }, files.any { Messages.isExecutableName(it.name) })),
                            peerName = senderName,
                        )
                    }
                }
            },
            events = events,
        )
        receiver = session
        return try { session.run() } finally { receiver = null; approval = null }
    }

    fun respondToOffer(accept: Boolean) {
        approval?.complete(accept)
    }

    // ------------------------------------------------------------------------------------- Send

    fun startSend(request: SendRequest, payload: QrPayload): Boolean {
        if (_state.value.isActive) return false
        val gen = generation.incrementAndGet()
        historyId = null
        lastSend = request
        _state.value = TransferUiState(role = Role.SEND, transport = request.transport, phase = Phase.Connecting,
            verifiedCode = null, files = request.files.mapIndexed { i, f -> FileReport(i, f.name, f.size ?: -1) })
        scope.launch { runSend(gen, request, payload) }
        return true
    }

    private fun runSend(gen: Int, request: SendRequest, payload: QrPayload) {
        val resolver = context.contentResolver
        val files = request.files
        val onConnected = { set(gen) { it.copy(phase = Phase.Verifying) } }
        val channel: SecureChannel = try {
            when (payload) {
                is QrPayload.Wifi -> WifiConnector.connect(payload, WifiNetworks.find(context.getSystemService(ConnectivityManager::class.java)), onConnected)
                is QrPayload.Bluetooth -> BluetoothConnector.connect(context, request.bluetoothAddress ?: throw IOException("No device"), payload, onConnected)
            }
        } catch (e: Exception) {
            val cf = classifyConnectError(e, request.transport)
            val failure = if (cf == Messages.ConnectFailure.NOT_VERIFIED) FailureKind.PEER_NOT_VERIFIED else FailureKind.NETWORK
            val reports = files.mapIndexed { i, f -> FileReport(i, f.name, f.size ?: -1, state = FileState.NOT_TRANSFERRED) }
            finish(gen, Messages.outcome(Role.SEND, request.transport, SessionResult(EndState.FAILED, reports, failure), cf))
            return
        }
        if (gen != generation.get()) { channel.abort(); return }
        set(gen) { it.copy(verifiedCode = Fingerprint.shortCode(payload.fingerprint)) }
        val session = SenderSession(
            channel, payload.token.copyOf(), settings.state.value.deviceName,
            files.map { SourceFiles.outgoing(resolver, it) }, Tracker(gen, Role.SEND, request.transport),
        )
        sender = session
        val result = try { session.run() } finally { sender = null }
        finish(gen, Messages.outcome(Role.SEND, request.transport, result))
    }

    private fun classifyConnectError(e: Throwable, transport: Transport): Messages.ConnectFailure {
        var c: Throwable? = e
        while (c != null) {
            if (c is FingerprintMismatchException) return Messages.ConnectFailure.NOT_VERIFIED
            c = c.cause
        }
        return when {
            e is HandshakeTimeoutException || e is SocketTimeoutException && transport == Transport.BLUETOOTH -> Messages.ConnectFailure.TIMEOUT
            e is SSLException -> if (e.toString().contains("does not match")) Messages.ConnectFailure.NOT_VERIFIED else Messages.ConnectFailure.TLS
            transport == Transport.BLUETOOTH -> Messages.ConnectFailure.BLUETOOTH_CONNECT
            e is ConnectException && e.message?.contains("ECONNREFUSED") == true -> Messages.ConnectFailure.REFUSED
            e is ConnectException || e is NoRouteToHostException || e is SocketTimeoutException -> Messages.ConnectFailure.UNREACHABLE
            else -> Messages.ConnectFailure.UNREACHABLE
        }
    }

    // ------------------------------------------------------------------------------- Lifecycle

    /** Cancels whatever is running, on either role. Safe to call at any time. */
    fun cancel() {
        val st = _state.value
        if (!st.isActive) return
        approval?.complete(false)
        receiver?.cancel()
        sender?.cancel()
        val sessionRunning = receiver != null || sender != null
        if (!sessionRunning) {
            // Still setting up (listening or connecting): end immediately; late results are ignored.
            val gen = generation.incrementAndGet()
            listener?.close()
            val transport = st.transport ?: Transport.WIFI
            val role = st.role ?: Role.RECEIVE
            val files = st.files.map { it.copy(state = FileState.NOT_TRANSFERRED) }
            val outcome = if (role == Role.RECEIVE && (st.phase is Phase.Ready || st.phase is Phase.Starting)) {
                null
            } else {
                Messages.outcome(role, transport, SessionResult(EndState.CANCELED_BY_ME, files))
            }
            _state.value = if (outcome == null) TransferUiState() else TransferUiState(role, transport, Phase.Finished(outcome), files = files)
            if (outcome != null) record(outcome)
        }
    }

    /** Leaves the result screen. */
    fun dismiss() {
        if (_state.value.isActive) return
        generation.incrementAndGet()
        _state.value = TransferUiState()
    }

    /** Called by the service when Android ends it (e.g. dataSync time limit) or the task is removed. */
    fun interruptBySystem() = cancel()

    private fun finish(gen: Int, outcome: Outcome) {
        if (gen != generation.get()) return
        set(gen) { it.copy(phase = Phase.Finished(outcome), files = outcome.files.ifEmpty { it.files }, peerName = outcome.peerName ?: it.peerName) }
        record(outcome)
    }

    private fun record(outcome: Outcome) {
        // Receiver setup problems with no files are not worth a history row.
        if (outcome.files.isEmpty() && outcome.role == Role.RECEIVE) { historyId = null; return }
        val status = when (outcome.state) {
            EndState.COMPLETED -> HistoryStatus.COMPLETED
            EndState.PARTIAL -> HistoryStatus.PARTIAL
            EndState.DECLINED -> HistoryStatus.DECLINED
            EndState.CANCELED_BY_ME, EndState.CANCELED_BY_PEER -> HistoryStatus.CANCELED
            EndState.FAILED, EndState.REJECTED -> HistoryStatus.FAILED
        }
        history.upsert(entry(outcome.role, outcome.transport, status, outcome.files, outcome.peerName, outcome.title))
        historyId = null
    }

    private fun entry(role: Role, transport: Transport, status: HistoryStatus, files: List<FileReport>, peer: String?, detail: String?): HistoryEntry {
        val id = historyId ?: UUID.randomUUID().toString().also { historyId = it }
        return HistoryEntry(
            id = id,
            timestamp = System.currentTimeMillis(),
            direction = if (role == Role.SEND) Direction.SENT else Direction.RECEIVED,
            transport = transport.label,
            status = status,
            peerName = peer,
            detail = detail,
            files = files.map {
                HistoryFile(it.name, it.size, it.bytes, it.state.name, it.saved?.uri, it.saved?.displayName, it.saved?.destinationLabel, it.saved?.mimeType)
            },
        )
    }

    /** Translates session callbacks into UI state, throttled for progress. */
    private inner class Tracker(private val gen: Int, private val role: Role, private val transport: Transport) : SessionEvents {
        private val speed = SpeedEstimator()
        private var offered: List<Pair<String, Long>> = emptyList()
        private var lastEmit = 0L
        private var index = 0

        override fun onPeerAuthenticated(peerName: String) = set(gen) { it.copy(peerName = peerName) }

        override fun onOffer(files: List<OfferedFile>) {
            offered = files.map { it.name to it.size }
        }

        override fun onWaitingForApproval() = set(gen) { it.copy(phase = Phase.AwaitingAcceptance) }

        override fun onAccepted() {
            if (offered.isEmpty()) offered = _state.value.files.map { it.name to it.size }
            val files = offered.mapIndexed { i, (n, s) -> FileReport(i, n, s) }
            set(gen) { it.copy(files = files, phase = Phase.Transferring(progress(0, 0, 0))) }
            history.upsert(entry(role, transport, HistoryStatus.IN_PROGRESS, files, _state.value.peerName, null))
        }

        private fun progress(i: Int, fileBytes: Long, batchBytes: Long): Progress {
            val size = offered.getOrNull(i)?.second?.takeIf { it >= 0 }
            val batchSize = if (offered.all { it.second >= 0 }) offered.sumOf { it.second } else null
            val bps = speed.bytesPerSecond()
            return Progress(i, offered.size, offered.getOrNull(i)?.first ?: "", fileBytes, size, batchBytes, batchSize,
                bps, batchSize?.let { speed.etaSeconds(it - batchBytes) })
        }

        override fun onFileStarted(index: Int) {
            this.index = index
            set(gen) { st -> st.copy(phase = Phase.Transferring(progress(index, 0, (st.phase as? Phase.Transferring)?.progress?.batchBytes ?: (st.phase as? Phase.Saving)?.progress?.batchBytes ?: 0))) }
        }

        override fun onProgress(index: Int, fileBytes: Long, batchBytes: Long) {
            speed.add(batchBytes)
            val now = System.currentTimeMillis()
            if (now - lastEmit < 200) return
            lastEmit = now
            set(gen) { it.copy(phase = Phase.Transferring(progress(index, fileBytes, batchBytes))) }
        }

        override fun onSaving(index: Int) = set(gen) { st ->
            val p = (st.phase as? Phase.Transferring)?.progress ?: progress(index, 0, 0)
            st.copy(phase = Phase.Saving(p))
        }

        override fun onFileFinished(report: FileReport) = set(gen) { st ->
            val files = st.files.toMutableList()
            if (report.index in files.indices) files[report.index] = report
            st.copy(files = files)
        }
    }

    companion object {
        private const val TAG = "AKAsend"
        const val RECEIVE_SESSION_MS = 10 * 60 * 1000L
    }
}
