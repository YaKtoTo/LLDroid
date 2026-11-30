package com.lldroid.agent.connector

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Секция настроек коннектора в общем экране настроек. */
@Composable
fun ConnectorSettingsSection() {
    val context = LocalContext.current
    val state = ConnectorService.state
    val status = ConnectorService.statusText

    var url by remember { mutableStateOf(ConnectorSettings.hostUrl) }
    var enabled by remember { mutableStateOf(ConnectorSettings.enabled) }
    var allowInput by remember { mutableStateOf(ConnectorSettings.allowInput) }
    var allowShell by remember { mutableStateOf(ConnectorSettings.allowShell) }
    var pairingCode by remember { mutableStateOf(ConnectorSettings.currentPairingCode()) }
    var hasToken by remember { mutableStateOf(ConnectorSettings.hasToken) }

    LaunchedEffect(state) {
        if (state == ConnectorState.OFF) {
            enabled = false
            hasToken = ConnectorSettings.hasToken
        } else {
            enabled = ConnectorSettings.enabled
            if (state == ConnectorState.CONNECTED) {
                hasToken = ConnectorSettings.hasToken
                pairingCode = ConnectorSettings.currentPairingCode()
            }
        }
    }
    LaunchedEffect(pairingCode) {
        if (pairingCode.isNotBlank()) {
            while (true) {
                delay(15_000)
                if (ConnectorSettings.currentPairingCode() != pairingCode) {
                    pairingCode = ""
                    break
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(16.dp))

    Text("Коннектор", style = MaterialTheme.typography.titleMedium)
    Text(
        "Удалённое управление функциями LLDroid для внешних агентов. " +
            "Устройство само подключается к вашему WSS-хосту.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Surface(
        color = when (state) {
            ConnectorState.CONNECTED -> MaterialTheme.colorScheme.primaryContainer
            ConnectorState.ERROR -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            status,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }

    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Адрес хоста") },
        placeholder = { Text("wss://example.com/connector") },
        singleLine = true,
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Включить коннектор", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Постоянное уведомление и локальная остановка.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = { on ->
                if (on) {
                    val trimmed = url.trim()
                    if (trimmed.isBlank()) {
                        Toast.makeText(context, "Укажите адрес хоста", Toast.LENGTH_SHORT).show()
                        enabled = false
                    } else {
                        ConnectorSettings.hostUrl = trimmed
                        ConnectorSettings.enabled = true
                        enabled = true
                        ConnectorService.start(context)
                    }
                } else {
                    ConnectorSettings.enabled = false
                    enabled = false
                    ConnectorService.stop(context)
                }
            },
        )
    }

    Text("Код сопряжения", style = MaterialTheme.typography.titleSmall)
    Text(
        pairingCode.ifBlank { "Код не создан" },
        style = MaterialTheme.typography.headlineSmall,
        fontFamily = FontFamily.Monospace,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                pairingCode = ConnectorSettings.generatePairingCode()
            },
        ) {
            Text("Новый код")
        }
        if (pairingCode.isNotBlank()) {
            TextButton(
                onClick = {
                    val clipboard =
                        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText("LLDroid pairing code", pairingCode),
                    )
                    Toast.makeText(context, "Код скопирован", Toast.LENGTH_SHORT).show()
                },
            ) {
                Text("Скопировать")
            }
        }
    }
    Text(
        if (hasToken) "Токен устройства сохранён" else "Токен ещё не выдан",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (hasToken) {
        TextButton(
            onClick = {
                ConnectorSettings.revoke()
                hasToken = false
                pairingCode = ""
                enabled = false
                ConnectorService.stop(context)
                Toast.makeText(context, "Доступ отозван", Toast.LENGTH_SHORT).show()
            },
        ) {
            Text("Отозвать токен")
        }
    }

    SwitchRow(
        title = "Разрешить управление",
        description = "Тапы, свайпы, ввод текста и запуск приложений.",
        checked = allowInput,
        onCheckedChange = {
            allowInput = it
            ConnectorSettings.allowInput = it
        },
    )
    SwitchRow(
        title = "Разрешить shell",
        description = "Обычный shell без root/Shizuku. Опасные команды блокируются.",
        checked = allowShell,
        onCheckedChange = {
            allowShell = it
            ConnectorSettings.allowShell = it
        },
    )

    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
}

@Composable
private fun SwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
