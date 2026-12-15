package com.rifevk.nie.core

/**
 * A model shown in the picker: either the bundled RIFE 4.6 or a user-imported
 * model folder (zip import). [dirName] is the folder name and doubles as the
 * display name for custom models.
 */
data class ModelEntry(
    val id: String,
    val dirName: String,
    val label: String,
    val description: String,
    val versionTag: String, // v4 | v2 | v1
    val custom: Boolean = false,
) {
    val supportsAnyFactor: Boolean get() = versionTag == "v4"

    /**
     * Name passed to the native RIFE loader. The C++ code only sniffs
     * "rife-v4" / "rife-v2" / "rife-v3" substrings to pick the architecture.
     */
    val nativeName: String
        get() = when {
            !custom -> dirName
            versionTag == "v4" -> "rife-v4-$dirName"
            versionTag == "v2" -> "rife-v2-$dirName"
            else -> "rife-custom-$dirName"
        }

    companion object {
        val BuiltIn46 = ModelEntry(
            id = "rife-v4.6",
            dirName = "rife-v4.6",
            label = "RIFE 4.6",
            description = "",
            versionTag = "v4",
            custom = false,
        )
    }
}
