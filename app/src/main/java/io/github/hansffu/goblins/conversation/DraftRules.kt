package io.github.hansffu.goblins.conversation

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.ui.components.plain

internal fun Draft.answeredSinceEdit(thread: Conversation): Boolean {
    if (body.isBlank() || seen == null || !thread.completeTail) return false
    val question = thread.messages.find { it.id.remote == (parent ?: seen) && it.question } ?: return false
    val answer = thread.answerTo(question) ?: return false
    return thread.messages.dropWhile { it.id.remote != seen }.drop(1).contains(answer)
}

internal val Draft.title get() = subject ?: plain(body.lineSequence().first()).take(100)
internal val Draft.route get() = ThreadPage(entry, instance, goblin, thread)
