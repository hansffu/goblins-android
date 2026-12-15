package io.github.hansffu.goblins.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import io.github.hansffu.goblins.ui.theme.muted

@Composable
internal fun Unavailable() {
    Text("This item is unavailable. It may have changed or its Host may be disconnected.", color = muted)
}
