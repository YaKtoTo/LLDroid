package com.lldroid.agent

import androidx.compose.runtime.Composable
import com.lldroid.agent.ui.v4.V4LicensesScreen

/** Экран «Лицензии» перенесён в UI v4; обёртка сохраняет прежнюю точку входа. */
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    V4LicensesScreen(onBack = onBack)
}
