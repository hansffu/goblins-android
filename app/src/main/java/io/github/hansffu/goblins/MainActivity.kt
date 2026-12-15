package io.github.hansffu.goblins

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.hansffu.goblins.sync.ConnectionManager.RetryTrigger

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppViewModel> {
        viewModelFactory { initializer { AppViewModel((application as GoblinsApplication).store) } }
    }

    override fun onStart() {
        super.onStart()
        connectionLog("activity=foreground")
        model.store.notifications.refresh()
        model.store.manager.retryDisconnected(RetryTrigger.FOREGROUND)
    }

    override fun onStop() {
        connectionLog("activity=background")
        super.onStop()
    }

    private var delivery by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkBar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = darkBar, navigationBarStyle = darkBar)
        if (savedInstanceState == null) delivery = intent
        setContent {
            GoblinsApp(model, delivery, { delivery = null }, ::finish)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        delivery = intent
    }
}
