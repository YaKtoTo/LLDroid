package com.lldroid.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lldroid.agent.debian.DebianAbi
import com.lldroid.agent.debian.DebianManager
import com.lldroid.agent.debian.DebianStatus
import com.lldroid.agent.debian.QemuRuntime
import kotlinx.coroutines.launch

@Composable
fun DebianSettingsSection() {
    val state by DebianManager.state.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    var output by remember { mutableStateOf("") }
    var defaultShell by remember { mutableStateOf(SettingsManager.debianShellDefault) }
    var usePrivileges by remember { mutableStateOf(SettingsManager.debianUsePrivileges) }
    var confirmDelete by remember { mutableStateOf(false) }
    val lastTerminal = TerminalStore.sessions.lastOrNull()
    val abi = remember { DebianAbi.forDevice() }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

    Spacer(modifier = Modifier.height(16.dp))
    Text(
        AppText.t("Linux-среда (Debian)"),
        style = MaterialTheme.typography.titleMedium,
    )
    Text(
        AppText.t(
            "Debian внутри приложения: apt, компиляторы, Python, git и работа с /sdcard. " +
                "Root/Shizuku не обязательны.",
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
        text = AppText.f(
            "Архитектура: {0}",
            abi?.label ?: AppText.t("не поддерживается на этом устройстве"),
        ),
        style = MaterialTheme.typography.bodySmall,
    )

    val statusText = when (val s = state) {
        DebianStatus.NotInstalled -> AppText.t("Не установлена")
        is DebianStatus.Installing -> s.message
        is DebianStatus.Ready -> AppText.f(
            "Готово: Debian {0}, {1}",
            s.debianVersion,
            formatBytes(s.rootfsBytes),
        )
        is DebianStatus.Failed -> AppText.f("Ошибка: {0}", s.message)
    }
    Text(
        text = statusText,
        style = MaterialTheme.typography.bodyMedium,
        color = if (state is DebianStatus.Failed) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    )

    val installing = state is DebianStatus.Installing
    val pageMode = remember { DebianManager.pageSizeMode() }
    val pageProblem = remember { DebianManager.pageSizeProblem() }
    if (pageProblem != null) {
        Text(
            text = pageProblem,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    } else if (pageMode == QemuRuntime.Mode.QEMU) {
        Text(
            text = AppText.f(
                "Страницы памяти {0} байт: работает qemu-фоллбэк (медленнее, чем на 4 КБ).",
                DebianManager.pageSize(),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (installing) {
        val progress = (state as DebianStatus.Installing).progress
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            )
        }
    }

    if (!hasAllFilesAccess()) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            AppText.t(
                "Нет доступа ко всем файлам: /sdcard будет доступен частично. " +
                    "Выдайте «Все файлы» в настройках Android.",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        OutlinedButton(
            onClick = { openAllFilesSettings(context) },
        ) {
            Text(AppText.t("Открыть настройки доступа"))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state is DebianStatus.NotInstalled || state is DebianStatus.Failed) {
            Button(
                onClick = { DebianManager.install() },
                enabled = abi != null && !installing,
                modifier = Modifier.weight(1f),
            ) {
                Text(AppText.t("Установить"))
            }
        }
        if (state is DebianStatus.Ready) {
            Button(
                onClick = {
                    scope.launch { output = DebianManager.diagnostics() }
                },
                enabled = !installing,
                modifier = Modifier.weight(1f),
            ) {
                Text(AppText.t("Диагностика"))
            }
        }
        if (state is DebianStatus.Ready && !installing) {
            OutlinedButton(
                onClick = { confirmDelete = true },
                modifier = Modifier.weight(1f),
            ) {
                Text(AppText.t("Удалить"))
            }
        }
    }

    if (lastTerminal != null) {
        OutlinedButton(
            onClick = { TerminalStore.requestOpen(lastTerminal.id) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(AppText.t("Открыть последний терминал"))
        }
    }

    if (state is DebianStatus.Ready) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    AppText.t("Shell по умолчанию — Debian"),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    AppText.t("Для Android-команд агент использует backend=android."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = defaultShell,
                onCheckedChange = {
                    Haptics.tick(view)
                    defaultShell = it
                    SettingsManager.debianShellDefault = it
                },
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    AppText.t("Разрешить Debian использовать root/Shizuku"),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    AppText.t(
                        "lldroid-priv и sudo для Android-команд используют те же root/Shizuku, " +
                            "что включены выше. Каждая команда пишется в аудит.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = usePrivileges,
                onCheckedChange = {
                    Haptics.tick(view)
                    usePrivileges = it
                    SettingsManager.debianUsePrivileges = it
                },
            )
        }
    }

    if (output.isNotBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        SelectionContainer {
            Text(
                text = output,
                style = mono,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .verticalScroll(rememberScrollState()),
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(AppText.t("Удалить Debian?")) },
            text = {
                Text(
                    AppText.t(
                        "Будут удалены rootfs и установленные пакеты. /workspace сохранится.",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        DebianManager.remove()
                    },
                ) {
                    Text(AppText.t("Удалить"))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(AppText.t("Отмена"))
                }
            },
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "—"
    val mb = bytes / 1024.0 / 1024.0
    return if (mb >= 1024) {
        String.format(java.util.Locale.US, "%.1f ГБ", mb / 1024)
    } else {
        String.format(java.util.Locale.US, "%.0f МБ", mb)
    }
}
