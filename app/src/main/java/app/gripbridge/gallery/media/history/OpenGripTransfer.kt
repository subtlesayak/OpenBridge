package app.gripbridge.gallery.media.history

import android.content.Context
import android.net.Uri
import app.gripbridge.gallery.media.GalleryDownloadQueue
import app.gripbridge.gallery.media.GalleryQueueJournal
import org.json.JSONArray
import org.json.JSONObject

/** User-selected transfer file. Existing files and receipts stay in place. */
internal object OpenGripTransfer {
    private const val FORMAT = "opengrip-library-transfer"
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_RECORDS = 10_000

    data class Result(val receipts: Int, val skipped: Int, val queue: Int)

    fun write(context: Context, target: Uri, cancelled: () -> Boolean): Result {
        val history = ImportHistoryRepository.get(context)
        history.reconcile(cancelled)
        val rows = history.list(cancelled)
        val store = history.store as SqliteImportHistoryStore
        val records = JSONArray()
        var skipped = 0
        for (entry in rows) {
            if (cancelled()) throw java.io.InterruptedIOException()
            val receipt = entry.receipt
            if (receipt?.sha256 == null) {
                skipped++
                continue
            }
            check(records.length() < MAX_RECORDS) { "Too many receipts for one transfer" }
            val draft = store.encode(entry.draft).apply {
                remove("uri")
                remove("folderTree")
                remove("scope")
            }
            val proof = store.encode(receipt).apply { remove("verifiedFolderFile") }
            records.put(JSONObject().put("draft", draft).put("receipt", proof)
                .putOpt("completed", entry.completedAt).putOpt("completionKind", entry.completionKind?.name))
        }
        val queue = JSONArray()
        GalleryQueueJournal.get(context).snapshot().filter { it.state in transferableStates }.forEach { job ->
            queue.put(JSONObject().put("camera", job.camera).put("file", job.source.identity)
                .put("name", job.source.name).put("bytes", job.source.bytes).put("storage", job.source.store.name))
        }
        val bytes = JSONObject().put("format", FORMAT).put("version", 1).put("receipts", records)
            .put("queue", queue).toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_BYTES) { "Transfer file is too large" }
        if (cancelled()) throw java.io.InterruptedIOException()
        checkNotNull(context.contentResolver.openOutputStream(target, "wt")).use { it.write(bytes) }
        return Result(records.length(), skipped, queue.length())
    }

    private val transferableStates = setOf(GalleryDownloadQueue.State.WAITING, GalleryDownloadQueue.State.RESUME,
        GalleryDownloadQueue.State.RESTART, GalleryDownloadQueue.State.REFRESH)
}
