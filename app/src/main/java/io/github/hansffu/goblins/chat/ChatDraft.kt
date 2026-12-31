package io.github.hansffu.goblins.chat

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import io.github.hansffu.goblins.sync.uploadPath
import java.io.File
import kotlinx.coroutines.Job

internal data class PreparedFile(val bytes: ByteArray, val extension: String, val preview: ImageBitmap? = null,
                                 val name: String? = null)

internal class Attachment(
    label: String,
    val camera: File? = null,
    val prepare: (() -> PreparedFile)? = null,
) {
    var label by mutableStateOf(label)
    var path by mutableStateOf<String?>(null)
    var preview by mutableStateOf<ImageBitmap?>(null)
    var progress by mutableFloatStateOf(0f)
    var error by mutableStateOf<String?>(null)
    var job: Job? = null
    // Normally a file follows the whole draft. Returning queue entries can
    // append more text after an upload that hasn't even got a path yet.
    var position: Int? = null
}

private val mention = Regex("""(?<!\S)@(${uploadPath.pattern})(?=\s|$)""")

internal fun String.isPhotoPath() = endsWith(".jpg") || endsWith(".png")

// Parse only our generated references. Other @mentions belong to the user's text.
internal fun String.attachments(): Pair<String, List<String>> {
    val paths = mention.findAll(this).map { it.groupValues[1] }.toList()
    return if (paths.isEmpty()) this to paths else mention.replace(this, "").trim() to paths
}

// Keep captions separated by files in the same order in the sent bubble.
internal fun String.messageParts(): List<Pair<String, List<String>>> = buildList {
    var start = 0
    var caption = ""
    var paths = mutableListOf<String>()
    for (match in mention.findAll(this@messageParts)) {
        val between = substring(start, match.range.first)
        if (between.isNotBlank()) {
            if (paths.isNotEmpty()) add(caption to paths)
            caption = between.trim('\n')
            paths = mutableListOf()
        }
        paths.add(match.groupValues[1])
        start = match.range.last + 1
    }
    if (paths.isNotEmpty()) add(caption to paths)
    if (start < length) add(substring(start) to emptyList())
}

internal class ChatDraft {
    var composer by mutableStateOf(TextFieldState())
        private set
    val text get() = composer.text.toString()
    val files = mutableStateListOf<Attachment>()
    val ready get() = (text.isNotBlank() || files.isNotEmpty()) && files.all { it.path != null }

    // Move pending files with the end of their caption, whether the edit
    // came from the keyboard or a programmatic replacement.
    private fun trackEdit(before: CharSequence, after: CharSequence) {
        if (files.none { it.position != null }) return
        val prefix = before.commonPrefixWith(after).length
        val suffix = before.commonSuffixWith(after).length.coerceAtMost(minOf(before.length, after.length) - prefix)
        val oldEnd = before.length - suffix
        val newEnd = after.length - suffix
        for (file in files) {
            val at = file.position ?: continue
            if (at >= prefix) file.position = newEnd + (at - oldEnd).coerceAtLeast(0)
        }
    }

    val trackFiles = InputTransformation { trackEdit(originalText, asCharSequence()) }

    fun edit(value: String) {
        trackEdit(composer.text, value)
        composer.setTextAndPlaceCursorAtEnd(value)
    }

    fun message(): String {
        val body = StringBuilder(text)
        val end = body.length
        for (index in files.indices.reversed()) {
            val file = files[index]
            val at = file.position?.coerceIn(0, end) ?: end
            val separator = if (at > 0 || index > 0) "\n" else ""
            val after = if (at < body.length && !body[at].isWhitespace()) "\n" else ""
            body.insert(at, separator + "@" + checkNotNull(file.path) + after)
        }
        return body.toString()
    }

    fun submitted(): () -> Unit {
        val sent = text
        val included = files.toList()
        return {
            if (text == sent) edit("")
            included.forEach(::remove)
        }
    }

    fun remove(item: Attachment) {
        files.remove(item)
        item.job?.cancel()
        item.camera?.delete()
    }

    fun clear() {
        files.toList().forEach(::remove)
        composer = TextFieldState()
    }

    fun append(returned: List<String>) {
        if (returned.isEmpty()) return
        // Restore chips only when they can be separated without rewriting a
        // message. In a combined draft keep each mention next to its caption.
        if (returned.size == 1 && text.isEmpty() && files.isEmpty()) {
            val lines = returned.single().split('\n')
            val tail = lines.takeLastWhile { it.startsWith('@') && uploadPath.matches(it.drop(1)) }
            val caption = lines.dropLast(tail.size)
            if (tail.isNotEmpty() && caption != listOf("")) {
                edit(caption.joinToString("\n"))
                for (line in tail) files.add(Attachment(line.substringAfterLast('/')).also { it.path = line.drop(1) })
                return
            }
        }
        val earlier = if (files.all { it.path != null }) {
            val body = message()
            files.toList().forEach(::remove)
            body
        } else {
            files.forEach { if (it.position == null) it.position = text.length }
            text
        }
        val prefix = if (earlier.isEmpty() && files.isEmpty()) "" else earlier + "\n\n"
        // Returned messages go after existing files, unlike edits to their captions.
        composer.setTextAndPlaceCursorAtEnd(prefix + returned.joinToString("\n\n"))
    }
}
