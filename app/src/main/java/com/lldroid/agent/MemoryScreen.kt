package com.lldroid.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val hapticView = LocalView.current
    var entries by remember { mutableStateOf<List<MemoryStore.Entry>>(emptyList()) }
    var totalEntries by remember { mutableIntStateOf(0) }
    var addOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(SettingsManager.memoryEnabled) }

    fun refresh() {
        val all = MemoryStore.all()
        totalEntries = all.size
        entries = all.take(200)
    }

    LaunchedEffect(Unit) {
        MemoryStore.init(ctx)
        refresh()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(AppText.t("Память")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = AppText.t("Назад"),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                AppText.t("Использовать память"),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                AppText.t("Агент подмешивает факты в начало каждой задачи."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = {
                                enabled = it
                                SettingsManager.memoryEnabled = it
                                Haptics.tick(hapticView)
                            },
                        )
                    }

                    Text(
                        AppText.t(
                            "Факты, предпочтения и пути. Не храните пароли, токены и коды 2FA.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Button(
                        onClick = { addOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(AppText.t("Добавить факт"))
                    }

                    if (entries.isEmpty()) {
                        Text(
                            AppText.t("Память пуста."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(entries, key = { it.id }) { entry ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                entry.text,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (entry.tags.isNotEmpty()) {
                                Text(
                                    entry.tags.joinToString(", "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                MemoryStore.delete(entry.id)
                                refresh()
                                Haptics.tick(hapticView)
                            },
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = AppText.t("Удалить"),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
            if (entries.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider()
                        OutlinedButton(
                            onClick = { confirmClear = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(AppText.t("Очистить всё"))
                        }
                        if (totalEntries > entries.size) {
                            Text(
                                AppText.f(
                                    "Показаны первые {0} из {1}",
                                    entries.size,
                                    totalEntries,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(AppText.t("Очистить всю память?")) },
            text = {
                Text(
                    AppText.t(
                        "Все сохранённые факты будут удалены без возможности восстановления.",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        MemoryStore.clear()
                        refresh()
                        Haptics.tick(hapticView)
                    },
                ) {
                    Text(
                        AppText.t("Очистить всё"),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(AppText.t("Отмена"))
                }
            },
        )
    }

    if (addOpen) {
        var text by remember { mutableStateOf("") }
        var tags by remember { mutableStateOf("") }
        var pinned by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addOpen = false },
            title = { Text(AppText.t("Новый факт")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it; error = "" },
                        label = { Text(AppText.t("Текст")) },
                        minLines = 2,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tags,
                        onValueChange = { tags = it },
                        label = { Text(AppText.t("Теги через запятую")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            AppText.t("Закрепить"),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(checked = pinned, onCheckedChange = { pinned = it })
                    }
                    if (error.isNotBlank()) {
                        Text(
                            error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (MemoryStore.isSecret(text)) {
                            error = AppText.t("Похоже на секрет — не сохраняю.")
                        } else {
                            val saved = MemoryStore.save(
                                text,
                                tags.split(',').map { it.trim() }.filter { it.isNotBlank() },
                                pinned,
                            )
                            if (saved == null) {
                                error = AppText.t("Пустой факт.")
                            } else {
                                addOpen = false
                                refresh()
                            }
                        }
                    },
                ) {
                    Text(AppText.t("Сохранить"))
                }
            },
            dismissButton = {
                TextButton(onClick = { addOpen = false }) {
                    Text(AppText.t("Отмена"))
                }
            },
        )
    }
}
