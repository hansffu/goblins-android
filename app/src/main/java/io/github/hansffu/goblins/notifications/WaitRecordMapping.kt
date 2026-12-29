package io.github.hansffu.goblins.notifications

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.persistence.WaitRecord

internal fun WaitingItem.record(previous: WaitRecord?): WaitRecord {
    val answer = conversation?.messages?.lastOrNull { it.fromHuman && !it.direct }?.id?.remote
    val changed = conversation?.changedAt ?: 0
    if (previous != null && previous.key == waitKey &&
        (answer == null || previous.lastAnswer == answer) && changed == previous.changed) return previous
    return WaitRecord(waitKey, id.entry, conversation != null, lastAnswer = answer, changed = changed)
}
