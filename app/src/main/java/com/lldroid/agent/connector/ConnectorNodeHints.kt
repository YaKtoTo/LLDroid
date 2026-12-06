package com.lldroid.agent.connector

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Accessibility-дерево не отдаёт autofill hints, поэтому OTP/2FA определяются
 * по view id, hint text, content description, input type и maxTextLength.
 * Поле `autofillHints` остаётся для хостов/тестов, которые знают hints заранее.
 */
internal fun AccessibilityNodeInfo.toConnectorFieldHints(): ConnectorFieldHints =
    ConnectorFieldHints(
        isPassword = isPassword,
        isEditable = isEditable,
        inputType = inputType,
        maxTextLength = maxTextLength,
        viewId = viewIdResourceName.orEmpty(),
        hintText = hintText?.toString().orEmpty(),
        contentDescription = contentDescription?.toString().orEmpty(),
    )
