package io.github.hansffu.goblins

import android.app.Application
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class GoblinsApplication : Application() {
    lateinit var manager: ConnectionManager
        private set

    override fun onCreate() {
        super.onCreate()
        manager = createManager(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    }
}
