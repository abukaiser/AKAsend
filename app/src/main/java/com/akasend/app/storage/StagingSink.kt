package com.akasend.app.storage

import com.akasend.app.protocol.IncomingFile
import com.akasend.app.protocol.IncomingSink
import com.akasend.app.protocol.OfferedFile
import com.akasend.app.protocol.SavedLocation
import com.akasend.app.protocol.StorageFullException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/** Exposes a verified, fully written staged file at its final destination. */
fun interface Committer {
    /**
     * Must either expose a complete copy of [staged] under (a de-duplicated variant of) [safeName]
     * and return its location, or throw and leave nothing behind.
     */
    @Throws(IOException::class)
    fun commit(staged: File, safeName: String, mimeType: String): SavedLocation
}

/**
 * Receiver storage: every incoming file is first written to a private staging directory
 * (not visible to other apps, excluded from backup). Only after the session verified size and
 * SHA-256 is [IncomingFile.commit] called to move/export it to the destination.
 */
class StagingSink(
    private val stagingDir: File,
    private val usableSpace: () -> Long,
    private val committer: Committer,
    /** True when committing makes a second copy (e.g. export to a user-selected folder). */
    private val commitCopies: Boolean,
    private val mimeForName: (String) -> String,
    private val reserveBytes: Long = DEFAULT_RESERVE,
) : IncomingSink {

    override fun hasSpaceFor(files: List<OfferedFile>): Boolean {
        val known = files.filter { it.sizeKnown }.map { it.size }
        val required = if (commitCopies) (known.maxOrNull() ?: 0L) else known.sum()
        return required + reserveBytes <= usableSpace()
    }

    override fun begin(index: Int, file: OfferedFile): IncomingFile {
        if (!stagingDir.exists() && !stagingDir.mkdirs()) throw IOException("Cannot create staging area")
        if (usableSpace() < reserveBytes) throw StorageFullException()
        val staged = File(stagingDir, UUID.randomUUID().toString() + ".part")
        val safeName = FileNames.sanitize(file.name)
        return Staged(staged, safeName)
    }

    private inner class Staged(private val staged: File, private val safeName: String) : IncomingFile {
        private val fos = FileOutputStream(staged)
        private val out = BufferedOutputStream(fos, 128 * 1024)
        private var sinceCheck = 0L
        private var closed = false

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            sinceCheck += length
            if (sinceCheck >= CHECK_EVERY) {
                sinceCheck = 0
                if (usableSpace() < reserveBytes) throw StorageFullException()
            }
            try {
                out.write(buffer, offset, length)
            } catch (e: IOException) {
                if (e.message?.contains("ENOSPC") == true || e.message?.contains("No space", ignoreCase = true) == true) {
                    throw StorageFullException()
                }
                throw e
            }
        }

        private fun closeStream() {
            if (closed) return
            closed = true
            out.flush()
            fos.fd.sync()
            out.close()
        }

        override fun commit(): SavedLocation {
            try {
                closeStream()
                return committer.commit(staged, safeName, mimeForName(safeName))
            } finally {
                staged.delete()
            }
        }

        override fun discard() {
            runCatching { if (!closed) { closed = true; out.close() } }
            staged.delete()
        }
    }

    companion object {
        const val DEFAULT_RESERVE = 64L * 1024 * 1024
        private const val CHECK_EVERY = 8L * 1024 * 1024

        /** Removes leftovers of interrupted transfers (e.g. after process death). */
        fun clearStaging(stagingDir: File) {
            stagingDir.listFiles()?.forEach { it.delete() }
        }
    }
}

/** Commits by atomic rename into a directory on the same filesystem (the app-managed destination). */
class DirectoryCommitter(
    private val dir: File,
    private val label: String,
    private val uriFor: (File) -> String,
) : Committer {
    override fun commit(staged: File, safeName: String, mimeType: String): SavedLocation {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create destination")
        val target: File
        synchronized(LOCK) {
            // Reserve a unique name atomically; never overwrite an existing file.
            var candidate: File
            var attempts = 0
            do {
                candidate = File(dir, FileNames.unique(safeName) { File(dir, it).exists() })
                attempts++
            } while (!candidate.createNewFile() && attempts < 100)
            target = candidate
        }
        if (!staged.renameTo(target)) {
            target.delete()
            throw IOException("Could not move file into place")
        }
        return SavedLocation(target.name, uriFor(target), label, mimeType)
    }

    companion object {
        private val LOCK = Any()
    }
}
