package com.akasend.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast

/** User-initiated actions only. Received files are never opened or installed automatically. */
object FileActions {
    fun open(context: Context, uri: Uri, mime: String?) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime ?: "application/octet-stream")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("", uri)
        }
        launch(context, Intent.createChooser(intent, "Open with"), "No app on this phone can open this file type.")
    }

    fun share(context: Context, uri: Uri, mime: String?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime ?: "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("", uri)
        }
        launch(context, Intent.createChooser(intent, "Share"), "No app available to share with.")
    }

    fun openWifiSettings(context: Context) =
        launch(context, Intent(Settings.Panel.ACTION_WIFI), null) || launch(context, Intent(Settings.ACTION_WIFI_SETTINGS), "Open Wi-Fi settings manually.")

    fun openBluetoothSettings(context: Context) =
        launch(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Open Bluetooth settings manually.")

    fun openAppSettings(context: Context) =
        launch(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)), null)

    private fun launch(context: Context, intent: Intent, failure: String?): Boolean = try {
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent); true
    } catch (_: ActivityNotFoundException) {
        failure?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }; false
    } catch (_: SecurityException) {
        failure?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }; false
    }
}
