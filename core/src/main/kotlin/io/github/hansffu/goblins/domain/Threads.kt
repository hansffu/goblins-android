package io.github.hansffu.goblins.domain

class Threads(host: HostOverview, val goblin: Goblin) {
    private val waiting = host.waiting.filter { it.goblin.id == goblin.id }
    private val owed = waiting.mapNotNull { it.conversation }.sortedBy { it.changedAt }
    private val all = host.live?.conversations.orEmpty().filter { it.goblin == goblin.id }
        .sortedByDescending { it.messages.lastOrNull()?.createdAt }
    val resolved = all.filter { it.status == "resolved" }
    val open = owed + all.filter { it.status != "resolved" && it !in owed }
    val mayBeOutside = goblin.activity == Activity.WAITING && waiting.isEmpty() && open.none { it.status == "blocking" }
    val outside = mayBeOutside && host.live?.mailbox == MailboxFreshness.CURRENT
    fun owes(thread: Conversation) = thread in owed
}

fun Conversation.answerTo(question: Message): Message? {
    val later = messages.dropWhile { it.id != question.id }.drop(1)
    return later.firstOrNull { it.fromHuman && it.parent == question.id.remote }
        ?: later.firstOrNull()?.takeIf { it.fromHuman && it.parent == null }
}

fun Conversation.activeQuestion() = messages.lastOrNull { it.question && !it.fromHuman }
    ?.takeIf { completeTail && answerTo(it) == null && messages.dropWhile { m -> m != it }.none { m -> m.fromHuman } }

data class Destination(val instance: String, val goblin: ItemId, val thread: Conversation? = null)
sealed interface Delivery {
    data class Sent(val conversation: String, val message: Message) : Delivery
    data object Blocked : Delivery
    data object NotSent : Delivery
    data object Unconfirmed : Delivery
}

// Two explicit parents distinguish identical short replies to different questions.
// With either link absent, keep guarding the same body on this target.
fun Send.blocks(recipient: ItemId, thread: String?, replyTo: String?, text: String): Boolean =
    !raidOperation && !operation.remote.startsWith("run-") && decision == null && goblin == recipient && target == thread &&
        if (parent != null && replyTo != null) parent == replyTo else body == text
