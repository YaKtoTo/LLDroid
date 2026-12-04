package com.lldroid.agent

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
fun WebSearchSettingsSection() {
    val context = LocalContext.current
    var provider by remember { mutableStateOf(SettingsManager.searchProvider) }
    var menu by remember { mutableStateOf(false) }
    var endpoint by remember(provider) { mutableStateOf(SettingsManager.searchEndpoint) }
    var apiKey by remember(provider) { mutableStateOf(SettingsManager.searchApiKey) }
    var savedProvider by remember { mutableStateOf(SettingsManager.searchProvider) }
    var savedEndpoint by remember { mutableStateOf(SettingsManager.searchEndpoint) }
    var savedKey by remember { mutableStateOf(SettingsManager.searchApiKey) }

    val configured = when {
        provider == SearchProvider.DUCKDUCKGO -> true
        provider == SearchProvider.DEEPSEEK -> SettingsManager.hasApiKey(LlmProvider.DEEPSEEK)
        provider.needsEndpoint && endpoint.isBlank() -> false
        provider.needsKey && apiKey.isBlank() -> false
        else -> true
    }
    val changed = provider != savedProvider || endpoint != savedEndpoint || apiKey != savedKey
    val canSave = configured && changed

    Spacer(modifier = Modifier.height(16.dp))

    Text(AppText.t("Веб-поиск"), style = MaterialTheme.typography.titleMedium)
    Text(
        AppText.t(
            "Провайдер поиска для агента. Настройте локальный SearXNG или API-ключ.",
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { menu = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(provider.label)
            Spacer(modifier = Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = AppText.t("Провайдер"))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            SearchProvider.entries.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.label) },
                    onClick = {
                        provider = item
                        menu = false
                    },
                )
            }
        }
    }

    Text(
        AppText.t(providerDescription(provider)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (provider.needsEndpoint) {
        OutlinedTextField(
            value = endpoint,
            onValueChange = { endpoint = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(AppText.t("Endpoint SearXNG")) },
            singleLine = true,
        )
        Text(
            "search.formats: [html, json]",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (provider.needsKey) {
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(AppText.t("API-ключ поиска")) },
            singleLine = true,
            visualTransformation =
                androidx.compose.ui.text.input.PasswordVisualTransformation(),
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            AppText.t(if (configured) "Настроено" else "Не настроено"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Button(
            onClick = {
                SettingsManager.searchProvider = provider
                SettingsManager.searchEndpoint = endpoint
                SettingsManager.searchApiKey = apiKey
                savedProvider = SettingsManager.searchProvider
                savedEndpoint = SettingsManager.searchEndpoint
                savedKey = SettingsManager.searchApiKey
                Toast.makeText(
                    context,
                    AppText.t("Сохранено"),
                    Toast.LENGTH_SHORT,
                ).show()
            },
            enabled = canSave,
        ) {
            Text(AppText.t("Сохранить"))
        }
    }

    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
}

private fun providerDescription(provider: SearchProvider): String = when (provider) {
    SearchProvider.DUCKDUCKGO ->
        "Без ключа: DuckDuckGo HTML → Bing. Может упираться в лимиты."
    SearchProvider.SEARXNG ->
        "Локальный метапоиск. Нужен включённый JSON API."
    SearchProvider.DEEPSEEK ->
        "Поиск DeepSeek по API. Используется ключ DeepSeek из раздела API."
    SearchProvider.TAVILY ->
        "Поиск, оптимизированный для агентов. Нужен API-ключ."
    SearchProvider.EXA ->
        "Нативный поиск для агентов от Exa. Нужен API-ключ."
    SearchProvider.BRAVE ->
        "Brave Search API. Нужен API-ключ."
    SearchProvider.SERPER ->
        "Google через Serper. Нужен API-ключ."
}
