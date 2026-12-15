package com.rifevk.nie.shared.settings

import android.content.Context
import com.rifevk.nie.shared.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Material-You friendly settings store backed by SharedPreferences.
 * Kept in the KMP android source set so the shared models stay commonMain-only.
 */
class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("rymosh_settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings {
        val defaults = AppSettings(
            threads = Runtime.getRuntime().availableProcessors(),
        )
        val raw = prefs.getString(KEY, null) ?: return defaults
        return runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(defaults)
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit().putString(KEY, json.encodeToString(AppSettings.serializer(), next)).apply()
    }

    private companion object {
        const val KEY = "settings_json"
    }
}
