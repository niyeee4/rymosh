package com.rifevk.nie.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-app log. Native pipeline lines are forwarded through the Rust bridge as
 * "LOG" progress events, Kotlin adds its own events. The file is capped.
 *
 * Lifecycle policy:
 *  - cleared only when the user actively exits the app (MainActivity finishing),
 *  - kept across crashes and process kills so it can be exported on next launch,
 *  - never touched while the app is merely in the background.
 */
object AppLog {
    private const val MAX_LINES = 4000
    private val lock = Any()
    private var file: File? = null

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            val f = File(context.filesDir, "logs/app.log")
            f.parentFile?.mkdirs()
            file = f
            _lines.value = runCatching { f.readLines().takeLast(MAX_LINES) }.getOrDefault(emptyList())
        }
    }

    fun log(tag: String, message: String) = append("${time()} [$tag] $message")

    fun app(message: String) = log("app", message)

    fun native(message: String) = log("native", message)

    private fun append(line: String) {
        synchronized(lock) {
            val f = file ?: return
            val next = _lines.value + line
            val trimmed = if (next.size > MAX_LINES) next.takeLast(MAX_LINES) else next
            runCatching {
                if (next.size > MAX_LINES) {
                    f.writeText(trimmed.joinToString("\n") + "\n")
                } else {
                    f.appendText(line + "\n")
                }
            }
            _lines.value = trimmed
        }
    }

    fun clear() {
        synchronized(lock) {
            runCatching { file?.delete() }
            _lines.value = emptyList()
        }
    }

    fun exportFile(): File? = file

    private fun time(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
}
