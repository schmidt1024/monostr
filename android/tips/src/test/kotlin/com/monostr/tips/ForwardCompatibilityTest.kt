package com.monostr.tips

import com.monostr.monero.Address
import com.monostr.monero.MoneroKeys
import com.monostr.monero.Network
import com.monostr.tips.event.Event
import com.monostr.tips.event.UnsignedEvent
import com.monostr.tips.watcher.WatcherClient
import com.monostr.tips.watcher.WatcherException
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Protocol 1.0 freeze: receivers ignore tags and JSON fields they do not know. */
class ForwardCompatibilityTest {
    private val signer = FakeSigner("a".repeat(64))
    private val mainnet = "42nsXK8WbVGTNayQ6Kjw5UdgqbQY5KCCufdxdCgF7NgTfjC69Mna7DJSYyie77hZTQ8H92G2HwgFhgEUYnDzrnLnQdF28r3"
    private val unknownTags = listOf(listOf("onion", "abc.onion"), listOf("x-future", "1", "2", "3"))

    private fun Event.withUnknownTags(): Event = copy(tags = tags + unknownTags)

    @Test
    fun `kind 10037 payment info ignores unknown tags`() = runTest {
        val signed = signer.sign(PaymentInfo.build(Address.parse(mainnet), Watcher.Http("https://watcher.monostr.com", "c".repeat(64)), 1))
        val plain = PaymentInfo.parse(signed)
        assertNotNull((plain as PaymentInfo.Enabled))
        assertEquals(plain, PaymentInfo.parse(signed.withUnknownTags()))
    }

    @Test
    fun `kind 9738 tip intent ignores unknown tags`() = runTest {
        val pid = PaymentId.parse("0123456789abcdef")!!
        val signed = signer.sign(
            TipIntent.create("b".repeat(64), "c".repeat(64), 5_000_000_000L, TipType.LIKE, "hi", pid, createdAt = 1700000000).toUnsignedEvent(),
        )
        val plain = TipIntent.parse(signed)
        assertNotNull(plain)
        assertEquals(plain, TipIntent.parse(signed.withUnknownTags()))
    }

    @Test
    fun `kind 9739 tip receipt ignores unknown tags`() = runTest {
        val signed = signer.sign(
            TipReceipt.build("b".repeat(64), "c".repeat(64), "a".repeat(64), 4_900_000_000L, "e".repeat(64), TipType.BOOST, createdAt = 1700000100),
        )
        val plain = TipReceipt.parse(signed)
        assertNotNull(plain)
        assertEquals(plain, TipReceipt.parse(signed.withUnknownTags()))
    }

    @Test
    fun `kind 10038 watcher status ignores unknown tags`() = runTest {
        val address = MoneroKeys.generate().address(Network.MAINNET)
        val tags = listOf(
            listOf("p", "b".repeat(64)), listOf("address", address.encode()), listOf("network", "mainnet"),
            listOf("height", "3512345"), listOf("version", "0.4.0"), listOf("protocol", "1.0"),
        )
        val signed = signer.sign(UnsignedEvent(Kinds.WATCHER_STATUS, "", tags, 1_000))
        val plain = WatcherStatus.parse(signed)
        assertNotNull(plain)
        assertEquals(plain, WatcherStatus.parse(signed.withUnknownTags()))
    }

    // --- GET /v1/info ---

    private val server = MockWebServer()

    @BeforeEach
    fun start() = server.start()

    @AfterEach
    fun stop() = server.shutdown()

    private fun client() = WatcherClient(server.url("/").toString(), signer, okhttp3.OkHttpClient(), clock = { 1_700_000_000L })

    private val d = "d".repeat(64)

    private fun infoBody(protocol: String?, extra: String = "") =
        """{"pubkey":"$d","relays":["wss://relay.monostr.com"],"network":"mainnet","height":3512345,"version":"0.6.0"""" +
            (protocol?.let { ""","protocol":$it""" } ?: "") + extra + "}"

    @Test
    fun `info ignores unknown top-level fields of any shape`() = runTest {
        server.enqueue(MockResponse().setBody(infoBody("\"1.0\"", ""","onion":"abc.onion","future":{"a":[1]}""")))
        val info = client().info()
        assertEquals(d, info.pubkey)
        assertEquals(listOf("wss://relay.monostr.com"), info.relays)
        assertEquals("mainnet", info.network)
        assertEquals(3512345L, info.height)
        assertEquals("0.6.0", info.version)
        assertEquals("1.0", info.protocol)
    }

    @Test
    fun `info with protocol absent reads as null`() = runTest {
        server.enqueue(MockResponse().setBody(infoBody(null)))
        assertEquals(null, client().info().protocol)
    }

    @Test
    fun `info with protocol null reads as null`() = runTest {
        server.enqueue(MockResponse().setBody(infoBody("null")))
        assertEquals(null, client().info().protocol)
    }

    @Test
    fun `info with protocol as json number is a protocol error`() = runTest {
        server.enqueue(MockResponse().setBody(infoBody("1.0")))
        assertThrowsSuspend<WatcherException.Protocol> { client().info() }
    }
}
