package com.lldroid.agent

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.nio.charset.StandardCharsets

private data class LegalTexts(
    val license: String,
    val notice: String,
    val thirdParty: String,
)

private data class LegalDocument(
    val title: String,
    val subtitle: String,
    val text: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val texts = remember {
        runCatching {
            LegalTexts(
                license = context.readLegalAsset("LICENSE"),
                notice = context.readLegalAsset("NOTICE"),
                thirdParty = context.readLegalAsset("THIRD_PARTY_NOTICES.txt"),
            )
        }
    }
    var opened by remember { mutableStateOf<LegalDocument?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(AppText.t("Лицензии")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = AppText.t("Назад"),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ListItem(
                headlineContent = { Text("GitHub") },
                supportingContent = {
                    Text(AppText.t("Исходный код, релизы и документация"))
                },
                leadingContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = "GitHub",
                        modifier = Modifier.size(28.dp),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        uriHandler.openUri("https://github.com/YaKtoTo/LLDroid")
                    },
            )
            Text(
                text = AppText.t("GitHub и логотип GitHub — товарные знаки GitHub, Inc."),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()

            Text(
                text = AppText.t(
                    "LLDroid распространяется по Apache License 2.0. Здесь собраны " +
                        "тексты лицензий самого приложения и сторонних библиотек.",
                ),
                style = MaterialTheme.typography.bodyMedium,
            )

            texts.onSuccess { value ->
                val documents = listOf(
                    LegalDocument(
                        title = AppText.t("Лицензия LLDroid"),
                        subtitle = "Apache-2.0",
                        text = value.license,
                    ),
                    LegalDocument(
                        title = "NOTICE",
                        subtitle = "LLDroid",
                        text = value.notice,
                    ),
                    LegalDocument(
                        title = AppText.t("Сторонние библиотеки"),
                        subtitle = "Apache-2.0 · MIT · BSD-2-Clause · JSON",
                        text = value.thirdParty,
                    ),
                )
                documents.forEach { document ->
                    ListItem(
                        headlineContent = { Text(document.title) },
                        supportingContent = {
                            Text(
                                text = document.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { opened = document },
                    )
                    HorizontalDivider()
                }
            }.onFailure { error ->
                Text(
                    text = AppText.f(
                        "Не удалось загрузить лицензии: {0}",
                        error.message ?: error.javaClass.simpleName,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    opened?.let { document ->
        LegalTextDialog(document = document, onDismiss = { opened = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LegalTextDialog(document: LegalDocument, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(document.title) },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = AppText.t("Назад"),
                                )
                            }
                        },
                    )
                },
            ) { padding ->
                Text(
                    text = document.text,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

private fun Context.readLegalAsset(name: String): String =
    assets.open("legal/$name")
        .bufferedReader(StandardCharsets.UTF_8)
        .use { it.readText() }
