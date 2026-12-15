package io.github.hansffu.goblins

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import io.github.hansffu.goblins.hosts.HostsStore
import io.github.hansffu.goblins.sync.ConnectionManager.RetryTrigger
import kotlinx.coroutines.*

internal fun connectionLog(event: String) {
    if (BuildConfig.DEBUG) android.util.Log.d("GoblinsConnection", event)
}

class GoblinsApplication : Application() {
    internal lateinit var store: HostsStore
        private set

    override fun onCreate() {
        super.onCreate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        store = HostsStore(this, scope)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                // Callbacks are serialized. Ignore duplicate notifications and superseded handovers.
                private var current: Network? = null
                private var seenNetwork = false
                private var pending: Job? = null

                override fun onAvailable(network: Network) {
                    if (current == network) return
                    current = network
                    pending?.cancel()
                    val changed = seenNetwork
                    seenNetwork = true
                    pending = scope.launch {
                        delay(1_000)
                        store.manager.retryDisconnected(
                            if (changed) RetryTrigger.NETWORK_CHANGED else RetryTrigger.INITIAL_NETWORK
                        )
                    }
                }

                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    if (current == network) connectionLog("blocked=$blocked")
                }

                override fun onLost(network: Network) {
                    if (current != network) return
                    current = null
                    pending?.cancel()
                }
            })
    }
}
