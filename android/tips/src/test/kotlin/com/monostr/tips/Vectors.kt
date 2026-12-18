package com.monostr.tips

import com.monostr.tips.event.Event
import com.monostr.tips.event.EventJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** One shared example of the tips protocol (docs/protocol/vectors/README.md): an event or an HTTP body, and what a reader must make of it. */
data class Vector(
    val name: String,
    val since: String,
    val sides: Set<String>,
    val event: Event?,
    val body: String?,
    val context: JsonObject,
    val valid: Boolean,
    val fields: JsonObject,
)

/** Reads the vector files of docs/protocol/vectors (the working directory of `:tips:test` is android/tips). */
object Vectors {
    private val dir = File("../../docs/protocol/vectors")

    private val TOP_KEYS = setOf("name", "since", "sides", "event", "body", "context", "expect")
    private val EXPECT_KEYS = setOf("valid", "fields")
    private val SIDES = setOf("client", "watcher")

    /** Strict: a missing or misspelt key fails the load, so a typo cannot turn a vector into one that checks nothing. */
    fun load(name: String): List<Vector> {
        val file = File(dir, "$name.json")
        return EventJson.json.parseToJsonElement(file.readText()).jsonArray.map { element ->
            val o = element.jsonObject
            val vectorName = o.getValue("name").jsonPrimitive.content
            require(o.keys.all { it in TOP_KEYS }) { "$vectorName: unknown keys ${o.keys - TOP_KEYS}" }
            val event = o["event"]?.let { EventJson.json.decodeFromJsonElement(Event.serializer(), it) }
            val body = o["body"]?.jsonPrimitive?.content
            require((event == null) != (body == null)) { "$vectorName: exactly one of event and body" }
            val expect = requireNotNull(o["expect"]) { "$vectorName: no expect" }.jsonObject
            require(expect.keys == EXPECT_KEYS) { "$vectorName: expect needs exactly $EXPECT_KEYS, has ${expect.keys}" }
            val sides = requireNotNull(o["sides"]) { "$vectorName: no sides" }.jsonArray.map { it.jsonPrimitive.content }.toSet()
            require(sides.isNotEmpty() && sides.all { it in SIDES }) { "$vectorName: sides must be client and/or watcher, are $sides" }
            Vector(
                name = vectorName,
                since = requireNotNull(o["since"]) { "$vectorName: no since" }.jsonPrimitive.content,
                sides = sides,
                event = event,
                body = body,
                context = requireNotNull(o["context"]) { "$vectorName: no context" }.jsonObject,
                valid = expect.getValue("valid").jsonPrimitive.boolean,
                fields = expect.getValue("fields").jsonObject,
            )
        }
    }

    /** A parsed value as the JSON a vector's `fields` holds it in. */
    fun json(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is List<*> -> JsonArray(value.map(::json))
        else -> throw IllegalArgumentException("no JSON form for ${value::class}")
    }
}
