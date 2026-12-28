package com.lldroid.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

/**
 * Add/edit a custom OpenAI-compatible provider: name, base URL, key, models.
 */
@Composable
internal fun ProviderDialog(
    initial: ProviderConfig?,
    onDismiss: () -> Unit,
    onSaved: (ProviderConfig) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var name by remember { mutableStateOf(initial?.label.orEmpty()) }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var apiKey by remember {
        mutableStateOf(initial?.let { SettingsManager.apiKey(it) } ?: "")
    }
    var model by remember {
        mutableStateOf(initial?.let { SettingsManager.model(it) } ?: "")
    }
    var vision by remember { mutableStateOf(initial?.vision ?: true) }
    val providerId = remember {
        initial?.id ?: "custom-${UUID.randomUUID()}"
    }
    val initialBaseUrl = remember { initial?.baseUrl?.trim()?.trimEnd('/').orEmpty() }
    val originalModels = remember { SettingsManager.models(providerId) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchedForUrl by remember { mutableStateOf<String?>(null) }
    val currentBaseUrl = baseUrl.trim().trimEnd('/')
    // Старый список моделей валиден только для исходного URL; для нового
    // адреса показываем лишь то, что загрузили именно с него.
    val models = when {
        fetchedForUrl == currentBaseUrl -> fetchedModels
        currentBaseUrl == initialBaseUrl -> originalModels
        else -> emptyList()
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var modelMenu by remember { mutableStateOf(false) }

    fun validationError(): String? {
        if (name.trim().isEmpty()) {
            return if (AppText.isRu) "Укажите название" else "Enter a name"
        }
        val url = baseUrl.trim()
        if (url.isEmpty()) {
            return if (AppText.isRu) "Укажите Base URL" else "Enter a base URL"
        }
        if (url.toHttpUrlOrNull() == null) {
            return if (AppText.isRu) {
                "Некорректный Base URL (нужен http:// или https://)"
            } else {
                "Invalid base URL (http:// or https:// required)"
            }
        }
        if (!LlmApi.isAllowedHttpBaseUrl(url)) {
            return if (AppText.isRu) {
                "HTTP разрешён только для localhost или частной сети; используйте HTTPS"
            } else {
                "HTTP is allowed only for localhost or private networks; use HTTPS"
            }
        }
        val resolvedModel = model.trim().ifBlank { models.firstOrNull().orEmpty() }
        if (resolvedModel.isBlank()) {
            return if (AppText.isRu) {
                "Укажите модель или загрузите список моделей"
            } else {
                "Enter a model ID or load the model list"
            }
        }
        return null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                AppText.t(
                    if (initial == null) "Добавить провайдера" else "Изменить провайдера",
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    AppText.t(
                        "Любой OpenAI-совместимый API. Укажите base URL с /v1, ключ и модель.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(AppText.t("Название")) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(AppText.t("Base URL")) },
                    placeholder = { Text("https://openrouter.ai/api/v1") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(AppText.t("API-ключ")) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(AppText.t("Модель (ID)")) },
                    placeholder = { Text(AppText.t("например, openai/gpt-4o-mini")) },
                    singleLine = true,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            if (baseUrl.isBlank()) return@TextButton
                            val targetUrl = currentBaseUrl
                            val targetKey = apiKey
                            scope.launch {
                                loading = true
                                error = null
                                try {
                                    val ids = LlmApi.listCustomModels(targetUrl, targetKey)
                                    if (currentBaseUrl == targetUrl) {
                                        fetchedModels = ids
                                        fetchedForUrl = targetUrl
                                        if (model.isBlank()) model = ids.firstOrNull().orEmpty()
                                    }
                                    if (ids.isEmpty()) {
                                        error = AppText.t("Сервер не вернул моделей")
                                    }
                                } catch (e: Exception) {
                                    error = e.message ?: AppText.t("Не удалось загрузить модели")
                                } finally {
                                    loading = false
                                }
                            }
                        },
                        enabled = !loading && baseUrl.isNotBlank(),
                    ) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(AppText.t("Загрузить модели"))
                        }
                    }
                    if (models.isNotEmpty()) {
                        Text(
                            if (AppText.isRu) {
                                AppText.f("{0} моделей", models.size)
                            } else {
                                if (models.size == 1) "1 model" else "${models.size} models"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (models.isNotEmpty()) {
                    Box {
                        TextButton(onClick = { modelMenu = true }) {
                            Text(AppText.t("Выбрать из загруженных"))
                        }
                        DropdownMenu(
                            expanded = modelMenu,
                            onDismissRequest = { modelMenu = false },
                        ) {
                            models.forEach { id ->
                                DropdownMenuItem(
                                    text = { Text(id) },
                                    onClick = {
                                        model = id
                                        modelMenu = false
                                    },
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            AppText.t("Модель поддерживает изображения"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            AppText.t("Нужно для инструмента see."),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = vision,
                        onCheckedChange = {
                            Haptics.tick(view)
                            vision = it
                        },
                    )
                }
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && baseUrl.isNotBlank() && !loading,
                onClick = {
                    val problem = validationError()
                    if (problem != null) {
                        error = problem
                        return@TextButton
                    }
                    val typedModel = model.trim()
                    val urlChanged = currentBaseUrl != initialBaseUrl
                    val finalModels = models.toMutableList()
                    if (typedModel.isNotBlank() && typedModel !in finalModels) {
                        finalModels += typedModel
                    }
                    val finalModel = typedModel.ifBlank {
                        finalModels.firstOrNull().orEmpty()
                    }
                    val config = ProviderConfig.custom(
                        id = providerId,
                        label = name.trim(),
                        baseUrl = baseUrl.trim(),
                        vision = vision,
                    )
                    if (urlChanged) SettingsManager.clearModels(providerId)
                    SettingsManager.saveCustomProvider(config)
                    if (finalModels.isNotEmpty()) {
                        SettingsManager.setModels(providerId, finalModels)
                    }
                    SettingsManager.setApiKey(config, apiKey)
                    if (finalModel.isNotBlank()) {
                        SettingsManager.setModel(config, finalModel)
                    }
                    SettingsManager.providerId = config.id
                    onSaved(config)
                },
            ) {
                Text(AppText.t("Сохранить"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(AppText.t("Отмена"))
            }
        },
    )
}

