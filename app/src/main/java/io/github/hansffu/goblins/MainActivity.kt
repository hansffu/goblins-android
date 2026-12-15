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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val shell = ShellState(title = getString(R.string.app_name))
        setContent { GoblinsApp(shell) }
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
private fun GoblinsApp(shell: ShellState) {
    MaterialTheme(colorScheme = GoblinsColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            NavHost(
                navController = rememberNavController(),
                startDestination = Start,
                modifier = Modifier.safeDrawingPadding(),
            ) {
                composable<Start> { StartScreen(shell) }
            }
        }
    }
}

@Composable
private fun StartScreen(shell: ShellState) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize(),
    ) {
        Image(painterResource(R.drawable.goblin), contentDescription = null)
        Text(shell.title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
    }
}
