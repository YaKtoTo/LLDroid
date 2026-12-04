package com.lldroid.agent.connector

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Кнопки «Разрешить»/«Запретить» в уведомлении подтверждения. */
class ConnectorApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ConnectorApprovals.ACTION_RESOLVE) return
        val id = intent.getStringExtra(ConnectorApprovals.EXTRA_ID) ?: return
        val decision = intent.getStringExtra(ConnectorApprovals.EXTRA_DECISION) ?: return
        ConnectorApprovals.resolve(id, decision)
    }
}
