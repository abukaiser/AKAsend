package com.akasend.app.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import com.akasend.app.BuildConfig
import com.akasend.app.R
import com.akasend.app.update.AppInfo
import com.akasend.app.update.UpdateInfo
import com.akasend.app.update.UpdateManager
import com.akasend.app.update.VersionNotes
import com.akasend.app.update.WHATS_NEW
import com.akasend.app.update.compareVersions
import com.akasend.app.ui.Route
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.SurfaceCard

private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1_048_576.0)

/** Settings → Updates: check for updates, update inside the app, automatic check, version history. */
@Composable
fun UpdatesSection(
    state: UpdateManager.State,
    autoCheck: Boolean,
    onAutoCheck: (Boolean) -> Unit,
    updates: UpdateManager,
    onOpen: (Route) -> Unit,
) {
    val context = LocalContext.current
    val info = state.info
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SurfaceCard {
            SectionTitle("App version")
            Text("You have version ${BuildConfig.VERSION_NAME}" + if (BuildConfig.DEBUG) " (test build)" else "", style = MaterialTheme.typography.bodyLarge)

            Spacer(Modifier.size(8.dp))
            if (state.checking) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Checking…")
                }
            } else if (state.progress == null) {
                OutlinedButton(onClick = updates::check, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Check for updates")
                }
            }

            if (state.upToDate && info != null && !info.hasUpdate) {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("You have the latest version (${info.current}).", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (info?.hasUpdate == true) {
                Text("Version ${info.latest} is available", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
                UpdateActions(state, info, updates)
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            }
        }

        SurfaceCard {
            SettingSwitch(
                autoCheck, "Check automatically",
                "When AKAsend opens, ask GitHub (github.com) if there is a new version. This is AKAsend's only internet use; transfers never use the internet.",
                onAutoCheck,
            )
        }

        SettingsGroup {
            ListRow(painterResource(R.drawable.ic_history), "Version history", "What changed in each version") { onOpen(Route.VERSION_HISTORY) }
            ListRow(painterResource(R.drawable.ic_download), "All versions on GitHub", "Opens ${AppInfo.RELEASES_URL.removePrefix("https://")}") {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, AppInfo.RELEASES_URL.toUri())) }
            }
        }
    }
}

/** Update to version X → progress → Install. Shared by the Updates page and the popup. */
@Composable
fun UpdateActions(state: UpdateManager.State, info: UpdateInfo, updates: UpdateManager) {
    val context = LocalContext.current
    val apk = info.apk ?: return
    val progress = state.progress
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            progress != null -> {
                val pct = (progress * 100).toInt()
                Text("Downloading version ${info.latest}… $pct% of ${mb(apk.size)}", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Downloading, $pct percent" },
                )
                Text("Keep AKAsend open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.ready != null -> {
                Text("Downloaded and checked. Tap Install, then Install (or Update) on the Android screen. Your settings and history stay.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { updates.install(context) }, modifier = Modifier.fillMaxWidth()) { Text("Install version ${info.latest}") }
                TextButton(onClick = { updates.openInstallPermission(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Allow installing updates")
                }
            }
            else -> {
                Text("Downloads ${mb(apk.size)} in the app, then Android asks you to install it. Your settings and history stay.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { updates.download { updates.install(context) } }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.error != null) "Try again" else "Update to version ${info.latest}")
                }
            }
        }
    }
}

/**
 * "Update available" popup after the automatic check on start: Update now (download with
 * progress, then Android's installer) or Later (not asked again until AKAsend is opened again).
 */
@Composable
fun UpdateAvailableDialog(state: UpdateManager.State, updates: UpdateManager) {
    val info = state.info ?: return
    val downloading = state.progress != null
    AlertDialog(
        onDismissRequest = { if (!downloading) updates.later() },
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Filled.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Update available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Version ${info.latest} of AKAsend is ready. You have ${info.current}.", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                UpdateActions(state, info, updates)
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {},
        dismissButton = { if (!downloading) TextButton(onClick = updates::later) { Text("Later") } },
    )
}

/** Shown once when AKAsend starts on a newer version than last time, with what's new. */
@Composable
fun UpdatedNoticeDialog(from: String, notes: List<VersionNotes>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary) },
        title = { Text("AKAsend was updated") },
        text = {
            Column(Modifier.widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("You now have version ${BuildConfig.VERSION_NAME} (before: $from).")
                if (notes.isNotEmpty()) {
                    Text("What's new", fontWeight = FontWeight.SemiBold)
                    notes.flatMap { it.items }.forEach { Bullet(it) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

/** Settings → Updates → Version history. */
@Composable
fun VersionHistoryScreen() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WHATS_NEW.forEach { v ->
            SurfaceCard {
                val current = compareVersions(v.version, BuildConfig.VERSION_NAME) == 0
                SectionTitle("Version ${v.version}" + if (current) " (installed)" else "")
                v.items.forEach { Bullet(it) }
            }
        }
    }
}

@Composable
fun Bullet(text: String) {
    Row {
        Text("•", color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
