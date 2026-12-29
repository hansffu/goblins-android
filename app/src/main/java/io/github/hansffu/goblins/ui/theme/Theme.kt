package io.github.hansffu.goblins.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

internal val lime = Color(0xFFA7E46B)
internal val amber = Color(0xFFFFC45D)
internal val muted = Color(0xFFA9B5AB)
internal val blue = Color(0xFFA1D6FF)
internal val panel = Color(0xFF171C18)
internal val raised = Color(0xFF1D241E)
internal val line = Color(0xFF2B352D)
internal val greenTint = Color(0xFF293A21)
internal val goldTint = Color(0xFF332712)
// Direct messages: typed into a Goblin's own chat.
internal val violet = Color(0xFFCDB6F7)
internal val violetTint = Color(0xFF261F35)
internal val palette = darkColorScheme(
    primary = lime, onPrimary = Color(0xFF122007), background = Color(0xFF0F1210),
    surface = panel, onSurface = Color(0xFFEAF0E8), onBackground = Color(0xFFEAF0E8),
    onSurfaceVariant = muted, surfaceVariant = raised, outlineVariant = line,
)
