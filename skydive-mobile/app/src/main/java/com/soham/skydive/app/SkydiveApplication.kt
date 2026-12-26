package com.soham.skydive.app

import android.app.Application

/**
 * Application entry point for SKYDIVE MOBILE.
 * Keeps [onCreate] fast and non-blocking: native `llama.cpp`, Room DB, and DataStore
 * are lazily initialized on first use off the cold-start critical path.
 */
class SkydiveApplication : Application() {

    lateinit var container: SkydiveAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = SkydiveAppContainer(this)
        container.bindWorkerDependencies()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }
}
