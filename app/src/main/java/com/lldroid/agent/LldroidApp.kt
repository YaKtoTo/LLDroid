package com.lldroid.agent

import android.app.Application

class LldroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsManager.init(this)
        ShizukuBridge.init(this)
    }
}
