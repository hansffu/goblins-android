package io.github.hansffu.goblins.navigation

import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.inbox.Review
import kotlinx.serialization.Serializable

@Serializable
internal data class TabRoot(val inbox: Boolean = false)

internal fun NotificationTarget.parentTab() = TabRoot(this == Root || this is Review || this is ThreadPage)
