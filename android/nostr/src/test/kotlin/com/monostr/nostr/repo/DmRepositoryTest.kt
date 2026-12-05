package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.Signer
import com.monostr.nostr.SigningRejectedException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Nip44Version
import rust.nostr.sdk.NostrSigner
import rust.nostr.sdk.PublicKey
import rust.nostr.sdk.giftWrap
import rust.nostr.sdk.giftWrapFromSeal
import rust.nostr.sdk.nip44Encrypt
import com.monostr.nostr.PublishResult
import java.io.IOException
import java.nio.file.Path

class DmRepositoryTest {
    @TempDir lateinit var dir: Path
    private val alice = Keys.parse("0000000000000000000000000000000000000000000000000000000000000001")
    private val bob = Keys.parse("0000000000000000000000000000000000000000000000000000000000000002")
    private val carol = Keys.generate()
    private suspend fun engine(signer: Signer = LocalSigner(alice.secretKey().toHex())) = NostrEngine.create(dir.resolve("lmdb").toString(), signer, emptyList())
    private fun Unwrap.ok(): DmIncoming = (this as? Unwrap.Ok)?.message ?: error("expected Ok, got $this")

    /** Hand-builds a kind 1059 wrap from a raw (possibly malicious) rumor JSON, bypassing `privateMsgRumor`/`giftWrap`'s own id computation. */
    private fun wrapOf(rumorJson: String, sealer: Keys, receiver: PublicKey): Event {
        val ciphertext = nip44Encrypt(sealer.secretKey(), receiver, rumorJson, Nip44Version.V2)
        val seal = EventBuilder(Kind(13u), ciphertext).signWithKeys(sealer)
        return giftWrapFromSeal(receiver, seal, emptyList())
    }

    @Test
    fun `a wrap from bob unwraps to an incoming message with bob as peer`() = runTest {
        val e = engine()
        val rumor = EventBuilder.privateMsgRumor(alice.publicKey(), "hi alice").build(bob.publicKey())
        val wrap = giftWrap(NostrSigner.keys(bob), alice.publicKey(), rumor, emptyList())
        val m = NostrDmRepository(e).unwrap(wrap, silent = false).ok()
        assertEquals(rumor.id()!!.toHex(), m.rumorId); assertEquals(bob.publicKey().toHex(), m.peer)
        assertFalse(m.outgoing); assertEquals("hi alice", m.content); assertEquals(rumor.createdAt().asSecs().toLong(), m.createdAt); assertEquals(wrap.id().toHex(), m.wrapId)
        e.close()
    }

    @Test
    fun `self copy and peer wrap share the rumor id and the self copy is outgoing with bob as peer`() = runTest {
        val e = engine()
        val rumor = EventBuilder.privateMsgRumor(bob.publicKey(), "hi bob").build(alice.publicKey())
        val selfCopy = giftWrap(NostrSigner.keys(alice), alice.publicKey(), rumor, emptyList())
        val m = NostrDmRepository(e).unwrap(selfCopy, silent = false).ok()
        assertTrue(m.outgoing); assertEquals(bob.publicKey().toHex(), m.peer); assertEquals(rumor.id()!!.toHex(), m.rumorId)
        e.close()
    }

    @Test
    fun `foreign p and wrong kind are rejected`() = runTest {
        val e = engine()
        val toCarol = EventBuilder.privateMsgRumor(carol.publicKey(), "not for alice").build(bob.publicKey())
        val wrapForAlice = giftWrap(NostrSigner.keys(bob), alice.publicKey(), toCarol, emptyList()) // decryptable by alice, but p = carol
        assertEquals(Unwrap.Rejected, NostrDmRepository(e).unwrap(wrapForAlice, silent = false))
        val note = EventBuilder.textNote("kind 1 inside a wrap").build(bob.publicKey())
        assertEquals(Unwrap.Rejected, NostrDmRepository(e).unwrap(giftWrap(NostrSigner.keys(bob), alice.publicKey(), note, emptyList()), silent = true))
        e.close()
    }

    @Test
    fun `silent unwrap is locked without a silent answer and interactive unwrap still works`() = runTest {
        val mute = object : Signer by LocalSigner(alice.secretKey().toHex()) {
            override suspend fun nip44DecryptSilent(peerPubkey: String, payload: String): String? = null
        }
        val e = engine(mute)
        val rumor = EventBuilder.privateMsgRumor(alice.publicKey(), "psst").build(bob.publicKey())
        val wrap = giftWrap(NostrSigner.keys(bob), alice.publicKey(), rumor, emptyList())
        val repo = NostrDmRepository(e)
        assertEquals(Unwrap.Locked, repo.unwrap(wrap, silent = true))
        assertEquals("psst", repo.unwrap(wrap, silent = false).ok().content)
        e.close()
    }

    @Test
    fun `a rumor without an id is rejected`() = runTest {
        val e = engine()
        val json = """{"pubkey":"${bob.publicKey().toHex()}","created_at":1700000000,"kind":14,"tags":[["p","${alice.publicKey().toHex()}"]],"content":"no id here"}"""
        val wrap = wrapOf(json, bob, alice.publicKey())
        assertEquals(Unwrap.Rejected, NostrDmRepository(e).unwrap(wrap, silent = true))
        assertEquals(Unwrap.Rejected, NostrDmRepository(e).unwrap(wrap, silent = false))
        e.close()
    }

    @Test
    fun `a rumor with a forged id is rejected`() = runTest {
        val e = engine()
        val forged = "ab".repeat(32)
        val json = """{"id":"$forged","pubkey":"${bob.publicKey().toHex()}","created_at":1700000000,"kind":14,"tags":[["p","${alice.publicKey().toHex()}"]],"content":"forged"}"""
        val wrap = wrapOf(json, bob, alice.publicKey())
        assertEquals(Unwrap.Rejected, NostrDmRepository(e).unwrap(wrap, silent = false))
        e.close()
    }

    @Test
    fun `a seal by bob wrapping a rumor claiming carol as author is rejected`() = runTest {
        val e = engine()
        // A validly-idd rumor (author = carol) sealed by bob's key instead of carol's: neither the
        // no-id nor the forged-id check fires, so this exercises the sender/author mismatch path
        // (rust-nostr's own "sender public key mismatch" check inside fromGiftWrap, and/or our
        // rumor.author() != sender check).
        val rumor = EventBuilder.privateMsgRumor(alice.publicKey(), "spoof").build(carol.publicKey())
        val wrap = wrapOf(rumor.asJson(), bob, alice.publicKey())
        assertEquals(Unwrap.Rejected, NostrDmRepository(e).unwrap(wrap, silent = false))
        e.close()
    }

    @Test
    fun `a wrap our key cannot decrypt is rejected, a signer refusal is locked`() = runTest {
        val e = engine()
        // addressed to alice but its content is no NIP-44 payload: a local key can never open it
        val garbage = EventBuilder(Kind(1059u), "not a payload").tags(listOf(rust.nostr.sdk.Tag.parse(listOf("p", alice.publicKey().toHex())))).signWithKeys(Keys.generate())
        assertEquals(Unwrap.Rejected, NostrDmRepository(e).unwrap(garbage, silent = true))
        e.close()

        val declining = object : Signer by LocalSigner(alice.secretKey().toHex()) {
            override suspend fun nip44Decrypt(peerPubkey: String, payload: String): String = throw SigningRejectedException()
        }
        val e2 = NostrEngine.create(dir.resolve("lmdb2").toString(), declining, emptyList())
        val mine = giftWrap(NostrSigner.keys(bob), alice.publicKey(), EventBuilder.privateMsgRumor(alice.publicKey(), "hi").build(bob.publicKey()), emptyList())
        assertEquals(Unwrap.Locked, NostrDmRepository(e2).unwrap(mine, silent = false))
        e2.close()
    }

    private suspend fun connectedEngine(relay: com.monostr.nostr.SilentWsRelay): NostrEngine {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(alice.secretKey().toHex()), listOf(relay.url))
        e.connect()
        assertTrue(com.monostr.nostr.awaitTrue { e.connectedNormalRelayUrls().isNotEmpty() }, "loopback relay never connected")
        return e
    }

    @Test
    fun `a fetch every relay answered is complete`() = runTest {
        com.monostr.nostr.SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            val fetch = NostrDmRepository(e, fetchTimeout = java.time.Duration.ofSeconds(3)).fetchWraps(listOf(relay.url), since = 0)
            assertTrue(fetch.completed)
            assertTrue(fetch.wraps.isEmpty())
            e.close()
        }
    }

    @Test
    fun `a fetch that ran into the timeout is not complete`() = runTest {
        com.monostr.nostr.SilentWsRelay().use { relay ->
            val e = connectedEngine(relay)
            val fetch = NostrDmRepository(e, fetchTimeout = java.time.Duration.ofMillis(500)).fetchWraps(listOf(relay.url), since = 0)
            assertFalse(fetch.completed)
            e.close()
        }
    }

    @Test
    fun `a fetch an own relay refused is not complete`() = runTest {
        // CLOSED, then EOSE so the fetch itself returns in time: only the refusal makes it incomplete
        com.monostr.nostr.SilentWsRelay(closeWith = "auth-required: we only serve members", answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            val fetch = NostrDmRepository(e, fetchTimeout = java.time.Duration.ofSeconds(3)).fetchWraps(listOf(relay.url), since = 0)
            assertFalse(fetch.completed)
            e.close()
        }
    }

    @Test
    fun `an own relay's auth refusal travels with the fetch, another refusal only makes it incomplete`() = runTest {
        com.monostr.nostr.SilentWsRelay(closeWith = "auth-required: we only serve members", answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            val fetch = NostrDmRepository(e, fetchTimeout = java.time.Duration.ofSeconds(3)).fetchWraps(listOf(relay.url), since = 0)
            assertFalse(fetch.completed)
            assertEquals(setOf(relay.url), fetch.authRefused.keys)
            assertTrue(fetch.authRefused.values.all { it > 0 }) // the refusal's own CLOSED sequence
            e.close()
        }
    }

    private val strfryRefusal = "ERROR: auth-required: requested filter requires authentication"

    private suspend fun wrapForAlice(): String =
        giftWrap(NostrSigner.keys(bob), alice.publicKey(), EventBuilder.privateMsgRumor(alice.publicKey(), "hi").build(bob.publicKey()), emptyList()).asJson()

    @Test
    fun `a fetch refused before the relay accepted our AUTH is repeated after the AUTH OK`() = runTest {
        // strfry: the REQ that overtakes the AUTH gets CLOSED, the OK follows later; the second REQ is served
        com.monostr.nostr.SilentWsRelay(authChallenge = "c", refuseUntilAuth = strfryRefusal, authOkDelayMs = 1500, serve = listOf(wrapForAlice())).use { relay ->
            val e = connectedEngine(relay)
            val fetch = NostrDmRepository(e, fetchTimeout = java.time.Duration.ofSeconds(3), authWait = java.time.Duration.ofSeconds(5))
                .fetchWraps(listOf(relay.url), since = 0)
            assertEquals(2, relay.requests.size, "expected the refused REQ and one more after the AUTH OK")
            assertEquals(1, fetch.wraps.size)
            assertTrue(fetch.completed)
            assertTrue(fetch.authRefused.isEmpty())
            e.close()
        }
    }

    @Test
    fun `a fetch refused for AUTH stays refused when the relay never accepts our AUTH`() = runTest {
        com.monostr.nostr.SilentWsRelay(authChallenge = "c", refuseUntilAuth = strfryRefusal, answerAuth = false, serve = listOf(wrapForAlice())).use { relay ->
            val e = connectedEngine(relay)
            val fetch = NostrDmRepository(e, fetchTimeout = java.time.Duration.ofSeconds(3), authWait = java.time.Duration.ofSeconds(1))
                .fetchWraps(listOf(relay.url), since = 0)
            assertEquals(1, relay.requests.size)
            assertTrue(fetch.wraps.isEmpty())
            assertFalse(fetch.completed)
            assertEquals(setOf(relay.url), fetch.authRefused.keys)
            assertTrue(fetch.authRefused.values.all { it > 0 }) // the refusal's own CLOSED sequence
            e.close()
        }
    }

    @Test
    fun `a restricted refusal makes the fetch incomplete but is no auth refusal`() = runTest {
        com.monostr.nostr.SilentWsRelay(closeWith = "restricted: paid relay", answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            val fetch = NostrDmRepository(e, fetchTimeout = java.time.Duration.ofSeconds(3)).fetchWraps(listOf(relay.url), since = 0)
            assertFalse(fetch.completed)
            assertTrue(fetch.authRefused.isEmpty())
            e.close()
        }
    }

    @Test
    fun `send stores both wraps locally and reports no relay when none is reachable`() = runTest {
        val e = engine()
        val r = NostrDmRepository(e).send(bob.publicKey().toHex(), "hello", peerRelays = emptyList(), ownRelays = emptyList())
        assertFalse(r.sentToPeer); assertFalse(r.sentToSelf); assertTrue(r.rumorId.length == 64)
        val wraps = e.query(rust.nostr.sdk.Filter().kind(rust.nostr.sdk.Kind(1059u)))
        assertEquals(2, wraps.size)
        // our own copy unwraps back to the same rumor id
        val own = wraps.first { it.tags().toVec().map { t -> t.asVec() }.any { t -> t[0] == "p" && t[1] == alice.publicKey().toHex() } }
        assertEquals(own.id().toHex(), r.selfWrapId)
        assertEquals(r.rumorId, NostrDmRepository(e).unwrap(own, silent = false).ok().rumorId)
        e.close()
    }

    // backlog 99 (spec 2026-11-20-dm-peer-leg-detached): in Tor mode the peer wrap travels only over the detached leg

    @Test
    fun `in tor mode the peer wrap goes only through the detached leg`() = runTest {
        val e = engine()
        val calls = ArrayList<Pair<Event, List<String>>>()
        val repo = NostrDmRepository(e, torMode = { true }, torPeerLeg = { wrap, relays ->
            calls += wrap to relays
            PublishResult(wrap.id().toHex(), 1059, listOf("wss://a.example"), mapOf("wss://b.example" to "auth-required: write"))
        })
        val result = repo.send(bob.publicKey().toHex(), "hi", listOf("wss://a.example", "wss://b.example"), emptyList())
        assertEquals(1, calls.size)
        val (wrap, relays) = calls.single()
        assertEquals(listOf("wss://a.example", "wss://b.example"), relays)
        assertEquals(1059, wrap.kind().asU16().toInt())
        assertEquals(listOf(bob.publicKey().toHex()), wrap.tags().publicKeys().map { it.toHex() })
        assertTrue(result.sentToPeer)
        e.close()
    }

    @Test
    fun `in tor mode a peer leg where every relay failed is not sent`() = runTest {
        val e = engine()
        var calls = 0
        val repo = NostrDmRepository(e, torMode = { true }, torPeerLeg = { wrap, _ ->
            calls++
            PublishResult(wrap.id().toHex(), 1059, emptyList(), mapOf("wss://a.example" to "auth-required: write"))
        })
        val result = repo.send(bob.publicKey().toHex(), "hi", listOf("wss://a.example"), emptyList())
        assertFalse(result.sentToPeer)
        assertEquals(1, calls)
        e.close()
    }

    @Test
    fun `in tor mode a detached failure throws`() = runTest {
        val e = engine()
        val repo = NostrDmRepository(e, torMode = { true }, torPeerLeg = { _, _ -> throw IOException("tor not ready") })
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.send(bob.publicKey().toHex(), "hi", listOf("wss://a.example"), emptyList()) } }
        e.close()
    }

    @Test
    fun `outside tor mode the detached leg is never used`() = runTest {
        val e = engine()
        val repo = NostrDmRepository(e, torMode = { false }, torPeerLeg = { _, _ -> error("detached leg used outside Tor") })
        val result = repo.send(bob.publicKey().toHex(), "hi", emptyList(), emptyList())
        assertFalse(result.sentToPeer)
        e.close()
    }

    // backlog 99, owner 2026-11-20: in Tor mode the self copy leaves later, so a relay that gets both cannot pair them by time

    @Test
    fun `in tor mode the self copy is deferred and send returns before it`() = runTest {
        val e = engine()
        val deferred = ArrayList<suspend () -> Unit>()
        val repo = NostrDmRepository(e, torMode = { true },
            torPeerLeg = { wrap, _ -> PublishResult(wrap.id().toHex(), 1059, listOf("wss://a.example"), emptyMap()) },
            deferSelf = { deferred += it })
        val result = repo.send(bob.publicKey().toHex(), "hi", listOf("wss://a.example"), listOf("wss://self.example"))
        assertEquals(1, deferred.size)
        assertFalse(result.sentToSelf)
        assertTrue(result.selfWrapId != null)
        e.close()
    }

    @Test
    fun `outside tor mode the self copy is never deferred`() = runTest {
        val e = engine()
        val repo = NostrDmRepository(e, torMode = { false }, deferSelf = { error("self copy deferred outside Tor") })
        repo.send(bob.publicKey().toHex(), "hi", emptyList(), emptyList())
        e.close()
    }

    @Test
    fun `a failed detached leg defers no self copy`() = runTest {
        val e = engine()
        val deferred = ArrayList<suspend () -> Unit>()
        val repo = NostrDmRepository(e, torMode = { true }, torPeerLeg = { _, _ -> throw IOException("tor not ready") }, deferSelf = { deferred += it })
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.send(bob.publicKey().toHex(), "hi", listOf("wss://a.example"), listOf("wss://self.example")) } }
        assertTrue(deferred.isEmpty())
        e.close()
    }

    // backlog 132: a private report is one wrap to the project account, never a copy for the sender

    private val reported = "cd".repeat(32)
    private val reportedNote = "ef".repeat(32)
    private val report = com.monostr.nostr.model.Report(reported, reportedNote, com.monostr.nostr.model.ReportReason.SPAM, "bot")

    /** The event of one `["EVENT", {...}]` frame the loopback relay recorded. */
    private fun eventOf(frame: String): Event = Event.fromJson(frame.substringAfter(",").trim().removeSuffix("]"))

    private fun pTags(e: Event): List<String> = e.tags().toVec().map { it.asVec() }.filter { it.size >= 2 && it[0] == "p" }.map { it[1] }

    @Test
    fun `a report is one kind 1059 wrap to the project account whose rumor carries the report`() = runTest {
        com.monostr.nostr.SilentWsRelay(acceptEvents = true, answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            // bob stands in for the project account, so the test holds its key
            val sent = NostrDmRepository(e, projectPubkey = bob.publicKey().toHex()).sendReport(report, listOf(relay.url))
            assertTrue(sent)
            assertTrue(com.monostr.nostr.awaitTrue { relay.events.isNotEmpty() })
            Thread.sleep(300) // a second event would arrive right behind the first
            assertEquals(1, relay.events.size, "published: ${relay.events}")
            val wrap = eventOf(relay.events.single())
            assertEquals(1059, wrap.kind().asU16().toInt())
            assertEquals(listOf(bob.publicKey().toHex()), pTags(wrap))
            val rumor = rust.nostr.sdk.UnwrappedGift.fromGiftWrap(NostrSigner.keys(bob), wrap).rumor()
            assertEquals(14, rumor.kind().asU16().toInt())
            assertEquals(report.tags(bob.publicKey().toHex()), rumor.tags().toVec().map { it.asVec() })
            assertEquals(report.content(), rumor.content())
            assertEquals(alice.publicKey().toHex(), rumor.author().toHex())
            // the project's own DM code takes it as an ordinary incoming message from the sender
            val e2 = NostrEngine.create(dir.resolve("lmdb-project").toString(), LocalSigner(bob.secretKey().toHex()), emptyList())
            val m = NostrDmRepository(e2).unwrap(wrap, silent = false).ok()
            assertEquals(alice.publicKey().toHex(), m.peer); assertFalse(m.outgoing)
            e2.close()
            e.close()
        }
    }

    @Test
    fun `nothing a report publishes is addressed to or opens for the sender`() = runTest {
        com.monostr.nostr.SilentWsRelay(acceptEvents = true, answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            val repo = NostrDmRepository(e, projectPubkey = bob.publicKey().toHex())
            assertTrue(repo.sendReport(report, listOf(relay.url)))
            assertTrue(com.monostr.nostr.awaitTrue { relay.events.isNotEmpty() })
            Thread.sleep(300)
            for (frame in relay.events) {
                val ev = eventOf(frame)
                assertFalse(alice.publicKey().toHex() in pTags(ev), "addressed to the sender: $frame")
                assertFalse(repo.unwrap(ev, silent = false) is Unwrap.Ok, "the sender's DM store would pick up $frame")
            }
            // the local database holds no wrap for the sender either
            val mine = e.query(rust.nostr.sdk.Filter().kind(Kind(1059u)).pubkey(alice.publicKey()))
            assertTrue(mine.isEmpty())
            e.close()
        }
    }

    @Test
    fun `a report no relay takes is not sent`() = runTest {
        com.monostr.nostr.SilentWsRelay(rejectEvents = true, answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            assertFalse(NostrDmRepository(e, projectPubkey = bob.publicKey().toHex()).sendReport(report, listOf(relay.url)))
            e.close()
        }
        val e = engine()
        assertFalse(NostrDmRepository(e).sendReport(report, emptyList()))
        e.close()
    }

    @Test
    fun `a report goes to the project account by default`() = runTest {
        val e = engine()
        val calls = ArrayList<Event>()
        val repo = NostrDmRepository(e, torMode = { true }, torPeerLeg = { wrap, _ ->
            calls += wrap
            PublishResult(wrap.id().toHex(), 1059, listOf("wss://a.example"), emptyMap())
        })
        assertTrue(repo.sendReport(report, listOf("wss://a.example")))
        assertEquals(listOf(com.monostr.nostr.ClientTag.PROJECT_PUBKEY), pTags(calls.single()))
        e.close()
    }

    @Test
    fun `in tor mode a report goes only through the detached leg and defers nothing`() = runTest {
        com.monostr.nostr.SilentWsRelay(acceptEvents = true, answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            val calls = ArrayList<Pair<Event, List<String>>>()
            val repo = NostrDmRepository(e, projectPubkey = bob.publicKey().toHex(), torMode = { true },
                torPeerLeg = { wrap, relays ->
                    calls += wrap to relays
                    PublishResult(wrap.id().toHex(), 1059, emptyList(), mapOf(relays.first() to "blocked"))
                },
                deferSelf = { error("a report has no self copy to defer") })
            assertFalse(repo.sendReport(report, listOf(relay.url)))
            val (wrap, relays) = calls.single()
            assertEquals(listOf(relay.url), relays)
            assertEquals(listOf(bob.publicKey().toHex()), pTags(wrap))
            Thread.sleep(300)
            assertTrue(relay.events.isEmpty(), "the session published: ${relay.events}")
            e.close()
        }
    }

    /** Every kind 1059 the local database holds: after a report none may be left (final review item 1). */
    private suspend fun storedWraps(e: NostrEngine): List<Event> = e.query(rust.nostr.sdk.Filter().kind(Kind(1059u)))

    @Test
    fun `a sent report leaves no wrap in the local database`() = runTest {
        com.monostr.nostr.SilentWsRelay(acceptEvents = true, answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            assertTrue(NostrDmRepository(e, projectPubkey = bob.publicKey().toHex()).sendReport(report, listOf(relay.url)))
            assertTrue(com.monostr.nostr.awaitTrue { relay.events.isNotEmpty() })
            val id = eventOf(relay.events.single()).id().toHex()
            assertNull(e.eventById(id))
            assertTrue(storedWraps(e).isEmpty())
            e.close()
        }
    }

    @Test
    fun `a report no relay takes leaves no wrap in the local database`() = runTest {
        com.monostr.nostr.SilentWsRelay(rejectEvents = true, answerEose = true).use { relay ->
            val e = connectedEngine(relay)
            assertFalse(NostrDmRepository(e, projectPubkey = bob.publicKey().toHex()).sendReport(report, listOf(relay.url)))
            assertTrue(storedWraps(e).isEmpty())
            e.close()
        }
        val e = engine()
        assertFalse(NostrDmRepository(e).sendReport(report, emptyList()))
        assertTrue(storedWraps(e).isEmpty())
        e.close()
    }

    @Test
    fun `in tor mode a report is never stored`() = runTest {
        val e = engine()
        var id = ""
        val repo = NostrDmRepository(e, torMode = { true }, torPeerLeg = { wrap, _ ->
            id = wrap.id().toHex()
            assertNull(e.eventById(id), "the wrap was stored before the detached leg")
            PublishResult(id, 1059, listOf("wss://a.example"), emptyMap())
        })
        assertTrue(repo.sendReport(report, listOf("wss://a.example")))
        assertNull(e.eventById(id))
        assertTrue(storedWraps(e).isEmpty())
        e.close()
    }

    @Test
    fun `the self copy delay lies between 5 and 60 seconds`() {
        repeat(1_000) { val ms = NostrDmRepository.torSelfDelayMs(kotlin.random.Random(it)); assertTrue(ms in 5_000L..60_000L, "$ms") }
    }
}
