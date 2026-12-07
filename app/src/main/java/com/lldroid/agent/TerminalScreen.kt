package com.lldroid.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
fun TerminalScreen(onBack: () -> Unit) {
    val session = TerminalStore.find(TerminalStore.selectedId)
    val clipboard = LocalClipboardManager.current
    val scroll = rememberScrollState()
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

    LaunchedEffect(session?.text, session?.running) {
        if (session?.running == true) {
            scroll.scrollTo(scroll.maxValue)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack) {
                    Text(AppText.t("Назад"))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session?.title ?: AppText.t("Терминал"),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                    )
                    Text(
                        text = session?.let {
                            "${it.backend} · ${it.command.take(120)}"
                        } ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            HorizontalDivider()

            if (session == null) {
                Text(
                    AppText.t("Сессия терминала не найдена."),
                    modifier = Modifier.padding(16.dp),
                )
                return@Column
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val status = when {
                    session.running -> AppText.t("выполняется…")
                    session.timedOut -> AppText.t("таймаут")
                    else -> AppText.f("exit {0}", session.exitCode ?: -1)
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (session.running) {
                        MaterialTheme.colorScheme.primary
                    } else if (session.timedOut || (session.exitCode ?: 0) != 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(modifier = Modifier.weight(1f))
                if (session.running) {
                    OutlinedButton(onClick = { session.cancelRun() }) {
                        Text(AppText.t("Стоп"))
                    }
                }
                Button(
                    onClick = { clipboard.setText(AnnotatedString(session.text)) },
                    enabled = session.text.isNotBlank(),
                ) {
                    Text(AppText.t("Копировать"))
                }
            }

            if (session.truncated) {
                Text(
                    AppText.t("Показан только конец вывода."),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }

            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.text.ifBlank { AppText.t("(пусто)") },
                    style = mono,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}
