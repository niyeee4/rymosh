package com.rifevk.nie.core

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import java.util.UUID

data class PickedVideo(
    val uri: Uri,
    val path: String,
    val displayName: String,
    val extension: String,
    val sizeBytes: Long,
)

private val VIDEO_EXTENSIONS = setOf(
    "mp4", "mkv", "mov", "avi", "webm", "wmv", "flv", "m4v", "3gp", "ogv", "ts", "mts", "m2ts",
)

fun ContentResolver.queryDisplayName(uri: Uri): String? =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }

fun Context.copyVideoToCache(uri: Uri): PickedVideo {
    val resolver = contentResolver
    val name = resolver.queryDisplayName(uri) ?: "input_${UUID.randomUUID()}.mp4"
    val mime = resolver.getType(uri)
    var extension = File(name).extension.lowercase(Locale.ROOT)
    if (extension !in VIDEO_EXTENSIONS) {
        extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime ?: "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it in VIDEO_EXTENSIONS } ?: "mp4"
    }
    // Job inputs live in filesDir: the system may clear cacheDir at any time,
    // which killed long encodes midway (missing temp files).
    val inputDir = File(filesDir, "input").apply { mkdirs() }
    val target = File(inputDir, "source.$extension")
    var size = 0L
    resolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { output ->
            size = input.copyTo(output)
        }
    } ?: throw IllegalStateException("Cannot open the selected video")
    return PickedVideo(uri, target.absolutePath, name, extension, size)
}

fun outputDirectory(context: Context): File {
    val public = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "rymosh")
    return if (context.hasAllFilesAccess()) public
    else File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "rymosh")
}

fun Context.hasAllFilesAccess(): Boolean =
    if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

fun sanitizeFileName(name: String): String {
    val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
    return cleaned.ifEmpty { "video" }
}
