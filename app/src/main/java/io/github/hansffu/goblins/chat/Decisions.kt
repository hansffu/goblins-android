package io.github.hansffu.goblins.chat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.serialization.json.*

internal data class Answer(val open: Boolean = false, val fields: Map<String, JsonElement> = emptyMap())

private fun JsonObject.array(name: String) = get(name) as? JsonArray
private fun JsonObject.options(): List<Triple<JsonElement, String, String?>> {
    if (string("type") == "boolean") return listOf(
        Triple(JsonPrimitive(true), "Yes", null), Triple(JsonPrimitive(false), "No", null))
    val schema = this["items"] as? JsonObject ?: this
    val named = schema.array("anyOf") ?: schema.array("oneOf")
    if (named != null) return named.mapNotNull {
        val option = it as? JsonObject ?: return@mapNotNull null
        val id = option.string("const") ?: return@mapNotNull null
        Triple(JsonPrimitive(id), option.string("title") ?: id, option.string("description"))
    }
    return schema.array("enum").orEmpty().mapIndexedNotNull { index, value ->
        if (value !is JsonPrimitive || !value.isString) return@mapIndexedNotNull null
        val label = (schema.array("enumNames")?.getOrNull(index) as? JsonPrimitive)?.contentOrNull
        Triple(value, label ?: value.content, null)
    }
}

internal fun Form.content(answer: Answer): JsonObject? {
    val required = schema.array("required").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val properties = schema["properties"] as? JsonObject ?: return null
    if (!answer.fields.keys.containsAll(required)) return null
    val values = mutableMapOf<String, JsonElement>()
    for ((key, value) in answer.fields) {
        val field = properties[key] as? JsonObject ?: return null
        val text = (value as? JsonPrimitive)?.content.orEmpty()
        values[key] = when (field.string("type")) {
            "integer" -> JsonPrimitive(text.toLongOrNull() ?: return null)
            "number" -> JsonPrimitive(text.toBigDecimalOrNull() ?: return null)
            "string" -> value as? JsonPrimitive ?: return null
            "boolean" -> if (value is JsonPrimitive && !value.isString && value.booleanOrNull != null) value else return null
            "array" -> value as? JsonArray ?: return null
            else -> return null
        }
    }
    return JsonObject(values)
}

internal fun readable(text: String) = text.lineSequence().joinToString("\n") { safeLine(it) }

@Composable
private fun QuestionField(name: String, field: JsonObject, required: Boolean, value: JsonElement?,
                          update: (JsonElement?) -> Unit) {
    val type = field.string("type")
    val options = remember(field) { field.options() }
    val title = readable(field.string("title") ?: name)
    Text(if (required) title else "$title (optional)", fontWeight = FontWeight.SemiBold)
    field.string("description")?.let { Text(readable(it), color = muted) }
    when {
        type !in listOf("array", "string", "boolean", "integer", "number") ->
            Text("This field cannot be answered here.", color = muted)
        options.isNotEmpty() -> options.forEach { (id, label, description) ->
            val multiple = type == "array"
            val checked = (value as? JsonArray).orEmpty()
            val selected = if (multiple) id in checked else id == value
            Row(Modifier.fillMaxWidth().border(1.dp, if (selected) lime else line, RoundedCornerShape(14.dp))
                .clickable {
                    update(when {
                        multiple -> JsonArray(if (selected) checked - id else checked + id)
                        selected && !required -> null
                        else -> id
                    })
                }.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (multiple) Checkbox(selected, null) else RadioButton(selected, null)
                Column {
                    Text(readable(label))
                    if (description != null) Text(readable(description), color = muted)
                }
            }
        }
        type == "array" && (field["items"] as? JsonObject)?.string("type") == "string" ->
            OutlinedTextField((value as? JsonArray).orEmpty().joinToString("\n") { it.jsonPrimitive.content },
                { text -> update(if (text.isEmpty() && !required) null else JsonArray(text.lines().map(::JsonPrimitive))) },
                Modifier.fillMaxWidth(), maxLines = 5, placeholder = { Text("One answer per line") })
        type == "array" -> Text("This field cannot be answered here.", color = muted)
        else -> OutlinedTextField((value as? JsonPrimitive)?.content.orEmpty(),
            { update(if (it.isEmpty() && !required) null else JsonPrimitive(it)) },
            Modifier.fillMaxWidth(), maxLines = 5,
            placeholder = { Text(if (type == "string") "Answer" else "Number") })
    }
}

@Composable
internal fun DecisionCard(item: Decision, session: ChatSession, expand: (Inspection) -> Unit) {
    val view = session.screen
    val form = item.form
    val answer = session.answers[item.id] ?: Answer()
    val block = item.block?.let(view.details::get)
    val ready = item.block == null || block != null && item.block !in view.loading
    val enabled = view.enabled && ready
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().background(goldTint.copy(alpha = .42f), shape)
        .border(1.dp, amber.copy(alpha = .45f), shape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val heading = when {
            form == null -> "Permission"
            form.blocking -> "Question"
            else -> "Question · Not blocking"
        }
        val child = view.requester(item)
        Text(readable(heading + child?.let { " · ${it.name}" }.orEmpty()), color = amber, fontWeight = FontWeight.SemiBold)
        Text(readable(child?.ownTitle(item.title) ?: item.title))
        if (block != null) ToolDetails(block, expand, decision = true)
        if (!ready) Text("Loading details…", color = muted)
        val fields = form?.schema?.get("properties") as? JsonObject
        val count = if (form == null) item.options.size else fields?.values.orEmpty().sumOf {
            (it as? JsonObject)?.options()?.size ?: 0
        }
        TextButton({ session.answers[item.id] = answer.copy(open = !answer.open) }, enabled = ready) {
            Text(when {
                answer.open -> "Hide options ▴"
                count == 0 -> "Answer question ▾"
                else -> "Show $count options ▾"
            })
        }
        if (answer.open && form == null) {
            item.options.forEach { option ->
                OutlinedButton({ session.viewer?.decide(item, option.id) }, Modifier.fillMaxWidth(), enabled = enabled) {
                    Text(readable(option.label))
                }
            }
        } else if (answer.open && form != null) {
            fields?.forEach { (name, spec) ->
                key(name) {
                    QuestionField(name, spec as? JsonObject ?: params {},
                        JsonPrimitive(name) in form.schema.array("required").orEmpty(), answer.fields[name]) { value ->
                        val current = session.answers[item.id] ?: answer
                        session.answers[item.id] = current.copy(fields = if (value == null) current.fields - name
                            else current.fields + (name to value))
                    }
                }
            }
            val content = form.content(answer)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ session.viewer?.decide(item, "decline") }, Modifier.weight(1f), enabled = enabled) {
                    Text("Decline")
                }
                Button({ session.viewer?.decide(item, "accept", content) }, Modifier.weight(1f),
                    enabled = enabled && content != null) { Text("Send answer") }
            }
            TextButton({ session.viewer?.decide(item, "cancel") }, enabled = enabled) { Text("Dismiss question") }
        }
    }
}
