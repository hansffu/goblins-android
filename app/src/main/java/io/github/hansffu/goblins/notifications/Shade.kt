package io.github.hansffu.goblins.notifications

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import io.github.hansffu.goblins.MainActivity
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.ShadeReceiver
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.home.title
import io.github.hansffu.goblins.ui.components.displayName
import io.github.hansffu.goblins.ui.components.plain

internal const val OPEN_ITEM = "io.github.hansffu.goblins.OPEN_ITEM"
internal const val OPEN_HOSTS = "io.github.hansffu.goblins.OPEN_HOSTS"
internal const val OPEN_INBOX = "io.github.hansffu.goblins.OPEN_INBOX"
internal const val REPLY = "reply"

internal class Shade(private val context: Context) {
    val system = context.getSystemService(NotificationManager::class.java)
    val scale get() = context.resources.configuration.fontScale
    val width get() = context.resources.configuration.screenWidthDp

    fun register() {
        system.createNotificationChannels(Category.entries.map {
            NotificationChannel(it.name, it.label, if (it == Category.COVERAGE)
                NotificationManager.IMPORTANCE_MIN else NotificationManager.IMPORTANCE_HIGH).apply {
                description = it.description
                if (it == Category.COVERAGE) {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            }
        })
    }

    fun enabled() = if (!system.areNotificationsEnabled()) emptySet() else
        Category.entries.filterTo(mutableSetOf()) {
            system.getNotificationChannel(it.name)?.importance != NotificationManager.IMPORTANCE_NONE
        }

    private fun open(intent: Intent) = PendingIntent.getActivity(context, 0,
        intent.setClass(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE)

    private fun base(category: Category, target: PendingIntent, publicTitle: String, icon: Int) =
        Notification.Builder(context, category.name)
            .setSmallIcon(icon).setContentIntent(target)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAllowSystemGeneratedContextualActions(false)
            .setPublicVersion(Notification.Builder(context, category.name)
                .setSmallIcon(R.drawable.inbox).setContentTitle(publicTitle)
                .setContentText("Unlock to see it").setContentIntent(target)
                .setShowWhen(false).build())

    private fun action(label: String, target: PendingIntent, reply: String? = null) =
        Notification.Action.Builder(null, label, target).apply {
            setAuthenticationRequired(true)
            setAllowGeneratedReplies(false)
            if (reply != null) addRemoteInput(RemoteInput.Builder(REPLY).setLabel(reply).build())
        }.build()

    // Reserve the system icon, chevron and margins. Measure the actual text at the
    // configured font scale, including line breaks and action button padding.
    private fun fits(row: ShadeItem, title: String, expanded: String, labels: List<String>): Boolean {
        if (!row.quick(scale, width) || expanded.length > 500 || title.length > 100) return false
        val metrics = context.resources.displayMetrics
        val available = ((minOf(width, 432) - 120) * metrics.density).toInt()
        val paint = TextPaint().apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, metrics)
        }
        if (paint.measureText(title) > available) return false
        val layout = StaticLayout.Builder.obtain(expanded, 0, expanded.length, paint, available).build()
        if (layout.lineCount > 5) return false
        return labels.sumOf { (paint.measureText(it) + 24 * metrics.density).toInt() } <= available
    }

    fun item(row: ShadeItem, token: String, alert: Boolean, grouped: Boolean): Notification {
        val item = row.item
        val request = item.request
        val g = item.goblin
        val name = g.displayName.take(80)
        val kind = request?.kind
        val icon = when (kind) {
            null -> R.drawable.notice_question
            RequestKind.HOST_COMMAND -> R.drawable.notice_command
            RequestKind.PORT -> R.drawable.notice_port
            RequestKind.DOCKER -> R.drawable.notice_docker
            RequestKind.DEV_SHELL -> R.drawable.notice_refresh
            else -> R.drawable.parcel
        }
        val title = when (kind) {
            null -> "$name is waiting on you"
            RequestKind.HOST_COMMAND -> "$name wants to run a command on ${row.host}"
            RequestKind.PACKAGE -> "$name wants ${plain(row.ask).take(80).ifBlank { "a package" }}"
            RequestKind.PORT -> "$name wants to forward a port"
            else -> "$name · ${kind.title}"
        }
        val detail = when (kind) {
            null -> listOfNotNull(plain(row.ask).ifBlank { "Open the conversation" },
                row.question?.context?.let(::plain)?.takeIf { it.isNotBlank() }).joinToString("\n")
            RequestKind.HOST_COMMAND -> plain(row.ask).take(80) +
                "\nReview in the app. Host commands can’t be approved here."
            RequestKind.PORT -> request.port?.let { "From ${row.host} ${it.source} to Sandbox :${it.destination}" }
            RequestKind.PACKAGE -> "Package · ${plain(row.ask)}"
            else -> null
        } ?: "Review in the app before deciding."
        fun Intent.identity() = putExtra("entry", item.id.entry).putExtra("instance", row.instance)
            .putExtra("goblin", g.id.remote).putExtra("item", item.id.remote)
            .putExtra("kind", if (request == null) "conversation" else "request")
            .putExtra("approval", request?.approval).putExtra("stretch", row.stretch)
            .putExtra("parent", row.question?.id?.remote)
            .putExtra("noticeHost", row.host).putExtra("noticeContext", row.context.take(500))
            .putExtra("noticeTitle", if (kind == null) "$name’s question" else "$name · ${kind.title}")
            .putExtra("noticeIcon", icon).putExtra("noticeName", name)
        val target = open(Intent(OPEN_ITEM, Uri.parse("goblins://open/$token")).identity())
        fun broadcast(verb: String): PendingIntent {
            // The base data URI is fixed by the creator (no FILL_IN_DATA).
            // A RemoteInput sender may supply text but cannot change its destination.
            val data = Uri.Builder().scheme("goblins").authority("action")
                .appendPath(token).appendPath(verb).appendPath(row.stretch)
            if (verb == REPLY) {
                data.appendPath(item.id.entry).appendPath(row.instance).appendPath(g.id.remote)
                    .appendPath(item.id.remote).appendPath(requireNotNull(row.question).id.remote)
            }
            val intent = Intent(context, ShadeReceiver::class.java).identity()
                .setData(data.build()).setAction(verb)
            return PendingIntent.getBroadcast(context, 0, intent,
                if (verb == REPLY) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
        }
        val body = (row.status ?: detail).take(2000)
        val expanded = "${row.context}\n\n$body"
        val choices = row.choices(scale).takeIf { options ->
            fits(row, title, expanded, options.map { "Reply: $it" } + "Reply")
        }.orEmpty()
        val quick = detail.length <= 2000 && fits(row, title, expanded,
            if (request == null) listOf("Reply", "Open") else listOf("Deny", "Approve"))
        return base(item.category, target, "A Goblin is waiting on you", icon).apply {
            setContentTitle(title)
            setSubText(row.host)
            setContentText(if (row.status == null && request != null && kind != RequestKind.HOST_COMMAND) row.context else body)
            setStyle(Notification.BigTextStyle().bigText(expanded.take(2500)))
            setColor(if (kind == RequestKind.HOST_COMMAND) 0xffff987b.toInt() else 0xffffc45d.toInt())
            setWhen(item.since)
            setDeleteIntent(broadcast("dismiss"))
            if (grouped || !alert) setGroup(item.id.entry)
            setOnlyAlertOnce(!alert)
            if (!alert) setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            if (row.sending) setProgress(0, 0, true)
            when {
                row.sending -> Unit
                !quick -> addAction(action(if (request == null || row.status != null) "Open" else "Review", target))
                request != null -> {
                    addAction(action("Deny", broadcast("deny")))
                    addAction(action("Approve", broadcast("approve")))
                }
                else -> {
                    choices.forEachIndexed { index, choice ->
                        addAction(action("Reply: $choice", broadcast("choice$index")))
                    }
                    addAction(action("Reply", broadcast(REPLY), "Reply to $name"))
                    if (choices.isEmpty()) addAction(action("Open", target))
                }
            }
        }.build()
    }

    fun summary(entry: ServerEntry, group: ServerGroup, catchUp: Boolean): Notification {
        val count = group.count
        val alert = group.alerts(catchUp)
        val title = if (count == 1) "1 thing waiting" else "$count things waiting"
        return base(group.channel, open(Intent(OPEN_INBOX)), title, R.drawable.inbox)
            .setContentTitle("$title on ${entry.label}").setContentText("Open Inbox")
            .setSubText(entry.label)
            .setStyle(Notification.InboxStyle().setBigContentTitle("$title on ${entry.label}")
                .setSummaryText("$count waiting on ${entry.label}").addLine("Open Inbox"))
            .setGroup(entry.id).setGroupSummary(true)
            .setGroupAlertBehavior(if (alert) Notification.GROUP_ALERT_SUMMARY else Notification.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(!alert).build()
    }

    fun coverage(hosts: List<String>): Notification {
        val who = hosts.singleOrNull() ?: "${hosts.size} Servers"
        val body = if (hosts.size == 1) "The phone can’t reach $who’s Server. Tap to see Hosts."
            else "Check connections in Hosts.\n" + hosts.joinToString()
        return base(Category.COVERAGE, open(Intent(OPEN_HOSTS)), "Notifications may be missing", R.drawable.inbox)
            .setContentTitle("Notifications from $who may be missing")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setOngoing(true).setShowWhen(false).setOnlyAlertOnce(true).build()
    }

    fun stale(source: Intent, category: Category, reason: String, draft: Boolean,
        group: String = "stale", header: Boolean = false): Notification {
        val target = open(Intent(OPEN_ITEM, source.data).putExtras(source).putExtra("staleGroup", group))
        val dismiss = Intent(context, ShadeReceiver::class.java).setAction("clearNote")
            .setData(Uri.Builder().scheme("goblins").authority("note").appendPath(group).build())
        val status = "$reason. " + if (draft) "Your reply is saved as a draft in the conversation." else "Open to check."
        return base(category, target, "Goblins", source.getIntExtra("noticeIcon", R.drawable.inbox)).apply {
            setColor(0xffffc45d.toInt())
            setContentTitle(source.getStringExtra("noticeTitle"))
            setSubText(source.getStringExtra("noticeHost"))
            setContentText(status)
            setStyle(Notification.BigTextStyle().bigText(source.getStringExtra("noticeContext") + "\n\n$status"))
            addAction(action(if (draft) "Open conversation" else "Open", target))
            setAutoCancel(true)
            setDeleteIntent(PendingIntent.getBroadcast(context, 0, dismiss, PendingIntent.FLAG_IMMUTABLE))
            setGroup(group)
            setGroupSummary(header)
            setOnlyAlertOnce(true)
            setGroupAlertBehavior(if (header) Notification.GROUP_ALERT_CHILDREN else Notification.GROUP_ALERT_SUMMARY)
            if (!draft) setTimeoutAfter(600_000)
        }.build()
    }
}
