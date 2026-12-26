package com.lldroid.agent

import androidx.compose.runtime.Composable
import com.lldroid.agent.ui.v4.V4MemoryScreen

/** Экран «Память» перенесён в UI v4; обёртка сохраняет прежнюю точку входа. */
@Composable
fun MemoryScreen(onBack: () -> Unit) {
    V4MemoryScreen(onBack = onBack)
}
