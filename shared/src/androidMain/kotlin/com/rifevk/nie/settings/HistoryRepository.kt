package com.rifevk.nie.shared.settings

import android.content.Context
import com.rifevk.nie.shared.model.JobRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

/** Job history persisted as a small JSON file in the app's private storage. */
class HistoryRepository(context: Context) {
    private val file = File(context.filesDir, "history.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val _records = MutableStateFlow(read())
    val records: StateFlow<List<JobRecord>> = _records.asStateFlow()

    private fun read(): List<JobRecord> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer, file.readText())
        }.getOrDefault(emptyList())
    }

    private fun write(list: List<JobRecord>) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(ListSerializer, list))
        }
        _records.value = list
    }

    fun add(record: JobRecord) {
        write((listOf(record) + _records.value).take(100))
    }

    fun remove(id: String) {
        write(_records.value.filterNot { it.id == id })
    }

    fun clear() = write(emptyList())

    private companion object {
        val ListSerializer = kotlinx.serialization.builtins.ListSerializer(JobRecord.serializer())
    }
}
