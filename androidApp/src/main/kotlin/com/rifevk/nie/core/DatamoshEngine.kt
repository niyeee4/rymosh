package com.rifevk.nie.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToLong

/**
 * Runs the bundled FFglitch tools (ffgac = ffmpeg fork, ffedit = motion vector
 * editor with QuickJS). The binaries ship as lib*.so so Android extracts them
 * to nativeLibraryDir, where they are executable.
 *
 * The workflow follows the Datamosh 2 After Effects plugin: prime the source
 * as MPEG-4 Part 2 with forced motion vectors, export the donor motion
 * vectors, run a QuickJS glitch script that blends them into the receiver,
 * then bake the result back to a normal video.
 */
class DatamoshEngine(private val context: Context) {

    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)
    private val ffgac = File(nativeDir, "libffgac.so")
    private val ffedit = File(nativeDir, "libffedit.so")

    val isAvailable: Boolean
        get() = ffgac.isFile && ffedit.isFile

    data class SwapPair(
        val receiverStartFrame: Int,
        val receiverLength: Int,
        val donorStartFrame: Int,
        val donorLength: Int,
        val blend: Int,
        val fadeIn: Int,
        val fadeOut: Int,
        val holdFrames: Boolean = false,
        val injectFrames: Boolean = false,
    )

    private fun workDir(): File = File(context.cacheDir, "datamosh").apply { mkdirs() }

    /**
     * Starts an H.264 encoder that reads raw RGBA frames from stdin. The
     * caller writes width*height*4 bytes per frame and closes the stream.
     */
    fun startEncoder(
        width: Int,
        height: Int,
        fps: Double,
        crf: Int,
        preset: String,
        output: File,
    ): Process? {
        val command = listOf(
            ffgac.ensureExecutable().absolutePath, "-y", "-hide_banner",
            "-f", "rawvideo", "-pix_fmt", "rgba",
            "-s", "${width}x$height", "-r", rateArg(fps), "-i", "-",
            "-an",
            "-c:v", "libx264", "-preset", preset, "-crf", crf.toString(),
            "-pix_fmt", "yuv420p", "-movflags", "+faststart",
            output.absolutePath,
        )
        AppLog.native("Datamosh: ${command.joinToString(" ")}")
        return runCatching {
            ProcessBuilder(command)
                .directory(workDir())
                .redirectErrorStream(true)
                .start()
        }.getOrNull()
    }

    private fun File.ensureExecutable(): File = apply {
        if (!canExecute()) setExecutable(true, false)
    }

    private fun run(tool: File, args: List<String>): Boolean {
        val command = listOf(tool.ensureExecutable().absolutePath) + args
        AppLog.native("Datamosh: ${command.joinToString(" ")}")
        val process = try {
            ProcessBuilder(command)
                .directory(workDir())
                .redirectErrorStream(true)
                .start()
        } catch (t: Throwable) {
            AppLog.native("Datamosh: cannot start ${tool.name}: ${t.message}")
            return false
        }
        process.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                if (line.isNotBlank()) AppLog.native("Datamosh: $line")
            }
        }
        val code = process.waitFor()
        if (code != 0) AppLog.native("Datamosh: ${tool.name} exited with $code")
        return code == 0
    }

    /**
     * Primes a video (or a slice of it) as almost-all-P-frames MPEG-4 Part 2
     * with forced motion vectors, the raw material ffedit can rewrite.
     */
    fun prime(input: File, output: File, fps: Double, startSec: Double? = null): Boolean {
        val args = mutableListOf("-y", "-hide_banner")
        if (startSec != null) args += listOf("-ss", sec(startSec))
        args += listOf(
            "-i", input.absolutePath,
            "-an",
            "-mpv_flags", "nopimb+forcemv",
            "-qscale:v", "2",
            "-fcode", "7",
            "-g", "1000",
            "-vcodec", "mpeg4",
            "-f", "rawvideo",
            output.absolutePath,
        )
        if (!run(ffgac, args)) return false
        // Remux the elementary stream into a proper container. The raw m4v
        // demuxer has no reliable frame rate of its own, so state the comp
        // rate explicitly: without it the mp4 muxer falls back to 1200k tbn
        // and a 25 fps guess even when the packets are 23.976.
        val remuxed = File(output.parentFile, output.nameWithoutExtension + "_c.mp4")
        val ok = run(
            ffgac,
            listOf(
                "-y", "-hide_banner",
                "-r", rateArg(fps),
                "-i", output.absolutePath,
                "-c", "copy", remuxed.absolutePath,
            ),
        )
        if (ok) {
            output.delete()
            remuxed.renameTo(output)
        }
        return ok
    }

    /** Exports every frame's motion vectors as JSON (ffedit -f mv:0 -e). */
    fun exportMotionVectors(primed: File, output: File): Boolean = run(
        ffedit,
        listOf(
            "-hide_banner",
            "-i", primed.absolutePath,
            "-f", "mv:0",
            "-e", output.absolutePath,
        ),
    )

    /** Rewrites the motion vectors of [primed] with a QuickJS glitch script. */
    fun mosh(primed: File, script: File, output: File): Boolean = run(
        ffedit,
        listOf(
            "-y", "-hide_banner",
            "-i", primed.absolutePath,
            "-f", "mv",
            "-s", script.absolutePath,
            "-o", output.absolutePath,
        ),
    )

    data class HoldCut(
        val atFrame: Int,
        val copies: Int,
        val inject: Boolean,
        val rangeFrames: Int,
    )

    /**
     * Applies hold/inject on the *encoded* primed stream, exactly like the
     * original Datamosh pipeline. Splitting and concatenating compressed
     * packets keeps the held frame's original P-frame deltas: a hold that
     * starts on the I-frame stays a real freeze, while a hold on a P-frame
     * keeps the glitch motion the mosh step expects. Duplicating decoded
     * frames instead would turn every hold into a zero-MV still and change the
     * effect (or look like a frozen/stuttering clip).
     */
    fun holdPrimed(
        primed: File,
        output: File,
        holds: List<HoldCut>,
        fps: Double,
        totalFrames: Int,
    ): Boolean {
        val safeTotal = totalFrames.coerceAtLeast(1)
        if (holds.isEmpty()) {
            return run(
                ffgac,
                listOf(
                    "-y", "-hide_banner", "-i", primed.absolutePath,
                    "-c", "copy", "-copyinkf", output.absolutePath,
                ),
            )
        }
        val work = File(output.parentFile, "hf_${System.nanoTime()}").apply { mkdirs() }
        val parts = mutableListOf<File>()
        var cursor = 0
        var index = 0

        fun plain(from: Int, to: Int?): Boolean {
            val a = from.coerceIn(0, safeTotal)
            val b = to?.coerceIn(a, safeTotal)
            if (b != null && b <= a) return true
            val part = File(work, "seg_${index++}.mp4")
            if (!splitPrimed(primed, part, a, b?.minus(a) ?: -1, fps, exactFrame = false)) return false
            parts += part
            return true
        }

        for (hold in holds.sortedBy { it.atFrame }) {
            val at = hold.atFrame.coerceIn(cursor, safeTotal)
            if (at >= safeTotal) break
            if (!plain(cursor, at)) {
                work.deleteRecursively()
                return false
            }
            val held = File(work, "hold_${index++}.mp4")
            if (!splitPrimed(primed, held, at, 1, fps, exactFrame = true)) {
                work.deleteRecursively()
                return false
            }
            repeat(hold.copies.coerceAtLeast(1)) { parts += held }
            cursor = if (hold.inject) at
            else (at + hold.rangeFrames.coerceAtLeast(1)).coerceAtMost(safeTotal)
        }
        // Copy the remainder. When a hold ends exactly at the end there is
        // nothing left: an empty trailing segment in the concat list can
        // make the demuxer drop the last frame.
        if (cursor < safeTotal && !plain(cursor, null)) {
            work.deleteRecursively()
            return false
        }
        if (parts.isEmpty()) {
            work.deleteRecursively()
            return false
        }
        val list = File(work, "hf_list.txt")
        list.writeText(
            parts.joinToString("\n") { "file '${it.absolutePath.replace("'", "'\\''")}'" } + "\n",
        )
        val ok = run(
            ffgac,
            listOf(
                "-y", "-hide_banner",
                "-f", "concat", "-safe", "0", "-i", list.absolutePath,
                "-c", "copy", "-copyinkf", output.absolutePath,
            ),
        )
        AppLog.native(
            "Datamosh: hold surgery ${if (ok) "ok" else "failed"} " +
                "(${parts.size} segments, ${holds.size} cuts)",
        )
        work.deleteRecursively()
        return ok
    }

    private fun splitPrimed(
        input: File,
        output: File,
        startFrame: Int,
        frames: Int,
        fps: Double,
        exactFrame: Boolean,
    ): Boolean {
        // The original pipeline seeks 50us before the frame boundary so the
        // packet at that boundary is included instead of the previous one.
        val startUs = (
            (startFrame * 1_000_000.0 / fps).roundToLong() - 50L
            ).coerceAtLeast(0L)
        val args = mutableListOf(
            "-y", "-hide_banner",
            "-i", input.absolutePath,
            "-vcodec", "copy", "-copyinkf",
            "-ss", "${startUs}us",
        )
        if (exactFrame) {
            args += listOf(
                "-t", String.format(java.util.Locale.US, "%.9f", 1.0 / fps),
            )
        } else if (frames > 0) {
            args += listOf("-vframes", frames.toString())
        }
        args += output.absolutePath
        return run(ffgac, args)
    }

    /** Re-encodes a moshed file to a normal H.264 video, optionally with audio. */
    fun bake(
        video: File,
        output: File,
        fps: Double,
        crf: Int,
        preset: String,
        audio: File? = null,
        copyVideo: Boolean = false,
        trimStartFrames: Int = 0,
        trimEndFrames: Int = 0,
        durationSec: Double = 0.0,
    ): Boolean {
        val args = mutableListOf(
            "-y", "-hide_banner", "-err_detect", "ignore_err",
            "-r", rateArg(fps), "-i", video.absolutePath,
        )
        val trimming = !copyVideo && (trimStartFrames > 0 || trimEndFrames > 0)
        if (audio != null) {
            args += listOf("-i", audio.absolutePath, "-map", "0:v:0", "-map", "1:a:0")
            val audioFilter = buildString {
                if (trimming) {
                    val end =
                        if (trimEndFrames > 0) ":end=${num(trimEndFrames / fps)}" else ""
                    append("atrim=start=${num(trimStartFrames / fps)}$end,")
                    append("asetpts=PTS-STARTPTS,")
                }
                // Pad to the exact expected length: apad + -shortest either
                // ignored the video end or truncated the video when the audio
                // came out short.
                if (durationSec > 0.0) {
                    append("apad=whole_dur=${num(durationSec)}")
                } else {
                    append("apad")
                }
            }
            args += listOf("-af", audioFilter, "-c:a", "aac", "-b:a", "320k")
        } else {
            args += listOf("-map", "0:v:0", "-an")
        }
        // A datamosh preview renders one pre-roll frame so the first held
        // frame is a P-frame; drop it here so the clip starts exactly where
        // the effect layer starts. A Work area export trims to its range.
        if (trimming) {
            val end = if (trimEndFrames > 0) ":end_frame=$trimEndFrames" else ""
            args += listOf(
                "-vf", "trim=start_frame=$trimStartFrames$end,setpts=PTS-STARTPTS",
            )
        }
        // The mosh output already carries one PTS per frame. Re-filtering it
        // with fps= can duplicate the last frame (a freeze at the end) when
        // the container timebase does not divide the frame rate exactly.
        if (copyVideo) {
            args += listOf("-c:v", "copy")
        } else {
            args += listOf(
                "-c:v", "libx264",
                "-preset", preset,
                "-crf", crf.toString(),
                "-pix_fmt", "yuv420p",
            )
        }
        args += listOf("-fps_mode", "passthrough", "-movflags", "+faststart", output.absolutePath)
        return run(ffgac, args)
    }

    /** Runs a filter graph and encodes the mapped video output. */
    fun filterVideo(
        input: File,
        output: File,
        graph: String,
        label: String,
        fps: Double,
        crf: Int,
        preset: String,
    ): Boolean = run(
        ffgac,
        listOf(
            "-y", "-hide_banner", "-i", input.absolutePath,
            "-filter_complex", graph,
            "-map", "[$label]",
            "-an",
            // The graph already produces exactly one tick per frame. Keeping
            // passthrough here made some encoders reject the 1/fps timebase
            // and drop the entire output, so let the encoder normalise to the
            // comp rate.
            "-r", rateArg(fps),
            "-c:v", "libx264", "-preset", preset, "-crf", crf.toString(),
            "-pix_fmt", "yuv420p",
            output.absolutePath,
        ),
    )

    /** Runs a filter graph and encodes the mapped audio output at 48 kHz. */
    fun filterAudio(
        input: File,
        output: File,
        graph: String,
        label: String,
    ): Boolean = run(
        ffgac,
        listOf(
            "-y", "-hide_banner", "-i", input.absolutePath,
            "-filter_complex", graph,
            "-map", "[$label]",
            "-c:a", "aac", "-b:a", "320k", "-ar", "48000",
            output.absolutePath,
        ),
    )

    /** Builds the audio track of the timeline from the audio-bearing layers. */
    fun buildAudio(
        sources: List<AudioSource>,
        durationSec: Double,
        output: File,
    ): Boolean {
        if (sources.isEmpty()) return false
        val args = mutableListOf("-y", "-hide_banner")
        sources.forEach { args += listOf("-i", it.path) }
        val graph = StringBuilder()
        sources.forEachIndexed { index, source ->
            val offsetSec = source.offsetMs / 1000.0
            val lengthSec = maxOf(0.001, source.lengthMs / 1000.0)
            // Normalise rate/format first: mixing 32 kHz and 48 kHz sources
            // made amix emit non-monotonic timestamps and the m4a ended up
            // empty ("Queue input is backward in time").
            graph.append(
                "[$index:a]aresample=48000," +
                    "aformat=sample_fmts=fltp:channel_layouts=stereo," +
                    "atrim=start=${num(offsetSec)}:end=${num(offsetSec + lengthSec)}," +
                    "asetpts=PTS-STARTPTS," +
                    "volume=${num(source.volume.coerceIn(0, 400) / 100.0)}," +
                    "adelay=${source.startMs}|${source.startMs}[a$index];"
            )
        }
        if (sources.size == 1) {
            // Rebuild timestamps from the sample count so the muxer never
            // sees a gap or a backward jump.
            graph.append("[a0]asetpts=N/SR/TB[out]")
        } else {
            sources.indices.forEach { graph.append("[a${it}]") }
            graph.append(
                "amix=inputs=${sources.size}:duration=longest:normalize=1," +
                    "asetpts=N/SR/TB[out]"
            )
        }
        args += listOf(
            "-filter_complex", graph.toString(),
            "-map", "[out]",
            "-t", num(durationSec),
            "-c:a", "aac",
            "-b:a", "320k",
            "-ar", "48000",
            output.absolutePath,
        )
        return run(ffgac, args)
    }

    /**
     * Audio datamosh: inside every swap receiver the audio is replaced by the
     * donor audio, blended by [SwapPair.blend] and faded in/out with the same
     * fade values as the video.
     */
    fun glitchAudio(input: File, output: File, pairs: List<SwapPair>, fps: Double): Boolean {
        if (pairs.isEmpty()) {
            return run(ffgac, listOf("-y", "-hide_banner", "-i", input.absolutePath, "-c", "copy", output.absolutePath))
        }
        val chunks = buildList {
            var cursor = 0.0
            pairs.sortedBy { it.receiverStartFrame }.forEach { pair ->
                val rIn = pair.receiverStartFrame / fps
                val rOut = (pair.receiverStartFrame + pair.receiverLength) / fps
                val dIn = pair.donorStartFrame / fps
                if (rIn > cursor) add(Chunk.Plain(cursor, rIn))
                add(Chunk.Swap(rIn, rOut, dIn, pair.blend, pair.fadeIn / fps, pair.fadeOut / fps))
                cursor = maxOf(cursor, rOut)
            }
            add(Chunk.Plain(cursor, Double.MAX_VALUE))
        }
        val splitCount = chunks.size + chunks.count { it is Chunk.Swap }
        val graph = StringBuilder("[0:a]asplit=$splitCount")
        repeat(splitCount) { graph.append("[s$it]") }
        var splitIndex = 0
        chunks.forEachIndexed { index, chunk ->
            graph.append(";")
            when (chunk) {
                is Chunk.Plain -> {
                    graph.append(
                        "[s${splitIndex++}]atrim=start=${num(chunk.from)}" +
                            (if (chunk.to == Double.MAX_VALUE) "" else ":end=${num(chunk.to)}") +
                            ",asetpts=PTS-STARTPTS[c$index]"
                    )
                }
                is Chunk.Swap -> {
                    val length = maxOf(0.001, chunk.to - chunk.from)
                    val weight = (chunk.blend / 100.0).coerceIn(0.0, 1.0)
                    val fadeIn = chunk.fadeIn.coerceIn(0.0, length / 2)
                    val fadeOut = chunk.fadeOut.coerceIn(0.0, length / 2)
                    val recv = splitIndex++
                    val donor = splitIndex++
                    graph.append(
                        "[s$recv]atrim=start=${num(chunk.from)}:end=${num(chunk.to)}," +
                            "asetpts=PTS-STARTPTS,volume=${num(1.0 - weight)}[rv$index]"
                    )
                    graph.append(";")
                    graph.append(
                        "[s$donor]atrim=start=${num(chunk.donorFrom)}:end=${num(chunk.donorFrom + length)}," +
                            "asetpts=PTS-STARTPTS"
                    )
                    if (fadeIn > 0) graph.append(",afade=t=in:st=0:d=${num(fadeIn)}")
                    if (fadeOut > 0) {
                        graph.append(",afade=t=out:st=${num(length - fadeOut)}:d=${num(fadeOut)}")
                    }
                    graph.append(",volume=${num(weight)}[dv$index]")
                    graph.append(";[rv$index][dv$index]amix=inputs=2:duration=first:normalize=0[c$index]")
                }
            }
        }
        graph.append(";")
        chunks.indices.forEach { graph.append("[c$it]") }
        graph.append("concat=n=${chunks.size}:v=0:a=1[out]")
        return run(
            ffgac,
            listOf(
                "-y", "-hide_banner", "-i", input.absolutePath,
                "-filter_complex", graph.toString(),
                "-map", "[out]",
                "-c:a", "aac", "-b:a", "320k",
                output.absolutePath,
            ),
        )
    }

    /**
     * Single-layer MV module settings (the "Multiply" preset in Datamosh 2).
     * The layer itself is both the range and the source of the motion vectors;
     * the script scales them by intensity, gates by threshold, blends with the
     * original, accelerates over the module and optionally holds/injects.
     */
    data class MultiplyModule(
        val startFrame: Int,
        val lengthFrames: Int,
        val intensity: Int,
        val acceleration: Int,
        val blend: Int,
        val threshold: Int,
        val useMap: Boolean,
        val holdFrames: Boolean,
        val injectFrames: Boolean,
    )

    /**
     * Builds the QuickJS glitch script. [mvFrames] is the donor slice of the
     * exported motion vector JSON, aligned so its first frame maps to the
     * first receiver frame. [multiply] modules are appended after the swap
     * modules and run the MV preset from the Datamosh 2 glitch engine.
     */
    fun writeSwapScript(
        output: File,
        pairs: List<SwapPair>,
        mvFrames: Map<Int, JSONArray>,
        compWidth: Int,
        compHeight: Int,
        fps: Double,
        durationSec: Double,
        rangeStartFrame: Int = 0,
        multiply: List<MultiplyModule> = emptyList(),
    ): Boolean {
        val modules = JSONArray()
        val moduleMvData = JSONArray()
        pairs.forEachIndexed { index, pair ->
            val key = "swap$index"
            val module = JSONObject()
                .put("key", key)
                .put("label", "Swap")
                .put("timeIn", (pair.receiverStartFrame - rangeStartFrame) / fps)
                .put("duration", pair.receiverLength / fps)
                .put("colorIndex", index)
                .put(
                    "moshData",
                    JSONObject()
                        .put("useSwap", true)
                        .put("useMap", false)
                        .put("holdFrames", false)
                        .put("injectFrames", false)
                        .put("intensity", 50)
                        .put("acceleration", 0)
                        .put("blend", 0)
                        .put("threshold", 0)
                        .put(
                            "swap",
                            JSONObject()
                                .put("swapWI", pair.blend)
                                .put("swapFI", pair.fadeIn)
                                .put("swapFO", pair.fadeOut),
                        ),
                )
            modules.put(module)
            val frames = mvFrames[index] ?: JSONArray()
            moduleMvData.put(JSONObject().put("key", key).put("mvs", frames))
        }
        multiply.forEachIndexed { index, moduleConfig ->
            val key = "mul$index"
            val module = JSONObject()
                .put("key", key)
                .put("label", "Multiply")
                .put("timeIn", (moduleConfig.startFrame - rangeStartFrame) / fps)
                .put("duration", moduleConfig.lengthFrames / fps)
                .put("colorIndex", pairs.size + index)
                .put(
                    "moshData",
                    JSONObject()
                        .put("useSwap", false)
                        .put("useMap", moduleConfig.useMap)
                        .put("holdFrames", moduleConfig.holdFrames)
                        .put("injectFrames", moduleConfig.injectFrames)
                        .put("intensity", moduleConfig.intensity)
                        .put("acceleration", moduleConfig.acceleration)
                        .put("blend", moduleConfig.blend)
                        .put("threshold", moduleConfig.threshold)
                        .put(
                            "preset",
                            JSONObject()
                                .put("type", "default")
                                .put("value", "multiply")
                                .put("label", "Multiply")
                                .put("mv0", "inMV0*(intensity*4)")
                                .put("mv1", "inMV1*(intensity*4)"),
                        )
                        .put(
                            "swap",
                            JSONObject()
                                .put("swapWI", 0)
                                .put("swapFI", 0)
                                .put("swapFO", 0),
                        ),
                )
            modules.put(module)
        }
        val instructions = JSONObject()
            .put("accelThreshold", false)
            .put(
                "compData",
                JSONObject()
                    .put("size", JSONArray(listOf(compWidth, compHeight)))
                    .put("frameRate", fps)
                    .put("workAreaIn", 0.0)
                    .put("workAreaOut", durationSec)
                    .put("duration", durationSec),
            )
            .put("modules", modules)
            .put("moduleMVData", moduleMvData)
            .put("mapBlockData", JSONArray())
        val script = SCRIPT_TEMPLATE.replace("@@MOSH_INSTRUCTIONS@@", instructions.toString())
        return runCatching {
            output.writeText(script)
            true
        }.getOrDefault(false)
    }

    private sealed interface Chunk {
        data class Plain(val from: Double, val to: Double) : Chunk
        data class Swap(
            val from: Double,
            val to: Double,
            val donorFrom: Double,
            val blend: Int,
            val fadeIn: Double,
            val fadeOut: Double,
        ) : Chunk
    }

    companion object {
        private fun num(value: Double): String = String.format(java.util.Locale.US, "%.6f", value)
        private fun sec(value: Double): String = num(value)

        /**
         * Exact ffmpeg rate string. NTSC rates are rationals (24000/1001,
         * 30000/1001...), and passing the rounded decimal made every
         * timestamp drift by a tiny amount per frame. ffmpeg accepts the
         * fraction directly.
         */
        fun rateArg(fps: Double): String {
            ntscRate(fps)?.let { return it }
            return num(fps)
        }

        /** Timebase expression for settb, e.g. 1001/24000 for 23.976. */
        fun timebaseArg(fps: Double): String {
            val rate = ntscRate(fps) ?: return "1/${num(fps)}"
            val parts = rate.split("/")
            return "${parts[1]}/${parts[0]}"
        }

        private fun ntscRate(fps: Double): String? {
            val rates = listOf(
                "24000/1001" to 24000.0 / 1001.0,
                "30000/1001" to 30000.0 / 1001.0,
                "60000/1001" to 60000.0 / 1001.0,
                "120000/1001" to 120000.0 / 1001.0,
            )
            return rates.firstOrNull { kotlin.math.abs(it.second - fps) < 1e-3 }?.first
        }

        /**
         * Minimal swap-only port of the Datamosh 2 glitch engine. For every
         * frame inside a module the receiver motion vectors are blended with
         * the donor ones: swapWeight = blend * fadeIn * fadeOut.
         */
        private val SCRIPT_TEMPLATE = """
            var moshInstructions = JSON.parse(`@@MOSH_INSTRUCTIONS@@`);
            var frameNumber = 1;
            var currentModule;
            var frameIn, frameOut, frameDuration;
            var swapFI, swapFO, swapWI;
            var intensity, blend, oppBlend, acceleration, threshold, accelerate;
            var accelThreshold = moshInstructions.accelThreshold;
            var frameRate = moshInstructions.compData.frameRate;
            var workAreaIn = moshInstructions.compData.workAreaIn;

            export function glitch_frame(frame, number_of_frames, last_frame) {
                moshInstructions.modules.forEach(function (module) {
                    frameIn = Math.round(frameRate * module.timeIn - frameRate * workAreaIn);
                    frameOut = Math.round(frameRate * (module.duration + module.timeIn) - frameRate * workAreaIn);
                    frameDuration = frameOut - frameIn;
                    if (frameNumber >= frameIn && frameNumber <= frameOut) {
                        currentModule = module;
                        swapFI = module.moshData.swap.swapFI;
                        swapFO = module.moshData.swap.swapFO;
                        swapWI = module.moshData.swap.swapWI;
                        intensity = module.moshData.intensity * 0.01;
                        blend = module.moshData.blend > 100 ? 1 : module.moshData.blend * 0.01;
                        oppBlend = 1 - blend;
                        acceleration = module.moshData.acceleration * 0.1;
                        threshold = module.moshData.threshold;
                        accelerate = 1 + ((frameNumber - frameIn) / frameRate) * acceleration;
                        alterMVs(frame, module);
                    }
                });
                frameNumber++;
            }

            function alterMVs(frame, module) {
                frame["mv"]["overflow"] = "truncate";
                var mvs = frame["mv"];
                if (!mvs) return;
                var fwd_mvs = mvs["forward"];
                if (!fwd_mvs) return;
                for (var i = 0; i < fwd_mvs.length; i++) {
                    var row = fwd_mvs[i];
                    for (var j = 0; j < row.length; j++) {
                        effectMVs(row[j], i, j);
                    }
                }
            }

            function effectMVs(mv, i, j) {
                var inMV0 = mv[0];
                var inMV1 = mv[1];
                var mv0 = inMV0;
                var mv1 = inMV1;
                if (currentModule.moshData.useSwap) {
                    var fadeInFunction = swapFI > frameNumber - frameIn ? (frameNumber - frameIn) / swapFI : 1;
                    var fadeOutFunction = frameDuration - swapFO < frameNumber - frameOut
                        ? (frameDuration - (frameNumber - frameOut)) / swapFO
                        : 1;
                    var swapWeight = 0.01 * swapWI * fadeInFunction * fadeOutFunction;
                    var oppWeight = 1 - swapWeight;
                    moshInstructions.moduleMVData.forEach(function (mvObj) {
                        if (mvObj.key == currentModule.key) {
                            var index = frameNumber - frameIn + 1;
                            if (mvObj.mvs.length > index && mvObj.mvs[index].mv.forward) {
                                mv0 = mvObj.mvs[index].mv.forward[i][j][0] * swapWeight + inMV0 * oppWeight;
                                mv1 = mvObj.mvs[index].mv.forward[i][j][1] * swapWeight + inMV1 * oppWeight;
                            }
                        }
                    });
                } else {
                    // Datamosh 2 MV module, "multiply" preset.
                    var xyAverage = (Math.abs(inMV0) + Math.abs(inMV1)) / 2;
                    var accelThresholdMult = accelThreshold ? accelerate : 1;
                    if (
                        threshold == 0 ||
                        (Math.sign(threshold) == -1
                            ? xyAverage < Math.abs(threshold * accelThresholdMult)
                            : xyAverage > threshold * 2 - threshold * accelThresholdMult)
                    ) {
                        mv0 = inMV0 * (intensity * 4);
                        mv1 = inMV1 * (intensity * 4);
                        mv0 = mv0 * oppBlend + inMV0 * blend;
                        mv1 = mv1 * oppBlend + inMV1 * blend;
                        mv0 = inMV0 !== mv0 ? mv0 * accelerate : mv0;
                        mv1 = inMV1 !== mv1 ? mv1 * accelerate : mv1;
                    }
                }
                mv[0] = mv0;
                mv[1] = mv1;
            }
        """.trimIndent()
    }
}

data class AudioSource(
    val path: String,
    val startMs: Long,
    val offsetMs: Long,
    val lengthMs: Long,
    val volume: Int = 100,
)
