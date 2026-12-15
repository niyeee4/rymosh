package com.rifevk.nie.shared.model

import kotlinx.serialization.Serializable

@Serializable
data class VideoInfo(
    val path: String = "",
    val displayName: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fpsNum: Int = 0,
    val fpsDen: Int = 1,
    val durationMs: Long = 0,
    val frameCount: Long = 0,
    val videoCodec: String = "",
    val pixelFormat: String = "",
    val profile: String = "",
    val audioCodec: String = "",
    val sizeBytes: Long = 0,
) {
    val fps: Double get() = if (fpsDen > 0) fpsNum.toDouble() / fpsDen else 0.0
    val hasAudio: Boolean get() = audioCodec.isNotBlank()
    val resolution: String get() = if (width > 0) "${width}×$height" else "unknown"
}

@Serializable
data class JobConfig(
    val inputPath: String,
    val outputName: String,
    val extension: String = "mp4",
    val factor: Int = 2,
    val modelId: String = RifeModel.RIFE_46.id,
    val crf: Int = 18,
    val tta: Boolean = false,
    val uhd: Boolean = false,
    val threads: Int = 2,
    val gpuId: Int = 0,
    val tempDir: String,
    val keepAudio: Boolean = true,
    val modelDir: String = "",
    val outputPath: String = "",
    val fp16Arithmetic: Boolean = false,
    val streaming: Boolean = true,
    val speedMode: Boolean = false,
)

/** One progress event emitted by the native pipeline. */
@Serializable
data class JobProgress(
    val stage: String = "IDLE",
    val percent: Int = 0,
    val message: String = "",
    val current: Long = 0,
    val total: Long = 0,
)

enum class JobStage(val key: String, val label: String) {
    PROBING("PROBING", "Analysing video"),
    EXTRACTING("EXTRACTING", "Extracting frames"),
    INTERPOLATING("INTERPOLATING", "Interpolating"),
    ENCODING("ENCODING", "Encoding video"),
    MUXING("MUXING", "Muxing audio"),
    DONE("DONE", "Completed"),
    FAILED("FAILED", "Failed"),
    CANCELLED("CANCELLED", "Cancelled");

    companion object {
        fun fromKey(key: String): JobStage = entries.firstOrNull { it.key == key } ?: PROBING
    }
}

@Serializable
data class JobRecord(
    val id: String,
    val inputName: String,
    val outputPath: String,
    val modelId: String,
    val factor: Int,
    val createdAt: Long,
    val durationMs: Long,
    val status: String = "DONE",
    val message: String = "",
)

@Serializable
data class AppSettings(
    val themeMode: String = "system", // system | light | dark
    val dynamicColor: Boolean = true,
    val seedColor: Long = 0xFF6750A4,
    val defaultModelId: String = RifeModel.RIFE_46.id,
    val defaultFactor: Int = 4,
    val defaultCrf: Int = 5,
    val tta: Boolean = false,
    val uhd: Boolean = false,
    val threads: Int = 2,
    val gpuId: Int = 0,
    val fp16Arithmetic: Boolean = true,
    val streaming: Boolean = true,
    val speedMode: Boolean = true,
    // Width of the layer header panel in the timeline, in dp.
    val timelineHeaderWidth: Float = 116f,
    // Repeat preview inside the work area.
    val timelineLoopPlayback: Boolean = false,
    // Preview quality (fraction of the view: Full/Half/Third/Quarter).
    val timelinePreviewFraction: Float = 0.5f,
    // Update prompt bookkeeping: skipped until this time, or never again.
    val updateSkipUntilMs: Long = 0L,
    val updateNever: Boolean = false,
)
