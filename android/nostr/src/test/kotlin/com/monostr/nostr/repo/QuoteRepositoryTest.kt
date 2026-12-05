package com.monostr.nostr.repo

import com.monostr.nostr.NostrEngine
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.connectedEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import java.nio.file.Path
import java.time.Duration

class QuoteRepositoryTest {
    @TempDir lateinit var dir: Path
    private val alice = Keys.generate()
    private var time = 1_000_000L
    /** Real dispatcher: the load waits for a real loopback connection, virtual test time would skip it. */
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private suspend fun engine() = NostrEngine.create(dir.resolve("lmdb").toString(), null, emptyList())
    /** The test relays run on loopback, which the default filter refuses: these tests let every hint through. */
    private fun repo(e: NostrEngine) = NostrQuoteRepository(e, scope = io, now = { time }, timeout = Duration.ofSeconds(3), relayFilter = { true })
    private fun note(text: String) = EventBuilder.textNote(text).signWithKeys(alice)

    @Test
    fun `a stored note is found without any relay load`() = runTest {
        val e = engine()
        val ev = note("stored")
        e.save(ev)
        val r = repo(e)
        val found = r.get(ev.id().toHex()) as QuoteResult.Found
        assertEquals("stored", found.note.content)
        assertEquals(0, r.loads)
        assertEquals(found, r.cached(ev.id().toHex()))
        e.close()
    }

    @Test
    fun `a stored zap receipt is found as a zap, a malformed one as missing`() = runTest {
        val e = engine()
        val bob = Keys.generate()
        val zapper = Keys.generate() // the signer's own p tag is dropped by rust-nostr: the receipt comes from a third key
        val request = EventBuilder(Kind(9734u), "thanks")
            .tags(listOf(Tag.parse(listOf("p", bob.publicKey().toHex())), Tag.parse(listOf("amount", "1000000")))).signWithKeys(alice)
        val receipt = EventBuilder(Kind(9735u), "").tags(
            listOf(Tag.parse(listOf("p", bob.publicKey().toHex())), Tag.parse(listOf("description", request.asJson()))),
        ).signWithKeys(zapper)
        val broken = EventBuilder(Kind(9735u), "").tags(listOf(Tag.parse(listOf("description", request.asJson())))).signWithKeys(zapper)
        e.save(receipt)
        e.save(broken)
        val r = repo(e)
        val zap = (r.get(receipt.id().toHex()) as QuoteResult.Zap).zap
        assertEquals(1_000L, zap.amountSat)
        // no invoice: nothing binds the request to this receipt, so it lends no sender (ZapQuoteTest covers the bound case)
        assertEquals(null, zap.sender)
        assertEquals("", zap.comment)
        assertEquals(0, r.loads)
        assertEquals(QuoteResult.Zap(zap), r.cached(receipt.id().toHex()))
        assertEquals(QuoteResult.Missing, r.get(broken.id().toHex()))
        e.close()
    }

    @Test
    fun `a missing note is fetched from the hint relay, stored, and the hint relay is released`() = runTest {
        val ev = note("from the hint")
        SilentWsRelay(serve = listOf(ev.asJson())).use { relay ->
            val e = engine()
            val r = repo(e)
            val found = r.get(ev.id().toHex(), listOf(relay.url))
            assertEquals("from the hint", (found as QuoteResult.Found).note.content)
            assertEquals(1, relay.requests.size)
            assertTrue(e.eventById(ev.id().toHex()) != null)
            assertTrue(e.temporaryRelayUrls().isEmpty())
            e.close()
        }
    }

    @Test
    fun `hints naming a loopback or lan relay are not contacted`() = runTest {
        SilentWsRelay(answerEose = true).use { relay ->
            val e = engine()
            val r = NostrQuoteRepository(e, scope = io, now = { time }, timeout = Duration.ofSeconds(3))
            assertEquals(QuoteResult.Missing, r.get("cd".repeat(32), listOf(relay.url, "wss://192.168.1.5", "ws://relay.example.com")))
            assertEquals(0, relay.requests.size)
            assertTrue(e.temporaryRelayUrls().isEmpty())
            e.close()
        }
    }

    @Test
    fun `at most three hint relays are used`() = runTest {
        val relays = (1..5).map { SilentWsRelay(answerEose = true) }
        try {
            val e = engine()
            val r = repo(e)
            assertEquals(QuoteResult.Missing, r.get("ab".repeat(32), relays.map { it.url }))
            assertEquals(listOf(1, 1, 1, 0, 0), relays.map { it.requests.size })
            assertTrue(e.temporaryRelayUrls().isEmpty())
            e.close()
        } finally {
            relays.forEach { it.close() }
        }
    }

    @Test
    fun `an unknown note is missing and remembered for ten minutes`() = runTest {
        SilentWsRelay(answerEose = true).use { relay ->
            val e = engine()
            val r = repo(e)
            val id = "ab".repeat(32)
            assertEquals(QuoteResult.Missing, r.get(id, listOf(relay.url)))
            assertEquals(QuoteResult.Missing, r.get(id, listOf(relay.url)))
            assertEquals(1, r.loads)
            time += 601
            assertNull(r.cached(id))
            r.get(id, listOf(relay.url))
            assertEquals(2, r.loads)
            e.close()
        }
    }

    @Test
    fun `concurrent gets for one id share a single relay load`() = runTest {
        val ev = note("popular")
        SilentWsRelay(serve = listOf(ev.asJson())).use { relay ->
            val e = engine()
            val r = repo(e)
            val results = (1..5).map { async { r.get(ev.id().toHex(), listOf(relay.url)) } }.awaitAll()
            assertTrue(results.all { it is QuoteResult.Found })
            assertEquals(1, r.loads)
            assertEquals(1, relay.requests.size)
            e.close()
        }
    }

    @Test
    fun `a quoted note is mapped without its own quote card`() = runTest {
        val e = engine()
        val inner = note("inner")
        val outer = EventBuilder(Kind(1u), "outer\n\n${inner.id().toNostrUri()}").signWithKeys(alice)
        e.save(outer)
        val found = repo(e).get(outer.id().toHex()) as QuoteResult.Found
        assertNull(found.note.quotedId)
        assertEquals("outer\n\n${inner.id().toNostrUri()}", found.note.displayContent)
        e.close()
    }

    private fun mediaPost(kind: Int, text: String) = EventBuilder(Kind(kind.toUShort()), text).tags(listOf(
        Tag.parse(listOf("title", "Alps")), Tag.parse(listOf("imeta", "url https://192.0.2.1/a.jpg", "m image/jpeg")),
    )).signWithKeys(alice)

    @Test
    fun `a stored picture or video post is found with its title, text and media`() = runTest {
        // backlog 135
        val e = engine()
        val r = repo(e)
        for (kind in listOf(20, 21, 22)) {
            val ev = mediaPost(kind, "view $kind")
            e.save(ev)
            val found = r.get(ev.id().toHex()) as QuoteResult.Found
            assertEquals(kind, found.note.kind)
            assertEquals("Alps", found.note.title)
            assertEquals("view $kind", found.note.content)
            assertEquals(listOf("https://192.0.2.1/a.jpg"), found.note.media.map { it.url })
        }
        assertEquals(0, r.loads)
        e.close()
    }

    @Test
    fun `a withdrawn picture post is not found, nor is a kind the app cannot draw`() = runTest {
        val e = engine()
        val ev = mediaPost(20, "gone")
        // the request arrives first: the database keeps the post, the quote must not show it
        e.save(EventBuilder(Kind(5u), "").tags(listOf(Tag.parse(listOf("e", ev.id().toHex())))).signWithKeys(alice))
        e.save(ev)
        val r = repo(e)
        assertTrue(e.eventById(ev.id().toHex()) != null)
        assertEquals(QuoteResult.Missing, r.get(ev.id().toHex()))
        val list = EventBuilder(Kind(30000u), "").tags(listOf(Tag.parse(listOf("d", "x")))).signWithKeys(alice)
        e.save(list)
        assertEquals(QuoteResult.Missing, r.get(list.id().toHex()))
        e.close()
    }

    @Test
    fun `an expired note is not found, as a withdrawn one`() = runTest {
        // backlog 136: an expiration long past in real time, the database stores it
        val e = engine()
        val ev = EventBuilder.textNote("expired").tags(listOf(Tag.parse(listOf("expiration", "1000")))).signWithKeys(alice)
        e.save(ev)
        assertTrue(e.eventById(ev.id().toHex()) != null)
        assertEquals(QuoteResult.Missing, repo(e).get(ev.id().toHex()))
        e.close()
    }

    @Test
    fun `final review I3, a remembered quote that expires since is not shown any more`() = runTest {
        // the repository's own clock decides (final review M4), not the real time
        val e = engine()
        val ev = EventBuilder.textNote("soon gone").tags(listOf(Tag.parse(listOf("expiration", (time + 60).toString())))).signWithKeys(alice)
        e.save(ev)
        val id = ev.id().toHex()
        val repo = repo(e)
        assertTrue(repo.get(id) is QuoteResult.Found)
        time += 60
        assertEquals(QuoteResult.Missing, repo.cached(id))
        assertEquals(QuoteResult.Missing, repo.get(id))
        e.close()
    }

    @Test
    fun `a video post missing locally is fetched from the hint relay in the one request`() = runTest {
        val ev = mediaPost(21, "from the hint")
        SilentWsRelay(serve = listOf(ev.asJson())).use { relay ->
            val e = engine()
            val found = repo(e).get(ev.id().toHex(), listOf(relay.url))
            assertEquals("from the hint", (found as QuoteResult.Found).note.content)
            assertEquals(1, relay.requests.size)
            val kinds = Regex("\"kinds\":\\[([^\\]]*)]").find(relay.requests.single())!!.groupValues[1].split(",").map { it.trim().toInt() }
            assertTrue(kinds.containsAll(listOf(20, 21, 22)), relay.requests.single())
            e.close()
        }
    }

    private fun relayList(k: Keys, vararg tags: List<String>) = EventBuilder(Kind(10002u), "").tags(tags.map { Tag.parse(it) }).signWithKeys(k)

    /** A real locator over an own relay that has nothing, the [indexer] serving kind 10002, and foreign relays on loopback. */
    private suspend fun withLocator(indexer: SilentWsRelay, block: suspend (NostrEngine, NostrQuoteRepository) -> Unit) {
        val own = SilentWsRelay(answerEose = true)
        val e = connectedEngine(dir, own)
        val pool = ForeignRelays(e, io, cap = 8, lingerMs = 500)
        val authors = NostrAuthorRelaysRepository(e, indexers = listOf(indexer.url), now = { time }, fetchTimeout = Duration.ofSeconds(3), foreign = pool, relayFilter = { true })
        val locator = NostrEventLocator(e, authors, pool, enabled = { true }, scope = io, now = { time }, timeout = Duration.ofSeconds(3), relayFilter = { true })
        val r = NostrQuoteRepository(e, scope = io, now = { time }, timeout = Duration.ofSeconds(3), relayFilter = { true }, locator = locator)
        try {
            block(e, r)
        } finally {
            pool.close()
            e.close()
            own.shutdown()
        }
    }

    @Test
    fun `quote found on the author's write relay`() = runTest {
        val ev = note("from the outbox")
        val id = ev.id().toHex()
        SilentWsRelay(serveFor = { req -> if (id in req) listOf(ev.asJson()) else emptyList() }).use { f2 ->
            SilentWsRelay(serveFor = { req -> if ("10002" in req) listOf(relayList(alice, listOf("r", f2.url, "write")).asJson()) else emptyList() }).use { idx ->
                withLocator(idx) { _, r ->
                    val found = r.get(id, author = alice.publicKey().toHex())
                    assertEquals("from the outbox", (found as QuoteResult.Found).note.content)
                }
            }
        }
    }

    @Test
    fun `without an author the quoting note's mentioned people are asked`() = runTest {
        // owner 2026-11-12: a bare nevent quote (no author) of a note that lives only on its author's own relay
        val ev = note("only on vult's relay")
        val id = ev.id().toHex()
        val stranger = Keys.generate().publicKey().toHex()
        SilentWsRelay(serveFor = { req -> if (id in req) listOf(ev.asJson()) else emptyList() }).use { f2 ->
            SilentWsRelay(serveFor = { req -> if ("10002" in req) listOf(relayList(alice, listOf("r", f2.url, "write")).asJson()) else emptyList() }).use { idx ->
                withLocator(idx) { _, r ->
                    val found = r.get(id, guesses = listOf(stranger, alice.publicKey().toHex()))
                    assertEquals("only on vult's relay", (found as QuoteResult.Found).note.content)
                }
            }
        }
    }

    @Test
    fun `missing is asked again with a new author`() = runTest {
        val ev = note("late author")
        val id = ev.id().toHex()
        SilentWsRelay(serveFor = { req -> if (id in req) listOf(ev.asJson()) else emptyList() }).use { f2 ->
            SilentWsRelay(serveFor = { req -> if ("10002" in req) listOf(relayList(alice, listOf("r", f2.url, "write")).asJson()) else emptyList() }).use { idx ->
                withLocator(idx) { _, r ->
                    assertEquals(QuoteResult.Missing, r.get(id))
                    assertTrue(r.get(id, author = alice.publicKey().toHex()) is QuoteResult.Found)
                }
            }
        }
    }

    @Test
    fun `same inputs within ten minutes stay missing`() = runTest {
        val id = "ef".repeat(32)
        SilentWsRelay(answerEose = true).use { f2 ->
            SilentWsRelay(serveFor = { req -> if ("10002" in req) listOf(relayList(alice, listOf("r", f2.url, "write")).asJson()) else emptyList() }).use { idx ->
                withLocator(idx) { _, r ->
                    val a = alice.publicKey().toHex()
                    assertEquals(QuoteResult.Missing, r.get(id, author = a))
                    val asked = f2.requests.size
                    val loads = r.loads
                    assertEquals(QuoteResult.Missing, r.get(id, author = a))
                    assertEquals(asked, f2.requests.size)
                    assertEquals(loads, r.loads)
                }
            }
        }
    }

    @Test
    fun `hint relays are leased within the foreign budget`() = runTest {
        // spec 2026-10-23 §3/§4.4: a quote's hints count toward the one budget; a full budget asks only the own relays
        val ev = note("hinted quote")
        val id = ev.id().toHex()
        SilentWsRelay().use { blocker ->
            SilentWsRelay(serve = listOf(ev.asJson())).use { hint ->
                val e = engine()
                val pool = ForeignRelays(e, io, cap = 1, lingerMs = 200)
                try {
                    val r = NostrQuoteRepository(e, scope = io, now = { time }, timeout = Duration.ofSeconds(3), relayFilter = { true }, foreign = pool)
                    assertEquals(listOf(blocker.url), pool.lease(listOf(blocker.url)))
                    assertEquals(QuoteResult.Missing, r.get(id, listOf(hint.url)))
                    assertEquals(0, hint.requests.size, "asked outside the budget")
                    assertEquals(setOf(blocker.url), pool.attached())
                    // a hint that found no room was not asked: no Missing mark, the same input asks again once a slot is free
                    assertNull(r.cached(id))
                    pool.release(listOf(blocker.url))
                    assertTrue(r.get(id, listOf(hint.url)) is QuoteResult.Found)
                    assertEquals(1, hint.requests.size)
                    // given back: it lingers, then goes
                    assertTrue(com.monostr.nostr.awaitTrue(2000) { pool.attached().isEmpty() && e.temporaryRelayUrls().isEmpty() }, "still attached: ${pool.attached()}")
                } finally {
                    pool.close()
                    e.close()
                }
            }
        }
    }
}
