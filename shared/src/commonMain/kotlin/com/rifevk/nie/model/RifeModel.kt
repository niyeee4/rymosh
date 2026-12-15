package com.rifevk.nie.shared.model

import kotlinx.serialization.Serializable

/**
 * Models bundled with the app. The directory names match the ncnn model folders
 * from nihui/rife-ncnn-vulkan.
 */
@Serializable
enum class RifeModel(
    val id: String,
    val dirName: String,
    val label: String,
    val description: String,
    val versionTag: String,
) {
    // Only 4.6 is bundled right now. The selection UI stays in place so more
    // models can be added later without touching the screens.
    RIFE_46(
        id = "rife-v4.6",
        dirName = "rife-v4.6",
        label = "RIFE 4.6",
        description = "Best quality, supports any multiplier",
        versionTag = "v4",
    );

    /** Only RIFE 4.x understands arbitrary timesteps. */
    val supportsAnyFactor: Boolean get() = versionTag == "v4"
}

@Serializable
enum class InterpolationFactor(val value: Int, val label: String) {
    X2(2, "2×"),
    X4(4, "4×"),
    X6(6, "6×"),
    X8(8, "8×");

    companion object {
        fun fromValue(value: Int): InterpolationFactor =
            entries.firstOrNull { it.value == value } ?: X2
    }
}
