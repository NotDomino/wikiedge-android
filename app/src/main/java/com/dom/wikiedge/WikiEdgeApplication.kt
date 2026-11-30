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

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (this::container.isInitialized && level >= TRIM_MEMORY_BACKGROUND) {
            container.zimRepository.trimCaches()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (this::container.isInitialized) {
            container.zimRepository.trimCaches()
        }
    }
}
