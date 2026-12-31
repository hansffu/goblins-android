package io.github.hansffu.goblins

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import io.github.hansffu.goblins.domain.Connection
import io.github.hansffu.goblins.notifications.OPEN_HOSTS
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val CHANNEL = "keep_connected"
private const val NOTICE = 2 // Item notifications use 1 with a tag.
private const val STOP = "stop"

/** Main-thread owners of the same service. Only the user's switch controls Keep connected. */
internal class ConnectionLifetime(private val start: () -> Unit, private val stop: () -> Unit) {
    val keepConnected = MutableStateFlow(false)
    private var chats = 0
    val needed get() = keepConnected.value || chats > 0

    fun keep(enabled: Boolean) {
        if (enabled == keepConnected.value) return
        if (enabled && !needed) start()
        keepConnected.value = enabled
        if (!needed) stop()
    }

    fun chat(): Closeable? {
        if (!needed) try {
            start()
        } catch (_: IllegalStateException) {
            // Android may already have backgrounded the activity during navigation.
            return null
        }
        chats++
        return Closeable {
            chats--
            if (!needed) stop()
        }
    }
}

internal class BackgroundConnection(private val context: Context) {
    private val system = context.getSystemService(NotificationManager::class.java)
    val lifetime = ConnectionLifetime(
        { context.startForegroundService(Intent(context, ConnectionService::class.java)) },
        { context.stopService(Intent(context, ConnectionService::class.java)) },
    )
    val running = lifetime.keepConnected.asStateFlow()

    init {
        system.createNotificationChannel(NotificationChannel(
            CHANNEL, "Keep connected", NotificationManager.IMPORTANCE_LOW
        ).apply {
            setSound(null, null)
            setShowBadge(false)
        })
    }

    private fun visible() = system.areNotificationsEnabled() &&
        system.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE

    val available = MutableStateFlow(visible())

    fun refresh() {
        available.value = visible()
        if (!available.value && running.value) stop()
    }

    fun start() {
        refresh()
        if (!available.value) return
        lifetime.keep(true)
    }

    fun stop() {
        lifetime.keep(false)
    }
}

// Give the existing application subscription foreground priority only for
// this session. Stopping must leave ordinary foreground use and retries intact.
class ConnectionService : Service() {
    private val store get() = (application as GoblinsApplication).store
    private val scope = MainScope()
    private var started = false

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val background = store.background
        background.refresh()
        if (intent?.action == STOP) background.stop()
        if (!background.lifetime.needed) {
            stopSelf(startId)
        } else if (!started) {
            val states = store.manager.connections
            startForeground(NOTICE, notice(status(states.value), background.running.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            started = true
            connectionLog("service=started")
            scope.launch {
                states.map { status(it) }.distinctUntilChanged().combine(background.running, ::Pair).collect { (text, keep) ->
                    if (text == null) background.stop()
                    else if (background.lifetime.needed)
                        getSystemService(NotificationManager::class.java).notify(NOTICE, notice(text, keep))
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun status(states: Map<String, Connection>): String? {
        if (states.isEmpty()) return null
        val live = states.values.count { it is Connection.Live }
        return "$live of ${states.size} Hosts connected"
    }

    private fun notice(status: String?, keep: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setAction(OPEN_HOSTS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ConnectionService::class.java)
            .setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.inbox)
            .setContentTitle(if (keep) "Keep connected" else "Chat open")
            .setContentText(if (keep) status ?: "No Hosts" else "Keeping Chat connected while the screen is off")
            .setContentIntent(if (keep) open else null)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (keep) addAction(Notification.Action.Builder(null, "Stop", stop).setAuthenticationRequired(true).build())
            }
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (started) connectionLog("service=stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
