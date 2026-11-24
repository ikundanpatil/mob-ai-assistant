package com.example

import android.app.Application

class MobApplication : Application() {

    val appContainer: MobAppContainer by lazy { MobAppContainer.from(this) }

    override fun onCreate() {
        super.onCreate()
        // Clean leftover temporary voice cloning samples from prior terminated sessions once per process.
        appContainer.cleanupOrphanedVoiceSamplesOnce()
    }
}
