package com.updateanything.app

import android.app.Application
import com.google.android.material.color.DynamicColors

class UpdateAnythingApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}

