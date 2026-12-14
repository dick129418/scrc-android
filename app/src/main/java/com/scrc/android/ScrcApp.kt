package com.scrc.android

import android.app.Application

class ScrcApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppTheme.apply(this)
    }
}
