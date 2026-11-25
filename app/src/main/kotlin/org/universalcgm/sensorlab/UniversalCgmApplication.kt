package org.universalcgm.sensorlab

import android.app.Application

class UniversalCgmApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
