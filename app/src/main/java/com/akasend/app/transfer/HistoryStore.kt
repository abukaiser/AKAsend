package com.akasend.app.transfer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
enum class Direction { SENT, RECEIVED }

@Serializable
enum class HistoryStatus { IN_PROGRESS, COMPLETED, PARTIAL, DECLINED, CANCELED, FAILED, INTERRUPTED }

@Serializable
data class HistoryFile(
    val name: String,
    val size: Long,
    val bytes: Long,
    val state: String,
    /** Content URI of the saved copy (receiver only). Never a staging path. */
    val savedUri: String? = null,
    val savedName: String? = null,
    val destination: String? = null,
    val mimeType: String? = null,
)

/**
 * One transfer in local history. Contains file names, sizes, status, transport and time only —
 * never tokens, QR payloads, keys, addresses or file contents.
 */
@Serializable
data class HistoryEntry(
    val id: String,
    val timestamp: Long,
    val direction: Direction,
    val transport: String,
    val status: HistoryStatus,
    val peerName: String? = null,
    val detail: String? = null,
    val files: List<HistoryFile>,
) {
    val totalBytes: Long get() = files.sumOf { it.bytes }
}

/** Small JSON-file-backed history, written atomically. Excluded from backup by the manifest rules. */
class HistoryStore(dir: File) {
    private val file = File(dir, "history.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<HistoryEntry>> = _entries.asStateFlow()

    private fun load(): List<HistoryEntry> = try {
        if (file.exists()) json.decodeFromString<List<HistoryEntry>>(file.readText()) else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun save(list: List<HistoryEntry>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(list))
        tmp.renameTo(file)
        _entries.value = list
    }

    fun upsert(entry: HistoryEntry) = synchronized(lock) {
        val list = _entries.value.filterNot { it.id == entry.id }
        save((listOf(entry) + list).sortedByDescending { it.timestamp }.take(MAX_ENTRIES))
    }

    /** Called at startup: anything still IN_PROGRESS was cut off by process death. */
    fun markInterrupted() = synchronized(lock) {
        val list = _entries.value
        if (list.none { it.status == HistoryStatus.IN_PROGRESS }) return
        save(list.map {
            if (it.status == HistoryStatus.IN_PROGRESS) {
                it.copy(status = HistoryStatus.INTERRUPTED, detail = "The app was closed by the system during the transfer.",
                    files = it.files.map { f -> if (f.state == "SAVED") f else f.copy(state = "NOT_TRANSFERRED") })
            } else it
        })
    }

    fun clear() = synchronized(lock) { save(emptyList()) }

    companion object { const val MAX_ENTRIES = 200 }
}
