package io.github.hansffu.goblins.navigation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal interface AppDestination
internal interface NotificationTarget : AppDestination
internal interface RunDestination : AppDestination

@Serializable
@SerialName("io.github.hansffu.goblins.Root")
internal object Root : NotificationTarget, RunDestination
