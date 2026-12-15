package io.github.hansffu.goblins.ui.components

import java.net.URI

internal data class MessageBlock(val text: String, val language: String? = null, val table: Boolean = false, val code: String? = null)

private val fence = Regex("""(?m)^`{3}([^`\r\n]*)(?:\r\n|\n|\r|\z)""")
private val dividerCell = Regex(""":?-+:?""")
private fun tableDivider(line: String) = '|' in line &&
    line.trim().trim('|').split('|').all { dividerCell.matches(it.trim()) }

// Index the original body so Copy preserves tabs, CRLF and the newline before the closing fence.
internal fun messageBlocks(body: String, limit: Int = body.length): List<MessageBlock> = buildList {
    fun prose(value: String) {
        val lines = value.lines()
        var i = 0
        while (i < lines.size) {
            val start = i++
            if ('|' in lines[start] && i < lines.size && tableDivider(lines[i])) {
                while (i < lines.size && '|' in lines[i]) i++
                add(MessageBlock(lines.subList(start, i).joinToString("\n"), table = true))
            } else if (lines[start].isNotBlank()) add(MessageBlock(lines[start]))
        }
    }
    var start = 0
    fun code(end: Int, language: String) {
        if (start < limit || end == limit) add(MessageBlock(body.substring(start, minOf(end, limit)), language,
            code = body.substring(start, end)))
    }
    var language: String? = null
    for (match in fence.findAll(body)) {
        if (language == null) {
            if (match.range.first >= limit) break
            prose(body.substring(start, match.range.first))
            language = plain(match.groupValues[1])
        } else {
            if (match.groupValues[1].isNotBlank()) continue
            code(match.range.first, language)
            language = null
        }
        start = match.range.last + 1
        if (start >= limit && language == null) return@buildList
    }
    if (language == null) prose(body.substring(start, limit)) else code(body.length, language)
}

internal fun previewLimit(body: String): Int {
    var lines = 1
    for (i in body.indices) {
        if (i == 4000 || body[i] == '\n' && ++lines > 25)
            return if (body[i - 1].isHighSurrogate()) i - 1 else i
    }
    return body.length
}

internal fun webAddress(raw: String): URI? {
    if (safeLine(raw) != raw) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    return uri.takeIf { it.scheme in listOf("http", "https") && it.host != null && it.rawUserInfo == null }
}

// No nested markup, autolinks or HTML interpretation.
internal val inlineToken = Regex("""(!?)\[([^\[\]]*)\]\(([^\s)]+)\)|`([^`]+)`|\*\*([^*]+)\*\*|\*([^*]+)\*""")
