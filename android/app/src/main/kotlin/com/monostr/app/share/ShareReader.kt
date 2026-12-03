package com.monostr.app.share

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.monostr.app.ui.compose.ReceivedImages
import com.monostr.nostr.model.NoteMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** What the intent names, nothing read yet. Any other shape of extras gives an empty result, never an exception. */
data class RawShare(val text: CharSequence?, val uris: List<Uri>)

/**
 * Reads another app's share for [SharedIntake]. Everything in it is untrusted: only the shapes Android documents for
 * `SEND` and `SEND_MULTIPLE` count, the types come from the resolver, and the pictures are copied while the read grant lasts.
 */
object ShareReader {
    fun raw(action: String?, text: CharSequence?, stream: Any?, streams: List<Any?>?, max: Int): RawShare = when (action) {
        Intent.ACTION_SEND -> RawShare(text, listOfNotNull(stream as? Uri).take(max))
        // a sequence: a huge list costs no more than its first max URIs; one URI named twice is one tile
        Intent.ACTION_SEND_MULTIPLE -> RawShare(text, streams.orEmpty().asSequence().filterIsInstance<Uri>().distinct().take(max).toList())
        else -> RawShare(null, emptyList())
    }

    /** The longest a share is read before Monostr opens without its media; a var for the device test. */
    @VisibleForTesting internal var limitMs = 8_000L

    /**
     * [read] within [limitMs]: past it Monostr opens with the shared text alone and says its media could not be read, at once. A
     * provider blocked in a binder call cannot be interrupted, so the read goes on in its own scope (the activity that waits
     * for it finishes); whatever it still copies is released when it ends.
     */
    suspend fun readWithin(raw: RawShare, resolver: ContentResolver, ownPackage: String, dir: File, limit: Long = limitMs): PendingShare {
        val lock = Any()
        var handed: PendingShare? = null // both guarded by lock
        var givenUp = false
        val done = CompletableDeferred<Unit>()
        val job = CoroutineScope(Dispatchers.IO).launch {
            try {
                val share = read(raw, resolver, ownPackage, dir)
                val kept = synchronized(lock) { if (!givenUp) handed = share; !givenUp }
                if (!kept) SharedIntake.releaseAll(share) { ReceivedImages.release(it, dir) }
                done.complete(Unit)
            } catch (e: Throwable) { // read released its own copies
                done.completeExceptionally(e)
            }
        }
        // from here on nothing the read finishes is handed over; what it handed over already is returned
        fun giveUp(): PendingShare? = synchronized(lock) { givenUp = true; handed }.also { job.cancel() }
        try {
            withTimeoutOrNull(limit) { done.await() }
        } catch (e: CancellationException) { // the waiting activity went away first
            giveUp()?.let { share -> SharedIntake.releaseAll(share) { ReceivedImages.release(it, dir) } }
            throw e
        }
        giveUp()?.let { return it }
        Log.w(TAG, "share not read within $limit ms")
        return PendingShare(SharedIntake.text(raw.text), emptyList(), dropped = raw.uris.isNotEmpty(), unreadable = raw.uris.isNotEmpty())
    }

    /**
     * Types from the resolver, selection, copies; called off the main thread. On any failure, cancellation included, no copy
     * is left. No context switch of its own: a cancellation on the way back out of one would lose a finished read's copies.
     */
    suspend fun read(raw: RawShare, resolver: ContentResolver, ownPackage: String, dir: File): PendingShare {
        val items = ArrayList<SharedItem>()
        try {
            var dropped = false
            // another app's item whose type or bytes could not be read (no grant, a failing provider): said apart from the limit
            var unreadable = false
            val found = ArrayList<Found>()
            for (uri in raw.uris) {
                currentCoroutineContext().ensureActive()
                val foreign = ReceivedImages.foreignContent(uri.scheme, uri.authority, ownPackage)
                val type = if (foreign) typeOf(resolver, uri) else null
                val kind = SharedIntake.kind(uri.scheme, uri.authority, type, ownPackage)
                if (kind == null || type == null) {
                    dropped = true
                    if (foreign && type == null) unreadable = true
                } else {
                    found += Found(uri, kind, type)
                }
            }
            val (picked, left) = SharedIntake.select(found.map { it.kind }, NoteMedia.MAX_ATTACH)
            if (left) dropped = true
            for (i in picked) {
                currentCoroutineContext().ensureActive()
                val (uri, kind, type) = found[i]
                if (kind == SharedIntake.Kind.VIDEO) {
                    // the read grant is handed on to MainActivity with the intent that brings it forward (ShareActivity), so the
                    // video is read from its source at «Upload»; a copy of a video of a few hundred MB would only cost time and space
                    items += SharedItem(uri.toString(), video = true)
                    continue
                }
                val copy = copyOf(resolver, uri, type, dir)
                if (copy == null) {
                    dropped = true
                    unreadable = true
                } else {
                    items += SharedItem(ReceivedImages.source(copy), video = false)
                }
            }
            currentCoroutineContext().ensureActive()
            return PendingShare(SharedIntake.text(raw.text), items, dropped, unreadable)
        } catch (e: Throwable) {
            items.forEach { runCatching { ReceivedImages.release(it.source, dir) } }
            throw e
        }
    }

    /** A provider that throws (a revoked grant, a hostile app) gives no type. */
    private fun typeOf(resolver: ContentResolver, uri: Uri): String? = try {
        resolver.getType(uri)
    } catch (e: Exception) {
        Log.w(TAG, "type not read (${e.javaClass.simpleName})")
        null
    }

    private data class Found(val uri: Uri, val kind: SharedIntake.Kind, val type: String)

    /** Too large or unreadable: null, and nothing is left in [dir]. */
    private fun copyOf(resolver: ContentResolver, uri: Uri, type: String, dir: File): File? = try {
        resolver.openInputStream(uri)?.use { ReceivedImages.copy(it, type, dir) }
    } catch (e: Exception) {
        Log.w(TAG, "picture not copied (${e.javaClass.simpleName})")
        null
    }

    /** One tag for everything of a share in the log. */
    private const val TAG = "ShareActivity"
}
