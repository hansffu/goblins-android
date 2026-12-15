@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.hansffu.goblins.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.*

/** Missing, explicit null and present values are distinct on this wire. */
sealed interface Field<out T> {
    data object Missing : Field<Nothing>
    data class Present<T>(val value: T) : Field<T>
}

class WireCodec<T> internal constructor(
    name: String,
    val read: (JsonElement) -> T,
    val write: (T) -> JsonElement,
) : KSerializer<T> {
    override val descriptor = buildClassSerialDescriptor("goblins.$name")
    override fun deserialize(decoder: Decoder): T = read((decoder as JsonDecoder).decodeJsonElement())
    override fun serialize(encoder: Encoder, value: T) = (encoder as JsonEncoder).encodeJsonElement(write(value))
}

class Method<P, R> internal constructor(
    val name: String,
    val params: WireCodec<P>,
    val result: WireCodec<R>,
)

class Notification<P> internal constructor(val name: String, val params: WireCodec<P>)

internal fun <T> WireCodec<T>.optional(o: JsonObject, key: String): Field<T> =
    o[key]?.let { Field.Present(read(it)) } ?: Field.Missing

internal fun <T> JsonObjectBuilder.optional(key: String, field: Field<T>, codec: WireCodec<T>) {
    if (field is Field.Present) put(key, codec.write(field.value))
}

internal fun <T> WireCodec<T>.nullableValue() = WireCodec<T?>("nullable",
    { if (it == JsonNull) null else read(it) }, { it?.let(write) ?: JsonNull })

internal fun <T> WireCodec<T>.checked(test: (T) -> Boolean) = WireCodec<T>("checked",
    { read(it).also { v -> require(test(v)) } }, { require(test(it)); write(it) })

internal fun <T> arrayOfValues(codec: WireCodec<T>) = WireCodec<List<T>>("array",
    { it.jsonArray.map(codec.read) }, { JsonArray(it.map(codec.write)) })

internal fun <T> dictionary(codec: WireCodec<T>) = WireCodec<Map<String, T>>("dictionary",
    { it.jsonObject.mapValues { (_, v) -> codec.read(v) } },
    { JsonObject(it.mapValues { (_, v) -> codec.write(v) }) })

internal val rawValue = WireCodec<JsonElement>("raw", { it }, { it })
internal val textValue = WireCodec<String>("string",
    { require(it.jsonPrimitive.isString); it.jsonPrimitive.content }, { JsonPrimitive(it) })
internal val flagValue = WireCodec<Boolean>("boolean",
    { require(!it.jsonPrimitive.isString); it.jsonPrimitive.content.toBooleanStrict() }, { JsonPrimitive(it) })

private fun JsonElement.number(): String {
    require(!jsonPrimitive.isString)
    return jsonPrimitive.content
}

internal val intValue = WireCodec<Int>("int", { it.number().toInt() }, { JsonPrimitive(it) })
internal val uintValue = WireCodec<UInt>("uint", { it.number().toUInt() }, { JsonPrimitive(it) })
internal val ushortValue = WireCodec<UShort>("ushort", { it.number().toUShort() }, { JsonPrimitive(it) })
internal val ulongValue = WireCodec<ULong>("ulong", { it.number().toULong() }, { JsonPrimitive(it) })
