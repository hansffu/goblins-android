package io.github.hansffu.goblins

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.hansffu.goblins.domain.Connection
import io.github.hansffu.goblins.domain.Incompatibility
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.serialization.Serializable

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val shell = ShellState(title = getString(R.string.app_name))
        val manager = (application as GoblinsApplication).manager
        setContent { GoblinsApp(shell, manager) }
    }
}

private data class ShellState(val title: String)

@Serializable
private object Start

private val GoblinsColors = darkColorScheme(
    primary = Color(0xFFACEE68),
    background = Color(0xFF10231D),
    onBackground = Color(0xFFFFFBE7),
)

@Composable
private fun GoblinsApp(shell: ShellState, manager: ConnectionManager) {
    MaterialTheme(colorScheme = GoblinsColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            NavHost(
                navController = rememberNavController(),
                startDestination = Start,
                modifier = Modifier.safeDrawingPadding(),
            ) {
                composable<Start> { StartScreen(shell, manager) }
            }
        }
    }
}

@Composable
private fun StartScreen(shell: ShellState, manager: ConnectionManager) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize(),
    ) {
        Image(painterResource(R.drawable.goblin), contentDescription = null)
        Text(shell.title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
        val connections = manager.connections.collectAsState().value
        for (entry in manager.entries) {
            when (val state = connections[entry.id]) {
                is Connection.Live -> Text(stringResource(R.string.connected, entry.label, state.goblins.size))
                is Connection.Incompatible -> Text(stringResource(R.string.incompatible, entry.label, stringResource(state.reason.description())))
                else -> Text(stringResource(R.string.offline, entry.label))
            }
        }
    }
}

private fun Incompatibility.description() = when (this) {
    Incompatibility.HANDSHAKE -> R.string.invalid_handshake
    Incompatibility.INVALID_SNAPSHOT -> R.string.invalid_snapshot
    Incompatibility.SUBSCRIPTION -> R.string.subscription_required
    Incompatibility.FRAME_LIMIT -> R.string.frame_limit
    Incompatibility.INVALID_RESULT -> R.string.invalid_result
}
