package com.akasend.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.akasend.app.AkasendApp
import com.akasend.app.R
import com.akasend.app.storage.Destination
import com.akasend.app.storage.FileNames
import com.akasend.app.transfer.IncomingOffer
import com.akasend.app.transfer.Messages
import com.akasend.app.transfer.Phase
import com.akasend.app.transfer.Problem
import com.akasend.app.transfer.Role
import com.akasend.app.transfer.Transport
import com.akasend.app.transfer.TransferUiState
import com.akasend.app.ui.FileActions
import com.akasend.app.ui.components.FileLine
import com.akasend.app.ui.components.OptionCard
import com.akasend.app.ui.components.QrCode
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.StatusCard
import com.akasend.app.ui.components.SurfaceCard
import com.akasend.app.ui.components.Tone
import kotlinx.coroutines.delay

@Composable
fun ReceiveScreen(
    app: AkasendApp,
    state: TransferUiState,
    transport: Transport,
    onTransport: (Transport) -> Unit,
    onStart: (Transport) -> Unit,
) {
    val context = LocalContext.current
    val controller = app.controller
    if (state.role == Role.RECEIVE) {
        when (val p = state.phase) {
            Phase.Starting -> { BusyCard("Starting receive mode…", "Preparing a secure listener.", onCancel = controller::cancel); return }
            is Phase.Ready -> { ReadyCard(state.transport ?: transport, p, controller::cancel); return }
            Phase.Verifying -> { BusyCard("A phone is connecting", "Checking its invitation before showing anything.", onCancel = controller::cancel); return }
            is Phase.Incoming -> { IncomingCard(p.offer, state, onAccept = { controller.respondToOffer(true) }, onDecline = { controller.respondToOffer(false) }); return }
            is Phase.Finished -> {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (p.outcome.problem) {
                        Problem.WIFI_NOT_CONNECTED, Problem.WIFI_LOST -> OutlinedButton(onClick = { FileActions.openWifiSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Open Wi-Fi settings") }
                        Problem.BLUETOOTH_OFF, Problem.BLUETOOTH_PERMISSION -> OutlinedButton(onClick = { FileActions.openBluetoothSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Open Bluetooth settings") }
                        else -> Unit
                    }
                    ResultCard(p.outcome, onDone = controller::dismiss, onRetry = null)
                    Button(onClick = { controller.dismiss(); onStart(state.transport ?: transport) }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (p.outcome.problem != null) "Try again" else "Receive more files")
                    }
                }
                return
            }
            else -> if (activeTransfer(state, onCancel = controller::cancel, onDone = controller::dismiss, onRetry = null)) return
        }
    }

    val settings by app.settings.state.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SurfaceCard {
            SectionTitle("Receive with")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OptionCard(transport == Transport.WIFI, painterResource(R.drawable.ic_wifi), "Same Wi-Fi",
                    "Both phones on one Wi-Fi network or hotspot. Faster, best for large files.", "Faster") { onTransport(Transport.WIFI) }
                OptionCard(transport == Transport.BLUETOOTH, painterResource(R.drawable.ic_bluetooth), "Bluetooth",
                    "Works with Wi-Fi and mobile data off. The phones must be paired.") { onTransport(Transport.BLUETOOTH) }
            }
            Column(Modifier.padding(top = 12.dp)) {
                val ready = transportReadiness(transport) {}
                Text(
                    "Files are saved to " + when (val d = settings.destination) {
                        Destination.AppStorage -> "AKAsend storage"
                        is Destination.Folder -> app.storage.folderLabel(d.treeUri)
                    } + ". Change this in Settings.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp),
                )
                Button(onClick = { onStart(transport) }, enabled = ready, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Show my receive code")
                }
            }
        }
        StatusCard(Tone.INFO, "How it works", "You approve every transfer",
            "Your phone shows a one-time code. The sender scans it, then you see the file names and sizes and choose Accept or Decline. Nothing is saved before you accept.")
    }
}

@Composable
private fun ReadyCard(transport: Transport, ready: Phase.Ready, onStop: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ready.expiresAtMillis) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val remaining = ((ready.expiresAtMillis - now) / 1000).coerceAtLeast(0)
    SurfaceCard {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Ready to receive via ${transport.label}", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text("On the sending phone: AKAsend → Send → ${transport.label} → Scan receiver's code.",
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            QrCode(ready.qr, "One-time receive code for the sending phone to scan", Modifier.fillMaxWidth(0.85f).widthIn(max = 320.dp).aspectRatio(1f))
            Text("Receiver code ${ready.shortCode}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("The sender sees this same code after verifying your phone.", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            Text(
                "New code in ${remaining / 60}:${"%02d".format(remaining % 60)}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.takeIf { remaining <= 10 } ?: Modifier,
            )
            if (transport == Transport.BLUETOOTH) {
                Text("This phone must already be paired with the sender in Android Bluetooth settings.",
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text("Keep both phones on the same Wi-Fi. Treat this code like a password: only show it to the sender.",
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("Stop receiving") }
        }
    }
}

@Composable
private fun IncomingCard(offer: IncomingOffer, state: TransferUiState, onAccept: () -> Unit, onDecline: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusCard(Tone.INFO, "Incoming request", "${offer.senderName} wants to send you ${Messages.plural(offer.files.size, "file")}",
            "Total: " + Messages.bytes(offer.knownTotal) + if (offer.unknownCount > 0) " + ${offer.unknownCount} of unknown size" else "")
        if (offer.hasExecutable) {
            StatusCard(Tone.WARNING, "Note", "Includes app or program files",
                "Files such as .apk will be saved as ordinary files. AKAsend never opens or installs them automatically.")
        }
        SurfaceCard {
            SectionTitle("Files")
            Text("Names and types are provided by the sender.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val shown = offer.files.take(50)
            shown.forEachIndexed { i, f ->
                if (i > 0) HorizontalDivider()
                FileLine(FileNames.sanitize(f.name), if (f.sizeKnown) Messages.bytes(f.size) else "Size unknown")
            }
            if (offer.files.size > shown.size) Text("…and ${offer.files.size - shown.size} more", style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onDecline, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Decline") }
            Button(onClick = onAccept, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Accept") }
        }
        Text("If you don't respond within 90 seconds the request is declined automatically.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
