package com.rifevk.nie

import android.app.Application
import com.rifevk.nie.core.AppLog
import com.rifevk.nie.core.ModelManager
import com.rifevk.nie.shared.settings.HistoryRepository
import com.rifevk.nie.shared.settings.SettingsRepository
import kotlinx.serialization.json.Json

class RifeVkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        // Persist crashes in the log; it survives until the user exits the app.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                AppLog.app("CRASH in ${thread.name}: ${throwable.stackTraceToString()}")
            }
            previous?.uncaughtException(thread, throwable) ?: throwable.printStackTrace()
        }
        AppLog.app("Application started")
    }

    val settings by lazy { SettingsRepository(this) }
    val history by lazy { HistoryRepository(this) }
    val models by lazy { ModelManager(this) }

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = true
        }
    }
}
