package com.akasend.app.ui.screens

import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.akasend.app.protocol.EndState
import com.akasend.app.protocol.FileReport
import com.akasend.app.protocol.FileState
import com.akasend.app.transfer.Messages
import com.akasend.app.transfer.Outcome
import com.akasend.app.transfer.Phase
import com.akasend.app.transfer.Progress
import com.akasend.app.transfer.Role
import com.akasend.app.transfer.TransferUiState
import com.akasend.app.ui.FileActions
import com.akasend.app.ui.components.FileLine
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.StatusCard
import com.akasend.app.ui.components.SurfaceCard
import com.akasend.app.ui.components.Tone

@Composable
fun BusyCard(title: String, message: String, verifiedCode: String? = null, onCancel: () -> Unit) {
    SurfaceCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.padding(end = 16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (verifiedCode != null) {
            Spacer(Modifier.height(12.dp))
            Text("✓ Receiver verified · code $verifiedCode", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.tertiary)
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

@Composable
fun ProgressCard(state: TransferUiState, progress: Progress, saving: Boolean, onCancel: () -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    val verb = if (state.role == Role.SEND) "Sending" else "Receiving"
    SurfaceCard {
        Text(if (saving) "Verifying and saving…" else "$verb via ${state.transport?.label}", style = MaterialTheme.typography.titleMedium)
        state.peerName?.let {
            Text((if (state.role == Role.SEND) "To " else "From ") + it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(16.dp))
        Text(progress.fileName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("File ${progress.fileIndex + 1} of ${progress.fileCount}", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(10.dp))
        val fraction = progress.batchSize?.takeIf { it > 0 }?.let { (progress.batchBytes.toDouble() / it).toFloat().coerceIn(0f, 1f) }
        val amount = if (progress.batchSize != null) "${Messages.bytes(progress.batchBytes)} of ${Messages.bytes(progress.batchSize)}"
        else "${Messages.bytes(progress.batchBytes)} transferred (total size unknown)"
        if (fraction != null && !saving) {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().semantics { stateDescription = "${(fraction * 100).toInt()} percent, $amount" })
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().semantics { stateDescription = amount })
        }
        Spacer(Modifier.height(8.dp))
        Text(amount, style = MaterialTheme.typography.bodyMedium)
        val speed = progress.bytesPerSecond
        if (speed != null && !saving) {
            val eta = progress.etaSeconds?.let { " · about ${Messages.duration(it)} left" } ?: ""
            Text("${Messages.bytes(speed)}/s$eta", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        state.verifiedCode?.let {
            Spacer(Modifier.height(8.dp))
            Text("Secure connection · receiver code $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Cancel transfer") }
        Text("You can switch apps or lock the screen; the transfer continues in the background.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Cancel transfer?") },
            text = { Text("Files that were already verified are kept. The file in progress is discarded.") },
            confirmButton = { TextButton(onClick = { confirm = false; onCancel() }) { Text("Cancel transfer") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep going") } },
        )
    }
}

@Composable
fun ResultCard(outcome: Outcome, onDone: () -> Unit, onRetry: (() -> Unit)?) {
    val tone = when (outcome.state) {
        EndState.COMPLETED -> Tone.SUCCESS
        EndState.PARTIAL, EndState.DECLINED, EndState.CANCELED_BY_ME, EndState.CANCELED_BY_PEER -> Tone.WARNING
        EndState.FAILED, EndState.REJECTED -> Tone.ERROR
    }
    val label = when (outcome.state) {
        EndState.COMPLETED -> "Success"
        EndState.PARTIAL -> "Partly done"
        EndState.DECLINED -> "Declined"
        EndState.CANCELED_BY_ME, EndState.CANCELED_BY_PEER -> "Canceled"
        EndState.FAILED, EndState.REJECTED -> "Failed"
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        StatusCard(tone, label, outcome.title, outcome.message) {
            Spacer(Modifier.height(4.dp))
            if (onRetry != null && outcome.retryable) {
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("Try again") }
            }
            OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Done") }
        }
        if (outcome.files.isNotEmpty()) FileOutcomes(outcome.files, outcome.role)
    }
}

@Composable
fun FileOutcomes(files: List<FileReport>, role: Role) {
    val context = LocalContext.current
    SurfaceCard {
        SectionTitle("Files")
        files.forEachIndexed { i, f ->
            if (i > 0) HorizontalDivider()
            val size = if (f.size >= 0) Messages.bytes(f.size) else "${Messages.bytes(f.bytes)} (size was unknown)"
            val status = Messages.fileState(f.state, role)
            FileLine(f.saved?.displayName ?: f.name, "$status · $size")
            val saved = f.saved
            if (saved != null && f.state == FileState.SAVED && role == Role.RECEIVE) {
                Text("Saved to ${saved.destinationLabel}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    TextButton(onClick = { FileActions.open(context, saved.uri.toUri(), saved.mimeType) }) { Text("Open") }
                    TextButton(onClick = { FileActions.share(context, saved.uri.toUri(), saved.mimeType) }) { Text("Share") }
                }
            }
        }
    }
}

/** Renders whichever in-progress or final state the shared controller is in. Returns false if idle. */
@Composable
fun activeTransfer(state: TransferUiState, onCancel: () -> Unit, onDone: () -> Unit, onRetry: (() -> Unit)?): Boolean {
    when (val p = state.phase) {
        Phase.Connecting -> BusyCard("Connecting…", "Reaching the receiver over ${state.transport?.label}.", onCancel = onCancel)
        Phase.Verifying -> BusyCard("Verifying…", if (state.role == Role.SEND) "Checking that this is the receiver you scanned." else "A sender connected. Checking its invitation.", onCancel = onCancel)
        Phase.AwaitingAcceptance -> BusyCard("Waiting for acceptance", "${state.peerName ?: "The receiver"} needs to accept the files on their phone.", state.verifiedCode, onCancel)
        is Phase.Transferring -> ProgressCard(state, p.progress, saving = false, onCancel = onCancel)
        is Phase.Saving -> ProgressCard(state, p.progress, saving = true, onCancel = onCancel)
        is Phase.Finished -> ResultCard(p.outcome, onDone, onRetry)
        else -> return false
    }
    return true
}
