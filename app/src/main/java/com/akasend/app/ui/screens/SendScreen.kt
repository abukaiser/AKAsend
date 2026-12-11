package com.akasend.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.akasend.app.AkasendApp
import com.akasend.app.R
import com.akasend.app.storage.SelectedFile
import com.akasend.app.storage.SourceFiles
import com.akasend.app.transfer.Messages
import com.akasend.app.protocol.EndState
import com.akasend.app.transfer.Phase
import com.akasend.app.transfer.Role
import com.akasend.app.transfer.Transport
import com.akasend.app.transfer.TransferUiState
import com.akasend.app.ui.components.FileLine
import com.akasend.app.ui.components.OptionCard
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.StatusCard
import com.akasend.app.ui.components.SurfaceCard
import com.akasend.app.ui.components.Tone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun SendScreen(
    app: AkasendApp,
    state: TransferUiState,
    files: List<SelectedFile>,
    transport: Transport,
    onTransport: (Transport) -> Unit,
    btAddress: String?,
    onBtAddress: (String) -> Unit,
    scanError: String?,
    onScan: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val onDone = {
        val finished = state.phase as? Phase.Finished
        if (finished?.outcome?.state == EndState.COMPLETED) app.selection.value = emptyList()
        app.controller.dismiss()
    }
    if (state.role == Role.SEND && activeTransfer(state, onCancel = app.controller::cancel, onDone = onDone, onRetry = onRetry)) return

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val resolver = context.contentResolver
            CoroutineScope(Dispatchers.IO).launch {
                val added = uris.map { SourceFiles.describe(resolver, it) }
                app.selection.value = (app.selection.value + added).distinctBy { it.uri }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SurfaceCard {
            SectionTitle("1. Files")
            if (files.isEmpty()) {
                Text("No files selected. You can also share files to AKAsend from any app.", style = MaterialTheme.typography.bodyMedium)
            } else {
                val available = files.filter { it.available }
                val known = available.mapNotNull { it.size }.sum()
                val unknown = available.count { it.size == null }
                Text(
                    Messages.plural(available.size, "file") + " · " + Messages.bytes(known) + if (unknown > 0) " + $unknown of unknown size" else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                files.forEachIndexed { i, f ->
                    if (i > 0) HorizontalDivider()
                    val detail = when {
                        !f.available -> "Unavailable: AKAsend can no longer read this file. Remove it or choose it again."
                        f.size == null -> "Size unknown"
                        else -> Messages.bytes(f.size)
                    }
                    FileLine(f.name, detail) {
                        IconButton(onClick = { app.selection.value = app.selection.value.filterNot { it.uri == f.uri } }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove ${f.name}")
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Button(onClick = { pick.launch(arrayOf("*/*")) }) { Text(if (files.isEmpty()) "Choose files" else "Add files") }
                if (files.isNotEmpty()) OutlinedButton(onClick = { app.selection.value = emptyList() }) { Text("Clear") }
            }
        }

        SurfaceCard {
            SectionTitle("2. Transfer method")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OptionCard(transport == Transport.WIFI, painterResource(R.drawable.ic_wifi), "Same Wi-Fi",
                    "Both phones on one Wi-Fi network or hotspot. Faster, best for large files. No internet needed.", "Faster") { onTransport(Transport.WIFI) }
                OptionCard(transport == Transport.BLUETOOTH, painterResource(R.drawable.ic_bluetooth), "Bluetooth",
                    "Works with Wi-Fi and mobile data off. Slower, best for smaller files. Phones must be paired.") { onTransport(Transport.BLUETOOTH) }
            }
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val ready = transportReadiness(transport) {}
                if (ready && transport == Transport.BLUETOOTH) {
                    Text("Send to which paired phone?", style = MaterialTheme.typography.titleSmall)
                    PairedDevicePicker(btAddress, onBtAddress)
                }
            }
        }

        SurfaceCard {
            SectionTitle("3. Verify the receiver")
            Text(
                "On the receiving phone open AKAsend → Receive → ${transport.label}. Then scan the code it shows. " +
                    "Scanning proves you're connecting to that exact phone.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (scanError != null) {
                StatusCard(Tone.ERROR, "Can't use this code", scanError, null, Modifier.padding(top = 8.dp))
            }
            val canScan = files.any { it.available } && (transport == Transport.WIFI || btAddress != null)
            Button(onClick = onScan, enabled = canScan, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 56.dp)) {
                Icon(painterResource(R.drawable.ic_qr), contentDescription = null, modifier = Modifier.size(22.dp).padding(end = 4.dp))
                Text("Scan receiver's code")
            }
            if (!canScan) {
                Text(
                    when {
                        files.none { it.available } -> "Choose at least one file first."
                        else -> "Choose the paired phone to send to."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
