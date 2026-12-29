package io.github.hansffu.goblins.domain

class Threads(host: HostOverview, val goblin: Goblin) {
    private val waiting = host.waiting.filter { it.goblin.id == goblin.id }
    private val owed = waiting.mapNotNull { it.conversation }.sortedBy { it.changedAt }
    private val all = host.live?.conversations.orEmpty().filter { it.goblin == goblin.id }
        .sortedByDescending { it.messages.lastOrNull()?.createdAt }
    val resolved = all.filter { it.status == "resolved" }
    val open = owed + all.filter { it.status != "resolved" && it !in owed }
    fun owes(thread: Conversation) = thread in owed
}

// A direct message goes into the Goblin's chat, not its inbox, so it never answers a question there.
fun Conversation.answerTo(question: Message): Message? {
    val later = messages.dropWhile { it.id != question.id }.drop(1).filter { !it.direct }
    return later.firstOrNull { it.fromHuman && it.parent == question.id.remote }
        ?: later.firstOrNull()?.takeIf { it.fromHuman && it.parent == null }
}

fun Conversation.activeQuestion() = messages.lastOrNull { it.question && !it.fromHuman }
    ?.takeIf { completeTail && answerTo(it) == null && messages.dropWhile { m -> m != it }.none { m -> m.fromHuman && !m.direct } }

data class Destination(val instance: String, val goblin: ItemId, val thread: Conversation? = null)
sealed interface Delivery {
    data class Sent(val conversation: String, val message: Message) : Delivery
    data object Blocked : Delivery
    data object NotSent : Delivery
    data object Unconfirmed : Delivery
    /** The agent didn't take a direct message. Nothing was recorded. */
    data class Refused(val reason: String) : Delivery
}

// Two explicit parents distinguish identical short replies to different questions.
// With either link absent, keep guarding the same body on this target.
// Direct messages and inbox messages never guard each other: they reach different places.
fun Send.blocks(recipient: ItemId, thread: String?, replyTo: String?, text: String, direct: Boolean = false): Boolean =
    this.direct == direct && !raidOperation && !operation.remote.startsWith("run-") && decision == null && goblin == recipient && target == thread &&
        if (parent != null && replyTo != null) parent == replyTo else body == text
