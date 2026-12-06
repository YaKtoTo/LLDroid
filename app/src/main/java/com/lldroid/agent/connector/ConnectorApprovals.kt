package com.lldroid.agent.connector

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lldroid.agent.AppText
import com.lldroid.agent.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class ConnectorApprovalRequest(
    val id: String,
    val method: String,
    val title: String,
    val detail: String,
    val allowSession: Boolean,
)

/**
 * Локальное подтверждение опасных действий (shell и запуск приложений).
 * Пользователь видит high-priority уведомление с кнопками или диалог в
 * приложении. Решение "на 5 минут" кэшируется отдельно для каждого метода.
 * Без подтверждения запрос не выполняется.
 */
object ConnectorApprovals {
    const val ACTION_RESOLVE = "com.lldroid.agent.connector.APPROVAL"
    const val EXTRA_ID = "approval_id"
    const val EXTRA_DECISION = "decision"
    const val ALLOW = "allow"
    const val ALLOW_SESSION = "allow_session"
    const val DENY = "deny"
    const val CANCEL = "cancel"
    const val TIMEOUT = "timeout"

    private const val CHANNEL_ID = "lldroid_connector_approval"
    private const val NOTIFICATION_BASE = 4300
    private const val TIMEOUT_MS = 20_000L
    private const val GRANT_MS = 5 * 60_000L

    private val waiters = mutableMapOf<String, CompletableDeferred<String>>()
    private val grants = ConnectorApprovalGrants()
    private var nextNotificationId = NOTIFICATION_BASE

    /** Текущий запрос для диалога внутри приложения. */
    var pending by mutableStateOf<ConnectorApprovalRequest?>(null)
        private set

    fun init(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                AppText.t("Подтверждение действий коннектора"),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = AppText.t("Запросы внешнего агента на опасные действия")
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        }
    }

    suspend fun request(
        context: Context,
        method: String,
        detail: String,
        grantKey: String = method,
        allowSession: Boolean = true,
    ): String {
        if (allowSession && grants.isGranted(grantKey)) return ALLOW
        val id = UUID.randomUUID().toString()
        Log.d("LLDroid", "connector: approval $id requested for $method")
        val waiter = CompletableDeferred<String>()
        synchronized(waiters) { waiters[id] = waiter }
        val approval = ConnectorApprovalRequest(
            id = id,
            method = method,
            title = titleFor(method),
            detail = detail,
            allowSession = allowSession,
        )
        pending = approval
        val notificationId = synchronized(this) { nextNotificationId++ }
        showNotification(context, notificationId, approval, allowSession)
        try {
            val decision = withTimeoutOrNull(TIMEOUT_MS) { waiter.await() }
            if (decision == ALLOW_SESSION && allowSession) {
                grants.grant(grantKey, GRANT_MS)
            }
            return decision ?: TIMEOUT
        } finally {
            synchronized(waiters) { waiters.remove(id) }
            if (pending?.id == id) pending = null
            cancelNotification(context, notificationId)
        }
    }

    fun resolve(id: String, decision: String) {
        val waiter = synchronized(waiters) { waiters[id] } ?: return
        if (!waiter.isCompleted) waiter.complete(decision)
    }

    /** Отмена всех ожидающих подтверждений (разрыв, stop, cancel команды). */
    fun cancelAll() {
        grants.clear()
        val all = synchronized(waiters) {
            val copy = waiters.values.toList()
            waiters.clear()
            copy
        }
        all.forEach { waiter ->
            if (!waiter.isCompleted) waiter.complete(CANCEL)
        }
        pending = null
    }

    private fun titleFor(method: String): String = when (method) {
        "shell.exec" -> AppText.t("Внешний агент просит выполнить shell-команду")
        "app.launch" -> AppText.t("Внешний агент просит запустить приложение")
        else -> AppText.t("Внешний агент просит выполнить действие")
    }

    private fun showNotification(
        context: Context,
        notificationId: Int,
        request: ConnectorApprovalRequest,
        allowSession: Boolean,
    ) {
        val notificationsEnabled = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        if (!notificationsEnabled) {
            Log.w("LLDroid", "connector: notifications disabled; in-app approval only")
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(request.title)
            .setContentText(request.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(request.detail))
            .setContentIntent(open)
            .addAction(
                0,
                AppText.t("Разрешить"),
                actionIntent(context, request.id, ALLOW, 1),
            )
            .apply {
                if (allowSession) {
                    addAction(
                        0,
                        AppText.t("На 5 минут"),
                        actionIntent(context, request.id, ALLOW_SESSION, 2),
                    )
                }
            }
            .addAction(
                0,
                AppText.t("Запретить"),
                actionIntent(context, request.id, DENY, 3),
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setAutoCancel(false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(TIMEOUT_MS + 5_000)
            .build()
        try {
            manager.notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Уведомления запрещены: останется диалог в приложении.
        }
    }

    private fun actionIntent(
        context: Context,
        requestId: String,
        decision: String,
        code: Int,
    ): PendingIntent {
        val intent = Intent(context, ConnectorApprovalReceiver::class.java)
            .setAction(ACTION_RESOLVE)
            .putExtra(EXTRA_ID, requestId)
            .putExtra(EXTRA_DECISION, decision)
        return PendingIntent.getBroadcast(
            context,
            requestId.hashCode() * 31 + code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelNotification(context: Context, notificationId: Int) {
        try {
            context.getSystemService(NotificationManager::class.java)
                .cancel(notificationId)
        } catch (_: Exception) {
            // ignore
        }
    }
}
