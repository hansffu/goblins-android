@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.hansffu.goblins.protocol

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.Closeable
import java.io.EOFException
import java.io.StringReader
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/**
 * One duplex channel. Reads suspend until at least one byte or EOF (-1).
 * Writes send and flush all bytes. Both operations must be cancellable and
 * close must promptly unblock them, including when called from another thread.
 */
interface RpcStream : Closeable {
    suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int
    suspend fun write(bytes: ByteArray)
}

internal const val FRAME_MS = 3000L
internal const val RESPONSE_BYTES = 1024 * 1024
class ResponseTooLarge : java.io.IOException("Host reply exceeds the local $RESPONSE_BYTES byte limit")

private fun contentLength(header: String): Int {
    var length: Int? = null
    var contentType = false
    for (line in header.removeSuffix("\r\n\r\n").split("\r\n")) {
        require(':' in line)
        val value = line.substringAfter(':').trim()
        when (line.substringBefore(':').lowercase()) {
            "content-length" -> {
                require(length == null && value.isNotEmpty() && value.all { it in '0'..'9' })
                length = value.toIntOrNull() ?: throw ResponseTooLarge()
            }
            "content-type" -> {
                require(!contentType && value in setOf("application/json", "application/vscode-jsonrpc; charset=utf-8"))
                contentType = true
            }
            else -> error("Unknown RPC header")
        }
    }
    require(length != null && length > 0)
    if (length > RESPONSE_BYTES) throw ResponseTooLarge()
    return length
}

internal fun frame(body: JsonObject, limit: Int): ByteArray {
    val bytes = body.toString().encodeToByteArray(throwOnInvalidSequence = true)
    require(bytes.size <= limit) { "RPC request exceeds $limit bytes" }
    return "Content-Length: ${bytes.size}\r\n\r\n".encodeToByteArray() + bytes
}

private suspend fun RpcStream.fill(buffer: ByteArray, offset: Int, length: Int): Int {
    val n = read(buffer, offset, length)
    if (n == -1) throw EOFException("RPC stream ended")
    check(n in 1..length)
    return n
}

internal suspend fun RpcStream.readFrame(): JsonObject {
    val header = ByteArray(256)
    fill(header, 0, 1) // An idle Host connection has no frame deadline.
    val bytes = withTimeout(FRAME_MS) {
        var n = 1
        while (n < 4 || header[n - 4] != 13.toByte() || header[n - 3] != 10.toByte() ||
            header[n - 2] != 13.toByte() || header[n - 1] != 10.toByte()) {
            require(n < header.size) { "RPC header too long" }
            n += fill(header, n, 1)
        }
        val length = contentLength(header.decodeToString(0, n, throwOnInvalidSequence = true))
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) offset += fill(body, offset, length - offset)
        body
    }
    return parseObject(bytes.decodeToString(throwOnInvalidSequence = true))
}

// JsonObject alone would silently keep the last occurrence of duplicate keys.
internal fun parseObject(text: String): JsonObject = JsonReader(StringReader(text)).use { reader ->
    reader.strictness = Strictness.STRICT
    val result = reader.element(0).jsonObject
    require(reader.peek() == JsonToken.END_DOCUMENT)
    result
}

private fun JsonReader.element(depth: Int): JsonElement = when (peek()) {
    JsonToken.BEGIN_OBJECT -> {
        require(depth < 32)
        beginObject()
        val values = mutableMapOf<String, JsonElement>()
        while (hasNext()) {
            val key = nextName()
            require(key !in values) { "Duplicate JSON key" }
            values[key] = element(depth + 1)
        }
        endObject()
        JsonObject(values)
    }
    JsonToken.BEGIN_ARRAY -> {
        require(depth < 32)
        beginArray()
        val items = mutableListOf<JsonElement>()
        while (hasNext()) items.add(element(depth + 1))
        endArray()
        JsonArray(items)
    }
    JsonToken.NUMBER -> JsonUnquotedLiteral(nextString())
    JsonToken.STRING -> JsonPrimitive(nextString())
    JsonToken.BOOLEAN -> JsonPrimitive(nextBoolean())
    JsonToken.NULL -> { nextNull(); JsonNull }
    else -> error("Expected a JSON value")
}
