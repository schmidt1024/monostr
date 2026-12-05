package com.monostr.app.media

import com.monostr.nostr.model.Note
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

/**
 * The one rule for "may this picture leave the media server?" (spec 4.3 and 8): only the configured
 * server, only an address that names its SHA-256, and never while another own note in the local
 * database or the own profile still shows it. The local database does not know every own note;
 * the rest is an accepted risk (spec 12).
 */
class OwnPictures(
    private val server: StateFlow<String>,
    /** The user's own notes in the local database. */
    private val ownNotes: suspend () -> List<Note>,
    /** The fields of the own kind 0 as published now; null when they could not be read (not the same as "none"). */
    private val profileFields: suspend () -> Map<String, String>?,
    private val delete: suspend (server: String, sha256: String) -> Unit,
    /** Spec 2026-10-16 §8: the SHA-256s the account's stored drafts name; they protect their pictures too. */
    private val draftPictures: suspend () -> Collection<String> = { emptyList() },
    /** The picture and banner of the own kind 0 stored in the local database (no network), for [published]. */
    private val storedProfile: suspend () -> Collection<String> = { emptyList() },
) {
    /** The picture addresses of [note] that sit on the configured server. */
    fun candidates(note: Note): List<String> = note.media.map { it.url }.filter { sha256Of(it, server.value) != null }.distinct()

    /**
     * Deletes the blobs behind [urls] unless something still shows them; [exceptNoteId] is the note being
     * deleted, which does not protect its own pictures; a stored draft does (spec 2026-10-16 §8). Returns how
     * many deletes failed. A lookup that fails must never read as "nothing uses it": when the own notes, the
     * profile or the drafts cannot be read, nothing is deleted and every candidate counts as failed.
     */
    suspend fun remove(urls: List<String>, exceptNoteId: String? = null): Int {
        val base = server.value
        val hashes = urls.mapNotNull { sha256Of(it, base) }.distinct()
        if (hashes.isEmpty()) return 0
        // the hash, not the address: the same blob may be named with another extension
        val inUse = try {
            val fields = profileFields() ?: return hashes.size
            ownNotes().filter { it.id != exceptNoteId }.map(::shows) + fields.values.map { it.lowercase() } +
                draftPictures().map { it.lowercase() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return hashes.size
        }
        var failed = 0
        for (hash in hashes) {
            if (inUse.any { hash in it }) continue
            try {
                delete(base, hash)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
            }
        }
        return failed
    }

    /**
     * Spec 2026-10-16 §8: true when an own note or the stored own profile shows the blob [sha256], e.g. uploaded
     * there again (not fresh) while a draft holds the fresh upload. Local reads only, as it runs before every
     * discard; no stored kind 0 means no profile pictures. A lookup that fails counts as shown. Drafts are not
     * asked: the composer and the draft expiry discard exactly what a draft names.
     */
    suspend fun published(sha256: String): Boolean {
        val texts = try {
            ownNotes().map(::shows) + storedProfile().map { it.lowercase() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return true
        }
        val hash = sha256.lowercase()
        return texts.any { hash in it }
    }

    /** What [note] shows, lowercased: its text and, backlog 135, its media, which a picture or video post names only in `imeta` tags. */
    private fun shows(note: Note): String =
        if (note.media.isEmpty()) note.content.lowercase() else (note.content + "\n" + note.media.joinToString("\n") { it.url }).lowercase()

    companion object {
        private val HASH = Regex("^[0-9a-f]{64}$")

        /** The SHA-256 a Blossom address on [server] names (`<server>/<64 hex>[.ext]`), else null. */
        fun sha256Of(url: String, server: String): String? {
            val prefix = server.trim().trimEnd('/') + "/"
            if (!url.startsWith(prefix)) return null
            val name = url.substring(prefix.length)
            if ('/' in name || '?' in name || '#' in name) return null
            return name.substringBefore('.').takeIf { HASH.matches(it) }
        }
    }
}
