package com.dom.wikiedge

import android.app.Application

/**
 * Application entry point initializing the process-wide [AppContainer].
 */
class WikiEdgeApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
