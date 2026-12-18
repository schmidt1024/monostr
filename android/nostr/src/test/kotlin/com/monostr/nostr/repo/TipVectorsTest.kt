package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Event
import rust.nostr.sdk.Keys
import java.io.File
import java.nio.file.Path

/**
 * Runs the receipt vectors of docs/protocol/vectors/receipt.json that need more than a parser: a reader's database
 * (`context.deletions`, `context.earlier_receipts`) or its network setting (`context.client_network`). Each runs through
 * [NostrTipsRepository] as the app counts the tips of a note: the payment info, the receipts and the kind 5 events are
 * stored, then [NostrTipsRepository.localReceipts] for the tipped note (`e`) and its author (`context.recipient`). Valid
 * means the receipt is among the counted ones; `count` and `total` are the note's summary. A mainnet client is the
 * repository with `testNetworks = false`. The other receipt vectors run in android/tips (`VectorsTest`).
 */
class TipVectorsTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `receipt vectors that need the reader's database or network`() = runTest {
        val vectors = load("receipt").filter { v ->
            "client" in v.sides && listOf("deletions", "client_network", "earlier_receipts").any { it in v.context }
        }
        assertTrue(vectors.isNotEmpty(), "receipt: no vectors for the repository")
        val failures = mutableListOf<String>()
        for ((n, v) in vectors.withIndex()) {
            val engine = NostrEngine.create(dir.resolve("lmdb-$n").toString(), LocalSigner(Keys.generate().secretKey().toHex()), emptyList())
            try {
                val got = judge(engine, v)
                if ((got != null) != v.valid) {
                    failures += "${v.name}: expected valid=${v.valid}, got valid=${got != null}"
                    continue
                }
                for ((key, expected) in v.fields) {
                    val actual = got.orEmpty()
                    when {
                        key !in actual -> failures += "${v.name}: field '$key' is not known for this kind"
                        actual[key] != expected -> failures += "${v.name}: field '$key' expected $expected, got ${actual[key]}"
                    }
                }
            } finally {
                engine.close()
            }
        }
        assertTrue(failures.isEmpty(), "receipt:\n" + failures.joinToString("\n"))
    }

    /** The vector's receipt as the repository counts it; null when it is not counted. */
    private suspend fun judge(engine: NostrEngine, v: RawVector): Map<String, JsonElement>? {
        val recipient = v.context.getValue("recipient").jsonPrimitive.content
        v.context.getValue("payment_info").takeIf { it != JsonNull }?.let { engine.save(event(it)) }
        v.context["earlier_receipts"]?.jsonArray?.forEach { engine.save(event(it)) }
        val receipt = event(v.event)
        engine.save(receipt)
        v.context["deletions"]?.jsonArray?.forEach { engine.save(event(it)) }
        val mainnetOnly = when (val network = v.context["client_network"]?.jsonPrimitive?.content) {
            null, "stagenet" -> false
            "mainnet" -> true
            else -> error("${v.name}: unknown client_network $network")
        }
        val note = requireNotNull(v.event["tags"]!!.jsonArray.firstOrNull { it.jsonArray[0].jsonPrimitive.content == "e" }) {
            "${v.name}: the repository counts tips of a note, the receipt needs an e tag"
        }.jsonArray[1].jsonPrimitive.content
        val repo = NostrTipsRepository(engine, testNetworks = !mainnetOnly) { CLOCK }
        val summary = repo.localReceipts(mapOf(note to recipient))[note] ?: return null
        val r = summary.receipts.firstOrNull { it.id == receipt.id().toHex() } ?: return null
        return mapOf(
            "watcher_pubkey" to JsonPrimitive(r.watcherPubkey),
            "recipient" to JsonPrimitive(r.recipientPubkey),
            "sender" to (r.senderPubkey?.let(::JsonPrimitive) ?: JsonNull),
            "note" to (r.noteId?.let(::JsonPrimitive) ?: JsonNull),
            "amount" to (r.amount?.let(::JsonPrimitive) ?: JsonNull),
            "intent" to JsonPrimitive(r.intentId),
            "type" to JsonPrimitive(r.type.tag),
            "count" to JsonPrimitive(summary.count),
            "total" to JsonPrimitive(summary.total),
        )
    }

    private fun event(json: JsonElement): Event = Event.fromJson(json.toString())

    /** One vector of the shared files, read without the loader of android/tips (its test sources are not shared). */
    private class RawVector(val name: String, val sides: Set<String>, val event: JsonObject, val context: JsonObject, val valid: Boolean, val fields: JsonObject)

    /** The working directory of `:nostr:testDebugUnitTest` is android/nostr. Strict like the android/tips loader. */
    private fun load(name: String): List<RawVector> =
        Json.parseToJsonElement(File("../../docs/protocol/vectors/$name.json").readText()).jsonArray.map { element ->
            val o = element.jsonObject
            val vectorName = o.getValue("name").jsonPrimitive.content
            require(o.keys == setOf("name", "since", "sides", "event", "context", "expect")) { "$vectorName: keys ${o.keys}" }
            val expect = o.getValue("expect").jsonObject
            require(expect.keys == setOf("valid", "fields")) { "$vectorName: expect needs exactly valid and fields, has ${expect.keys}" }
            val sides = o.getValue("sides").jsonArray.map { it.jsonPrimitive.content }.toSet()
            require(sides.isNotEmpty() && sides.all { it == "client" || it == "watcher" }) { "$vectorName: sides $sides" }
            RawVector(
                name = vectorName,
                sides = sides,
                event = o.getValue("event").jsonObject,
                context = o.getValue("context").jsonObject,
                valid = expect.getValue("valid").jsonPrimitive.boolean,
                fields = expect.getValue("fields").jsonObject,
            )
        }

    private companion object {
        /** The repository's clock: an hour after the vectors' base time (no payment info refresh depends on it here). */
        const val CLOCK = 1_767_229_200L
    }
}
