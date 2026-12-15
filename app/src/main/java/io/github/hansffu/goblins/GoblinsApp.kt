package io.github.hansffu.goblins

import android.content.Intent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.navigation.AppNavHost

@Composable
internal fun GoblinsApp(model: AppViewModel, delivery: Intent?, consumed: () -> Unit, finish: () -> Unit) {
    val overview by model.overview.collectAsStateWithLifecycle()
    val error by model.store.error.collectAsStateWithLifecycle()
    overview?.let { AppNavHost(it, model.store, delivery, consumed) }
    error?.let { message ->
        AlertDialog(onDismissRequest = {}, text = { Text(message) }, confirmButton = {
            TextButton(onClick = { if (overview == null) finish() else model.store.error.value = null }) {
                Text("OK")
            }
        })
    }
}
