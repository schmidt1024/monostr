package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.awaitTrue
import com.monostr.tips.RelayHosts
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Keys
import java.nio.file.Path

/** The relay hints of an own article's naddr («Share as note», spec 2026-12-06): [noteLink]'s rule, accepted relays first. */
class ArticleHintsTest {
    @TempDir lateinit var dir: Path
    private val a = "wss://a.example.com"
    private val b = "wss://b.example.com"
    private val c = "wss://c.example.com"
    private val onion = "wss://abcdefghijklmnopabcdefghijklmnopabcdefghijklmnopabcd.onion"
    private val lan = "ws://192.168.1.5:7777"
    private val everyone = { _: String -> true }

    @Test fun acceptedRelaysArePreferred() {
        assertEquals(listOf(c), chooseHints(listOf("$c/"), listOf(a, b, c), setOf(a, b, c), everyone))
    }

    @Test fun withoutAcceptedOnesTheConnectedOwnRelaysCount() {
        assertEquals(listOf(a, b), chooseHints(emptyList(), listOf(a, b, c), setOf(a, b, c), everyone))
        assertEquals(listOf(b), chooseHints(emptyList(), listOf(a, b), setOf(b), everyone))
    }

    @Test fun anOnionHostIsDroppedEvenWhenAllowed() {
        assertEquals(listOf(a), chooseHints(listOf(onion, a), listOf(onion, a), setOf(onion, a), everyone))
    }

    @Test fun aRelayTheFilterRefusesIsDropped() {
        assertEquals(listOf(a), chooseHints(listOf(lan, a), listOf(lan, a), setOf(lan, a), RelayHosts::isPublicWss))
    }

    @Test fun atMostTwo() {
        assertEquals(listOf(a, b), chooseHints(listOf(a, b, c), emptyList(), setOf(a, b, c), everyone))
    }

    @Test fun noneLeftMeansNoHint() {
        assertTrue(chooseHints(listOf(onion, lan), listOf(onion, lan), setOf(onion, lan), RelayHosts::isPublicWss).isEmpty())
        assertTrue(chooseHints(listOf(a), listOf(a), emptySet(), everyone).isEmpty(), "not connected")
    }

    @Test
    fun theRepositoryNamesAConnectedRelayOnlyWhenTheFilterAllowsIt() = runTest {
        SilentWsRelay(acceptEvents = true).use { relay ->
            val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(Keys.generate().secretKey().toHex()), listOf(relay.url))
            e.connect()
            assertTrue(awaitTrue { e.connectedNormalRelayUrls().isNotEmpty() }, "loopback relay never connected")
            // a loopback relay is private: the default filter names none
            assertTrue(NostrPublishRepository(e).articleHints(listOf(relay.url)).isEmpty())
            assertEquals(listOf(relay.url), NostrPublishRepository(e, hintAllowed = { true }).articleHints(listOf(relay.url)))
            assertEquals(listOf(relay.url), NostrPublishRepository(e, hintAllowed = { true }).articleHints())
            e.close()
        }
    }

    @Test fun sourceHintsDropsOnionAndWsAndKeepsTwo() {
        val hints = sourceHints(listOf("wss://a.onion", "ws://b.com", "wss://c.com/", "wss://d.com", "wss://e.com"))
        assertEquals(listOf("wss://c.com", "wss://d.com"), hints)
    }

    @Test fun sourceHintsNeedNoConnection() {
        assertEquals(listOf(a, b), sourceHints(listOf(a, "$b/", a)))
        assertEquals(emptyList<String>(), sourceHints(emptyList()))
    }

    @Test fun sourceHintsDropCredentialsQueryAndFragmentButKeepAPath() {
        assertEquals(emptyList<String>(), sourceHints(listOf("wss://u:p@c.com", "wss://c.com/?x=1", "wss://c.com/#f", "wss://u@c.com")))
        // the existing rule takes a path (a relay may live under one): kept, slash trimmed
        assertEquals(listOf("wss://c.com/path"), sourceHints(listOf("wss://c.com/path/")))
        assertEquals(listOf("wss://d.com"), sourceHints(listOf("wss://u:p@c.com", "wss://d.com")))
    }
}
