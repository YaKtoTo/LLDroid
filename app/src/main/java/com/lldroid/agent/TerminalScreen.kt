package com.lldroid.agent

import androidx.compose.runtime.Composable
import com.lldroid.agent.ui.v4.V4TerminalScreen

/** Экран «Терминал» перенесён в UI v4; обёртка сохраняет прежнюю точку входа. */
@Composable
fun TerminalScreen(onBack: () -> Unit) {
    V4TerminalScreen(onBack = onBack)
}
