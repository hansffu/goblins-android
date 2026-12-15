package io.github.hansffu.goblins.raids

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.navigation.AppDestination
import io.github.hansffu.goblins.navigation.RunDestination
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("io.github.hansffu.goblins.RaidPage")
internal data class RaidPage(val entry: String, val instance: String, val raid: String) : RunDestination

@Serializable
@SerialName("io.github.hansffu.goblins.ActivityPage")
internal data class ActivityPage(val entry: String, val instance: String, val raid: String, val member: String? = null) : AppDestination

@Serializable
@SerialName("io.github.hansffu.goblins.Member")
internal data class Member(val entry: String, val instance: String, val raid: String, val goblin: String) : AppDestination

@Serializable
@SerialName("io.github.hansffu.goblins.Invite")
internal data class Invite(val entry: String, val instance: String, val raid: String) : AppDestination

internal fun NavGraphBuilder.raidsGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    raids: RaidViewModel,
    navigate: (AppDestination) -> Unit,
) {
    composable<RaidPage> { RaidScreen(overview(), { back(it) }, it.toRoute(), raids, navigate, navigate, navigate) }
    composable<ActivityPage> { RaidActivity(overview(), { back(it) }, it.toRoute(), raids, navigate) }
    composable<Member> { MemberSheet(overview(), { back(it) }, it.toRoute(), raids, navigate, navigate, navigate) }
    composable<Invite> { InviteScreen(overview(), { back(it) }, it.toRoute(), raids, navigate) }
}
