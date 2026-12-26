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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Экран диагностики (doctor). Не встроен в MainActivity: интеграция передаёт
 * состояние/колбэки и обрабатывает [onFix] по id действий [DoctorFixes].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DoctorScreen(
    state: DoctorUiState,
    lang: DoctorLang,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onFix: (fixId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val report = state.report
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(if (lang == DoctorLang.RU) "Диагностика" else "Diagnostics") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (lang == DoctorLang.RU) "Назад" else "Back",
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.running) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = if (lang == DoctorLang.RU) {
                                "Проверить снова"
                            } else {
                                "Run again"
                            },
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            item {
                DoctorSummaryCard(state = state, lang = lang, onRefresh = onRefresh)
            }
            if (report == null && state.error == null) {
                item {
                    Text(
                        if (lang == DoctorLang.RU) {
                            "Проверяем устройство…"
                        } else {
                            "Checking the device…"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val checks = report?.checks.orEmpty()
            items(checks, key = { it.id.wire }) { check ->
                DoctorCheckCard(check = check, lang = lang, onFix = onFix)
            }
            item {
                Spacer(Modifier.height(8.dp))
                if (report != null) {
                    Text(
                        (if (lang == DoctorLang.RU) "Версия " else "Version ") +
                            report.version + " · " + report.generatedAt,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun DoctorSummaryCard(
    state: DoctorUiState,
    lang: DoctorLang,
    onRefresh: () -> Unit,
) {
    val report = state.report
    val accent = report?.let { statusColor(it.overall) } ?: MaterialTheme.colorScheme.outline
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        when {
                            state.running -> if (lang == DoctorLang.RU) "Проверка…" else "Checking…"
                            report != null -> report.headline(lang)
                            state.error != null -> if (lang == DoctorLang.RU) {
                                "Не удалось выполнить диагностику"
                            } else {
                                "Diagnostics failed"
                            }
                            else -> if (lang == DoctorLang.RU) "Диагностика" else "Diagnostics"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (report != null) {
                        Text(
                            report.overall.label(lang),
                            style = MaterialTheme.typography.labelLarge,
                            color = accent,
                        )
                    }
                }
                if (state.running) {
                    CircularProgressIndicator(modifier = Modifier.width(28.dp), strokeWidth = 3.dp)
                }
            }
            if (report != null) {
                Text(
                    listOf(
                        "OK: ${report.count(DoctorStatus.OK)}",
                        "WARN: ${report.count(DoctorStatus.WARN)}",
                        "ERROR: ${report.count(DoctorStatus.ERROR)}",
                        "UNKNOWN: ${report.count(DoctorStatus.UNKNOWN)}",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.error?.let { error ->
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Button(
                onClick = onRefresh,
                enabled = !state.running,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (lang == DoctorLang.RU) "Проверить снова" else "Run again",
                )
            }
        }
    }
}

@Composable
private fun DoctorCheckCard(
    check: DoctorCheckResult,
    lang: DoctorLang,
    onFix: (String) -> Unit,
) {
    val accent = statusColor(check.status)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    check.title(lang),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = accent.copy(alpha = 0.14f),
                ) {
                    Text(
                        check.status.label(lang),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Text(
                check.summary.text(lang),
                style = MaterialTheme.typography.bodyMedium,
            )
            check.hint?.text(lang)?.takeIf { it.isNotBlank() }?.let { hint ->
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (check.details.isNotEmpty()) {
                Text(
                    check.details.toSortedMap().entries.joinToString(" · ") { (k, v) -> "$k=$v" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (check.fixes.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    check.fixes.forEachIndexed { index, fix ->
                        val onClick = { onFix(fix.id) }
                        if (index == 0) {
                            Button(onClick = onClick, modifier = Modifier.weight(1f)) {
                                Text(fix.label(lang))
                            }
                        } else {
                            OutlinedButton(onClick = onClick, modifier = Modifier.weight(1f)) {
                                Text(fix.label(lang))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Готовая обвязка: создаёт [DoctorController], запускает проверку при входе
 * и отдаёт состояние в [DoctorScreen]. Fix-действия по-прежнему наружу.
 */
@Composable
fun DoctorRoute(
    engine: DoctorEngine,
    lang: DoctorLang,
    onBack: () -> Unit,
    onFix: (fixId: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val controller = remember(engine) { DoctorController(engine, scope) }
    val state by controller.state.collectAsState()
    DisposableEffect(controller) {
        onDispose { controller.cancel() }
    }
    LaunchedEffect(controller, lang) {
        controller.refresh(lang)
    }
    DoctorScreen(
        state = state,
        lang = lang,
        onRefresh = { controller.refresh(lang) },
        onBack = onBack,
        onFix = { fixId ->
            if (fixId == DoctorFixes.RERUN) {
                controller.refresh(lang)
            } else {
                onFix(fixId)
            }
        },
    )
}

@Composable
private fun statusColor(status: DoctorStatus) = when (status) {
    DoctorStatus.OK -> MaterialTheme.colorScheme.primary
    DoctorStatus.WARN -> MaterialTheme.colorScheme.tertiary
    DoctorStatus.ERROR -> MaterialTheme.colorScheme.error
    DoctorStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
}
