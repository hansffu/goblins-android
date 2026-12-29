package io.github.hansffu.goblins.protocol

private val identifier = Regex("[A-Za-z0-9_-]{1,64}")
private fun String.bytes() = encodeToByteArray(throwOnInvalidSequence = true).size
private fun String.line() = isNotBlank() && '\n' !in this && '\r' !in this
private fun <T> Field<T>.valueOrNull() = (this as? Field.Present)?.value

// API.org places these limits on decoded mailbox values in addition to frame size.
internal fun validateMailbox(params: Any?) {
    fun id(value: String) = require(identifier.matches(value))
    fun claim(key: String, message: String, generation: ULong) {
        id(key)
        id(message)
        require(generation > 0uL)
    }
    when (params) {
        is MailboxSendParams -> with(params) {
            id(key)
            require(to is Field.Present && to.value.bytes() in 1..512)
            require(body.bytes() <= 8192)
            val thread = conversation.valueOrNull()
            thread?.let(::id)
            require(kind.valueOrNull() != ThreadKind.GOBLIN) { "Goblin route requires a goblin sender" }
            if (delivery.valueOrNull() == MessageDelivery.DIRECT) {
                require(kind.valueOrNull() == ThreadKind.HOST) { "Direct delivery requires a Host conversation" }
                require(type.valueOrNull() ?: MessageType.TEXT == MessageType.TEXT) { "Direct delivery is text only" }
            }
            if (kind == Field.Missing) {
                require(listOf(type, question, threadStatus, subject, inReplyTo).all { it == Field.Missing })
            } else {
                require(body.isNotBlank())
                subject.valueOrNull()?.let { require(thread == null && it.line() && it.bytes() <= 256) }
                inReplyTo.valueOrNull()?.let { require(thread != null); id(it) }
                val q = question.valueOrNull()
                require((type.valueOrNull() == MessageType.QUESTION) == (q != null))
                if (q != null) {
                    require(body.line() && q.context.isNotBlank() && q.options.size <= 9 && q.options.all { it.line() })
                    require(body.bytes() + q.context.bytes() + q.options.sumOf { it.bytes() } +
                        q.recommendation.valueOrNull().orEmpty().bytes() <= 8192)
                }
            }
        }
        is MailboxClaimParams -> claim(params.key, params.message, params.claimGeneration)
        is MailboxNextParams -> id(params.key)
        is MailboxRequeueParams -> {
            claim(params.key, params.message, params.claimGeneration)
            require(params.reason.bytes() in 1..512)
        }
        is MailboxReplyParams -> {
            claim(params.key, params.message, params.claimGeneration)
            require(params.body.bytes() <= 8192)
        }
        is ThreadStatusParams -> { id(params.key); id(params.conversation) }
        is MessageReadParams -> { id(params.key); id(params.message) }
    }
}

internal fun validateMailboxReply(result: Any?) {
    when (result) {
        is MailboxNextResult -> {
            val message = result.message
            if (message == null) require(result.claimGeneration == null)
            else require(message.state == MailboxState.CLAIMED && message.claimGeneration > 0uL &&
                message.claimGeneration == result.claimGeneration)
        }
        is MailboxCompleteResult -> require(result.state == MailboxState.COMPLETED)
    }
}
