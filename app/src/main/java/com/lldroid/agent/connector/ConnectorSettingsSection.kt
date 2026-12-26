package com.lldroid.agent.connector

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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lldroid.agent.AppText
import com.lldroid.agent.Haptics
import kotlinx.coroutines.delay

/** Секция настроек коннектора в общем экране настроек. */
@Composable
fun ConnectorSettingsSection(showHeader: Boolean = true) {
    val context = LocalContext.current
    val view = LocalView.current
    val state = ConnectorService.state
    val status = ConnectorService.statusText

    var url by remember { mutableStateOf(ConnectorSettings.hostUrl) }
    var enabled by remember { mutableStateOf(ConnectorSettings.enabled) }
    var allowInput by remember { mutableStateOf(ConnectorSettings.allowInput) }
    var allowShell by remember { mutableStateOf(ConnectorSettings.allowShell) }
    var allowWhileLocked by remember { mutableStateOf(ConnectorSettings.allowWhileLocked) }
    var inputBlockedText by remember {
        mutableStateOf(ConnectorSettings.inputBlockedPackages.joinToString(","))
    }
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

    if (showHeader) {
        Spacer(modifier = Modifier.height(16.dp))

        Text(AppText.t("Коннектор"), style = MaterialTheme.typography.titleMedium)
        Text(
            AppText.t(
                "Удалённое управление функциями LLDroid для внешних агентов. " +
                    "Устройство само подключается к вашему WSS-хосту.",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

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
            AppText.t(status),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }

    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(AppText.t("Адрес хоста")) },
        placeholder = { Text("wss://example.com/connector") },
        singleLine = true,
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(AppText.t("Включить коннектор"), style = MaterialTheme.typography.bodyLarge)
            Text(
                AppText.t("Постоянное уведомление и локальная остановка."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = { on ->
                Haptics.tick(view)
                if (on) {
                    val trimmed = url.trim()
                    if (trimmed.isBlank()) {
                        Toast.makeText(
                            context,
                            AppText.t("Укажите адрес хоста"),
                            Toast.LENGTH_SHORT,
                        ).show()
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

    Text(AppText.t("Код сопряжения"), style = MaterialTheme.typography.titleSmall)
    Text(
        pairingCode.ifBlank { AppText.t("Код не создан") },
        style = MaterialTheme.typography.headlineSmall,
        fontFamily = FontFamily.Monospace,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                pairingCode = ConnectorSettings.generatePairingCode()
            },
        ) {
            Text(AppText.t("Новый код"))
        }
    }
    Text(
        if (hasToken) {
            AppText.t("Токен устройства сохранён")
        } else {
            AppText.t("Токен ещё не выдан")
        },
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
                Toast.makeText(
                    context,
                    AppText.t("Доступ отозван"),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        ) {
            Text(AppText.t("Отозвать токен"))
        }
    }

    SwitchRow(
        title = AppText.t("Разрешить управление"),
        description = AppText.t("Тапы, свайпы, ввод текста и запуск приложений."),
        checked = allowInput,
        onCheckedChange = {
            allowInput = it
            ConnectorSettings.allowInput = it
        },
    )
    OutlinedTextField(
        value = inputBlockedText,
        onValueChange = { value ->
            inputBlockedText = value
            ConnectorSettings.inputBlockedPackages = value
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(AppText.t("Пакеты без ввода (через запятую)")) },
        supportingText = {
            Text(AppText.t("SystemUI заблокирован по умолчанию."))
        },
        singleLine = true,
    )
    SwitchRow(
        title = AppText.t("Разрешить shell"),
        description = AppText.t("Обычный shell без root/Shizuku. Опасные команды блокируются."),
        checked = allowShell,
        onCheckedChange = {
            allowShell = it
            ConnectorSettings.allowShell = it
        },
    )
    SwitchRow(
        title = AppText.t("Разрешить при заблокированном экране"),
        description = AppText.t(
            "Чтение, скриншоты и shell при заблокированном экране. По умолчанию выключено.",
        ),
        checked = allowWhileLocked,
        onCheckedChange = {
            allowWhileLocked = it
            ConnectorSettings.allowWhileLocked = it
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
        val view = LocalView.current
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = {
                Haptics.tick(view)
                onCheckedChange(it)
            },
        )
    }
}
