package com.lldroid.agent

import android.app.Application
import com.lldroid.agent.connector.ConnectorSettings
import com.lldroid.agent.debian.DebianManager

class LldroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsManager.init(this)
        ShizukuBridge.init(this)
        ConnectorSettings.init(this)
        DebianManager.init(this)
        TerminalStore.init(this)
        ShellJobs.init(this)
        RunCheckpointStore.init(this)
        SkillsRuntime.init(this)
        McpRuntime.init()
        AppText.select(SettingsManager.language)
    }
}
