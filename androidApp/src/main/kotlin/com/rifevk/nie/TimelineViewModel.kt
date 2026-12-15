package com.rifevk.nie

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rifevk.nie.core.AppLog
import com.rifevk.nie.core.AudioSource
import com.rifevk.nie.core.DatamoshEngine
import com.rifevk.nie.core.NativeBridge
import com.rifevk.nie.core.queryDisplayName
import com.rifevk.nie.core.sanitizeFileName
import com.rifevk.nie.shared.util.Fmt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class TimelineLayerKind { VIDEO, AUDIO, ADJUSTMENT }

enum class DatamoshType { SWAP, MULTIPLY, REMOVE }

enum class DatamoshRole { DONOR, RECEIVER }

/** Render/preview limit drawn on the ruler, After Effects style. */
data class WorkArea(val startFrame: Int, val endFrame: Int) {
    val lengthFrames: Int get() = (endFrame - startFrame).coerceAtLeast(1)
}

/**
 * Datamosh settings carried by an adjustment layer. A swap is a pair of
 * layers: the donor provides the motion vectors, the receiver receives them.
 */
data class DatamoshConfig(
    val type: DatamoshType = DatamoshType.SWAP,
    val role: DatamoshRole,
    val pairId: String,
    val blend: Int = 50,
    val fadeIn: Int = 0,
    val fadeOut: Int = 0,
    // MV (multiply) module, ported from the Datamosh 2 glitch engine.
    val intensity: Int = 50,
    val acceleration: Int = 0,
    val threshold: Int = 0,
    val useMap: Boolean = false,
    // Hold/inject belong to the single-layer MV module. A swap never holds.
    val holdFrames: Boolean = false,
    val injectFrames: Boolean = false,
) {
    val label: String
        get() = "Datamosh ${type.name.lowercase().replaceFirstChar { it.uppercase() }}"
}

data class TimelineLayer(
    val id: String,
    val name: String,
    val path: String,
    val kind: TimelineLayerKind,
    val sourceFrames: Int,
    val startFrame: Int,
    val endFrame: Int,
    val offsetFrame: Int = 0,
    val hasAudio: Boolean = false,
    // Playback/export gain in percent (100 = unchanged).
    val volume: Int = 100,
    val proxyPath: String? = null,
    val datamosh: DatamoshConfig? = null,
) {
    val lengthFrames: Int get() = endFrame - startFrame
}

data class TimelineState(
    val layers: List<TimelineLayer> = emptyList(),
    val selectedId: String? = null,
    // Extra tracks selected with a range drag in the header. selectedId stays
    // the active track (used by the effects dialog and trim arming).
    val selectedIds: Set<String> = emptySet(),
    // Set only by an explicit tap on a layer: arms edge trimming. Import
    // selection does not arm it.
    val trimArmedId: String? = null,
    val playhead: Int = 0,
    val playing: Boolean = false,
    val fps: Double = 24.0,
    val compWidth: Int = 1920,
    val compHeight: Int = 1080,
    val customComp: Boolean = false,
    val importing: Boolean = false,
    val status: String? = null,
    val previewFraction: Float = 0.5f, // Full / Half / Third / Quarter of the preview box
    val exporting: Boolean = false,
    val exportProgress: Float = 0f,
    val renderingDatamosh: Boolean = false,
    // Optional render range set by dragging on the ruler.
    val workArea: WorkArea? = null,
    // Set when the timeline was opened from "Pick a video": the video import
    // tool is redundant in that flow and is hidden.
    val hideVideoTool: Boolean = false,
    // Repeat playback inside the work area / project.
    val loopPlayback: Boolean = false,
) {
    val projectEnd: Int get() = layers.maxOfOrNull { it.endFrame } ?: 0
    val durationMs: Long get() = (projectEnd * 1000.0 / fps).toLong()
    val workStart: Int get() = workArea?.startFrame ?: 0
    val workEnd: Int get() = (workArea?.endFrame ?: projectEnd).coerceAtLeast(1)
}

/**
 * State for the timeline editor. Independent from the RIFE pipeline: it only
 * imports media, edits layer clips, plays audio and decodes preview frames.
 */
class TimelineViewModel(application: Application) : AndroidViewModel(application) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(TimelineState())
    val state: StateFlow<TimelineState> = _state.asStateFlow()

    init {
        // Restore user preferences from the last session.
        runCatching {
            val saved = (getApplication<Application>() as RifeVkApplication)
                .settings.settings.value
            _state.update {
                it.copy(
                    loopPlayback = saved.timelineLoopPlayback,
                    previewFraction = saved.timelinePreviewFraction.coerceIn(0.1f, 1f),
                )
            }
        }
    }

    // ------------------------------------------------------------- undo/redo
    private val undoStack = ArrayDeque<TimelineState>()
    private val redoStack = ArrayDeque<TimelineState>()
    private var editStart: TimelineState? = null
    // Long running work, so a new comp can cancel it.
    private var datamoshJob: Job? = null
    private var exportJob: Job? = null

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    fun canRedo(): Boolean = redoStack.isNotEmpty()

    /** Records the current state as an undo point for a discrete action. */
    fun pushUndo() {
        undoStack.addLast(_state.value)
        if (undoStack.size > 50) undoStack.removeFirst()
        redoStack.clear()
    }

    /** Starts a continuous gesture: it becomes one undo entry. */
    fun beginEdit() {
        if (editStart == null) editStart = _state.value
    }

    fun endEdit() {
        val before = editStart ?: return
        editStart = null
        if (before.layers != _state.value.layers || before.workArea != _state.value.workArea) {
            undoStack.addLast(before)
            if (undoStack.size > 50) undoStack.removeFirst()
            redoStack.clear()
        }
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(_state.value)
        restoreSnapshot(prev)
        AppLog.app("Timeline: undo (${undoStack.size} left, ${redoStack.size} redo)")
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(_state.value)
        restoreSnapshot(next)
        AppLog.app("Timeline: redo (${undoStack.size} undo, ${redoStack.size} redo)")
    }

    private fun restoreSnapshot(snapshot: TimelineState) {
        pause()
        _state.value = snapshot.copy(
            playing = false,
            exporting = false,
            renderingDatamosh = false,
            importing = false,
            status = null,
        )
        audioEdited()
    }

    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview: StateFlow<Bitmap?> = _preview.asStateFlow()

    // true while the hardware decoder renders straight to the attached Surface
    private val _hwActive = MutableStateFlow(false)
    val hwActive: StateFlow<Boolean> = _hwActive.asStateFlow()

    @Volatile
    private var previewSurface: Surface? = null

    private data class PreviewRequest(
        val path: String?,
        val timeMs: Long,
        val maxW: Int,
        val maxH: Int,
        val playing: Boolean,
    )

    private val previewRequests = Channel<PreviewRequest>(Channel.CONFLATED)
    private val previewSessions = object : LinkedHashMap<String, Long>(4, 0.75f, true) {}
    private var previewPath: String? = null
    private val previewPrefetch = Channel<String>(Channel.CONFLATED)
    private var previewBuffer: ByteBuffer? = null
    private var previewBufferSize = 0
    private val previewBitmaps = arrayOfNulls<Bitmap>(2)
    private var previewSlot = 0

    private var playJob: Job? = null
    private var audioPlayer: MediaPlayer? = null
    private var audioPath: String? = null
    private var audioPreparingPath: String? = null

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()
    private val audioManager: AudioManager by lazy {
        getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    private var audioFocusRequest: AudioFocusRequest? = null
    private var audioFocusGranted = false

    init {
        viewModelScope.launch(Dispatchers.IO) {
            var pending: PreviewRequest? = null
            while (true) {
                var request = pending
                pending = null
                if (request == null) {
                    // While waiting for the next frame, also service decoder
                    // prefetch for the clip that is about to start.
                    request = select {
                        previewRequests.onReceive { it }
                        previewPrefetch.onReceive { path ->
                            openPreviewSession(path)
                            null
                        }
                    }
                }
                var req = request ?: continue
                if (req.playing) {
                    // Playback is real time: never wait, and collapse
                    // anything queued so the decoder always works on the
                    // newest frame.
                    while (true) {
                        val next = previewRequests.tryReceive().getOrNull() ?: break
                        req = next
                    }
                } else {
                    // Paused scrubbing gets a small debounce: only the
                    // newest playhead position is worth decoding.
                    delay(35)
                    while (true) {
                        val next = previewRequests.tryReceive().getOrNull() ?: break
                        req = next
                    }
                }
                try {
                    if (req.path == null) {
                        // No video layer under the playhead (for example the
                        // only video was deleted but an audio layer remains):
                        // drop the last frame instead of freezing it forever.
                        closePreviewSession()
                        retriever?.release()
                        retriever = null
                        retrieverPath = null
                        _preview.value = null
                        continue
                    }
                    val bitmap = if (req.playing || previewSurface != null) {
                        // Sequential decoder first during playback. It reuses
                        // one decode session and hands each frame over exactly
                        // once, unlike MediaMetadataRetriever which seeks per
                        // frame.
                        decodeWithFfmpeg(req)
                    } else {
                        decodeWithRetriever(req) ?: decodeWithFfmpeg(req)
                    }
                    if (bitmap != null) {
                        // The finger may have moved while this frame was
                        // decoding: drop it and render only the newest
                        // request instead of flashing stale frames.
                        val newest = previewRequests.tryReceive().getOrNull()
                        if (newest != null) {
                            pending = newest
                        } else {
                            _preview.value = bitmap
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    // A decoder error must not kill the whole preview thread.
                    // Drop the session and let the next request reopen it.
                    AppLog.native(
                        "Preview: decode error ${error.javaClass.simpleName}: ${error.message}"
                    )
                    closePreviewSession()
                    releasePreviewMemory()
                    delay(80)
                }
            }
        }
    }

    // Platform decoder (MediaCodec under the hood) for the common formats.
    // Disabled: its scaler adds a regular dithering pattern to the picture and
    // the device logs show software FFmpeg is faster for our sources anyway.
    private var retriever: MediaMetadataRetriever? = null
    private var retrieverPath: String? = null
    private var retrieverSamples = 0
    private var retrieverTotalNs = 0L
    private var retrieverDisabled = true

    private fun decodeWithRetriever(request: PreviewRequest): Bitmap? {
        val path = request.path ?: return null
        if (retrieverDisabled) return null
        if (retrieverPath != path) {
            retriever?.release()
            retriever = null
            retriever = MediaMetadataRetriever()
            val opened = runCatching { retriever?.setDataSource(path) }.isSuccess
            if (!opened) {
                retriever?.release()
                retriever = null
                retrieverDisabled = true
                return null
            }
            retrieverPath = path
            retrieverSamples = 0
            retrieverTotalNs = 0L
        }
        val source = retriever ?: return null
        val started = System.nanoTime()
        val bitmap = runCatching {
            if (Build.VERSION.SDK_INT >= 27)
                source.getScaledFrameAtTime(
                    request.timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST,
                    request.maxW, request.maxH,
                )
            else
                source.getFrameAtTime(request.timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull()
        val elapsed = System.nanoTime() - started
        if (bitmap == null) {
            retrieverDisabled = true
            retriever?.release()
            retriever = null
            return null
        }
        retrieverSamples++
        retrieverTotalNs += elapsed
        if (retrieverSamples >= 6 && retrieverTotalNs / retrieverSamples > 50_000_000L) {
            // Software decode wins for this file.
            AppLog.native(
                "Preview: platform decoder avg ${retrieverTotalNs / retrieverSamples / 1_000_000}ms, " +
                    "switching to software FFmpeg"
            )
            retrieverDisabled = true
            retriever?.release()
            retriever = null
        }
        return bitmap
    }

    private fun decodeWithFfmpeg(request: PreviewRequest): Bitmap? {
        val path = request.path ?: return null
        val handle = openPreviewSession(path)
        if (handle == 0L) return null
        previewPath = path
        return decodePreview(request, handle)
    }

    /**
     * Keeps up to three decoders open (LRU). Crossing a cut between two clips,
     * or scrubbing back over it, then reuses the decoder instead of paying the
     * ~100-300 ms open cost every time.
     */
    private fun openPreviewSession(path: String): Long = synchronized(previewSessions) {
        previewSessions[path]?.let { return it }
        val handle = NativeBridge.previewOpen(path)
        if (handle == 0L) return 0L
        previewSessions[path] = handle
        AppLog.native("Preview: decoder opened for $path (handle=$handle)")
        previewSurface?.let { surface ->
            val ret = NativeBridge.previewSetSurface(handle, surface)
            AppLog.native("Preview: hardware surface attached (ret=$ret)")
        }
        while (previewSessions.size > 3) {
            val oldest = previewSessions.entries.iterator()
            val entry = oldest.next()
            oldest.remove()
            runCatching { NativeBridge.previewClose(entry.value) }
        }
        handle
    }

    private fun closePreviewSession() {
        synchronized(previewSessions) {
            previewSessions.values.forEach { runCatching { NativeBridge.previewClose(it) } }
            previewSessions.clear()
        }
        previewPath = null
        _hwActive.value = false
    }

    /** Drop the large preview allocations (called on errors / low memory). */
    private fun releasePreviewMemory() {
        previewBitmaps[0] = null
        previewBitmaps[1] = null
        previewBuffer = null
        previewBufferSize = 0
        retriever?.release()
        retriever = null
        retrieverPath = null
    }

    /** Called by the preview SurfaceView when its Surface appears/disappears. */
    fun setPreviewSurface(surface: Surface?) {
        previewSurface = surface
        synchronized(previewSessions) {
            previewSessions.values.forEach { handle ->
                val ret = NativeBridge.previewSetSurface(handle, surface)
                AppLog.native(
                    "Preview: surface ${if (surface == null) "detached" else "attached"} (ret=$ret)"
                )
            }
        }
        if (surface == null) _hwActive.value = false
    }

    private fun decodePreview(request: PreviewRequest, handle: Long): Bitmap? {
        if (NativeBridge.ensureLoaded() != null) return null
        val capacity = request.maxW * request.maxH * 4
        if (previewBuffer == null || previewBufferSize < capacity) {
            previewBuffer = ByteBuffer.allocateDirect(capacity)
            previewBufferSize = capacity
        }
        val buffer = previewBuffer!!
        buffer.clear()
        val size = IntArray(2)
        val written = NativeBridge.previewRead(
            handle, request.timeMs, request.maxW, request.maxH, buffer, size,
        )
        if (written == 0) {
            // frame rendered straight to the hardware Surface
            _hwActive.value = true
            return null
        }
        _hwActive.value = false
        if (written < 0 || size[0] <= 0 || size[1] <= 0) return null
        buffer.rewind()

        // double buffering: the UI keeps drawing the previous bitmap while the
        // other slot is filled, and a new instance makes the StateFlow emit.
        previewSlot = 1 - previewSlot
        var bitmap = previewBitmaps[previewSlot]
        if (bitmap == null || bitmap.width != size[0] || bitmap.height != size[1]) {
            bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
            previewBitmaps[previewSlot] = bitmap
        }
        bitmap.copyPixelsFromBuffer(buffer)
        return bitmap
    }

    private var previewTargetW = 0
    private var previewTargetH = 0

    /** View size in pixels, kept current even while playback skips refreshes. */
    fun setPreviewTarget(maxWidth: Int, maxHeight: Int) {
        previewTargetW = maxWidth
        previewTargetH = maxHeight
    }

    fun refreshPreview(maxWidth: Int, maxHeight: Int) {
        previewTargetW = maxWidth
        previewTargetH = maxHeight
        requestPreview(_state.value.playing)
    }

    private fun videoLayerAt(playhead: Int): TimelineLayer? =
        _state.value.layers.firstOrNull {
            it.kind == TimelineLayerKind.VIDEO && playhead >= it.startFrame && playhead < it.endFrame
        }

    /** First video layer that starts after [frame], used to prefetch. */
    private fun nextVideoLayerAfter(frame: Int): TimelineLayer? =
        _state.value.layers
            .filter { it.kind == TimelineLayerKind.VIDEO && it.startFrame > frame }
            .minByOrNull { it.startFrame }

    private fun requestPreview(playing: Boolean) {
        val s = _state.value
        val layer = videoLayerAt(s.playhead)
        if (layer == null || previewTargetW <= 0 || previewTargetH <= 0) {
            previewRequests.trySend(
                PreviewRequest(null, 0, previewTargetW, previewTargetH, playing)
            )
            return
        }
        val local = s.playhead - layer.startFrame + layer.offsetFrame
        val timeMs = (local * 1000.0 / s.fps).toLong()
        // Full quality must come from the source, not the 540p proxy.
        val fullQuality = s.previewFraction >= 0.999f
        val path = if (fullQuality) layer.path else (layer.proxyPath ?: layer.path)
        previewRequests.trySend(
            PreviewRequest(
                path,
                timeMs,
                previewTargetW,
                previewTargetH,
                playing,
            )
        )
    }

    fun setPreviewFraction(fraction: Float) {
        val safe = fraction.coerceIn(0.1f, 1f)
        AppLog.app("Preview quality: ${(safe * 100).roundToInt()}% of the view")
        _state.update { it.copy(previewFraction = safe) }
        // Survives leaving the app.
        runCatching {
            (getApplication<Application>() as RifeVkApplication).settings.update {
                it.copy(timelinePreviewFraction = safe)
            }
        }
    }

    // ---------------------------------------------------------------- export

    private class ExportSession(
        val handle: Long,
        val buffer: ByteBuffer,
        var bitmap: Bitmap? = null,
        var lastUse: Int = 0,
    )

    fun exportTimeline(crf: Int, preset: String) {
        val snapshot = _state.value
        if (snapshot.exporting || snapshot.layers.isEmpty()) return
        pause()
        _state.update {
            it.copy(exporting = true, exportProgress = 0f, status = null)
        }
        exportJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching { exportInternal(crf.coerceIn(0, 51), preset) }
                .onSuccess { path ->
                    AppLog.app("Timeline export finished: $path")
                    // Make the result visible to the gallery / video editors,
                    // exactly like the RIFE output path does.
                    runCatching {
                        MediaScannerConnection.scanFile(
                            getApplication(),
                            arrayOf(path),
                            arrayOf("video/mp4"),
                            null,
                        )
                    }
                    _state.update {
                        it.copy(exporting = false, exportProgress = 1f, status = "Exported: $path")
                    }
                }
                .onFailure { t ->
                    if (t is CancellationException) return@onFailure
                    AppLog.app("Timeline export failed: ${t.message}")
                    _state.update {
                        it.copy(exporting = false, status = "Export failed: ${t.message}")
                    }
                }
        }
    }

    private fun exportInternal(crf: Int, preset: String): String {
        val s = _state.value
        val compW = s.compWidth.coerceAtLeast(16)
        val compH = s.compHeight.coerceAtLeast(16)
        val fps = s.fps.coerceIn(1.0, 240.0)
        val totalFrames = max(1, s.projectEnd)
        val engine = DatamoshEngine(getApplication())
        if (!engine.isAvailable) throw IllegalStateException("Datamosh tools are missing from the APK")
        if (NativeBridge.ensureLoaded() != null) throw IllegalStateException("Native decoder is unavailable")

        val work = File(getApplication<Application>().cacheDir, "export").apply { mkdirs() }
        work.listFiles()?.forEach { it.deleteRecursively() }
        val baseVideo = File(work, "base_video.mp4")

        renderFrames(engine, s, compW, compH, fps, 0, totalFrames, crf, preset, baseVideo)

        val allPairs = collectSwapPairs(s)
        val pairs = allPairs.filterNot { pair ->
            // A rendered Datamosh Preview layer already contains this swap
            // (and its hold/inject surgery). Applying the adjustment pair
            // again during export would double the effect and extend/mismatch
            // the last frames, which looks like a freeze at the end.
            coveredByPreview(
                s,
                pair.receiverStartFrame,
                pair.receiverStartFrame + pair.receiverLength,
            )
        }
        val ops = relativeOps(
            surgeryOps(s, fps, skipPreviewCovered = true),
            0.0,
            totalFrames / fps,
        )
        // Remove frames are cut from the decoded render; hold/inject is
        // applied later on the primed stream (see applyDatamosh), exactly
        // like the original pipeline. Keep both in `ops` for timing.
        val removeOps = ops.filterIsInstance<RemoveOp>()
        val holdOps = ops.filterIsInstance<HoldOp>()
        val surgeryDuration = (totalFrames / fps + ops.sumOf { it.delta }).coerceAtLeast(0.1)
        // Swap modules are timed on the surgery output, not the original render.
        val mappedPairs = pairs.map { pair ->
            pair.copy(
                receiverStartFrame = (mapTime(ops, pair.receiverStartFrame / fps) * fps).roundToInt(),
                donorStartFrame = (mapTime(ops, pair.donorStartFrame / fps) * fps).roundToInt(),
            )
        }
        val mappedMultiply = collectMultiplyModules(s, skipPreviewCovered = true).map { module ->
            module.copy(startFrame = (mapTime(ops, module.startFrame / fps) * fps).roundToInt())
        }

        var videoSource = baseVideo
        if (removeOps.isNotEmpty()) {
            _state.update { it.copy(exportProgress = 0.58f, status = null) }
            val surgeryVideo = File(work, "surgery_video.mp4")
            val graph = buildSurgeryGraph(removeOps, fps, totalFrames / fps, video = true)
            if (engine.filterVideo(baseVideo, surgeryVideo, graph, "vout", fps, crf, preset)) {
                videoSource = surgeryVideo
            }
        }
        // Hold positions are in the remove-surgery timeline (input frames);
        // the mosh module times above additionally include injected copies.
        val holdCuts = holdOps.map { hold ->
            DatamoshEngine.HoldCut(
                atFrame = (mapTime(removeOps, hold.at) * fps).roundToInt(),
                copies = hold.copies,
                inject = hold.inject,
                rangeFrames = (hold.rangeLength * fps).roundToInt().coerceAtLeast(1),
            )
        }
        val holdTotalFrames = (totalFrames + removeOps.sumOf { (it.delta * fps).roundToInt() })
            .coerceAtLeast(1)

        val moshed = if (mappedPairs.isNotEmpty() || mappedMultiply.isNotEmpty()) {
            _state.update { it.copy(exportProgress = 0.62f, status = null) }
            applyDatamosh(
                engine, videoSource, mappedPairs, compW, compH, fps, surgeryDuration, work, 0,
                holdCuts, holdTotalFrames, mappedMultiply,
                primedCache = primedCacheFile(
                    s, "e", 0, totalFrames, removeOps,
                    includePreviewLayers = true,
                    encoder = "${crf}_$preset",
                ),
            )
        } else {
            null
        }

        val audioSources = s.layers.mapNotNull { layer ->
            if (!layer.hasAudio || layer.name.startsWith("Datamosh Preview")) return@mapNotNull null
            AudioSource(
                path = layer.path,
                startMs = (layer.startFrame * 1000.0 / fps).toLong(),
                offsetMs = (layer.offsetFrame * 1000.0 / fps).toLong(),
                lengthMs = (layer.lengthFrames * 1000.0 / fps).toLong(),
                volume = layer.volume,
            )
        }
        // Audio surgery is independent of the video preview layering: the
        // original audio still lives on the source layers, so it must get the
        // same hold/inject/remove pass (and the same swap glitch) even when
        // the video frames were already baked into a Datamosh Preview clip.
        val audioBaseFrames = max(
            1,
            s.layers
                .filterNot { it.name.startsWith("Datamosh Preview") }
                .maxOfOrNull { it.endFrame } ?: totalFrames,
        )
        val audioBaseSec = audioBaseFrames / fps
        val audioOps = relativeOps(surgeryOps(s, fps), 0.0, audioBaseSec)
        var finalAudio: File? = null
        if (audioSources.isNotEmpty()) {
            _state.update { it.copy(exportProgress = 0.68f, status = null) }
            val baseAudio = File(work, "base_audio.m4a")
            if (engine.buildAudio(audioSources, audioBaseSec, baseAudio)) {
                var audioSource = baseAudio
                if (audioOps.isNotEmpty()) {
                    val surgeryAudio = File(work, "surgery_audio.m4a")
                    val graph = buildSurgeryGraph(audioOps, fps, audioBaseSec, video = false)
                    if (engine.filterAudio(baseAudio, surgeryAudio, graph, "aout") &&
                        surgeryAudio.length() > 2048
                    ) {
                        audioSource = surgeryAudio
                    }
                }
                // Swap leaves the audio untouched; only the Multiply module's
                // hold/inject surgery (inside audioOps above) glitches it.
                finalAudio = audioSource
            }
        }

        _state.update { it.copy(exportProgress = 0.8f, status = null) }
        AppLog.app(
            "Timeline export graph: videoPairs=${pairs.size}/${allPairs.size} " +
                "videoOps=${ops.size} audioOps=${audioOps.size} " +
                "audioBase=${num6(audioBaseSec)}s duration=${num6(surgeryDuration)}s"
        )
        val output = exportOutputFile()
        val workArea = s.workArea
        val ok = engine.bake(
            video = moshed ?: videoSource,
            output = output,
            fps = fps,
            crf = crf,
            preset = preset,
            audio = finalAudio,
            copyVideo = moshed == null && videoSource == baseVideo && workArea == null,
            trimStartFrames = workArea?.startFrame ?: 0,
            trimEndFrames = workArea?.endFrame ?: 0,
            durationSec = if (workArea != null) workArea.lengthFrames / fps
            else surgeryDuration,
        )
        if (!ok) throw IllegalStateException("Final encode failed")
        AppLog.app(
            "Timeline export encoded: ${probeFrameCount(output, fps)} frames " +
                "(${String.format(java.util.Locale.US, "%.3f", surgeryDuration)} s expected)"
        )
        return output.absolutePath
    }

    private fun renderFrames(
        engine: DatamoshEngine,
        s: TimelineState,
        outW: Int,
        outH: Int,
        fps: Double,
        startFrame: Int,
        endFrame: Int,
        crf: Int,
        preset: String,
        output: File,
        skipLayerIds: Set<String> = emptySet(),
    ) {
        val totalFrames = (endFrame - startFrame).coerceAtLeast(1)
        val encoder = engine.startEncoder(outW, outH, fps, crf, preset, output)
            ?: throw IllegalStateException("Cannot start the encoder")
        val sessions = LinkedHashMap<String, ExportSession>()
        val decodeBuffer = ByteBuffer.allocateDirect(outW * outH * 4)
        // One decoder per layer (cap 4, least recently used is closed): split
        // parts share the same file but need independent source positions.
        fun sessionFor(layer: TimelineLayer, frame: Int): ExportSession? {
            sessions[layer.id]?.let {
                it.lastUse = frame
                return it
            }
            val handle = NativeBridge.previewOpen(layer.path)
            if (handle == 0L) return null
            if (sessions.size >= 4) {
                val oldest = sessions.entries.minByOrNull { it.value.lastUse }
                if (oldest != null) {
                    runCatching { NativeBridge.previewClose(oldest.value.handle) }
                    sessions.remove(oldest.key)
                }
            }
            return ExportSession(handle, decodeBuffer).also {
                it.lastUse = frame
                sessions[layer.id] = it
            }
        }
        try {
            val logThread = Thread {
                runCatching {
                    encoder.inputStream.bufferedReader().forEachLine { line ->
                        if (line.isNotBlank()) AppLog.native("Encode: $line")
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val composed = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(composed)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val frameBuffer = ByteBuffer.allocateDirect(outW * outH * 4)
            val frameBytes = ByteArray(outW * outH * 4)
            val size = IntArray(2)

            encoder.outputStream.use { raw ->
                val out = java.io.BufferedOutputStream(raw, 1 shl 20)
                for (frame in startFrame until endFrame) {
                    canvas.drawColor(Color.BLACK)
                    // The layer list is top-to-bottom: paint the bottom first.
                    for (layer in s.layers.asReversed()) {
                        if (layer.kind != TimelineLayerKind.VIDEO) continue
                        if (layer.id in skipLayerIds) continue
                        if (frame < layer.startFrame || frame >= layer.endFrame) continue
                        val session = sessionFor(layer, frame) ?: continue
                        val local = frame - layer.startFrame + layer.offsetFrame
                        val timeMs = (local * 1000.0 / fps).toLong()
                        session.buffer.clear()
                        val written = NativeBridge.previewRead(
                            session.handle, timeMs, outW, outH, session.buffer, size,
                        )
                        if (written <= 0 || size[0] <= 0 || size[1] <= 0) continue
                        session.buffer.rewind()
                        var bitmap = session.bitmap
                        if (bitmap == null || bitmap.width != size[0] || bitmap.height != size[1]) {
                            bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
                            session.bitmap = bitmap
                        }
                        bitmap.copyPixelsFromBuffer(session.buffer)
                        val scale = min(outW.toFloat() / bitmap.width, outH.toFloat() / bitmap.height)
                        val w = bitmap.width * scale
                        val h = bitmap.height * scale
                        canvas.drawBitmap(
                            bitmap,
                            null,
                            RectF((outW - w) / 2f, (outH - h) / 2f, (outW + w) / 2f, (outH + h) / 2f),
                            paint,
                        )
                    }
                    frameBuffer.clear()
                    composed.copyPixelsToBuffer(frameBuffer)
                    frameBuffer.rewind()
                    frameBuffer.get(frameBytes, 0, frameBytes.size)
                    out.write(frameBytes)
                    if (frame % 8 == 0) {
                        _state.update {
                            it.copy(
                                exportProgress = 0.05f + 0.55f * (frame - startFrame) / totalFrames,
                            )
                        }
                    }
                }
                out.flush()
            }
            val code = encoder.waitFor()
            logThread.join(500)
            if (code != 0) throw IllegalStateException("Encoder exited with $code")
        } finally {
            sessions.values.forEach { runCatching { NativeBridge.previewClose(it.handle) } }
            if (encoder.isAlive) encoder.destroy()
        }
    }

    private fun collectSwapPairs(s: TimelineState): List<DatamoshEngine.SwapPair> =
        s.layers
            .filter { it.datamosh?.type == DatamoshType.SWAP }
            .groupBy { it.datamosh!!.pairId }
            .values
            .mapNotNull { group ->
                val receiver = group.firstOrNull { it.datamosh?.role == DatamoshRole.RECEIVER }
                    ?: return@mapNotNull null
                val donor = group.firstOrNull { it.datamosh?.role == DatamoshRole.DONOR }
                    ?: return@mapNotNull null
                val config = receiver.datamosh ?: return@mapNotNull null
                DatamoshEngine.SwapPair(
                    receiverStartFrame = receiver.startFrame,
                    receiverLength = receiver.lengthFrames.coerceAtLeast(1),
                    donorStartFrame = donor.startFrame,
                    donorLength = donor.lengthFrames.coerceAtLeast(1),
                    blend = config.blend,
                    fadeIn = config.fadeIn,
                    fadeOut = config.fadeOut,
                    holdFrames = config.holdFrames,
                    injectFrames = config.injectFrames,
                )
            }
            .sortedBy { it.receiverStartFrame }

    // ------------------------------------------------- frame surgery (hold/inject/remove)

    private sealed interface SurgeryOp {
        val start: Double
        val end: Double
        val delta: Double
    }

    private class HoldOp(
        val at: Double,
        val copies: Int,
        val inject: Boolean,
        val frame: Double,
        val rangeLength: Double,
    ) : SurgeryOp {
        override val start get() = at
        // Without inject the whole module range is replaced by held frames,
        // exactly like the original pipeline; with inject only one frame is.
        override val end get() = at + if (inject) frame else rangeLength
        override val delta get() = if (inject) copies * frame else copies * frame - rangeLength
    }

    private class RemoveOp(val from: Double, val to: Double) : SurgeryOp {
        override val start get() = from
        override val end get() = to
        override val delta get() = -(to - from)
    }

    /** True when a rendered timeline clip already contains this frame range. */
    private fun coveredByPreview(s: TimelineState, startFrame: Int, endFrame: Int): Boolean =
        endFrame > startFrame && s.layers.any { layer ->
            layer.name.startsWith("Datamosh Preview") &&
                layer.startFrame < endFrame && layer.endFrame > startFrame
        }

    private fun surgeryOps(
        s: TimelineState,
        fps: Double,
        skipPreviewCovered: Boolean = false,
    ): List<SurgeryOp> {
        val frame = 1.0 / fps
        val ops = mutableListOf<SurgeryOp>()
        s.layers.filter { it.datamosh?.type == DatamoshType.REMOVE }.forEach { layer ->
            // Export renders the Datamosh Preview clip as-is. A remove layer
            // under such a clip has already been cut into the preview, so
            // applying it again would shorten the export (and desync audio).
            if (skipPreviewCovered && coveredByPreview(s, layer.startFrame, layer.endFrame)) {
                return@forEach
            }
            if (layer.endFrame > layer.startFrame) {
                ops += RemoveOp(layer.startFrame / fps, layer.endFrame / fps)
            }
        }
        // Hold/inject belongs to the single-layer MV (Multiply) module, not to
        // Swap. Held copies keep the primed P-frame residuals and are then
        // moshed with the module's own MV settings.
        s.layers
            .filter { it.datamosh?.type == DatamoshType.MULTIPLY && it.datamosh.holdFrames }
            .filterNot {
                skipPreviewCovered && coveredByPreview(s, it.startFrame, it.endFrame)
            }
            .forEach { layer ->
                val config = layer.datamosh ?: return@forEach
                val length = layer.lengthFrames.coerceAtLeast(1)
                ops += HoldOp(
                    at = layer.startFrame / fps,
                    copies = length,
                    inject = config.injectFrames,
                    frame = frame,
                    rangeLength = length / fps,
                )
            }
        return ops.sortedBy { it.start }
    }

    /** Maps a time from the original render to the surgery output. */
    private fun mapTime(ops: List<SurgeryOp>, time: Double): Double {
        var shift = 0.0
        for (op in ops) {
            if (op.end <= time + 1e-6) {
                shift += op.delta
            } else if (op.start < time - 1e-6) {
                return op.start + shift
            } else {
                break
            }
        }
        return time + shift
    }

    /** Re-bases surgery operations on a clip that starts at [base]. */
    private fun relativeOps(ops: List<SurgeryOp>, base: Double, limit: Double): List<SurgeryOp> =
        ops.mapNotNull { op ->
            if (op.start - base >= limit - 1e-6) return@mapNotNull null
            val end = op.end - base
            if (end <= 1e-6) return@mapNotNull null
            val start = (op.start - base).coerceAtLeast(0.0)
            when (op) {
                is HoldOp -> HoldOp(start, op.copies, op.inject, op.frame, op.rangeLength)
                is RemoveOp -> RemoveOp(start, end)
            }
        }

    /**
     * Builds the trim/loop/concat filter graph that applies hold, inject and
     * remove operations to the rendered video or audio.
     */
    private fun buildSurgeryGraph(
        ops: List<SurgeryOp>,
        fps: Double,
        endSec: Double,
        video: Boolean,
    ): String {
        val frame = 1.0 / fps
        val parts = mutableListOf<String>()
        val labels = mutableListOf<String>()
        var cursor = 0.0
        var index = 0
        val tag = if (video) "v" else "a"

        fun plain(from: Double, to: Double) {
            val a = max(from, 0.0)
            val b = if (to.isFinite()) to else endSec
            if (b - a < 1e-6) return
            val filter = if (video) {
                // Trim by frame index and re-stamp every segment on the same
                // 1/fps timebase. Mixing container timebases made concat drop
                // a boundary frame and the `fps` filter dropped another one,
                // which is what shortened hold/inject output.
                val first = (a * fps).roundToInt().coerceAtLeast(0)
                val last = (b * fps).roundToInt().coerceAtLeast(first + 1)
                "trim=start_frame=$first:end_frame=$last,setpts=PTS-STARTPTS," +
                    "settb=expr=${DatamoshEngine.timebaseArg(fps)},setpts=N"
            } else {
                "atrim=start=${num6(a)}:end=${num6(b)},asetpts=PTS-STARTPTS"
            }
            parts += "[0:$tag]$filter[${tag}p$index]"
            labels += "[${tag}p$index]"
            index++
        }

        ops.forEach { op ->
            if (op.start > cursor + 1e-6) plain(cursor, op.start)
            when (op) {
                is HoldOp -> {
                    val copies = op.copies.coerceAtLeast(1)
                    if (video) {
                        val firstFrame = (op.at * fps).roundToInt()
                        // setpts=N after settb=1/fps gives one PTS tick per
                        // frame. N*TB would round every hold copy to PTS 0,
                        // which makes FFmpeg drop all but one copy as
                        // duplicates when the graph is encoded.
                        parts += "[0:v]trim=start_frame=$firstFrame:end_frame=${firstFrame + 1}," +
                            "setpts=PTS-STARTPTS,loop=loop=${copies - 1}:size=1:start=0," +
                            "settb=expr=${DatamoshEngine.timebaseArg(fps)},setpts=N[vh$index]"
                    } else {
                        val samples = (48000.0 * frame).roundToInt().coerceAtLeast(1)
                        parts += "[0:a]atrim=start=${num6(op.at)}:end=${num6(op.at + frame)}," +
                            "asetpts=PTS-STARTPTS,aloop=loop=${copies - 1}:size=$samples[ah$index]"
                    }
                    labels += "[${tag}h$index]"
                    index++
                    if (op.inject) plain(op.at, op.at + frame)
                    // Skip the original range when not injecting: it was
                    // replaced by the held copies.
                    cursor = op.at + if (op.inject) frame else op.rangeLength
                }
                is RemoveOp -> cursor = op.to
            }
        }
        plain(cursor, endSec)
        // Every segment now carries the same 1/fps tick grid, so concat can
        // keep the exact frame count. Do not add an `fps` filter here: on a
        // 24fps grid it rounds one boundary frame away (72 -> 71 frames),
        // which shows up as a one-frame freeze at the end.
        val concat = "concat=n=${labels.size}:v=${if (video) 1 else 0}:a=${if (video) 0 else 1}"
        return parts.joinToString(";") + ";" + labels.joinToString("") + "$concat[$tag" + "out]"
    }

    private fun num6(value: Double): String =
        String.format(java.util.Locale.US, "%.6f", value)

    /**
     * Streams the (potentially huge) ffedit motion vector JSON and keeps only
     * the requested frame indices. Reading the whole file for a 1080p clip of
     * a few hundred frames used to blow up memory and fail the mosh pass.
     */
    private fun readMvFrames(file: File, wanted: Set<Int>): MutableMap<Int, JSONObject> {
        val out = HashMap<Int, JSONObject>()
        if (wanted.isEmpty()) return out
        file.bufferedReader().use { reader ->
            val marker = "\"frames\""
            var matched = 0
            var c = reader.read()
            while (c >= 0 && matched < marker.length) {
                if (c == marker[matched].code) {
                    matched++
                } else {
                    matched = if (c == marker[0].code) 1 else 0
                }
                c = reader.read()
            }
            if (matched < marker.length) return out
            while (c >= 0 && c != '['.code) c = reader.read()
            if (c < 0) return out
            var index = -1
            var depth = 0
            val sb = StringBuilder()
            var inString = false
            var escape = false
            while (true) {
                c = reader.read()
                if (c < 0) break
                if (index < 0 || depth == 0) {
                    // Between frames: the next object or the end of the array.
                    if (c == '{'.code) {
                        index++
                        depth = 1
                        sb.setLength(0)
                        sb.append('{')
                    } else if (c == ']'.code) {
                        break
                    }
                    continue
                }
                sb.append(c.toChar())
                if (inString) {
                    when {
                        escape -> escape = false
                        c == '\\'.code -> escape = true
                        c == '"'.code -> inString = false
                    }
                } else {
                    when (c) {
                        '"'.code -> inString = true
                        '{'.code, '['.code -> depth++
                        '}'.code, ']'.code -> {
                            depth--
                            if (depth == 0) {
                                if (index in wanted) {
                                    runCatching { out[index] = JSONObject(sb.toString()) }
                                }
                                sb.setLength(0)
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    /**
     * Cache slot for the primed stream. Keyed by everything that shapes it:
     * comp, rate, range, the video layers (order, file, in/out, source
     * offset), the remove surgery and the encoder profile. Datamosh settings
     * are deliberately not part of the key - tweaking intensity reuses it.
     */
    private fun primedCacheFile(
        s: TimelineState,
        profile: String,
        rangeStart: Int,
        rangeEnd: Int,
        removeOps: List<SurgeryOp>,
        includePreviewLayers: Boolean,
        encoder: String,
    ): File {
        val key = buildString {
            append("v2|").append(profile).append('|').append(encoder).append('|')
            append(s.compWidth).append('x').append(s.compHeight)
            append('@').append(num6(s.fps)).append('|')
            append(rangeStart).append("..").append(rangeEnd).append('|')
            s.layers
                .filter { it.kind == TimelineLayerKind.VIDEO }
                .filter { includePreviewLayers || !it.name.startsWith("Datamosh Preview") }
                .forEach {
                    append(it.id).append(',').append(it.path).append(',')
                    append(it.startFrame).append(',').append(it.endFrame).append(',')
                    append(it.offsetFrame).append(';')
                }
            append('|')
            removeOps.forEach {
                append(it.javaClass.simpleName).append(it.start).append(':').append(it.end)
                    .append(';')
            }
        }
        val dir = File(getApplication<Application>().cacheDir, "datamosh_cache")
            .apply { mkdirs() }
        val file = File(dir, "primed_${key.hashCode().toUInt().toString(16)}.mp4")
        runCatching {
            dir.listFiles()
                ?.filter { it != file }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(5)
                ?.forEach { it.delete() }
        }
        return file
    }

    private fun collectMultiplyModules(
        s: TimelineState,
        skipPreviewCovered: Boolean = false,
    ): List<DatamoshEngine.MultiplyModule> =
        s.layers
            .filter { it.datamosh?.type == DatamoshType.MULTIPLY }
            .filterNot {
                skipPreviewCovered && coveredByPreview(s, it.startFrame, it.endFrame)
            }
            .mapNotNull { layer ->
                val config = layer.datamosh ?: return@mapNotNull null
                DatamoshEngine.MultiplyModule(
                    startFrame = layer.startFrame,
                    lengthFrames = layer.lengthFrames.coerceAtLeast(1),
                    intensity = config.intensity,
                    acceleration = config.acceleration,
                    blend = config.blend,
                    threshold = config.threshold,
                    useMap = config.useMap,
                    holdFrames = config.holdFrames,
                    injectFrames = config.injectFrames,
                )
            }
            .sortedBy { it.startFrame }

    private fun applyDatamosh(
        engine: DatamoshEngine,
        baseVideo: File,
        pairs: List<DatamoshEngine.SwapPair>,
        compW: Int,
        compH: Int,
        fps: Double,
        durationSec: Double,
        work: File,
        rangeStart: Int,
        holds: List<DatamoshEngine.HoldCut> = emptyList(),
        holdTotalFrames: Int = 0,
        multiply: List<DatamoshEngine.MultiplyModule> = emptyList(),
        primedCache: File? = null,
    ): File? {
        val primed = if (primedCache != null && primedCache.isFile && primedCache.length() > 1024) {
            // Same base, same surgery, same rate: skip the expensive
            // render/prime pass entirely and read the cached stream.
            AppLog.app("Datamosh: reusing primed cache ${primedCache.name}")
            primedCache
        } else {
            val fresh = File(work, "primed.mp4")
            if (!engine.prime(baseVideo, fresh, fps)) return null
            if (primedCache != null) {
                runCatching { fresh.copyTo(primedCache, overwrite = true) }
            }
            fresh
        }
        // Hold/inject runs on the primed MPEG-4 packets, exactly like the
        // original app: duplicating encoded P-frames keeps their residuals,
        // so the mosh step smears real motion instead of a frozen still.
        var moshSource = primed
        if (holds.isNotEmpty()) {
            val held = File(work, "held.mp4")
            if (!engine.holdPrimed(primed, held, holds, fps, holdTotalFrames)) return null
            moshSource = held
        }
        val mvsFile = File(work, "mvs.json")
        if (!engine.exportMotionVectors(moshSource, mvsFile)) return null
        // Only the donor ranges are needed: stream the JSON instead of
        // loading every frame of the clip into memory.
        val wanted = HashSet<Int>()
        pairs.forEach { pair ->
            val start = (pair.donorStartFrame - rangeStart).coerceAtLeast(0)
            val usable = min(pair.receiverLength, pair.donorLength).coerceAtLeast(1)
            for (i in start..(start + usable)) wanted += i
        }
        val framesById = readMvFrames(mvsFile, wanted)
        mvsFile.delete()
        if (pairs.isNotEmpty() && framesById.isEmpty()) return null
        val mvFrames = pairs.mapIndexed { index, pair ->
            val slice = org.json.JSONArray()
            val start = (pair.donorStartFrame - rangeStart).coerceAtLeast(0)
            // Never read MVs past the donor layer: its length is what the
            // user trims to choose how much source motion is available.
            val usable = min(pair.receiverLength, pair.donorLength).coerceAtLeast(1)
            var i = start
            while (i <= start + usable) {
                slice.put(framesById[i] ?: JSONObject().put("mv", JSONObject()))
                i++
            }
            AppLog.app(
                "Datamosh swap $index: recv=${pair.receiverStartFrame}+${pair.receiverLength} " +
                    "donor=${pair.donorStartFrame}+${pair.donorLength} slice=${slice.length()}"
            )
            index to slice
        }.toMap()
        val script = File(work, "glitch.js")
        if (!engine.writeSwapScript(
                script, pairs, mvFrames, compW, compH, fps, durationSec, rangeStart, multiply,
            )
        ) {
            return null
        }
        val moshed = File(work, "moshed.mp4")
        if (!engine.mosh(moshSource, script, moshed)) return null
        return moshed
    }

    /** Reads the real frame count of an encoded clip, so a preview layer never
     *  runs past the end of its file (which looks like a frozen last frame). */
    private fun probeFrameCount(file: File, fps: Double): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            // Exact count when the platform reports it: the container
            // duration is the last frame's PTS, so the duration formula was
            // one frame short (24 frames -> 0.959 s -> 23).
            val exact = if (Build.VERSION.SDK_INT >= 28) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toIntOrNull()
            } else {
                null
            }
            if (exact != null && exact > 0) {
                exact
            } else {
                val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                if (ms > 0) (ms * fps / 1000.0).roundToInt().coerceAtLeast(1)
                else (fps.roundToInt().coerceAtLeast(1))
            }
        } catch (t: Throwable) {
            AppLog.app("Datamosh: cannot probe ${file.name}: ${t.message}")
            (fps.roundToInt().coerceAtLeast(1))
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun exportOutputFile(): File {
        val movies = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            "rymosh",
        )
        val dir = if (movies.exists() || movies.mkdirs()) {
            movies
        } else {
            getApplication<Application>().getExternalFilesDir(null) ?: getApplication<Application>().filesDir
        }
        // Same naming as RIFE: <source name>_<operation>.mp4
        val source = _state.value.layers
            .firstOrNull {
                it.kind == TimelineLayerKind.VIDEO && !it.name.startsWith("Datamosh Preview")
            }
            ?.name
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
            ?: "timeline"
        return File(dir, "${sanitizeFileName(source)}_datamosh.mp4")
    }

    /**
     * Renders the swap datamosh for the current pair(s) and inserts the result
     * as a new video layer in the timeline. Export is a separate action.
     */
    fun renderDatamoshPreview() {
        val s = _state.value
        if (s.exporting || s.renderingDatamosh) return
        val pairs = collectSwapPairs(s)
        if (pairs.isEmpty() && collectMultiplyModules(s).isEmpty()) {
            _state.update { it.copy(status = "Add an effect first") }
            return
        }
        pause()
        _state.update {
            it.copy(renderingDatamosh = true, exportProgress = 0f, status = null)
        }
        datamoshJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching { renderDatamoshClip(pairs) }
                .onSuccess { clip ->
                    AppLog.app("Datamosh preview ready: ${clip.name} ${clip.startFrame}..${clip.endFrame}")
                    _state.update { st ->
                        st.copy(
                            renderingDatamosh = false,
                            exportProgress = 1f,
                            layers = listOf(clip) + st.layers,
                            selectedId = clip.id,
                            selectedIds = setOf(clip.id),
                            trimArmedId = clip.id,
                            status = null,
                        )
                    }
                }
                .onFailure { t ->
                    if (t is CancellationException) return@onFailure
                    AppLog.app("Datamosh preview failed: ${t.message}")
                    _state.update {
                        it.copy(renderingDatamosh = false, status = "Datamosh failed: ${t.message}")
                    }
                }
        }
    }

    private fun renderDatamoshClip(pairs: List<DatamoshEngine.SwapPair>): TimelineLayer {
        val s = _state.value
        val fps = s.fps.coerceIn(1.0, 240.0)
        val multiply = collectMultiplyModules(s)
        // Render the whole timeline by default. The Work area (dragged on the
        // ruler) limits it, like After Effects - a preview that stopped at the
        // datamosh layer's end made playback jump when it ran out.
        val projectEnd = s.projectEnd.coerceAtLeast(1)
        val rangeStart = s.workStart.coerceIn(0, projectEnd - 1)
        val rangeEnd = s.workEnd.coerceIn(rangeStart + 1, projectEnd)
        val outW = (s.compWidth.coerceAtLeast(16) / 2) * 2
        val outH = (s.compHeight.coerceAtLeast(16) / 2) * 2
        val engine = DatamoshEngine(getApplication())
        if (!engine.isAvailable) throw IllegalStateException("Datamosh tools are missing")
        if (NativeBridge.ensureLoaded() != null) throw IllegalStateException("Native decoder is unavailable")

        val work = File(
            File(getApplication<Application>().cacheDir, "datamosh_preview"),
            UUID.randomUUID().toString(),
        ).apply { mkdirs() }
        // One frame of pre-roll: priming always starts with an I-frame, and an
        // I-frame has no motion vectors, so a hold at the very first rendered
        // frame would repeat a still I-frame forever (looked like a freeze).
        // Starting one frame earlier makes the effect's first frame a P-frame
        // with real motion, exactly like the export which primes from 0.
        val preRoll = if (rangeStart > 0) 1 else 0
        val renderStart = rangeStart - preRoll

        val baseSec = renderStart / fps
        val clipLenSec = (rangeEnd - renderStart) / fps
        val ops = relativeOps(surgeryOps(s, fps), baseSec, clipLenSec)
        val removeOps = ops.filterIsInstance<RemoveOp>()
        val holdOps = ops.filterIsInstance<HoldOp>()
        val surgeryLenSec = (clipLenSec + ops.sumOf { it.delta }).coerceAtLeast(1.0 / fps)
        val primedCache = primedCacheFile(
            s, "p", renderStart, rangeEnd, removeOps,
            includePreviewLayers = false,
            encoder = "intermediate",
        )
        // A repeated preview of the same base skips decoding, compositing and
        // the first encode pass entirely.
        val cacheHit = primedCache.isFile && primedCache.length() > 1024

        val base = File(work, "base.mp4")
        var moshInput = base
        if (!cacheHit) {
            val skip = s.layers.filter { it.name.startsWith("Datamosh Preview") }
                .map { it.id }.toSet()
            renderFrames(
                engine, s, outW, outH, fps, renderStart, rangeEnd, 14, "ultrafast", base, skip,
            )
            _state.update { it.copy(exportProgress = 0.35f) }
            if (removeOps.isNotEmpty()) {
                val surgery = File(work, "surgery.mp4")
                val graph = buildSurgeryGraph(removeOps, fps, clipLenSec, video = true)
                if (engine.filterVideo(base, surgery, graph, "vout", fps, 14, "ultrafast")) {
                    moshInput = surgery
                }
            }
            _state.update { it.copy(exportProgress = 0.55f) }
        }
        val mappedPairs = pairs.map { pair ->
            pair.copy(
                receiverStartFrame = (mapTime(ops, pair.receiverStartFrame / fps - baseSec) * fps).roundToInt(),
                donorStartFrame = (mapTime(ops, pair.donorStartFrame / fps - baseSec) * fps).roundToInt(),
            )
        }
        val mappedMultiply = multiply.map { module ->
            module.copy(
                startFrame = (mapTime(ops, module.startFrame / fps - baseSec) * fps).roundToInt(),
            )
        }
        val holdCuts = holdOps.map { hold ->
            DatamoshEngine.HoldCut(
                atFrame = (mapTime(removeOps, hold.at) * fps).roundToInt(),
                copies = hold.copies,
                inject = hold.inject,
                rangeFrames = (hold.rangeLength * fps).roundToInt().coerceAtLeast(1),
            )
        }
        val holdTotalFrames = ((rangeEnd - renderStart) +
            removeOps.sumOf { (it.delta * fps).roundToInt() }).coerceAtLeast(1)
        val moshed = applyDatamosh(
            engine, moshInput, mappedPairs, outW, outH, fps, surgeryLenSec, work, 0,
            holdCuts, holdTotalFrames, mappedMultiply,
            primedCache = primedCache,
        ) ?: throw IllegalStateException("Datamosh pass failed")
        _state.update { it.copy(exportProgress = 0.85f) }
        // Glitched audio for the preview: Multiply hold/inject repeats the
        // held frame's audio (Swap leaves audio alone). Without this the
        // preview clip was video-only and playback kept the original audio.
        val baseMs = renderStart * 1000.0 / fps
        val audioSources = s.layers.mapNotNull { layer ->
            if (!layer.hasAudio || layer.name.startsWith("Datamosh Preview")) {
                return@mapNotNull null
            }
            if (layer.endFrame <= renderStart || layer.startFrame >= rangeEnd) {
                return@mapNotNull null
            }
            val startMs = (layer.startFrame * 1000.0 / fps - baseMs).toLong()
            val trimMs = if (startMs < 0) -startMs else 0L
            val offsetMs = (layer.offsetFrame * 1000.0 / fps).toLong() + trimMs
            val lengthMs = (layer.lengthFrames * 1000.0 / fps).toLong() - trimMs
            if (lengthMs <= 0) return@mapNotNull null
            AudioSource(
                path = layer.path,
                startMs = max(0L, startMs),
                offsetMs = offsetMs,
                lengthMs = lengthMs,
                volume = layer.volume,
            )
        }
        var previewAudio: File? = null
        // Only needed when hold/inject/remove actually edits the audio.
        if (audioSources.isNotEmpty() && ops.isNotEmpty()) {
            val baseAudio = File(work, "base_audio.m4a")
            if (engine.buildAudio(audioSources, clipLenSec, baseAudio)) {
                var audioSource = baseAudio
                if (ops.isNotEmpty()) {
                    val surgeryAudio = File(work, "surgery_audio.m4a")
                    val graph = buildSurgeryGraph(ops, fps, clipLenSec, video = false)
                    // An empty surgery file has no stream and would make the
                    // final mux fail; keep the base audio in that case.
                    if (engine.filterAudio(baseAudio, surgeryAudio, graph, "aout") &&
                        surgeryAudio.length() > 2048
                    ) {
                        audioSource = surgeryAudio
                    }
                }
                previewAudio = audioSource
            }
        }
        _state.update { it.copy(exportProgress = 0.9f) }
        val output = File(work, "datamosh_preview.mp4")
        if (!engine.bake(
                moshed, output, fps, 20, "veryfast", previewAudio, false, preRoll,
                durationSec = (surgeryLenSec - preRoll / fps).coerceAtLeast(0.0),
            )
        ) {
            throw IllegalStateException("Final encode failed")
        }
        _state.update { it.copy(exportProgress = 0.95f) }
        // Use the encoded duration, not a formula. With hold/inject the
        // rendered clip can differ by a frame from the computed length; a
        // too-long preview layer would sit on its last frame at the end.
        val total = probeFrameCount(output, fps)
        AppLog.app("Datamosh preview clip: calculated=$surgeryLenSec s, probed=$total frames")
        return TimelineLayer(
            id = UUID.randomUUID().toString(),
            name = "Datamosh Preview",
            path = output.absolutePath,
            kind = TimelineLayerKind.VIDEO,
            sourceFrames = total,
            startFrame = rangeStart,
            endFrame = rangeStart + total,
            hasAudio = previewAudio != null,
        )
    }

    fun resetProject() {
        AppLog.app("Timeline: new comp")
        pause()
        // Cancel any datamosh render or export still running and drop its
        // temporary files.
        datamoshJob?.cancel()
        datamoshJob = null
        exportJob?.cancel()
        exportJob = null
        val cache = getApplication<Application>().cacheDir
        listOf("datamosh_preview", "export", "datamosh", "datamosh_cache").forEach {
            runCatching { File(cache, it).deleteRecursively() }
        }
        previewRequests.trySend(PreviewRequest(null, 0, 0, 0, false))
        undoStack.clear()
        redoStack.clear()
        editStart = null
        // Repeat/pick-video preferences are user settings, not project data.
        _state.value = TimelineState(
            loopPlayback = _state.value.loopPlayback,
            previewFraction = _state.value.previewFraction,
        )
        _preview.value = null
    }

    /** Hides the video import tool when the clip was already picked outside. */
    fun setHideVideoTool(hide: Boolean) {
        _state.update { it.copy(hideVideoTool = hide) }
    }

    fun setComp(width: Int, height: Int, fps: Double) {
        pushUndo()
        val safeFps = fps.coerceIn(1.0, 240.0)
        AppLog.app(
            "Comp settings: ${width.coerceIn(16, 8192)}x${height.coerceIn(16, 8192)} " +
                "@ ${Fmt.fpsNum(safeFps)}fps"
        )
        _state.update { s ->
            val ratio = safeFps / s.fps
            // Keep layers on the same wall-clock positions when the comp rate
            // changes: without this, a 24 fps clip in a 100 fps comp played
            // 4x too fast.
            val rescaled = if (abs(ratio - 1.0) < 1e-9) {
                s.layers
            } else {
                s.layers.map { layer ->
                    layer.copy(
                        startFrame = (layer.startFrame * ratio).roundToInt(),
                        endFrame = (layer.endFrame * ratio).roundToInt(),
                        offsetFrame = (layer.offsetFrame * ratio).roundToInt(),
                    )
                }
            }
            s.copy(
                compWidth = width.coerceIn(16, 8192),
                compHeight = height.coerceIn(16, 8192),
                fps = safeFps,
                customComp = true,
                layers = rescaled,
                playhead = (s.playhead * ratio).roundToInt()
                    .coerceIn(0, rescaled.maxOfOrNull { it.endFrame } ?: 0),
            )
        }
    }

    /**
     * Applies the swap settings from the Datamosh panel. When a datamosh layer
     * is selected its whole pair is updated, otherwise a new donor/receiver
     * pair of adjustment layers is created at the playhead.
     */
    fun applyDatamoshSwap(blend: Int, fadeIn: Int, fadeOut: Int) {
        pushUndo()
        val safeBlend = blend.coerceIn(0, 100)
        val safeFadeIn = fadeIn.coerceIn(0, 1000)
        val safeFadeOut = fadeOut.coerceIn(0, 1000)
        val current = _state.value
        val selectedPair = current.layers
            .firstOrNull { it.id == current.selectedId && it.datamosh?.type == DatamoshType.SWAP }
            ?.datamosh?.pairId
        if (selectedPair != null) {
            AppLog.app(
                "Datamosh swap updated: pair=$selectedPair blend=$safeBlend " +
                    "fadeIn=$safeFadeIn fadeOut=$safeFadeOut"
            )
            _state.update { s ->
                s.copy(layers = s.layers.map { layer ->
                    val config = layer.datamosh
                    if (config?.pairId != selectedPair) layer
                    else layer.copy(
                        datamosh = config.copy(
                            blend = safeBlend,
                            fadeIn = safeFadeIn,
                            fadeOut = safeFadeOut,
                        ),
                    )
                })
            }
            return
        }

        val fps = current.fps.coerceIn(1.0, 240.0)
        val length = max(1, fps.roundToInt())
        val start = current.playhead
        val pairId = UUID.randomUUID().toString()

        fun adjustment(role: DatamoshRole, from: Int): TimelineLayer {
            val config = DatamoshConfig(
                role = role,
                pairId = pairId,
                blend = safeBlend,
                fadeIn = safeFadeIn,
                fadeOut = safeFadeOut,
            )
            val roleLabel = role.name.lowercase().replaceFirstChar { it.uppercase() }
            return TimelineLayer(
                id = UUID.randomUUID().toString(),
                name = "${config.label} · $roleLabel",
                path = "",
                kind = TimelineLayerKind.ADJUSTMENT,
                sourceFrames = 1_000_000,
                startFrame = from,
                endFrame = from + length,
                datamosh = config,
            )
        }

        val receiver = adjustment(DatamoshRole.RECEIVER, start)
        val donor = adjustment(DatamoshRole.DONOR, start + length)
        AppLog.app(
            "Datamosh swap created: pair=$pairId start=$start len=$length " +
                "blend=$safeBlend fadeIn=$safeFadeIn fadeOut=$safeFadeOut"
        )
        _state.update {
            it.copy(
                // Datamosh 2 stacks the donor (MV source) above the swap.
                layers = listOf(donor, receiver) + it.layers,
                selectedId = receiver.id,
                selectedIds = setOf(receiver.id),
                trimArmedId = receiver.id,
            )
        }
    }

    /**
     * Creates or updates a single-layer MV ("Multiply") datamosh module.
     * Unlike a swap it needs no donor: the layer range itself is the effect
     * range and the source of the motion vectors.
     */
    fun applyDatamoshMultiply(
        intensity: Int,
        acceleration: Int,
        blend: Int,
        threshold: Int,
        useMap: Boolean,
        holdFrames: Boolean,
        injectFrames: Boolean,
    ) {
        pushUndo()
        val safeIntensity = intensity.coerceIn(0, 400)
        val safeAcceleration = acceleration.coerceIn(0, 100)
        val safeBlend = blend.coerceIn(0, 100)
        val safeThreshold = threshold.coerceIn(-100, 100)
        val current = _state.value
        val selected = current.layers
            .firstOrNull { it.id == current.selectedId && it.datamosh?.type == DatamoshType.MULTIPLY }
        if (selected != null) {
            AppLog.app(
                "Datamosh multiply updated: id=${selected.id} intensity=$safeIntensity " +
                    "accel=$safeAcceleration blend=$safeBlend threshold=$safeThreshold " +
                    "map=$useMap hold=$holdFrames inject=$injectFrames"
            )
            _state.update { s ->
                s.copy(layers = s.layers.map { layer ->
                    val config = layer.datamosh
                    if (layer.id != selected.id || config == null) layer
                    else layer.copy(
                        datamosh = config.copy(
                            intensity = safeIntensity,
                            acceleration = safeAcceleration,
                            blend = safeBlend,
                            threshold = safeThreshold,
                            useMap = useMap,
                            holdFrames = holdFrames,
                            injectFrames = if (holdFrames) injectFrames else false,
                        ),
                    )
                })
            }
            return
        }

        val fps = current.fps.coerceIn(1.0, 240.0)
        val length = max(1, fps.roundToInt())
        val start = current.playhead
        val config = DatamoshConfig(
            type = DatamoshType.MULTIPLY,
            role = DatamoshRole.RECEIVER,
            pairId = UUID.randomUUID().toString(),
            intensity = safeIntensity,
            acceleration = safeAcceleration,
            blend = safeBlend,
            threshold = safeThreshold,
            useMap = useMap,
            holdFrames = holdFrames,
            injectFrames = if (holdFrames) injectFrames else false,
        )
        val layer = TimelineLayer(
            id = UUID.randomUUID().toString(),
            name = "Datamosh Multiply",
            path = "",
            kind = TimelineLayerKind.ADJUSTMENT,
            sourceFrames = 1_000_000,
            startFrame = start,
            endFrame = start + length,
            datamosh = config,
        )
        AppLog.app(
            "Datamosh multiply created: id=${layer.id} start=$start len=$length " +
                "intensity=$safeIntensity accel=$safeAcceleration blend=$safeBlend " +
                "threshold=$safeThreshold map=$useMap hold=$holdFrames inject=$injectFrames"
        )
        _state.update {
            it.copy(
                layers = listOf(layer) + it.layers,
                selectedId = layer.id,
                selectedIds = setOf(layer.id),
                trimArmedId = layer.id,
            )
        }
    }

    /** Creates a datamosh layer that cuts out the frames it covers. */
    fun addRemoveLayer() {
        pushUndo()
        val s = _state.value
        val fps = s.fps.coerceIn(1.0, 240.0)
        val length = max(1, fps.roundToInt())
        val start = s.playhead
        val config = DatamoshConfig(
            type = DatamoshType.REMOVE,
            role = DatamoshRole.RECEIVER,
            pairId = UUID.randomUUID().toString(),
        )
        val layer = TimelineLayer(
            id = UUID.randomUUID().toString(),
            name = "Datamosh Remove",
            path = "",
            kind = TimelineLayerKind.ADJUSTMENT,
            sourceFrames = 1_000_000,
            startFrame = start,
            endFrame = start + length,
            datamosh = config,
        )
        AppLog.app("Datamosh remove layer created: start=$start len=$length")
        _state.update {
            it.copy(
                layers = listOf(layer) + it.layers,
                selectedId = layer.id,
                selectedIds = setOf(layer.id),
                trimArmedId = layer.id,
            )
        }
    }

    fun addMedia(uri: Uri, kind: TimelineLayerKind) {
        if (_state.value.importing) return
        AppLog.app("Timeline import (${kind.name}): $uri")
        viewModelScope.launch {
            _state.update { it.copy(importing = true, status = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = importFile(uri)
                    val displayName = getApplication<Application>().contentResolver
                        .queryDisplayName(uri) ?: file.name
                    val raw = NativeBridge.probeVideo(file.absolutePath)
                    val obj = json.parseToJsonElement(raw).jsonObject
                    obj["error"]?.jsonPrimitive?.contentOrNull?.let { throw IllegalStateException(it) }
                    val durationMs = obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L
                    val width = obj["width"]?.jsonPrimitive?.intOrNull ?: 0
                    val height = obj["height"]?.jsonPrimitive?.intOrNull ?: 0
                    val fpsNum = obj["fpsNum"]?.jsonPrimitive?.intOrNull ?: 0
                    val fpsDen = obj["fpsDen"]?.jsonPrimitive?.intOrNull ?: 1
                    val fps = if (fpsNum > 0 && fpsDen > 0) fpsNum.toDouble() / fpsDen else 24.0
                    val hasAudio = obj["hasAudio"]?.jsonPrimitive?.booleanOrNull ?: false
                    val audioCodec = obj["audioCodec"]?.jsonPrimitive?.contentOrNull ?: ""
                    ImportedMedia(
                        displayName, file.absolutePath, durationMs, fps, width, height,
                        hasAudio, audioCodec,
                    )
                }
            }
            result.onSuccess { media ->
                pushUndo()
                val followVideo = kind == TimelineLayerKind.VIDEO && !_state.value.customComp
                val fps = if (followVideo) media.fps.coerceIn(1.0, 240.0) else _state.value.fps
                val compWidth = if (followVideo && media.width > 0) media.width else _state.value.compWidth
                val compHeight = if (followVideo && media.height > 0) media.height else _state.value.compHeight
                val frames = max(1, (media.durationMs / 1000.0 * fps).roundToInt())
                // Append after the existing content: importing a second video
                // used to drop it on top at the playhead, silently covering
                // the first one. Drag it afterwards to place it.
                val start = max(_state.value.playhead, _state.value.projectEnd)
                val layer = TimelineLayer(
                    id = UUID.randomUUID().toString(),
                    name = media.name,
                    path = media.path,
                    kind = kind,
                    sourceFrames = frames,
                    startFrame = start,
                    endFrame = start + frames,
                    hasAudio = media.hasAudio,
                )
                AppLog.app(
                    "Timeline imported ${media.name}: ${media.width}x${media.height} " +
                        "${"%.3f".format(media.fps)}fps ${media.durationMs}ms " +
                        "audio=${media.hasAudio}(${media.audioCodec}) -> " +
                        "layer frames ${layer.startFrame}..${layer.endFrame} (${layer.lengthFrames}) " +
                        "comp ${compWidth}x${compHeight} @ ${Fmt.fpsNum(fps)}fps"
                )
                _state.update {
                    it.copy(
                        layers = listOf(layer) + it.layers,
                        selectedId = layer.id,
                        selectedIds = setOf(layer.id),
                        fps = fps,
                        compWidth = compWidth,
                        compHeight = compHeight,
                        importing = false,
                    )
                }
                if (kind == TimelineLayerKind.VIDEO && media.width > 0) {
                    generateProxy(layer)
                }
            }.onFailure { t ->
                AppLog.app("Timeline import failed: ${t.message}")
                _state.update {
                    it.copy(importing = false, status = t.message ?: "Could not import the file")
                }
            }
        }
    }

    private data class ImportedMedia(
        val name: String,
        val path: String,
        val durationMs: Long,
        val fps: Double,
        val width: Int,
        val height: Int,
        val hasAudio: Boolean,
        val audioCodec: String,
    )

    private fun importFile(uri: Uri): File {
        val resolver = getApplication<Application>().contentResolver
        val name = resolver.queryDisplayName(uri) ?: "clip"
        val extension = name.substringAfterLast('.', "").ifBlank { "mp4" }
        val dir = File(getApplication<Application>().cacheDir, "timeline").apply { mkdirs() }
        val target = File(dir, "${UUID.randomUUID()}.$extension")
        resolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("Cannot open the selected file")
        return target
    }

    /** Builds a small silent proxy once so preview decoding stays cheap. */
    private fun generateProxy(layer: TimelineLayer) {
        viewModelScope.launch(Dispatchers.IO) {
            // Encoding a proxy must not steal cycles from preview playback.
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val dir = File(getApplication<Application>().cacheDir, "timeline").apply { mkdirs() }
            val output = File(dir, "${layer.id}_proxy.mp4")
            val maxHeight = _state.value.compHeight.coerceIn(240, 720).coerceAtMost(540)
            AppLog.native("Proxy: building ${layer.name} at <=${maxHeight}p -> ${output.name}")
            val started = System.currentTimeMillis()
            val error = runCatching {
                NativeBridge.makeProxy(layer.path, output.absolutePath, maxHeight)
            }.getOrElse { it.message ?: "proxy failed" }
            if (error.isEmpty() && output.length() > 0) {
                AppLog.native(
                    "Proxy: ready for ${layer.name} in ${System.currentTimeMillis() - started}ms " +
                        "(${output.length() / 1024} KB)"
                )
                _state.update { s ->
                    s.copy(layers = s.layers.map {
                        if (it.id == layer.id) it.copy(proxyPath = output.absolutePath) else it
                    })
                }
            } else {
                AppLog.native("Proxy: failed for ${layer.name}: $error")
            }
        }
    }

    fun select(id: String?) {
        _state.update {
            it.copy(
                selectedId = id,
                selectedIds = id?.let { id2 -> setOf(id2) } ?: emptySet(),
                trimArmedId = id,
            )
        }
    }

    /** Range selection from a drag in the track header. */
    fun selectRange(ids: List<String>) {
        if (ids.isEmpty()) return
        _state.update {
            it.copy(
                selectedId = ids.last(),
                selectedIds = ids.toSet(),
                trimArmedId = ids.last(),
            )
        }
    }

    /** Sets the gain (percent) of the selected track(s). */
    fun setVolume(percent: Int) {
        pushUndo()
        val s = _state.value
        val ids = if (s.selectedIds.size > 1) s.selectedIds else setOfNotNull(s.selectedId)
        if (ids.isEmpty()) return
        val safe = percent.coerceIn(0, 400)
        AppLog.app("Timeline: volume $safe% for ${ids.size} layer(s)")
        _state.update { st ->
            st.copy(layers = st.layers.map { if (it.id in ids) it.copy(volume = safe) else it })
        }
    }

    /** Turns the work area on (whole project) or off. */
    fun toggleWorkArea() {
        pushUndo()
        _state.update { s ->
            s.copy(
                workArea = if (s.workArea == null) {
                    WorkArea(0, s.projectEnd.coerceAtLeast(1))
                } else {
                    null
                },
            )
        }
    }

    /** Moves/resizes the work area from a drag on the ruler. */
    fun setWorkArea(startFrame: Int, endFrame: Int) {
        _state.update { s ->
            val maxEnd = s.projectEnd.coerceAtLeast(1)
            val a = startFrame.coerceIn(0, maxEnd - 1)
            val b = endFrame.coerceIn(a + 1, maxEnd)
            s.copy(workArea = WorkArea(a, b))
        }
    }

    /**
     * Range selection by row index, resolved against the current layer list.
     * The header gesture only knows row numbers; using its own snapshot of the
     * list made the selection jump to unrelated tracks once layers moved.
     */
    fun selectRangeByIndex(from: Int, to: Int) {
        val layers = _state.value.layers
        if (layers.isEmpty()) return
        val a = from.coerceIn(0, layers.lastIndex)
        val b = to.coerceIn(0, layers.lastIndex)
        selectRange(layers.subList(min(a, b), max(a, b) + 1).map { it.id })
    }

    /** Adds or removes one track from the selection (header multi-select). */
    fun toggleSelection(id: String) {
        _state.update { s ->
            val next = if (id in s.selectedIds) s.selectedIds - id else s.selectedIds + id
            s.copy(
                selectedIds = next,
                selectedId = if (id in next) id else next.lastOrNull(),
                trimArmedId = if (id in next) id else next.lastOrNull(),
            )
        }
    }

    fun isTrimArmed(id: String): Boolean = _state.value.trimArmedId == id

    fun deleteLayer(id: String) {
        pushUndo()
        val layer = _state.value.layers.firstOrNull { it.id == id }
        AppLog.app("Timeline: deleted layer ${layer?.name ?: id}")
        layer?.proxyPath?.let { runCatching { File(it).delete() } }
        _state.update { s ->
            s.copy(
                layers = s.layers.filterNot { it.id == id },
                selectedId = if (s.selectedId == id) null else s.selectedId,
                selectedIds = s.selectedIds - id,
                trimArmedId = if (s.trimArmedId == id) null else s.trimArmedId,
            )
        }
        audioEdited()
    }

    /** Deletes every track in the current selection (range or single). */
    fun deleteSelected() {
        pushUndo()
        val s = _state.value
        val ids = if (s.selectedIds.size > 1) s.selectedIds else setOfNotNull(s.selectedId)
        if (ids.isEmpty()) return
        s.layers.filter { it.id in ids }.forEach { layer ->
            AppLog.app("Timeline: deleted layer ${layer.name}")
            layer.proxyPath?.let { runCatching { File(it).delete() } }
        }
        _state.update {
            it.copy(
                layers = it.layers.filterNot { layer -> layer.id in ids },
                selectedId = null,
                selectedIds = emptySet(),
                trimArmedId = null,
            )
        }
        audioEdited()
    }

    /** Called when a move/trim gesture ends so the final bounds are logged. */
    fun commitLayerEdit(id: String) {
        val layer = _state.value.layers.firstOrNull { it.id == id } ?: return
        AppLog.app(
            "Timeline layer edited: ${layer.name} start=${layer.startFrame} " +
                "end=${layer.endFrame} len=${layer.lengthFrames} offset=${layer.offsetFrame}"
        )
    }

    private var lastSeekLogMs = 0L

    fun seek(frame: Int) {
        // A running fling must never overwrite an explicit seek: that was the
        // reason tapping near zero looked like the playhead jumped away again.
        flingJob?.cancel()
        flingJob = null
        if (_state.value.playing) pause()
        _state.update { it.copy(playhead = frame.coerceIn(0, max(it.projectEnd, 0))) }
        val now = System.currentTimeMillis()
        if (now - lastSeekLogMs >= 400) {
            lastSeekLogMs = now
            val s = _state.value
            AppLog.app(
                "Timeline seek: frame=${s.playhead} time=${(s.playhead * 1000.0 / s.fps).toLong()}ms"
            )
        }
    }

    fun moveLayer(id: String, newStart: Int) {
        _state.update { s ->
            s.copy(layers = s.layers.map { layer ->
                if (layer.id != id) layer
                else {
                    val start = newStart.coerceAtLeast(0)
                    val length = layer.lengthFrames
                    layer.copy(startFrame = start, endFrame = start + length)
                }
            })
        }
        audioEdited()
    }

    /** Moves several tracks at once (range selection dragged on the canvas). */
    fun moveLayers(starts: Map<String, Int>) {
        if (starts.isEmpty()) return
        _state.update { s ->
            s.copy(layers = s.layers.map { layer ->
                val newStart = starts[layer.id] ?: return@map layer
                val start = newStart.coerceAtLeast(0)
                val length = layer.lengthFrames
                layer.copy(startFrame = start, endFrame = start + length)
            })
        }
        audioEdited()
    }

    /** Reorders the layer stack: index 0 is the topmost layer. */
    fun reorderLayer(fromIndex: Int, toIndex: Int) {
        _state.update { s ->
            if (fromIndex !in s.layers.indices || toIndex !in s.layers.indices || fromIndex == toIndex) {
                return@update s
            }
            val reordered = s.layers.toMutableList()
            val moved = reordered.removeAt(fromIndex)
            reordered.add(toIndex, moved)
            AppLog.app("Timeline: layer order $fromIndex -> $toIndex (${moved.name})")
            s.copy(layers = reordered)
        }
    }

    fun trimStart(id: String, newStart: Int) {
        _state.update { s ->
            s.copy(layers = s.layers.map { layer ->
                if (layer.id != id) layer
                else {
                    val adjustment = layer.datamosh != null
                    // Adjustment layers have no source media: they can be
                    // extended to the left freely.
                    val minStart = if (adjustment) 0 else max(0, layer.startFrame - layer.offsetFrame)
                    val start = newStart.coerceIn(minStart, layer.endFrame - 1)
                    val offset = if (adjustment) {
                        layer.offsetFrame
                    } else {
                        layer.offsetFrame + (start - layer.startFrame)
                    }
                    layer.copy(startFrame = start, offsetFrame = offset)
                }
            })
        }
        audioEdited()
    }

    fun trimEnd(id: String, newEnd: Int) {
        _state.update { s ->
            s.copy(layers = s.layers.map { layer ->
                if (layer.id != id) layer
                else {
                    val maxEnd = if (layer.datamosh != null) {
                        layer.startFrame + 1_000_000
                    } else {
                        layer.startFrame + (layer.sourceFrames - layer.offsetFrame)
                    }
                    val end = newEnd.coerceIn(layer.startFrame + 1, max(maxEnd, layer.startFrame + 1))
                    layer.copy(endFrame = end)
                }
            })
        }
        audioEdited()
    }

    /** Cuts the layer in two at the playhead, keeping source continuity. */
    fun splitLayerAtPlayhead(id: String) {
        val s = _state.value
        val layer = s.layers.firstOrNull { it.id == id } ?: return
        val at = s.playhead
        if (at <= layer.startFrame || at >= layer.endFrame) return
        val left = layer.copy(endFrame = at)
        val right = layer.copy(
            id = UUID.randomUUID().toString(),
            startFrame = at,
            offsetFrame = layer.offsetFrame + (at - layer.startFrame),
        )
        AppLog.app("Timeline: split ${layer.name} at frame $at")
        _state.update { st ->
            val out = mutableListOf<TimelineLayer>()
            // After Effects puts the new right-hand part above the original.
            st.layers.forEach { if (it.id == id) { out += right; out += left } else out += it }
            st.copy(
                layers = out,
                selectedId = right.id,
                selectedIds = setOf(right.id),
                trimArmedId = right.id,
            )
        }
        audioEdited()
    }

    // --------------------------------------------------------------- playback

    private var flingJob: Job? = null

    /** A drag/scrub started: stop playback and any running inertia. */
    fun beginScrub() {
        flingJob?.cancel()
        flingJob = null
        if (_state.value.playing) pause()
    }

    /** Inertial scrolling after a drag, in timeline frames per second. */
    fun fling(framesPerSecond: Float) {
        flingJob?.cancel()
        flingJob = null
        if (_state.value.playing || abs(framesPerSecond) < 2f) return
        flingJob = viewModelScope.launch {
            var velocity = framesPerSecond
            var remainder = 0f
            while (isActive && !_state.value.playing && abs(velocity) > 1f) {
                delay(16)
                // Playback or an explicit seek may have started while this
                // job was suspended; do not move the playhead underneath it.
                if (_state.value.playing) break
                remainder += velocity * 0.016f
                val whole = remainder.toInt()
                if (whole != 0) {
                    remainder -= whole
                    val end = max(_state.value.projectEnd, 0)
                    _state.update {
                        it.copy(playhead = (it.playhead + whole).coerceIn(0, end))
                    }
                }
                velocity *= 0.93f
            }
        }
    }

    fun togglePlayback() {
        if (_state.value.playing) pause() else play()
    }

    fun toggleLoopPlayback() {
        val next = !_state.value.loopPlayback
        _state.update { it.copy(loopPlayback = next) }
        // Survives leaving the app.
        runCatching {
            (getApplication<Application>() as RifeVkApplication).settings.update {
                it.copy(timelineLoopPlayback = next)
            }
        }
    }

    fun play() {
        if (_state.value.layers.isEmpty()) return
        flingJob?.cancel()
        flingJob = null
        if (_state.value.playhead >= _state.value.workEnd ||
            _state.value.playhead < _state.value.workStart
        ) {
            _state.update { it.copy(playhead = it.workStart) }
        }
        val start = _state.value
        val startAudioLayer = audioLayerAt(start.playhead)
        AppLog.app(
            "Timeline play from frame ${start.playhead} (fps=${start.fps}, " +
                "audio=${startAudioLayer?.name ?: "none"})"
        )
        _state.update { it.copy(playing = true) }
        requestAudioFocus()
        syncAudio(forceRestart = true)
        requestPreview(playing = true)
        playJob?.cancel()
        playJob = viewModelScope.launch {
            val fps = start.fps.coerceIn(1.0, 240.0)
            var startFrame = start.playhead
            var startNs = System.nanoTime()
            var lastFrame = startFrame
            var audioLayerPath = audioLayerAt(startFrame)?.path
            var audioLayerId = audioLayerAt(startFrame)?.id
            var prefetchedPath: String? = null

            val initialAudio = audioLayerAt(startFrame)
            val initialVideo = videoLayerAt(startFrame)
            // When the video carries its own audio, hold the picture until
            // that audio has finished seeking. The audio clock becomes the
            // master, so picture and sound cannot drift apart.
            var waitForAudio = initialAudio != null && initialVideo != null &&
                initialAudio.id == initialVideo.id
            var waitDeadlineNs = startNs + 900_000_000L
            var lastAudioPos = -1
            var lastAudioPosNs = startNs

            while (isActive && _state.value.playing) {
                val now = System.nanoTime()
                val end = _state.value.workEnd
                val videoLayer = videoLayerAt(lastFrame)
                val audioLayer = audioLayerAt(lastFrame)
                val sameLayerAudio = videoLayer != null && audioLayer != null &&
                    audioLayer.id == videoLayer.id

                if (waitForAudio) {
                    val ready = sameLayerAudio && audioPath == audioLayer?.path &&
                        !audioSeeking &&
                        runCatching { audioPlayer?.isPlaying == true }.getOrDefault(false)
                    if (ready || !sameLayerAudio || now > waitDeadlineNs) {
                        // Audio prepare/seek took wall-clock time. Restart the
                        // clock at the frame the user chose (or the current
                        // frame when crossing a clip boundary). Never rebase
                        // to MediaPlayer.currentPosition here: it can still
                        // report the old position for a moment, which used to
                        // pull the picture backwards right after pressing play.
                        startFrame = lastFrame
                        startNs = System.nanoTime()
                        lastAudioPos = runCatching {
                            audioPlayer?.currentPosition ?: -1
                        }.getOrDefault(-1)
                        lastAudioPosNs = startNs
                        requestPreview(playing = true)
                        AppLog.app(
                            "Timeline clock reset at frame $lastFrame (audio ready=$ready)"
                        )
                        waitForAudio = false
                    } else {
                        delay(5)
                        continue
                    }
                }

                var frame = startFrame +
                    ((now - startNs) * fps / 1_000_000_000.0).toInt()
                if (sameLayerAudio && audioPath == audioLayer?.path && !audioSeeking &&
                    videoLayer != null
                ) {
                    val pos = runCatching {
                        audioPlayer?.takeIf { it.isPlaying }?.currentPosition
                    }.getOrNull()
                    if (pos != null) {
                        val mapped = videoLayer.startFrame - videoLayer.offsetFrame +
                            (pos * fps / 1000.0).roundToInt()
                        if (mapped >= videoLayer.startFrame && mapped < videoLayer.endFrame) {
                            if (pos != lastAudioPos) {
                                lastAudioPos = pos
                                lastAudioPosNs = now
                            }
                            // If the position stops moving the track ended or
                            // the player stalled; let the wall clock continue.
                            // Also never let a briefly stale audio position
                            // pull the picture backwards during playback.
                            if (now - lastAudioPosNs < 400_000_000L && mapped >= lastFrame) {
                                frame = mapped
                            }
                        }
                    }
                }
                if (frame < lastFrame) frame = lastFrame

                if (frame >= end) {
                    if (_state.value.loopPlayback && end > _state.value.workStart) {
                        // Repeat inside the work area: restart the clock at
                        // its beginning instead of stopping.
                        val from = _state.value.workStart
                        _state.update { it.copy(playhead = from) }
                        lastFrame = from
                        startFrame = from
                        startNs = System.nanoTime()
                        requestPreview(playing = true)
                        syncAudio(forceRestart = true)
                        continue
                    }
                    _state.update { it.copy(playhead = end, playing = false) }
                    audioPlayer?.takeIf { it.isPlaying }?.pause()
                    abandonAudioFocus()
                    requestPreview(playing = false)
                    break
                }
                if (frame != lastFrame) {
                    _state.update { it.copy(playhead = frame) }
                    lastFrame = frame
                    // Push the frame straight to the decoder: waiting for
                    // Compose to notice the playhead would add a full
                    // recomposition of latency to every frame.
                    requestPreview(playing = true)
                    // Open the next clip's decoder before the cut so the
                    // picture does not stall on it.
                    nextVideoLayerAfter(frame)?.let { nextLayer ->
                        val distance = nextLayer.startFrame - frame
                        if (distance in 1..(fps * 1.5).roundToInt() &&
                            nextLayer.path != prefetchedPath
                        ) {
                            prefetchedPath = nextLayer.path
                            previewPrefetch.trySend(nextLayer.path)
                        }
                    }
                    val layer = audioLayerAt(frame)
                    // Compare the layer, not just the file: after a split the
                    // two parts share the same path but have different source
                    // offsets, so the audio must re-sync when crossing the cut.
                    if (layer?.id != audioLayerId) {
                        audioLayerId = layer?.id
                        audioLayerPath = layer?.path
                        syncAudio(forceRestart = true)
                        val nextVideo = videoLayerAt(frame)
                        waitForAudio =
                            layer != null && nextVideo != null && layer.id == nextVideo.id
                        if (waitForAudio) {
                            // Do not stall the picture for long when the next
                            // clip's audio is still preparing (a cut between
                            // two videos froze playback for up to 900 ms).
                            waitDeadlineNs = System.nanoTime() + 120_000_000L
                            lastAudioPos = -1
                        }
                    }
                }
                val nextNs = startNs +
                    (((frame + 1 - startFrame) * 1_000_000_000.0) / fps).toLong()
                val waitMs = ((nextNs - System.nanoTime()) / 1_000_000L).coerceIn(1L, 8L)
                delay(waitMs)
            }
        }
    }

    fun pause() {
        if (_state.value.playing) AppLog.app("Timeline pause at frame ${_state.value.playhead}")
        _state.update { it.copy(playing = false) }
        playJob?.cancel()
        audioGeneration++
        audioSeekTarget = -1
        audioPlayer?.takeIf { it.isPlaying }?.pause()
        abandonAudioFocus()
    }

    private fun audioLayerAt(playhead: Int): TimelineLayer? =
        _state.value.layers.firstOrNull {
            it.hasAudio && it.kind == TimelineLayerKind.AUDIO && playhead >= it.startFrame && playhead < it.endFrame
        } ?: _state.value.layers.firstOrNull {
            it.hasAudio && it.kind == TimelineLayerKind.VIDEO && playhead >= it.startFrame && playhead < it.endFrame
        }

    private fun localMs(layer: TimelineLayer, playhead: Int): Int =
        (((playhead - layer.startFrame + layer.offsetFrame) * 1000.0) / _state.value.fps)
            .toInt().coerceAtLeast(0)

    private var audioGeneration = 0
    private var audioSeeking = false
    private var audioSeekTarget = -1

    private fun requestAudioFocus() {
        if (audioFocusGranted) return
        val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener { change ->
                viewModelScope.launch(Dispatchers.Main) {
                    when (change) {
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            AppLog.native("Audio: focus gained")
                            audioPlayer?.setVolume(1f, 1f)
                            val player = audioPlayer
                            if (_state.value.playing && player != null && !player.isPlaying &&
                                !audioSeeking
                            ) {
                                startAudio(player)
                            }
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            AppLog.native("Audio: focus ducked")
                            audioPlayer?.setVolume(0.2f, 0.2f)
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            AppLog.native("Audio: focus lost ($change)")
                            pause()
                        }
                    }
                }
            }
            .build()
            .also { audioFocusRequest = it }
        audioFocusGranted =
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        AppLog.native("Audio: focus ${if (audioFocusGranted) "granted" else "denied"}")
    }

    private fun abandonAudioFocus() {
        if (!audioFocusGranted) return
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        audioFocusGranted = false
        AppLog.native("Audio: focus released")
    }

    private fun startAudio(player: MediaPlayer) {
        if (!_state.value.playing) {
            runCatching { player.pause() }
            return
        }
        runCatching { player.start() }
            .onSuccess {
                AppLog.native(
                    "Audio: playing at ${runCatching { player.currentPosition }.getOrDefault(-1)}ms"
                )
            }
            .onFailure {
                AppLog.native("Audio: start failed (${it.message})")
                _state.update { s ->
                    s.copy(status = "Audio unavailable: ${it.message ?: "decoder error"}")
                }
                releaseAudio()
            }
    }

    private fun syncAudio(forceRestart: Boolean = false) {
        val s = _state.value
        if (!s.playing) {
            audioPlayer?.takeIf { it.isPlaying }?.pause()
            audioSeekTarget = -1
            return
        }
        val layer = audioLayerAt(s.playhead)
        if (layer == null) {
            audioPlayer?.takeIf { it.isPlaying }?.pause()
            audioSeekTarget = -1
            return
        }
        val target = localMs(layer, s.playhead)
        val player = audioPlayer
        if (player == null || audioPath != layer.path) {
            if (audioPreparingPath != layer.path) prepareAudio(layer)
            return
        }
        val gain = (layer.volume.coerceIn(0, 400) / 100f)
        runCatching { player.setVolume(gain, gain) }
        if (forceRestart || (!player.isPlaying && !audioSeeking)) {
            // Never start the player at whatever position it happens to
            // hold: always seek to the current playhead first.
            audioSeekTarget = target
            performAudioSeek()
        }
    }

    /**
     * A layer was moved/trimmed/deleted. Any prepared audio position is stale,
     * so force the next start (or the current playback) to seek again.
     */
    private fun audioEdited() {
        if (!_state.value.playing) {
            audioSeekTarget = -1
            return
        }
        val layer = audioLayerAt(_state.value.playhead)
        if (layer == null) {
            audioPlayer?.takeIf { it.isPlaying }?.pause()
            audioSeekTarget = -1
            return
        }
        if (audioPath != layer.path) {
            syncAudio()
        } else {
            audioSeekTarget = localMs(layer, _state.value.playhead)
            performAudioSeek()
        }
    }

    /**
     * Seek the audio player without glitching: one seek in flight at a time,
     * always collapsed to the newest target, and playback resumes only once
     * the seek has completed.
     */
    private fun performAudioSeek() {
        val player = audioPlayer ?: return
        if (audioSeeking) return
        val target = audioSeekTarget
        if (target < 0) return
        audioSeekTarget = -1
        val position = runCatching { player.currentPosition }.getOrDefault(-1)
        if (abs(position - target) <= 1) {
            startAudio(player)
            return
        }
        audioSeeking = true
        AppLog.native("Audio: seek ${position}ms -> ${target}ms")
        player.setOnSeekCompleteListener { mp ->
            mp.setOnSeekCompleteListener(null)
            audioSeeking = false
            if (audioSeekTarget >= 0) {
                performAudioSeek()
            } else {
                AppLog.native("Audio: seek done at ${mp.currentPosition}ms")
                startAudio(mp)
            }
        }
        runCatching {
            // A freshly prepared player is in the Prepared state, where
            // pause() is illegal. Only pause when it is really playing, then
            // seekTo() is valid in every ready state.
            if (player.isPlaying) player.pause()
            // The default seek rounds to the previous sync point, which can be
            // a whole GOP behind. Closest-frame seeking keeps audio lined up
            // with the frame the user actually chose.
            player.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST)
        }.onFailure {
            AppLog.native("Audio: seek failed (${it.message})")
            player.setOnSeekCompleteListener(null)
            audioSeeking = false
            releaseAudio()
        }
    }

    private fun prepareAudio(layer: TimelineLayer) {
        AppLog.native("Audio: preparing ${layer.name} (${layer.hasAudio})")
        audioPreparingPath = layer.path
        val generation = ++audioGeneration
        audioPlayer?.release()
        audioPlayer = null
        audioPath = null
        audioSeeking = false
        viewModelScope.launch(Dispatchers.IO) {
            val player = MediaPlayer()
            val failure = runCatching {
                player.setAudioAttributes(audioAttributes)
                player.setVolume(
                    (layer.volume.coerceIn(0, 400) / 100f),
                    (layer.volume.coerceIn(0, 400) / 100f),
                )
                player.setOnErrorListener { _, what, extra ->
                    AppLog.native("Audio: MediaPlayer error $what/$extra")
                    _state.update { s ->
                        s.copy(status = "Audio error ($what/$extra)")
                    }
                    releaseAudio()
                    true
                }
                player.setDataSource(layer.path)
                player.prepare()
            }.exceptionOrNull()
            if (failure != null) {
                AppLog.native("Audio: prepare failed for ${layer.name}: ${failure.message}")
                player.release()
            }
            withContext(Dispatchers.Main) {
                audioPreparingPath = null
                if (failure != null) {
                    _state.update { s ->
                        s.copy(
                            status = "Audio unavailable: ${failure.message ?: "cannot open audio"}"
                        )
                    }
                    return@withContext
                }
                if (generation != audioGeneration || !_state.value.playing) {
                    player.release()
                    return@withContext
                }
                // The layer may have been moved/trimmed while the player was
                // preparing. Never used the stale snapshot captured when
                // preparation started: recompute the target from the current
                // layer, otherwise audio lags behind the picture.
                val fresh = _state.value.layers.firstOrNull { it.id == layer.id }
                val currentAudio = audioLayerAt(_state.value.playhead)
                if (fresh == null || currentAudio?.id != fresh.id) {
                    AppLog.native("Audio: layer changed while preparing, resyncing")
                    player.release()
                    syncAudio()
                    return@withContext
                }
                audioPlayer = player
                audioPath = fresh.path
                // Preparation may have taken a while: start from where the
                // playhead is *now*, not where it was when the file was opened.
                audioSeekTarget = localMs(fresh, _state.value.playhead)
                AppLog.native(
                    "Audio: ready (${player.duration}ms), syncing to ${audioSeekTarget}ms"
                )
                performAudioSeek()
            }
        }
    }

    private fun releaseAudio() {
        audioPreparingPath = null
        audioGeneration++
        audioPlayer?.release()
        audioPlayer = null
        audioPath = null
        abandonAudioFocus()
    }

    fun clearStatus() = _state.update { it.copy(status = null) }

    override fun onCleared() {
        releaseAudio()
        retriever?.release()
        retriever = null
        closePreviewSession()
        super.onCleared()
    }
}
