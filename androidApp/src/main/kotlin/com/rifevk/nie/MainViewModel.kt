package com.rifevk.nie

import android.app.Application
import android.media.MediaScannerConnection
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rifevk.nie.core.AppLog
import com.rifevk.nie.core.ModelEntry
import com.rifevk.nie.core.NativeBridge
import com.rifevk.nie.core.PickedVideo
import com.rifevk.nie.core.UpdateChecker
import com.rifevk.nie.core.UpdateInfo
import com.rifevk.nie.core.copyVideoToCache
import com.rifevk.nie.core.outputDirectory
import com.rifevk.nie.core.sanitizeFileName
import com.rifevk.nie.shared.model.AppSettings
import com.rifevk.nie.shared.model.JobConfig
import com.rifevk.nie.shared.model.JobProgress
import com.rifevk.nie.shared.model.JobRecord
import com.rifevk.nie.shared.model.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

data class PickedInput(
    val video: PickedVideo,
    val info: VideoInfo,
)

data class JobOptions(
    val outputName: String,
    val factor: Int = 4,
    val model: ModelEntry = ModelEntry.BuiltIn46,
    val crf: Int = 5,
    val tta: Boolean = false,
    val uhd: Boolean = false,
    val threads: Int = 2,
    val gpuId: Int = 0,
    val fp16Arithmetic: Boolean = false,
    val streaming: Boolean = true,
    val speedMode: Boolean = false,
)

data class UiState(
    val picked: PickedInput? = null,
    val probing: Boolean = false,
    val running: Boolean = false,
    val copyingModel: Boolean = false,
    val progress: JobProgress = JobProgress(),
    val lastOutput: String? = null,
    val lastDurationMs: Long = 0,
    val error: String? = null,
    val gpuDevices: List<String> = emptyList(),
    val nativeError: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as RifeVkApplication
    private val json = RifeVkApplication.json

    val settings: StateFlow<AppSettings> = app.settings.settings
    val history: StateFlow<List<JobRecord>> = app.history.records

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _models = MutableStateFlow(listOf(ModelEntry.BuiltIn46))
    val models: StateFlow<List<ModelEntry>> = _models.asStateFlow()

    private val _update = MutableStateFlow<UpdateInfo?>(null)
    val update: StateFlow<UpdateInfo?> = _update.asStateFlow()
    private val _updateProgress = MutableStateFlow<Float?>(null)
    val updateProgress: StateFlow<Float?> = _updateProgress.asStateFlow()

    /** One-shot navigation event: a video was probed and is ready to configure. */
    private val _openConfigure = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val openConfigure: SharedFlow<Unit> = _openConfigure.asSharedFlow()

    @Volatile
    private var jobHandle = 0L

    @Volatile
    private var cancelRequested = false

    init {
        viewModelScope.launch(Dispatchers.IO) { refreshModels() }
        val loadError = NativeBridge.ensureLoaded()
        if (loadError != null) {
            AppLog.app("Native core failed to load: $loadError")
            _state.update { it.copy(nativeError = loadError) }
        } else {
            AppLog.app("Native core loaded")
            viewModelScope.launch(Dispatchers.IO) {
                val gpus = parseGpuDevices(NativeBridge.gpuInfo())
                _state.update { it.copy(gpuDevices = gpus) }
            }
        }
    }

    private fun refreshModels() {
        _models.value = listOf(ModelEntry.BuiltIn46) + app.models.listCustomModels()
    }

    fun importModel(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.models.importZip(uri) }
                .onSuccess { entry ->
                    AppLog.app("Imported model ${entry.label} (${entry.versionTag})")
                    refreshModels()
                }
                .onFailure { t ->
                    AppLog.app("Model import failed: ${t.message}")
                    _state.update { it.copy(error = t.message ?: "Cannot import model") }
                }
        }
    }

    fun deleteModel(entry: ModelEntry) {
        if (!entry.custom) return
        app.models.deleteCustom(entry)
        AppLog.app("Deleted model ${entry.label}")
        refreshModels()
    }

    private fun parseGpuDevices(raw: String): List<String> = runCatching {
        val obj = json.parseToJsonElement(raw).jsonObject
        obj["devices"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
    }.getOrDefault(emptyList())

    fun pickVideo(uri: Uri) {
        if (_state.value.probing) return
        viewModelScope.launch {
            _state.update { it.copy(probing = true, error = null) }
            try {
                val picked = withContext(Dispatchers.IO) {
                    val video = getApplication<Application>().copyVideoToCache(uri)
                    val raw = NativeBridge.probeVideo(video.path)
                    val obj = json.parseToJsonElement(raw).jsonObject
                    val error = obj["error"]?.jsonPrimitive?.contentOrNull
                    if (error != null) throw IllegalStateException(error)
                    val info = json.decodeFromJsonElement(VideoInfo.serializer(), obj)
                    PickedInput(video, info)
                }
                _state.update { it.copy(picked = picked, probing = false) }
                AppLog.app(
                    "Picked ${picked.video.displayName}: ${picked.info.width}x${picked.info.height}, " +
                        "${picked.info.videoCodec}/${picked.info.pixelFormat}, " +
                        "audio=${picked.info.audioCodec.ifBlank { "none" }}"
                )
                _openConfigure.tryEmit(Unit)
            } catch (t: Throwable) {
                AppLog.app("Could not read video: ${t.message}")
                _state.update {
                    it.copy(probing = false, error = t.message ?: "Could not read the video")
                }
            }
        }
    }

    fun clearPicked() {
        _state.update { it.copy(picked = null) }
    }

    fun startJob(options: JobOptions) {
        val picked = _state.value.picked ?: return
        if (_state.value.running) return
        if (NativeBridge.ensureLoaded() != null) {
            _state.update { it.copy(error = "Native core is not available on this device") }
            return
        }

        cancelRequested = false
        jobHandle = 0L
        val startedAt = System.currentTimeMillis()
        AppLog.app(
            "Starting job: model=${options.model.id}, factor=${options.factor}x, " +
                "crf=${options.crf}, tta=${options.tta}, uhd=${options.uhd}, " +
                "threads=${options.threads}, gpu=${options.gpuId}, " +
                "fp16=${options.fp16Arithmetic}, streaming=${options.streaming}"
        )
        _state.update {
            it.copy(
                running = true,
                copyingModel = true,
                lastOutput = null,
                lastDurationMs = 0,
                error = null,
                progress = JobProgress(stage = "PROBING", message = "Preparing model"),
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                AppLog.app("Preparing model ${options.model.label}")
                val modelDir = app.models.ensureEntry(options.model)
                AppLog.app("Model ready: ${modelDir.absolutePath}")
                _state.update { it.copy(copyingModel = false) }

                val context = getApplication<Application>()
                val outputDir = outputDirectory(context).apply { mkdirs() }
                val baseName = sanitizeFileName(options.outputName)
                val outputFile = File(outputDir, "${baseName}_x${options.factor}.${picked.video.extension}")

                val tempDir = File(context.filesDir, "rife-job").apply {
                    deleteRecursively()
                    mkdirs()
                }

                val config = JobConfig(
                    inputPath = picked.video.path,
                    outputName = baseName,
                    extension = picked.video.extension,
                    factor = options.factor,
                    modelId = options.model.nativeName,
                    crf = options.crf,
                    tta = options.tta,
                    uhd = options.uhd,
                    threads = options.threads,
                    gpuId = options.gpuId,
                    tempDir = tempDir.absolutePath,
                    keepAudio = true,
                    modelDir = modelDir.absolutePath,
                    outputPath = outputFile.absolutePath,
                    fp16Arithmetic = options.fp16Arithmetic,
                    streaming = options.streaming,
                    speedMode = options.speedMode,
                )

                AppLog.app("Output: ${outputFile.absolutePath}")
                val callback = jobCallback(options, picked, startedAt)
                val handle = NativeBridge.runJob(
                    json.encodeToString(JobConfig.serializer(), config),
                    callback,
                )
                jobHandle = handle
                if (handle == 0L) {
                    _state.update {
                        it.copy(running = false, error = "Native core rejected the job")
                    }
                } else if (cancelRequested) {
                    NativeBridge.cancelJob(handle)
                }
            } catch (t: Throwable) {
                AppLog.app("Could not start job: ${t.message}")
                _state.update {
                    it.copy(
                        running = false,
                        copyingModel = false,
                        error = t.message ?: "Could not start the job",
                    )
                }
            }
        }
    }

    private fun jobCallback(
        options: JobOptions,
        picked: PickedInput,
        startedAt: Long,
    ) = object : NativeBridge.JobCallback {
        private var lastStage = ""

        override fun onEvent(eventJson: String) {
            val progress = runCatching {
                json.decodeFromString(JobProgress.serializer(), eventJson)
            }.getOrNull() ?: return

            if (progress.stage == "LOG") {
                AppLog.native(progress.message)
                return
            }

            _state.update { it.copy(progress = progress) }
            if (progress.stage != lastStage) {
                lastStage = progress.stage
                AppLog.app("${progress.stage}: ${progress.message}")
            }

            when (progress.stage) {
                "DONE" -> {
                    val elapsed = System.currentTimeMillis() - startedAt
                    _state.update {
                        it.copy(
                            running = false,
                            lastOutput = progress.message,
                            lastDurationMs = elapsed,
                            progress = progress,
                        )
                    }
                    record(options, picked, progress.message, "DONE", startedAt)
                    // Make the result visible to gallery / video editors.
                    runCatching {
                        MediaScannerConnection.scanFile(
                            getApplication(),
                            arrayOf(progress.message),
                            arrayOf("video/*"),
                            null,
                        )
                    }
                    jobHandle = 0L
                }
                "FAILED" -> {
                    _state.update {
                        it.copy(running = false, error = progress.message, progress = progress)
                    }
                    record(options, picked, "", "FAILED", startedAt)
                    jobHandle = 0L
                }
                "CANCELLED" -> {
                    _state.update {
                        it.copy(running = false, progress = progress)
                    }
                    record(options, picked, "", "CANCELLED", startedAt)
                    jobHandle = 0L
                }
            }
        }
    }

    private fun record(
        options: JobOptions,
        picked: PickedInput,
        outputPath: String,
        status: String,
        startedAt: Long,
    ) {
        app.history.add(
            JobRecord(
                id = UUID.randomUUID().toString(),
                inputName = picked.video.displayName,
                outputPath = outputPath,
                modelId = options.model.label,
                factor = options.factor,
                createdAt = System.currentTimeMillis(),
                durationMs = System.currentTimeMillis() - startedAt,
                status = status,
                message = outputPath,
            )
        )
    }

    fun cancelJob() {
        AppLog.app("Cancel requested")
        cancelRequested = true
        val handle = jobHandle
        if (handle != 0L) NativeBridge.cancelJob(handle)
    }

    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        app.settings.update(transform)
    }

    /** Checks GitHub releases. Auto checks respect Skip/Never. */
    fun checkForUpdates(manual: Boolean = false) {
        val current = settings.value
        if (!manual && (current.updateNever ||
                System.currentTimeMillis() < current.updateSkipUntilMs)
        ) {
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            // null on no update or no network: nothing is shown.
            _update.value = UpdateChecker.check(BuildConfig.VERSION_NAME)
        }
    }

    /** Skips this update for 7 days. */
    fun skipUpdate() {
        updateSettings {
            it.copy(updateSkipUntilMs = System.currentTimeMillis() + 7L * 24 * 3600 * 1000)
        }
        _update.value = null
    }

    /** Never asks again. */
    fun dismissUpdate() {
        updateSettings { it.copy(updateNever = true) }
        _update.value = null
    }

    fun closeUpdate() {
        _update.value = null
    }

    /** Downloads the release APK and opens the system installer. */
    fun downloadAndInstallUpdate() {
        val info = _update.value ?: return
        val url = info.apkUrl ?: return
        if (_updateProgress.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            _updateProgress.value = 0f
            val file = File(getApplication<Application>().cacheDir, "update/rymosh.apk")
            val ok = runCatching {
                file.parentFile?.mkdirs()
                val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Rymosh")
                }
                try {
                    if (conn.responseCode != 200) return@runCatching false
                    val total = conn.contentLengthLong.coerceAtLeast(0L)
                    conn.inputStream.use { input ->
                        file.outputStream().use { output ->
                            val buf = ByteArray(1 shl 16)
                            var done = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                done += n
                                if (total > 0) _updateProgress.value = done.toFloat() / total
                            }
                        }
                    }
                    true
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
            _updateProgress.value = null
            if (!ok) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        getApplication(), "Download failed", android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                _update.value = null
                installApk(file)
            }
        }
    }

    private fun installApk(file: File) {
        val context = getApplication<Application>()
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file,
            )
            context.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK,
                    )
                },
            )
        }.onFailure {
            android.widget.Toast.makeText(
                context, "Cannot open installer", android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun clearHistory() = app.history.clear()

    fun removeHistory(id: String) = app.history.remove(id)

    fun clearTemp() {
        viewModelScope.launch(Dispatchers.IO) {
            File(getApplication<Application>().filesDir, "rife-job").deleteRecursively()
            File(getApplication<Application>().cacheDir, "rife-job").deleteRecursively()
            File(getApplication<Application>().filesDir, "input").deleteRecursively()
            File(getApplication<Application>().cacheDir, "input").deleteRecursively()
        }
    }

    fun clearModels() {
        viewModelScope.launch(Dispatchers.IO) {
            app.models.remove(com.rifevk.nie.shared.model.RifeModel.RIFE_46)
        }
    }
}
