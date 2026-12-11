package com.akasend.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akasend.app.R
import com.akasend.app.transfer.Direction
import com.akasend.app.transfer.HistoryEntry
import com.akasend.app.transfer.TransferUiState
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.StatusCard
import com.akasend.app.ui.components.SurfaceCard
import com.akasend.app.ui.components.Tone

@Composable
fun HomeScreen(
    active: TransferUiState,
    recent: List<HistoryEntry>,
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onOpenActive: () -> Unit,
    onHistory: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.padding(top = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painterResource(R.drawable.akasend_logo), contentDescription = null,
                    modifier = Modifier.height(56.dp).padding(end = 12.dp),
                )
                Text("AKAsend", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { heading() })
            }
            Text("Send files directly between phones over Wi-Fi or Bluetooth. No internet, accounts or cloud.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (active.isActive) {
            StatusCard(Tone.INFO, "In progress", "A transfer is running", "Tap to view its progress.") {
                Button(onClick = onOpenActive) { Text("View transfer") }
            }
        }
        BigAction(painterResource(R.drawable.ic_upload), "Send", "Choose files and send them to another phone", onSend)
        BigAction(painterResource(R.drawable.ic_download), "Receive", "Show a code so the other phone can send to you", onReceive)

        if (recent.isNotEmpty()) {
            SurfaceCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Recent activity", Modifier.weight(1f))
                    TextButton(onClick = onHistory) { Text("See all") }
                }
                recent.take(3).forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider()
                    HistorySummaryLine(e)
                }
            }
        }
    }
}

@Composable
private fun BigAction(icon: androidx.compose.ui.graphics.painter.Painter, title: String, subtitle: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.buttonColors(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(36.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun HistorySummaryLine(e: HistoryEntry) {
    val verb = if (e.direction == Direction.SENT) "Sent" else "Received"
    val names = e.files.joinToString(", ") { it.savedName ?: it.name }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("$verb · ${statusLabel(e)} · ${e.transport}", style = MaterialTheme.typography.labelLarge)
        Text(names, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(formatTime(e.timestamp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
