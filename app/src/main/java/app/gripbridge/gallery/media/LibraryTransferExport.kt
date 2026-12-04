package app.gripbridge.gallery.media

import android.content.Context
import app.gripbridge.gallery.media.history.ImportHistoryEntry
import app.gripbridge.gallery.media.history.ImportHistoryRepository
import app.gripbridge.gallery.media.history.SqliteImportHistoryStore
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Produces the version 1 transfer consumed by Cameraderie. Originals remain in their current folders. */
internal object LibraryTransferExport {
    private const val MAX_RECEIPTS = 10_000
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val sha256 = Regex("[0-9a-f]{64}")

    fun create(context: Context): ByteArray {
        val history = ImportHistoryRepository.get(context)
        val store = history.store as SqliteImportHistoryStore
        val queue = GalleryQueueJournal(File(context.noBackupFilesDir, "action6-download-queue.json"))
        return encode(store, history.list(), queue.read())
    }

    internal fun encode(
        store: SqliteImportHistoryStore,
        entries: List<ImportHistoryEntry>,
        jobs: List<GalleryDownloadQueue.Job>,
    ): ByteArray {
        val receipts = JSONArray()
        for (entry in entries) {
            val receipt = entry.receipt ?: continue
            val name = receipt.displayName?.takeIf(String::isNotBlank) ?: entry.draft.displayName
            if (receipt.sha256 == null || !validName(name)) continue
            val draft = store.encode(entry.draft).apply {
                remove("uri")
                remove("folderTree")
            }
            val metadata = store.encode(receipt).apply { remove("verifiedFolderFile") }
            receipts.put(JSONObject()
                .put("draft", draft)
                .put("receipt", metadata)
                .putOpt("completed", entry.completedAt)
                .putOpt("completionKind", entry.completionKind?.name))
            check(receipts.length() <= MAX_RECEIPTS)
        }

        val queue = JSONArray()
        for (job in jobs) {
            val source = job.source
            if (!job.state.pending || !sha256.matches(job.camera) || !sha256.matches(source.identity) ||
                !validName(source.name) || source.bytes <= 0) continue
            queue.put(JSONObject()
                .put("camera", job.camera)
                .put("file", source.identity)
                .put("name", source.name)
                .put("bytes", source.bytes)
                .put("storage", source.store.name))
        }
        return JSONObject()
            .put("format", "opengrip-library-transfer")
            .put("version", 1)
            .put("receipts", receipts)
            .put("queue", queue)
            .toString().toByteArray(Charsets.UTF_8).also { check(it.size <= MAX_BYTES) }
    }

    private fun validName(name: String) = name.length in 1..255 && name != "." && name != ".." &&
        name.none { it == '/' || it == '\\' || it.isISOControl() }
}
