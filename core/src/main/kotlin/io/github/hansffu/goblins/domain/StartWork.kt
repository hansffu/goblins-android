package io.github.hansffu.goblins.domain

data class Configuration(val name: String, val manifest: String, val options: Map<String, String>) {
    val valid get() = name.matches(Regex("[A-Za-z0-9_-]{1,64}")) && manifest.startsWith("/") &&
        manifest.none(Char::isISOControl) && options.size <= 16 && options.all { (key, value) ->
            key.matches(Regex("[A-Za-z_][A-Za-z0-9_-]{0,31}")) &&
                value.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._-]{0,63}"))
        }
}

data class RecentProject(val project: ItemId, val updated: ULong)

data class RunWork(val project: ItemId, val instance: String, val config: Configuration,
    val message: String, val raid: Raid? = null) {
    // Match the submitted values even across reconnects. Map order isn't meaningful.
    val identity = buildList {
        add(config.name)
        add(config.manifest)
        add(raid?.id?.remote.orEmpty())
        add(message)
        config.options.toSortedMap().forEach { (k, v) -> add(k); add(v) }
    }.joinToString("") { "${it.length}:$it" }

    fun matches(send: Send) = send.operation.remote.startsWith("run-") &&
        send.goblin == project && send.body == identity

    fun canMessage(live: Connection.Live?, id: ItemId) = accepts(live) &&
        live?.goblins?.singleOrNull { it.id == id }?.let { it.raid?.id == raid?.id } == true

    fun accepts(live: Connection.Live?) = live != null && live.instance == instance &&
        (raid == null || raid.id.entry == project.entry && live.roster(raid.id)?.raid?.let {
            it.name == raid.name && !it.paused
        } == true)
}

sealed interface RunResult {
    data class Refused(val reason: String) : RunResult
    data class Incomplete(val reason: String, val uncertain: Boolean, val session: String? = null,
        val name: String? = null, val canRetryMessage: Boolean = false) : RunResult
    data class Done(val session: String, val conversation: String?) : RunResult
}
