package io.github.hansffu.goblins

import android.content.*

class ShadeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        (context.applicationContext as GoblinsApplication).store.notifications.receive(intent) { result.finish() }
    }
}
