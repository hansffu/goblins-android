package io.github.hansffu.goblins.hosts

import kotlinx.coroutines.flow.StateFlow

internal data class Computer(val name: String, val online: Boolean)

internal data class TailnetState(
    val account: String? = null,
    val connected: Boolean = false,
    val computers: List<Computer> = emptyList(),
    val message: String? = null,
    val canSignIn: Boolean = !connected,
    val canSignOut: Boolean = false,
)

internal interface Tailnet {
    val state: StateFlow<TailnetState>
    // A short-lived authorization URL, only for the browser. Never persist it.
    suspend fun signIn(): String?
    suspend fun signOut()
}
