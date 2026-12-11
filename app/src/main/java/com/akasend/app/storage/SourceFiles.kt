package com.akasend.app.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.akasend.app.protocol.Limits
import com.akasend.app.protocol.OutgoingFile
import java.io.IOException
import java.io.InputStream

/** A file the user picked or shared to AKAsend. Only metadata is read until sending starts. */
data class SelectedFile(
    val uri: Uri,
    val name: String,
    /** null when the provider does not report a size. */
    val size: Long?,
    val mimeType: String,
    val available: Boolean,
)

object SourceFiles {
    fun describe(resolver: ContentResolver, uri: Uri): SelectedFile {
        var name: String? = null
        var size: Long? = null
        var available = true
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si).takeIf { it >= 0 }
                }
            }
        } catch (_: SecurityException) {
            available = false
        } catch (_: Exception) {
            // Some providers do not support query(); the file may still be readable.
        }
        if (size == null && available) {
            size = try {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { l -> l >= 0 } }
            } catch (_: SecurityException) {
                available = false; null
            } catch (_: Exception) {
                null
            }
        }
        val mime = try { resolver.getType(uri) } catch (_: Exception) { null } ?: "application/octet-stream"
        val display = name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
        return SelectedFile(uri, display, size, mime, available)
    }

    /** Re-checks that the app can still open the file (URI grants can expire). */
    fun isReadable(resolver: ContentResolver, uri: Uri): Boolean = try {
        resolver.openInputStream(uri)?.use { true } ?: false
    } catch (_: Exception) {
        false
    }

    fun outgoing(resolver: ContentResolver, f: SelectedFile): OutgoingFile = object : OutgoingFile {
        override val name = f.name
        override val size = f.size ?: Limits.UNKNOWN_SIZE
        override val mimeType = f.mimeType
        override fun open(): InputStream = try {
            resolver.openInputStream(f.uri) ?: throw IOException("File unavailable")
        } catch (e: SecurityException) {
            throw IOException("Permission to read the file was revoked", e)
        }
    }
}
