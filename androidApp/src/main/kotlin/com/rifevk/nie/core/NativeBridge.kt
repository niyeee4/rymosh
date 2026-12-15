package com.rifevk.nie.core

import java.nio.ByteBuffer

/**
 * JNI surface of the Rust core (`librife_core.so`).
 *
 * The Rust layer owns the job registry/cancellation and forwards work to the
 * C++ RIFE + FFmpeg pipeline. FFmpeg and the C++ pipeline are preloaded in
 * dependency order because the APK ships them as separate shared libraries.
 */
object NativeBridge {

    interface JobCallback {
        fun onEvent(json: String)
    }

    private val libraries = listOf(
        "c++_shared",
        "avutil",
        "swresample",
        "avcodec",
        "swscale",
        "avformat",
        "avfilter",
        "avdevice",
        "rife_pipeline",
        "rife_core",
    )

    @Volatile
    private var loaded = false

    @Volatile
    private var loadError: String? = null

    @Synchronized
    fun ensureLoaded(): String? {
        if (loaded) return null
        loadError?.let { return it }
        return try {
            libraries.forEach { System.loadLibrary(it) }
            loaded = true
            null
        } catch (t: Throwable) {
            val message = t.message ?: t.toString()
            loadError = message
            message
        }
    }

    val isAvailable: Boolean get() = ensureLoaded() == null

    external fun runJob(configJson: String, callback: JobCallback): Long

    external fun cancelJob(handle: Long)

    external fun probeVideo(path: String): String

    // Preview decoder for the timeline (FFmpeg based, not RIFE). Open once per
    // media file, read frames while the playhead moves, close when done.
    external fun previewOpen(path: String): Long

    external fun previewRead(
        handle: Long,
        timeMs: Long,
        maxW: Int,
        maxH: Int,
        rgba: ByteBuffer,
        size: IntArray,
    ): Int

    external fun previewClose(handle: Long)

    // Attaches an android Surface so the hardware decoder can render frames
    // straight to it (null detaches).
    external fun previewSetSurface(handle: Long, surface: android.view.Surface?): Int

    // Builds a small silent proxy of a video for the timeline preview.
    // Returns an empty string on success, an error message otherwise.
    external fun makeProxy(input: String, output: String, maxHeight: Int): String

    external fun gpuInfo(): String

    external fun version(): String
}
