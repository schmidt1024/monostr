package com.monostr.app.data

import com.monostr.app.media.MediaUploader
import com.monostr.app.media.UploadedMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** What the article editor keeps of an unsent article. Stays on this device, one file per draft. */
@Serializable
data class ArticleDraft(
    val identifier: String,
    val title: String = "",
    val summary: String = "",
    val hashtags: String = "",
    val body: String = "",
    val cover: UploadedMedia? = null,
    /** A foreign cover kept on an edit. */
    val coverUrl: String? = null,
    val pictures: List<UploadedMedia> = emptyList(),
    /** Epoch seconds of the last save. */
    val updatedAt: Long,
    val baseEventId: String? = null,
    val baseTags: List<List<String>>? = null,
    val baseCreatedAt: Long? = null,
    /** The event a send no relay accepted produced, and the hash of the content it carried. */
    val pendingEventId: String? = null,
    val pendingHash: String? = null,
) {
    /** Blank title, blank body and no cover: nothing to keep. */
    val isEmpty: Boolean get() = title.isBlank() && body.isBlank() && cover == null && coverUrl == null

    val isEdit: Boolean get() = baseEventId != null

    /** The pictures uploaded for this draft: its cover and the body's. */
    val uploads: List<UploadedMedia> get() = pictures + listOfNotNull(cover)

    /** Over what a send publishes; the save time is not part of it. */
    fun contentHash(): String {
        val text = listOf(title, summary, hashtags, body, cover?.url ?: coverUrl.orEmpty()).joinToString("\u0000")
        return sha256Hex(text)
    }
}

private fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

/** Removes [draft] and asks the server to delete its fresh uploads; [MediaUploader.discard] keeps what a published event shows. */
suspend fun discardArticleDraft(store: ArticleDraftStore, pubkey: String, draft: ArticleDraft, uploader: MediaUploader) {
    store.remove(pubkey, draft.identifier)
    draft.uploads.forEach(uploader::discard)
}

/** The SHA-256s of every upload [pubkey]'s article drafts name: their covers and the body's pictures. */
suspend fun ArticleDraftStore.uploadHashes(pubkey: String): List<String> = list(pubkey).flatMap { d -> d.uploads.map { it.sha256 } }

/** Drafts of articles per account. A draft is never lost to a half write and never read by another account. */
interface ArticleDraftStore {
    /** Newest `updatedAt` first; unreadable files are skipped. */
    suspend fun list(pubkey: String): List<ArticleDraft>
    suspend fun load(pubkey: String, identifier: String): ArticleDraft?
    /** Writes [draft]; an empty one removes its file instead. */
    suspend fun save(pubkey: String, draft: ArticleDraft)
    suspend fun remove(pubkey: String, identifier: String)
    /** Removes every draft file of [pubkey] (also unreadable ones); returns the readable ones removed. */
    suspend fun removeAll(pubkey: String): List<ArticleDraft>
}

/**
 * `<account dir>/article-drafts/<identifier>.json` below [privateDir] (`noBackupFilesDir`: drafts are not backed up).
 * A write goes to `<name>.tmp`, is synced to the disk and renamed, so the file is never empty or half written; a failed
 * write leaves the previous file as it was.
 */
class FileArticleDraftStore(private val privateDir: File, private val io: CoroutineDispatcher) : ArticleDraftStore {
    /** One writer at a time: two saves of one draft would share a temp file. */
    private val lock = Mutex()

    private fun dir(pubkey: String) = File(accountDir(privateDir, pubkey), DIR)

    // a foreign `d` tag can be anything: only a plain identifier names the file itself, the rest its hash
    private fun file(pubkey: String, identifier: String): File {
        val name = if (isPlain(identifier)) identifier else sha256Hex(identifier)
        return File(dir(pubkey), "$name.json")
    }

    private fun isPlain(identifier: String) =
        identifier.length in 1..MAX_ID && identifier.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }

    private fun read(f: File): ArticleDraft? =
        try {
            json.decodeFromString(ArticleDraft.serializer(), f.readText())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    override suspend fun list(pubkey: String): List<ArticleDraft> = withContext(io) {
        dir(pubkey).listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            .mapNotNull(::read).sortedByDescending { it.updatedAt }
    }

    override suspend fun load(pubkey: String, identifier: String): ArticleDraft? = withContext(io) {
        file(pubkey, identifier).takeIf { it.isFile }?.let(::read)
    }

    override suspend fun save(pubkey: String, draft: ArticleDraft) {
        if (draft.isEmpty) return remove(pubkey, draft.identifier)
        withContext(io) {
            lock.withLock {
                val f = file(pubkey, draft.identifier)
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                try {
                    // synced before the rename: a power loss right after it must not leave an empty file in the draft's place
                    FileOutputStream(tmp).use { out ->
                        out.write(json.encodeToString(ArticleDraft.serializer(), draft).toByteArray())
                        out.fd.sync()
                    }
                    if (!tmp.renameTo(f)) throw IOException("rename failed")
                } catch (e: Throwable) {
                    tmp.delete()
                    throw e
                }
            }
        }
    }

    override suspend fun remove(pubkey: String, identifier: String) {
        withContext(io) { lock.withLock { file(pubkey, identifier).delete() } }
    }

    override suspend fun removeAll(pubkey: String): List<ArticleDraft> = withContext(io) {
        lock.withLock {
            val files = dir(pubkey).listFiles().orEmpty()
            val removed = files.filter { it.name.endsWith(".json") }.mapNotNull(::read)
            files.forEach { it.delete() }
            removed
        }
    }

    private companion object {
        const val DIR = "article-drafts"
        const val MAX_ID = 64
        val json = Json { ignoreUnknownKeys = true }
    }
}
