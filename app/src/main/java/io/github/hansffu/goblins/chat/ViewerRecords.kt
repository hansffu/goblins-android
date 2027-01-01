package io.github.hansffu.goblins.chat

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal val wire = Json { ignoreUnknownKeys = true }

@Serializable
internal data class Block(
    val id: String, val kind: String, val revision: Long, val text: String, val truncated: Boolean,
    val title: String? = null, val status: String? = null, val category: String? = null,
    val detail: JsonElement? = null,
)

@Serializable
internal data class Turn(
    val id: String, val kind: String, val active: Boolean, val blocks: List<Block>,
    val parent: String? = null, val before: String? = null,
) {
    val hasAnswer get() = blocks.any { it.kind == "assistant" && it.text.isNotBlank() }
}

@Serializable internal data class Page(val turns: List<Turn>, val cursor: String?)
@Serializable internal data class Snapshot(val seq: Long, val state: Agent, val turns: List<Turn>, val cursor: String?)
@Serializable internal data class Queued(val id: String, val text: String)
@Serializable internal data class Choice(val id: String, val label: String)
@Serializable internal data class Form(val schema: JsonObject, val blocking: Boolean)
@Serializable internal data class Decision(
    val id: String, val title: String, val options: List<Choice>, val block: String? = null, val form: Form? = null,
)
@Serializable internal data class Control(
    val id: String, val label: String, val value: String, val options: List<Choice>, val category: String? = null,
) {
    val supported get() = (category ?: id) in setOf("model", "mode", "thought_level")
}
@Serializable internal data class SlashCommand(val name: String, val description: String)
@Serializable internal data class Agent(
    val status: String, val queue: List<Queued>, val pending: List<Decision>,
    val controls: List<Control>, val error: String?, val commands: List<SlashCommand> = emptyList(),
    val subagents: List<Subagent> = emptyList(),
)
@Serializable internal data class Chunk(val id: String, val revision: Long, val offset: Long, val data: String, val next: Long?)
@Serializable internal data class Accepted(val returned: List<String>)

internal fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.also { require(!it.isString) }.long
internal fun params(block: JsonObjectBuilder.() -> Unit) = buildJsonObject(block)

// Use a buffered stream. A clean EOF is distinguishable from a partial final frame.
internal fun InputStream.viewerFrame(): JsonObject? {
    val bytes = ByteArrayOutputStream()
    while (true) {
        when (val b = read()) {
            -1 -> if (bytes.size() == 0) return null else throw EOFException()
            10 -> return wire.parseToJsonElement(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)).jsonObject
            else -> {
                require(bytes.size() < 4 * 1024 * 1024)
                bytes.write(b)
            }
        }
    }
}

internal class IncompatibleViewer : Exception()
internal class ViewerLost : Exception()

internal data class Background(val turns: List<Turn>, val cursor: String?) {
    val latest get() = turns.lastOrNull { it.hasAnswer }
    val earlier get() = turns.filter { turn ->
        turn.id != latest?.id && (turn.before != null || turn.blocks.any { it.kind != "user" && (it.text.isNotBlank() || it.kind != "assistant") })
    }
}

internal data class ChatView(
    val agent: Agent? = null, val turns: List<Turn> = emptyList(), val cursor: String? = null,
    val groups: Map<String, Background> = emptyMap(), val details: Map<String, Block> = emptyMap(),
    val expanded: Set<String> = emptySet(), val loading: Set<String> = emptySet(),
    val online: Boolean = false, val actions: Set<String> = emptySet(), val error: String? = null,
    val generation: Long = 0, val openWork: Set<String> = emptySet(),
    val child: String? = null, val openChildren: Set<String> = emptySet(), val missing: Set<String> = emptySet(),
) {
    /** Subagents by the block that marks their start in the parent conversation. */
    val anchors by lazy { agent?.subagents.orEmpty().filter { it.id != null }.associateBy { it.id!! } }
    private val childBlocks by lazy { agent?.subagents.orEmpty().flatMap { it.parts }.map { it.id }.toSet() - anchors.keys }
    val loaded by lazy { (turns + groups.values.flatMap { it.turns }).flatMap { it.blocks }.associateBy { it.id } }

    /** The parent's view of a turn. Subagent work stays with its subagent. */
    fun shown(turn: Turn): Turn = if (anchors.isEmpty()) turn else turn.copy(blocks = turn.blocks.filter {
        it.id in anchors || it.kind != "subagent" && it.id !in childBlocks
    })
    fun requester(item: Decision) = item.block?.let { id -> agent?.subagents?.find { child -> child.parts.any { it.id == id } } }

    val enabled get() = online && actions.isEmpty() && agent?.status in setOf("idle", "working", "paused")
    val canInterrupt get() = online && agent?.status == "working" && actions.all { it == "steer" }
    fun display(block: Block): Block = details[block.id]?.takeIf { it.revision >= block.revision || block.truncated } ?: block
}
