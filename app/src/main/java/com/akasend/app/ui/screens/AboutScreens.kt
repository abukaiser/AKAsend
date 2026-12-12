package com.akasend.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.akasend.app.BuildConfig
import com.akasend.app.R
import com.akasend.app.ui.Route
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.SurfaceCard
import com.akasend.app.update.AppInfo
import kotlinx.coroutines.launch

/** About AKAsend: what the app does, privacy, link to the developer. */
@Composable
fun AboutScreen(onOpen: (Route) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.akasend_logo), contentDescription = null, modifier = Modifier.height(88.dp))
            Text("AKAsend", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Text("Version ${BuildConfig.VERSION_NAME}" + if (BuildConfig.DEBUG) " · test build" else "",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Send files directly between two Android phones over Wi-Fi or Bluetooth. No internet, accounts or cloud.",
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        }

        SurfaceCard {
            SectionTitle("What AKAsend does")
            Feature("Wi-Fi or Bluetooth", "Send over the same Wi-Fi network (no internet needed) or Bluetooth Classic, even with Wi-Fi and mobile data off.")
            Feature("Scan to connect", "The receiver shows a one-time QR code; the sender scans it. Nobody else can join the transfer.")
            Feature("Accept or decline", "The receiver sees the sender's name, the file names and the total size before anything is saved.")
            Feature("Checked files", "Every file is checked with SHA-256 on both phones and only saved when it arrived complete.")
            Feature("Share from any app", "Use Share → AKAsend in your gallery or file manager.")
        }

        SurfaceCard {
            SectionTitle("Your data")
            Text(
                "Transfers are encrypted with TLS 1.3 and go only between the two phones. There are no accounts, analytics, ads, " +
                    "cloud storage or relay servers. Transfer history stays on this phone and is excluded from backups. " +
                    "The only internet use is the update check against GitHub, which you can turn off in Settings → Updates.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        SurfaceCard(Modifier.clickable { onOpen(Route.ABOUT_DEVELOPER) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DeveloperPhoto(56)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("About the developer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Developed by: ${AppInfo.DEVELOPER_NAME}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Footer()
    }
}

/** About the developer: photo, name and contact. Details live in update/AppInfo.kt. */
@Composable
fun AboutDeveloperScreen() {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var note by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SurfaceCard {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DeveloperPhoto(140)
                Text(buildDevBy(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                SelectionContainer {
                    Text("E-mail: ${AppInfo.DEVELOPER_EMAIL}", style = MaterialTheme.typography.bodyLarge)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("E-mail", AppInfo.DEVELOPER_EMAIL)))
                            note = "E-mail address copied"
                        }
                    }) { Text("Copy e-mail") }
                }
                Button(onClick = {
                    val subject = Uri.encode("AKAsend ${BuildConfig.VERSION_NAME}")
                    try {
                        context.startActivity(Intent(Intent.ACTION_SENDTO, "mailto:${AppInfo.DEVELOPER_EMAIL}?subject=$subject".toUri()))
                    } catch (_: ActivityNotFoundException) {
                        note = "No e-mail app found. Write to ${AppInfo.DEVELOPER_EMAIL}"
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Email, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Send an e-mail")
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        Footer()
    }
}

private fun buildDevBy() = "Developed by: ${AppInfo.DEVELOPER_NAME}"

@Composable
private fun DeveloperPhoto(sizeDp: Int) {
    Image(
        painterResource(R.drawable.developer_photo),
        contentDescription = "Portrait of ${AppInfo.DEVELOPER_NAME}",
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(sizeDp.dp).clip(if (sizeDp > 80) CircleShape else RoundedCornerShape(12.dp))
            .border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), if (sizeDp > 80) CircleShape else RoundedCornerShape(12.dp)),
    )
}

@Composable
private fun Feature(title: String, text: String) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
