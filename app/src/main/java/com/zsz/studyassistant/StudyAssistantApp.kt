package com.zsz.studyassistant

import android.app.Application
import com.zsz.studyassistant.data.CapturePrefs
import com.zsz.studyassistant.data.CrashLogger

class StudyAssistantApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        CapturePrefs.applyV079Defaults(getSharedPreferences("settings", MODE_PRIVATE), BuildConfig.VERSION_CODE)
    }
}
