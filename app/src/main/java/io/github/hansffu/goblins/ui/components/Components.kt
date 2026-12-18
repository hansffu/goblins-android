package io.github.hansffu.goblins.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.ui.theme.*

private val unsafe = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")
internal fun safeLine(value: String) = value.replace(unsafe, " ")
internal fun plain(value: String) = safeLine(value).trim()
internal val Goblin.displayName get() = plain(agentName).let { if (it.equals("You", ignoreCase = true)) "Goblin · $it" else it }

internal val ItemId.projectName get() = remote.trimEnd('/').substringAfterLast('/').ifBlank { "/" }

internal fun Goblin.context(host: String): String =
    listOfNotNull(host, project?.projectName, branch).map(::plain).filter(String::isNotBlank)
        .joinToString(" › ") + (raid?.let { " · " + plain(it.name) } ?: "")

// Only the middle is flexible. If the endpoints alone overflow, give each a visible slot.
@Composable
internal fun ContextLine(goblin: Goblin, host: String) {
    val full = goblin.context(host)
    val start = plain(host)
    val end = goblin.raid?.let { " · " + plain(it.name) }.orEmpty()
    val middle = full.removePrefix(start).removeSuffix(end)
    val style = LocalTextStyle.current.copy(fontSize = 12.sp, lineHeight = 16.sp, color = muted)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = full }) {
        val width = constraints.maxWidth
        val startWidth = measurer.measure(start, style, softWrap = false).size.width
        val endWidth = measurer.measure(end, style, softWrap = false).size.width
        val tight = startWidth + endWidth > width
        Row {
            Text(start, if (tight && startWidth > width / 2) Modifier.weight(1f) else Modifier,
                style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!tight && middle.isNotEmpty()) {
                Text(middle, Modifier.weight(1f, fill = false), style = style,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (end.isNotEmpty()) {
                Text(end, if (tight && endWidth > width / 2) Modifier.weight(1f) else Modifier,
                    style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun Label(value: String, color: Color = palette.onSurface, size: Int = 15,
                   bold: Boolean = false, modifier: Modifier = Modifier) {
    Text(plain(value), modifier, color, size.sp, lineHeight = (size + 4).sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Dot(color: Color) = Box(Modifier.size(9.dp).background(color, CircleShape))

@Composable
internal fun Chevron() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = muted)

@Composable
internal fun Tabs(inbox: Boolean, state: Overview, select: (Boolean) -> Unit) {
    val sections = if (state.loadingMailbox) null else state.inbox
    val needsYou = sections?.needsYou?.size ?: 0
    val unread = sections?.openConversations?.count { it.conversation!!.unread } ?: 0
    val count = needsYou + unread
    val description = buildList {
        if (needsYou > 0) add(if (needsYou == 1) "1 needs you" else "$needsYou need you")
        if (unread > 0) add("$unread unread")
    }.joinToString(", ")
    NavigationBar(Modifier.background(panel).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        .height(64.dp), containerColor = panel, windowInsets = WindowInsets(0)) {
        for (isInbox in listOf(false, true)) {
            val title = if (isInbox) "Inbox" else "Goblins"
            NavigationBarItem(selected = inbox == isInbox, onClick = { select(isInbox) },
                modifier = Modifier.semantics { if (isInbox && count > 0) stateDescription = description },
                colors = NavigationBarItemDefaults.colors(selectedIconColor = lime, indicatorColor = greenTint,
                    selectedTextColor = palette.onSurface, unselectedIconColor = muted, unselectedTextColor = muted),
                icon = {
                    BadgedBox(badge = {
                        if (isInbox && count > 0) Badge(
                            containerColor = if (needsYou > 0) amber else lime,
                            contentColor = if (needsYou > 0) Color.Black else palette.onPrimary,
                        ) {
                            Text("$count", Modifier.clearAndSetSemantics { testTag = "inbox-badge" })
                        }
                    }) {
                        Icon(androidx.compose.ui.res.painterResource(if (isInbox) R.drawable.inbox else R.drawable.grid), null)
                    }
                }, label = { Text(title, fontWeight = FontWeight.SemiBold) })
        }
    }
}

@Composable
internal fun Panel(color: Color = panel, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(color), content = content)
}

@Composable
internal fun Link(onClick: () -> Unit, background: Color = Color.Transparent,
                  actionLabel: String? = null, modifier: Modifier = Modifier,
                  content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().background(background).clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick)
        .heightIn(min = 56.dp).padding(horizontal = 13.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        content()
        Chevron()
    }
}

@Composable
internal fun Action(title: String, onClick: () -> Unit) {
    Panel(greenTint) { Link(onClick) { Label(title, lime, bold = true, modifier = Modifier.weight(1f)) } }
}

@Composable
internal fun Heading(title: String) {
    Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp)
}

@Composable
internal fun Page(
    back: () -> Unit = {},
    title: String? = null,
    footer: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        if (title != null) Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Label(title, size = 18, bold = true, modifier = Modifier.semantics { heading() })
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
        if (footer != null) Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { footer() }
    }
}

@Composable
internal fun Tag(value: String, color: Color = muted, background: Color = line, kind: String? = null) {
    Label(value, color, 12, true, Modifier.background(background, RoundedCornerShape(8.dp))
        .padding(horizontal = 8.dp, vertical = 5.dp).semantics {
            if (kind != null) contentDescription = "$kind, ${plain(value)}"
        })
}

@Composable
internal fun HostChip(name: String) = Tag(name, blue, Color(0xFF172D3B), "Host")

@Composable
internal fun RaidChip(name: String) = Tag(name, lime, greenTint, "Raid")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContextChips(goblin: Goblin, host: String) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HostChip(host)
        goblin.project?.let { Tag(it.projectName, kind = "Project") }
        goblin.branch?.let { Tag(it, kind = "Branch") }
        goblin.raid?.let { RaidChip(it.name) }
    }
}

internal val Activity?.tint get() = when (this) {
    Activity.WORKING -> lime
    Activity.WAITING -> amber
    else -> muted
}

@Composable
internal fun ActivityLabel(value: Activity?) {
    val title = when (value) {
        Activity.WORKING -> "working"
        Activity.WAITING -> "waiting for you"
        Activity.UNKNOWN -> "unknown"
        Activity.IDLE -> "idle"
        null -> return
    }
    Text(title, color = value.tint, fontSize = 13.sp, lineHeight = 16.sp)
}

@Composable
internal fun Configuration(name: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.Settings, "Configuration", Modifier.size(18.dp), muted)
        Label(name)
    }
}
