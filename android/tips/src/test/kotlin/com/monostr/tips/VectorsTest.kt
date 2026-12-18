package com.monostr.tips

import com.monostr.tips.event.Event
import com.monostr.tips.event.EventId
import com.monostr.tips.event.EventJson
import com.monostr.tips.event.UnsignedEvent
import com.monostr.tips.watcher.WatcherClient
import com.monostr.tips.watcher.WatcherException
import com.monostr.tips.watcher.WatcherInfo
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest

/**
 * Runs the shared protocol vectors (docs/protocol/vectors) against this module, client side. For each vector: the parse
 * result must be valid or not as `expect.valid` says, and every key of `expect.fields` must equal the parsed value. A key
 * the mapping of its kind does not know fails the test, so a vector cannot claim something that is never checked.
 */
class VectorsTest {

    @Test
    fun `payment info vectors`() = run("payment-info") { v ->
        when (val info = PaymentInfo.parse(v.event!!)) {
            PaymentInfo.Disabled -> null
            is PaymentInfo.Enabled -> buildMap {
                put("address", info.address.encode())
                put("network", NetworkTag.toTag(info.network))
                put("watcher_pubkey", info.watcherPubkey)
                put("amounts_hidden", info.amountsHidden)
                when (val w = info.watcher) {
                    is Watcher.Http -> {
                        put("watcher_form", "url")
                        put("watcher_url", w.url)
                    }
                    is Watcher.Personal -> {
                        put("watcher_form", "pubkey")
                        put("watcher_relays", w.relays)
                    }
                }
            }
        }
    }

    /** `online` is [WatcherStatus.isOnline] at `context.now`; `for_self` is the app's check before kind 10037 (`recipient == context.self`). */
    @Test
    fun `watcher status vectors`() = run("status") { v ->
        WatcherStatus.parse(v.event!!)?.let { s ->
            mapOf(
                "watcher_pubkey" to s.watcherPubkey,
                "recipient" to s.recipient,
                "address" to s.address.encode(),
                "network" to s.network?.let(NetworkTag::toTag),
                "height" to s.height,
                "version" to s.version,
                "protocol" to s.protocol,
                "online" to s.isOnline(v.context.getValue("now").jsonPrimitive.long),
                "for_self" to (s.recipient == v.context.getValue("self").jsonPrimitive.content),
            )
        }
    }

    /** The body is served by a local fake watcher and read with [WatcherClient.info]; a [WatcherException.Protocol] is «not valid». */
    @Test
    fun `watcher info vectors`() = run("info") { v ->
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody(v.body!!))
            val client = WatcherClient(server.url("/").toString(), FakeSigner("a".repeat(64)), okhttp3.OkHttpClient(), clock = { 1_767_225_600L })
            val info: WatcherInfo? = try {
                client.info()
            } catch (e: WatcherException.Protocol) {
                null
            }
            info?.let {
                mapOf(
                    "pubkey" to it.pubkey,
                    "relays" to it.relays,
                    "network" to it.network,
                    "height" to it.height,
                    "version" to it.version,
                    "protocol" to it.protocol,
                    "supports_hidden_amounts" to ProtocolVersion.supportsHiddenAmounts(it.protocol),
                )
            }
        } finally {
            server.shutdown()
        }
    }

    /**
     * [TipIntent.parse]; `context.now` is not used, the client checks no time. `sender` is the event author (the intent
     * keeps no copy), `bound` whether a well-formed `pid_nonce` was read (the client does not check the binding, a watcher
     * rule), `note` null for a profile tip, `amount` null when the tag
     * is missing.
     */
    @Test
    fun `tip intent vectors`() = run("intent") { v ->
        TipIntent.parse(v.event!!)?.let { i ->
            mapOf(
                "recipient" to i.recipientPubkey,
                "sender" to v.event.pubkey,
                "note" to i.noteId,
                "amount" to (if (i.hideAmount) null else i.amount),
                "pid" to i.paymentId.hex,
                "bound" to (i.pidNonce != null),
                "anon" to i.anonymous,
                "type" to i.type.tag,
                "expiration" to i.expiration,
                "comment" to i.comment,
            )
        }
    }

    /**
     * [TipReceipt.parse], then [ReceiptValidator.isValid] against `context.recipient` and `context.payment_info` (JSON
     * null: the recipient has none, [PaymentInfo.Disabled]). With `context.earlier_receipts` the receipts the reader
     * already holds count too: `count` and `total` ([ReceiptValidator.total]) are over the valid ones and this one.
     * Vectors with `deletions` or `client_network` need the reader's database and network setting: `TipVectorsTest` in
     * android/nostr runs them through the repository.
     */
    @Test
    fun `tip receipt vectors`() = run("receipt", skip = { "deletions" in it.context || "client_network" in it.context }) { v ->
        val recipient = v.context.getValue("recipient").jsonPrimitive.content
        val info = when (val pi = v.context.getValue("payment_info")) {
            JsonNull -> PaymentInfo.Disabled
            else -> PaymentInfo.parse(EventJson.json.decodeFromJsonElement(Event.serializer(), pi))
        }
        fun counted(e: Event): TipReceipt? = TipReceipt.parse(e)?.takeIf { ReceiptValidator.isValid(it, recipient, info) }
        counted(v.event!!)?.let { r ->
            val earlier = v.context["earlier_receipts"]?.jsonArray
                ?.mapNotNull { counted(EventJson.json.decodeFromJsonElement(Event.serializer(), it)) }.orEmpty()
            val all = earlier + r
            mapOf(
                "watcher_pubkey" to r.watcherPubkey,
                "recipient" to r.recipientPubkey,
                "sender" to r.senderPubkey,
                "note" to r.noteId,
                "amount" to r.amount,
                "intent" to r.intentId,
                "type" to r.type.tag,
                "count" to all.size,
                "total" to ReceiptValidator.total(all),
            )
        }
    }

    /** The events in the files, also those in a `context`, are what their ids say (no hand edit after signing). */
    @Test
    fun `vector event ids match their content`() {
        fun check(name: String, e: Event) =
            assertEquals(e.id, EventId.compute(e.pubkey, UnsignedEvent(e.kind, e.content, e.tags, e.createdAt)), "$name: id")
        fun walk(name: String, element: JsonElement) {
            when (element) {
                is JsonObject -> if ("sig" in element) check(name, EventJson.json.decodeFromJsonElement(Event.serializer(), element))
                    else element.forEach { (key, value) -> walk("$name.$key", value) }
                is JsonArray -> element.forEachIndexed { i, value -> walk("$name[$i]", value) }
                else -> Unit
            }
        }
        for (file in FILES) for (v in Vectors.load(file)) {
            v.event?.let { check(v.name, it) }
            walk("${v.name}.context", v.context)
        }
    }

    /**
     * The vector files are locked: SHA256SUMS (the output of `sha256sum *.json` in the folder) names every `*.json` file
     * of the folder and its SHA-256. A changed, added or removed vector file fails until the list is written again on purpose.
     */
    @Test
    fun `vector files match their checksums`() {
        val dir = File("../../docs/protocol/vectors")
        val listed = File(dir, "SHA256SUMS").readLines().filter { it.isNotEmpty() }.associate { line ->
            val (sum, file) = line.split("  ", limit = 2).also { require(it.size == 2 && it[0].length == 64 && '/' !in it[1]) { "SHA256SUMS: bad line '$line'" } }
            file to sum
        }
        val failures = mutableListOf<String>()
        for ((file, sum) in listed) {
            val f = File(dir, file)
            if (!f.isFile) {
                failures += "$file: listed in SHA256SUMS but missing"
                continue
            }
            val got = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
            if (got != sum) failures += "$file: SHA-256 $got, SHA256SUMS says $sum"
        }
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().map { it.name }
        assertTrue(files.isNotEmpty(), "no vector files")
        files.filter { it !in listed }.forEach { failures += "$it is not in SHA256SUMS" }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    /** The README promises unique names across all files. */
    @Test
    fun `vector names are unique across all files`() {
        val names = FILES.flatMap { file -> Vectors.load(file).map { it.name } }
        val twice = names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertTrue(twice.isEmpty(), "names used more than once: $twice")
    }

    /**
     * Parses every client vector of [file] but those [skip] names with [parse] (null = not valid) and collects every
     * mismatch, so one run names all failing vectors at once.
     */
    private fun run(file: String, skip: (Vector) -> Boolean = { false }, parse: suspend (Vector) -> Map<String, Any?>?) = runTest {
        val vectors = Vectors.load(file).filter { "client" in it.sides && !skip(it) }
        assertTrue(vectors.isNotEmpty(), "$file: no client vectors")
        val failures = mutableListOf<String>()
        for (v in vectors) {
            val parsed = parse(v)
            if ((parsed != null) != v.valid) {
                failures += "${v.name}: expected valid=${v.valid}, got valid=${parsed != null}"
                continue
            }
            val actual: Map<String, JsonElement> = parsed.orEmpty().mapValues { Vectors.json(it.value) }
            for ((key, expected) in v.fields) {
                val got = actual[key]
                when {
                    key !in actual -> failures += "${v.name}: field '$key' is not known for this kind"
                    got != expected -> failures += "${v.name}: field '$key' expected $expected, got $got"
                }
            }
        }
        assertTrue(failures.isEmpty(), "$file:\n" + failures.joinToString("\n"))
    }

    private companion object {
        val FILES = listOf("payment-info", "status", "info", "intent", "receipt")
    }
}
