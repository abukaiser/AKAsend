package com.akasend.app.storage

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.akasend.app.protocol.IncomingSink
import com.akasend.app.protocol.SavedLocation
import com.akasend.app.protocol.StorageFullException
import java.io.File
import java.io.IOException

/** Where received files go after verification. */
sealed interface Destination {
    data object AppStorage : Destination
    data class Folder(val treeUri: Uri) : Destination
}

class AndroidStorage(private val context: Context) {
    val stagingDir = File(context.noBackupFilesDir, "staging")
    val receivedDir = File(context.filesDir, "received")
    private val authority = context.packageName + ".files"

    fun usableSpace(): Long = try { StatFs(context.noBackupFilesDir.path).availableBytes } catch (_: Exception) { 0L }

    fun mimeFor(name: String): String {
        val ext = FileNames.extension(name)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    fun appStorageLabel() = "AKAsend storage"

    fun folderLabel(treeUri: Uri): String = try {
        val doc = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Selected folder"
    } catch (_: Exception) {
        "Selected folder"
    }

    fun hasFolderAccess(treeUri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission && it.isReadPermission }

    private fun appCommitter() = DirectoryCommitter(receivedDir, appStorageLabel()) {
        FileProvider.getUriForFile(context, authority, it).toString()
    }

    fun sink(destination: Destination): IncomingSink = when (destination) {
        Destination.AppStorage -> StagingSink(stagingDir, ::usableSpace, appCommitter(), commitCopies = false, mimeForName = ::mimeFor)
        is Destination.Folder -> StagingSink(
            stagingDir, ::usableSpace,
            FallbackCommitter(SafCommitter(context.contentResolver, destination.treeUri, folderLabel(destination.treeUri)), appCommitter()),
            commitCopies = true, mimeForName = ::mimeFor,
        )
    }

    fun clearStaging() = StagingSink.clearStaging(stagingDir)

    /** Whether a previously saved item can still be opened (file deleted or folder access revoked?). */
    fun isAvailable(uri: Uri): Boolean = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { it.moveToFirst() } == true
    } catch (_: Exception) {
        false
    }
}

/**
 * Exports a verified staged file into a user-selected folder through the Storage Access Framework.
 * Document providers generally have no atomic rename, so the document is created, filled, and
 * deleted again if anything fails — no partial file is left behind where the provider allows deletion.
 */
class SafCommitter(private val resolver: ContentResolver, private val treeUri: Uri, private val label: String) : Committer {
    override fun commit(staged: File, safeName: String, mimeType: String): SavedLocation {
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val existing = childNames()
        val name = FileNames.unique(safeName) { it in existing }
        val doc = try {
            DocumentsContract.createDocument(resolver, parent, mimeType, name)
        } catch (e: Exception) {
            throw IOException("Cannot create file in folder", e)
        } ?: throw IOException("Folder refused new file")
        try {
            val out = resolver.openOutputStream(doc, "w") ?: throw IOException("Cannot write to folder")
            out.use { o -> staged.inputStream().use { it.copyTo(o, 256 * 1024) } }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, doc) }
            if (e.message?.contains("ENOSPC") == true || e.message?.contains("No space", true) == true) throw StorageFullException()
            throw if (e is IOException) e else IOException("Export failed", e)
        }
        val finalName = runCatching {
            resolver.query(doc, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: name
        return SavedLocation(finalName, doc.toString(), label, mimeType)
    }

    private fun childNames(): Set<String> = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            buildSet { while (c.moveToNext()) c.getString(0)?.let(::add) }
        } ?: emptySet()
    } catch (_: Exception) {
        emptySet()
    }
}

/** Uses [primary]; if it fails for a reason other than low storage, saves via [fallback] instead and says so. */
class FallbackCommitter(private val primary: Committer, private val fallback: Committer) : Committer {
    override fun commit(staged: File, safeName: String, mimeType: String): SavedLocation = try {
        primary.commit(staged, safeName, mimeType)
    } catch (e: StorageFullException) {
        throw e
    } catch (e: Exception) {
        val loc = fallback.commit(staged, safeName, mimeType)
        loc.copy(destinationLabel = loc.destinationLabel + " (selected folder was unavailable)")
    }
}
