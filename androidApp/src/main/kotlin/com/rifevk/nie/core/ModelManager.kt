package com.rifevk.nie.core

import android.content.Context
import android.net.Uri
import com.rifevk.nie.shared.model.RifeModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * RIFE models are shipped in the APK assets and copied to filesDir on first
 * use (ncnn loads them from regular files).
 */
class ModelManager(private val context: Context) {

    fun modelDir(model: RifeModel): File = File(File(context.filesDir, "models"), model.dirName)

    fun isInstalled(model: RifeModel): Boolean = File(modelDir(model), ".ready").exists()

    fun installedSize(model: RifeModel): Long {
        val dir = modelDir(model)
        if (!dir.exists()) return 0
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun ensure(model: RifeModel, onProgress: (String) -> Unit = {}): File =
        withContext(Dispatchers.IO) {
            val dir = modelDir(model)
            if (File(dir, ".ready").exists()) return@withContext dir

            onProgress("Preparing ${model.label}")
            dir.deleteRecursively()
            dir.mkdirs()
            copyAssetDir("models/${model.dirName}", dir)
            File(dir, ".ready").writeText("1")
            onProgress("${model.label} ready")
            dir
        }

    fun remove(model: RifeModel) {
        modelDir(model).deleteRecursively()
    }

    // ------------------------------------------------------------ custom models

    fun customModelsDir(): File = File(context.filesDir, "custom_models").apply { mkdirs() }

    fun modelEntryDir(entry: ModelEntry): File =
        if (entry.custom) File(customModelsDir(), entry.dirName) else modelDir(RifeModel.RIFE_46)

    fun listCustomModels(): List<ModelEntry> {
        val dir = customModelsDir()
        return dir.listFiles().orEmpty()
            .filter { it.isDirectory && File(it, "flownet.param").exists() && File(it, "flownet.bin").exists() }
            .sortedBy { it.name.lowercase() }
            .map { folder ->
                val hasContext = File(folder, "contextnet.param").exists()
                val version = when {
                    !hasContext -> "v4"
                    folder.name.contains("v2") || folder.name.contains("v3") -> "v2"
                    else -> "v1"
                }
                ModelEntry(
                    id = "custom:${folder.name}",
                    dirName = folder.name,
                    label = folder.name,
                    description = "Imported model",
                    versionTag = version,
                    custom = true,
                )
            }
    }

    suspend fun ensureEntry(entry: ModelEntry): File = withContext(Dispatchers.IO) {
        if (entry.custom) {
            val dir = modelEntryDir(entry)
            require(File(dir, "flownet.param").exists()) { "Model files are missing" }
            dir
        } else {
            ensure(RifeModel.RIFE_46)
        }
    }

    fun deleteCustom(entry: ModelEntry) {
        if (entry.custom) modelEntryDir(entry).deleteRecursively()
    }

    /** Extracts a model zip. Valid layout: one folder containing flownet.param + flownet.bin. */
    suspend fun importZip(uri: Uri): ModelEntry = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "model-import").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(BufferedInputStream(input)).use { zip ->
                    var total = 0L
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        val target = File(tmp, name)
                        val root = tmp.canonicalPath + File.separator
                        require(target.canonicalPath.startsWith(root)) { "Invalid zip entry: $name" }
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { out ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val n = zip.read(buffer)
                                    if (n <= 0) break
                                    total += n
                                    require(total <= 2L * 1024 * 1024 * 1024) { "Zip is too large" }
                                    out.write(buffer, 0, n)
                                }
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: throw IllegalStateException("Cannot read the selected zip")

            val modelDir = tmp.walkTopDown()
                .filter { !it.path.contains("__MACOSX") }
                .filter { it.isFile && it.name == "flownet.param" }
                .map { it.parentFile }
                .firstOrNull()
                ?: throw IllegalArgumentException("Zip must contain flownet.param and flownet.bin")
            require(File(modelDir, "flownet.bin").exists()) {
                "Zip is missing flownet.bin"
            }

            val name = modelDir.name.ifBlank { "model-${System.currentTimeMillis()}" }
            val dest = File(customModelsDir(), name)
            if (dest.exists()) dest.deleteRecursively()
            dest.mkdirs()
            modelDir.listFiles()?.forEach { file ->
                file.copyRecursively(File(dest, file.name), overwrite = true)
            }
            File(dest, ".ready").writeText("1")

            val hasContext = File(dest, "contextnet.param").exists()
            val version = when {
                !hasContext -> "v4"
                name.contains("v2") || name.contains("v3") -> "v2"
                else -> "v1"
            }
            ModelEntry(
                id = "custom:$name",
                dirName = name,
                label = name,
                description = "Imported model",
                versionTag = version,
                custom = true,
            )
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun copyAssetDir(assetPath: String, dest: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            context.assets.open(assetPath).use { input ->
                dest.parentFile?.mkdirs()
                dest.outputStream().use { output -> input.copyTo(output) }
            }
        } else {
            dest.mkdirs()
            for (child in children) copyAssetDir("$assetPath/$child", File(dest, child))
        }
    }
}
