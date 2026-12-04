package com.lldroid.agent

import android.app.Application
import com.lldroid.agent.connector.ConnectorSettings

class LldroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsManager.init(this)
        ShizukuBridge.init(this)
        ConnectorSettings.init(this)
        AppText.select(SettingsManager.language)
    }
}
