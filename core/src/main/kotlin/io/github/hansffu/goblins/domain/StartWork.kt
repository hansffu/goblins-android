package io.github.hansffu.goblins.domain

import io.github.hansffu.goblins.protocol.ConfigurationTarget

sealed interface Configurations {
    data object Unsupported : Configurations
    data object Unavailable : Configurations
    data class Available(val manifest: String, val targets: List<ConfigurationTarget>) : Configurations {
        val choices = targets.map { Configuration(it.name, manifest, emptyMap(), it) }
    }
}

data class Configuration(val name: String, val manifest: String, val options: Map<String, String>,
    val target: ConfigurationTarget? = null, val seen: Boolean = false) {
    // A changed definition requires an explicit selection, even if the name survived.
    fun matches(list: Configurations?): Boolean {
        if (seen) return list == Configurations.Unsupported
        if (target == null) return true // Manual entry uses the supplied manifest.
        return list is Configurations.Available &&
            list.manifest == manifest && list.targets.singleOrNull { it.name == name } == target &&
            options.all { (key, value) -> target.options[key]?.choices?.containsKey(value) == true }
    }

    val valid get() = name.matches(Regex("[A-Za-z0-9_-]{1,64}")) && manifest.startsWith("/") &&
        manifest.none(Char::isISOControl) && options.size <= 16 && options.all { (key, value) ->
            key.matches(Regex("[A-Za-z_][A-Za-z0-9_-]{0,31}")) &&
                value.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._-]{0,63}"))
        }
}

data class RecentProject(val project: ItemId, val updated: ULong)

data class RunWork(val project: ItemId, val instance: String, val config: Configuration,
    val message: String, val raid: Raid? = null, val newRaid: String? = null, val role: String? = null) {
    // Match the submitted values even across reconnects. Map order isn't meaningful.
    val identity = buildList {
        add(config.name)
        add(config.manifest)
        add(raid?.id?.remote.orEmpty())
        add(message)
        // Preserve the original encoding for existing pending Runs. Options are pairs.
        if (newRaid != null || role != null) add("raid:${newRaid.orEmpty()}:${role.orEmpty()}")
        config.options.toSortedMap().forEach { (k, v) -> add(k); add(v) }
    }.joinToString("") { "${it.length}:$it" }

    fun matches(send: Send) = send.operation.remote.startsWith("run-") &&
        send.goblin == project && send.body == identity

    val raidName get() = newRaid ?: raid?.name

    fun canMessage(live: Connection.Live?, id: ItemId) = newRaid == null && accepts(live) &&
        live?.goblins?.singleOrNull { it.id == id }?.let { it.raid?.id == raid?.id } == true &&
        (raid == null || live.roster(raid.id)?.member(id)?.running == true)

    fun accepts(live: Connection.Live?) = live != null && live.instance == instance &&
        (role == null || raidName != null && rolePattern.matches(role)) &&
        (newRaid == null || raid == null && rolePattern.matches(newRaid) &&
            live.rosters.none { it.raid.name == newRaid }) &&
        (raid == null || raid.id.entry == project.entry && live.roster(raid.id)?.raid?.let {
            it.name == raid.name && !it.paused
        } == true)
}

sealed interface RunResult {
    data class Refused(val reason: String) : RunResult
    data class Incomplete(val reason: String, val uncertain: Boolean, val session: String? = null,
        val name: String? = null, val canRetryMessage: Boolean = false, val confirmedRaid: Raid? = null) : RunResult
    data class Done(val session: String, val conversation: String?) : RunResult
}
