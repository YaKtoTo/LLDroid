package com.lldroid.agent.connector

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.lldroid.agent.AppText

/**
 * Диалог подтверждения, который показывается поверх любого экрана LLDroid.
 * Дополняет уведомление: если приложение открыто, решение можно принять
 * сразу, не уходя в шторку.
 */
@Composable
fun ConnectorApprovalDialog() {
    val request = ConnectorApprovals.pending ?: return
    AlertDialog(
        onDismissRequest = {
            ConnectorApprovals.resolve(request.id, ConnectorApprovals.DENY)
        },
        title = { Text(request.title) },
        text = {
            Column {
                Text(request.detail)
                Spacer(modifier = androidx.compose.ui.Modifier.height(8.dp))
                Text(
                    AppText.t(
                        "Подтверждение необходимо для shell и запуска приложений. " +
                            "Если не ответить за 20 секунд, запрос будет отклонён.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    ConnectorApprovals.resolve(request.id, ConnectorApprovals.ALLOW)
                },
            ) {
                Text(AppText.t("Разрешить"))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (request.allowSession) {
                    TextButton(
                        onClick = {
                            ConnectorApprovals.resolve(
                                request.id,
                                ConnectorApprovals.ALLOW_SESSION,
                            )
                        },
                    ) {
                        Text(AppText.t("На 5 минут"))
                    }
                }
                TextButton(
                    onClick = {
                        ConnectorApprovals.resolve(request.id, ConnectorApprovals.DENY)
                    },
                ) {
                    Text(AppText.t("Запретить"))
                }
            }
        },
    )
}
