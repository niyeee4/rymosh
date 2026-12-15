package com.rifevk.nie.shared

import com.rifevk.nie.shared.model.JobConfig
import com.rifevk.nie.shared.model.RifeModel
import com.rifevk.nie.shared.util.Fmt
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SharedModelTest {
    @Test
    fun jobConfigUsesCamelCaseKeysForTheRustBridge() {
        val encoded = Json { encodeDefaults = true }.encodeToString(
            JobConfig.serializer(),
            JobConfig(
                inputPath = "/cache/source.mp4",
                outputName = "clip",
                tempDir = "/cache/job",
                modelDir = "/files/models/rife-v4.6",
                outputPath = "/Movies/rifevulkan/clip_x2.mp4",
            ),
        )
        listOf(
            "\"inputPath\"", "\"outputName\"", "\"tempDir\"", "\"modelDir\"",
            "\"outputPath\"", "\"modelId\"", "\"keepAudio\"", "\"gpuId\"",
        ).forEach { key -> assertTrue(encoded.contains(key), "missing $key in $encoded") }
    }

    @Test
    fun rife46SupportsEveryMultiplier() {
        assertTrue(RifeModel.RIFE_46.supportsAnyFactor)
    }

    @Test
    fun formattingHelpers() {
        assertEquals("1:05", Fmt.duration(65_000))
        assertEquals("1:02:03", Fmt.duration(3_723_000))
        assertEquals("1.5 KB", Fmt.bytes(1536))
        assertEquals("29.97 fps", Fmt.fps(30000, 1001))
    }
}
