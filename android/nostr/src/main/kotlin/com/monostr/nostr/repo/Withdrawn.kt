package com.monostr.nostr.repo

import com.monostr.nostr.NostrEngine
import com.monostr.nostr.model.Expiration
import com.monostr.nostr.model.NoteMapper
import com.monostr.nostr.model.PostKinds
import com.monostr.tips.Kinds
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import rust.nostr.sdk.Event
import rust.nostr.sdk.Filter
import com.monostr.tips.event.Event as JsonEvent

/**
 * NIP-09 for events the database could not refuse: it drops a note only when it held the note
 * before the author's kind 5 arrived. A note that comes later (a relay without NIP-09, a search
 * relay, the embedded original of a repost) is stored and must be kept off the screen here. Only a
 * request by the note's own author counts; `a` tags are not read.
 *
 * Backlog 136, NIP-40: an event of a kind in [Expiration.KINDS] whose `expiration` has passed goes the same way, is
 * remembered by the engine ([NostrEngine.knownExpired]) and is deleted from the database in the background; a repost goes
 * with an expired original, also one deleted before.
 */
object Withdrawn {
    /** A tip receipt too: its watcher retracts one whose payment never confirmed (kind 5 by the watcher, protocol spec §3.4). */
    private val WITHDRAWABLE = setOf(1, 6, 7, 16, Kinds.COMMENT, Kinds.POLL, Kinds.TIP_RECEIPT) + PostKinds.MEDIA + PostKinds.HIGHLIGHT
    private val HEX64 = Regex("[0-9a-f]{64}")
    private const val ID_CHUNK = 100

    // read in Kotlin: one FFI call per event instead of one per field and tag (slow on a phone)
    suspend fun filter(engine: NostrEngine, events: List<Event>, now: Long = nowSeconds()): List<Event> =
        filterDecoded(engine, events.map { it to NoteMapper.decoded(it) }, now).map { it.first }

    /** [filter] for events already read in Kotlin (spec perf 3.1): no second decode. */
    suspend fun filterDecoded(engine: NostrEngine, all: List<Pair<Event, JsonEvent>>, now: Long = nowSeconds()): List<Pair<Event, JsonEvent>> {
        // backlog 136: one tag lookup and one comparison per event of a covered kind (final review I2); an expired one is left
        // out, remembered by the engine (final review I1) and deleted without waiting
        var expired: HashSet<String>? = null
        for ((event, ev) in all) {
            if (ev.kind !in Expiration.KINDS || !Expiration.isExpired(Expiration.of(ev.tags), now)) continue
            (expired ?: HashSet<String>().also { expired = it }) += ev.id
            engine.forgetExpired(ev.id, event)
        }
        val expiredHere = expired
        val events = if (expiredHere != null) all.filter { it.second.id !in expiredHere } else all
        // a repost points at its original: the verified embedded copy, else the stored event its `e` tag names
        val originalOf = HashMap<String, Pair<String, String>>() // repost id -> (original id, original author)
        val bare = HashMap<String, String>() // repost id -> the id its `e` tag names, looked up together below
        val expiredOriginal = HashSet<String>() // reposts whose original has expired
        for ((_, ev) in events) {
            if (ev.kind != 6 && ev.kind != PostKinds.GENERIC_REPOST) continue
            // backlog 135: a generic repost of an article shows it by address, its `e` is not used; any other goes with its
            // original whatever its `k` tag says (a stranger's tag must not decide whether a withdrawal counts)
            if (ev.kind == PostKinds.GENERIC_REPOST && NoteMapper.repostedArticle(ev.tags) != null) continue
            val embedded = NoteMapper.verifiedEmbedded(ev)
            if (embedded != null) {
                val originalId = embedded.id().toHex()
                originalOf[ev.id] = originalId to embedded.author().toHex()
                // only when the content can carry the tag (final review M3: the usual repost costs nothing more). Kind and tags
                // come from the verified event itself, re-serialised, never from a second decode of the raw content: two parsers
                // may read one string differently (S1: duplicate members), and a stranger's repost must not make a real note expire
                // R2: a \u escape could spell the tag name past the plain check, so any escape sends it to the verified event too
                if (!ev.content.contains("expiration") && !ev.content.contains("\\u")) continue
                val original = runCatching { NoteMapper.decoded(embedded) }.getOrNull() ?: continue
                if (original.kind in Expiration.KINDS && Expiration.isExpired(Expiration.of(original.tags), now)) {
                    expiredOriginal += ev.id
                    engine.forgetExpired(originalId, embedded)
                }
            } else ev.firstTagValue("e")?.let { original ->
                // final review I1: an original found expired in this list or before (deleted since) is judged without a read
                if (expiredHere?.contains(original) == true || engine.knownExpired(original)) expiredOriginal += ev.id else bare[ev.id] = original
            }
        }
        if (bare.isNotEmpty()) {
            val stored = storedAuthors(engine, bare.values.toSet(), now)
            for ((repost, original) in bare) stored[original]?.let { (author, expired) ->
                originalOf[repost] = original to author
                if (expired) expiredOriginal += repost
            }
        }
        // notes, and reposts and reactions themselves (an un-repost or un-like is a kind 5 naming them)
        val candidates = events.filter { it.second.kind in WITHDRAWABLE }.associate { it.second.id to it.second.pubkey } + originalOf.values
        if (candidates.isEmpty()) return events
        val gone = requested(engine, candidates)
        if (gone.isEmpty() && expiredOriginal.isEmpty()) return events
        return events.filter { (_, ev) ->
            if (ev.id in gone || ev.id in expiredOriginal) return@filter false
            // a repost whose original is withdrawn goes with it
            val original = originalOf[ev.id]?.first
            original == null || original !in gone
        }
    }

    private fun nowSeconds() = System.currentTimeMillis() / 1000

    suspend fun isWithdrawn(engine: NostrEngine, event: Event, now: Long = nowSeconds()): Boolean = filter(engine, listOf(event), now).isEmpty()

    /**
     * Author and whether it has expired at [now] (backlog 136; one found expired is remembered and deleted like any other) of
     * the stored events [ids], one database read per [ID_CHUNK] ids (spec perf 3.6: was one `eventById` per repost). A
     * malformed id is left out (a relay may send any `e` tag); a failing read leaves its chunk out, so those reposts stay, as
     * with a failing single read before.
     */
    private suspend fun storedAuthors(engine: NostrEngine, ids: Set<String>, now: Long): Map<String, Pair<String, Boolean>> {
        val out = HashMap<String, Pair<String, Boolean>>()
        for (chunk in ids.filter { HEX64.matches(it) }.chunked(ID_CHUNK)) {
            try {
                for (event in engine.query(idsFilter(chunk))) {
                    val ev = NoteMapper.decoded(event)
                    val expired = ev.kind in Expiration.KINDS && Expiration.isExpired(Expiration.of(ev.tags), now)
                    if (expired) engine.forgetExpired(ev.id, event)
                    out[ev.id] = ev.pubkey to expired
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // these reposts stay
            }
        }
        return out
    }

    /** Ids among [authorOf] (note id -> author) that a stored kind 5 of the same author names. One query per [ID_CHUNK] ids. */
    private suspend fun requested(engine: NostrEngine, authorOf: Map<String, String>): Set<String> {
        val gone = HashSet<String>()
        for (chunk in authorOf.keys.chunked(ID_CHUNK)) {
            val filter = Filter.fromJson(
                buildJsonObject {
                    put("kinds", JsonArray(listOf(JsonPrimitive(5))))
                    put("#e", JsonArray(chunk.map { JsonPrimitive(it) }))
                }.toString(),
            )
            // each request read once in Kotlin, not field by field and tag by tag through the FFI
            for (r in engine.query(filter).map { NoteMapper.decoded(it) }) {
                r.tags.filter { it.size >= 2 && it[0] == "e" && authorOf[it[1]] == r.pubkey }.forEach { gone += it[1] }
            }
        }
        return gone
    }
}
