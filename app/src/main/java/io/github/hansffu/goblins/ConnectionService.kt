package io.github.hansffu.goblins

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import io.github.hansffu.goblins.domain.Connection
import io.github.hansffu.goblins.notifications.OPEN_HOSTS
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val CHANNEL = "keep_connected"
private const val NOTICE = 2 // Item notifications use 1 with a tag.
private const val STOP = "stop"

internal class BackgroundConnection(private val context: Context) {
    private val system = context.getSystemService(NotificationManager::class.java)
    val running = MutableStateFlow(false)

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
        context.startForegroundService(Intent(context, ConnectionService::class.java))
    }

    fun stop() {
        context.stopService(Intent(context, ConnectionService::class.java))
    }
}

// Give the existing application subscription foreground priority only for
// this session. Stopping must leave ordinary foreground use and retries intact.
class ConnectionService : Service() {
    private val store get() = (application as GoblinsApplication).store
    private val scope = MainScope()

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val background = store.background
        background.refresh()
        if (intent?.action == STOP || !background.available.value) {
            stopSelf()
        } else if (!background.running.value) {
            val states = store.manager.connections
            startForeground(NOTICE, notice(status(states.value)), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            background.running.value = true
            connectionLog("service=started")
            scope.launch {
                states.map { status(it) }.distinctUntilChanged().collect { text ->
                    if (text == null) stopSelf()
                    else getSystemService(NotificationManager::class.java).notify(NOTICE, notice(text))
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

    private fun notice(status: String?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setAction(OPEN_HOSTS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ConnectionService::class.java)
            .setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.inbox)
            .setContentTitle("Keep connected")
            .setContentText(status ?: "No Hosts")
            .setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, "Stop", stop).setAuthenticationRequired(true).build())
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (store.background.running.value) connectionLog("service=stopped")
        store.background.running.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
