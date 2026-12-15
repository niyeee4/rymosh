package com.rifevk.nie.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rifevk.nie.MainViewModel
import com.rifevk.nie.core.AppLog
import com.rifevk.nie.core.ModelEntry
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onRequestAllFiles: () -> Unit,
    onOpenLicenses: () -> Unit = {},
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val allFiles = rememberAllFilesAccess()
    val models by vm.models.collectAsStateWithLifecycle()
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importModel(it) }
    }
    val maxThreads = remember { Runtime.getRuntime().availableProcessors().coerceAtLeast(2) }
    val model = models.firstOrNull { it.id == settings.defaultModelId } ?: ModelEntry.BuiltIn46
    val context = LocalContext.current
    fun openUrl(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Settings", style = MaterialTheme.typography.headlineMedium)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SettingCard("App", Icons.Rounded.Info) {
                OutlinedButton(
                    onClick = { vm.checkForUpdates(manual = true) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Check for updates") }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { openUrl("https://github.com/niyeee4/rymosh/issues") },
                        modifier = Modifier.weight(1f),
                    ) { Text("Report a bug") }
                    OutlinedButton(
                        onClick = { openUrl("https://github.com/niyeee4/rymosh") },
                        modifier = Modifier.weight(1f),
                    ) { Text("Source code") }
                }
            }
            SettingCard("Appearance", Icons.Rounded.Palette) {
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (key, label) ->
                        FilterChip(
                            selected = settings.themeMode == key,
                            onClick = { vm.updateSettings { it.copy(themeMode = key) } },
                            label = { Text(label) },
                            leadingIcon = if (key == "dark") {
                                { Icon(Icons.Rounded.DarkMode, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                SwitchRow(
                    icon = Icons.Rounded.Palette,
                    title = "Material You colors",
                    subtitle = if (Build.VERSION.SDK_INT >= 31) ""
                    else "Requires Android 12 or newer",
                    checked = settings.dynamicColor && Build.VERSION.SDK_INT >= 31,
                    enabled = Build.VERSION.SDK_INT >= 31,
                    onChecked = { v -> vm.updateSettings { s -> s.copy(dynamicColor = v) } },
                )
            }

            SettingCard("Defaults", Icons.Rounded.Tune) {
                Text("Model", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    models.forEach { m ->
                        ModelChip(
                            model = m,
                            selected = m.id == settings.defaultModelId,
                            onClick = {
                                vm.updateSettings { s ->
                                    s.copy(
                                        defaultModelId = m.id,
                                        defaultFactor = if (!m.supportsAnyFactor && s.defaultFactor == 6) 4 else s.defaultFactor,
                                    )
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text("Multiplier", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                FactorSelector(
                    factor = settings.defaultFactor,
                    supportsAll = model.supportsAnyFactor,
                    onFactor = { f -> vm.updateSettings { it.copy(defaultFactor = f) } },
                )
                Spacer(Modifier.height(10.dp))
                LabeledSlider(
                    title = "CRF",
                    value = settings.defaultCrf.toFloat(),
                    range = 5f..25f,
                    steps = 19,
                    onChange = { v -> vm.updateSettings { it.copy(defaultCrf = v.roundToInt()) } },
                )
                SwitchRow(
                    icon = Icons.Rounded.Bolt,
                    title = "FP16 arithmetic",
                    subtitle = "Faster RIFE on supported GPUs, may slightly change output",
                    checked = settings.fp16Arithmetic,
                    onChecked = { v -> vm.updateSettings { it.copy(fp16Arithmetic = v) } },
                )
                SwitchRow(
                    icon = Icons.Rounded.Speed,
                    title = "Speed mode",
                    subtitle = "Interpolate at half resolution, then Lanczos x2 upscale",
                    checked = settings.speedMode,
                    onChecked = { v -> vm.updateSettings { it.copy(speedMode = v) } },
                )
                SwitchRow(
                    icon = Icons.Rounded.Layers,
                    title = "Streaming pipeline",
                    subtitle = "Decode → RIFE → encode without PNG temp files",
                    checked = settings.streaming,
                    onChecked = { v -> vm.updateSettings { it.copy(streaming = v) } },
                )
                SwitchRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "TTA mode",
                    subtitle = "Temporarily disabled",
                    checked = false,
                    onChecked = { },
                    enabled = false,
                )
                SwitchRow(
                    icon = Icons.Rounded.HighQuality,
                    title = "UHD mode",
                    subtitle = "Temporarily disabled",
                    checked = false,
                    onChecked = { },
                    enabled = false,
                )
                LabeledSlider(
                    title = "CPU threads",
                    value = settings.threads.toFloat(),
                    range = 1f..maxThreads.toFloat(),
                    steps = (maxThreads - 2).coerceAtLeast(0),
                    onChange = { v -> vm.updateSettings { it.copy(threads = v.roundToInt()) } },
                    valueText = { "${it.roundToInt()}" },
                )
            }

            SettingCard("Custom models", Icons.Rounded.Layers) {
                models.filter { it.custom }.forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.width(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                entry.versionTag.uppercase(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { vm.deleteModel(entry) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete")
                        }
                    }
                }
                if (models.none { it.custom }) {
                    Text(
                        "No custom models yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = {
                    importModel.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }) {
                    Text("Import model .zip")
                }
                Text(
                    "Zip layout: one folder (the model name) containing flownet.param and flownet.bin",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingCard("Storage", Icons.Rounded.Storage) {
                InfoRow(
                    Icons.Rounded.FolderOpen,
                    "Output folder",
                    "/Movies/rifevulkan",
                )
                InfoRow(
                    if (allFiles) Icons.Rounded.CheckCircle else Icons.Rounded.Info,
                    "All files access",
                    if (allFiles) "Granted" else "Not granted",
                )
                if (!allFiles) {
                    TextButton(onClick = onRequestAllFiles) { Text("Open permission settings") }
                }
                HorizontalDivider()
                TextButton(onClick = { vm.clearTemp() }) {
                    Icon(Icons.Rounded.CleaningServices, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Clear temporary frames")
                }
                TextButton(onClick = { vm.clearModels() }) {
                    Icon(Icons.Rounded.CleaningServices, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Remove extracted model files")
                }
            }

            AppLogCard()

            SettingCard("About", Icons.Rounded.Info) {
                InfoRow(Icons.Rounded.Info, "Version", "1.0.0")
                InfoRow(Icons.Rounded.Memory, "Engine", "RIFE · ncnn · Vulkan")
                InfoRow(Icons.Rounded.Movie, "ABI", "arm64-v8a")
                InfoRow(
                    Icons.Rounded.Speed,
                    "GPU",
                    state.gpuDevices.firstOrNull() ?: "CPU fallback",
                )
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onOpenLicenses) {
                    Text("Open source licenses")
                }
            }
        }
    }
}

@Composable
private fun SettingCard(
    title: String,
    icon: ImageVector,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun AppLogCard() {
    val context = LocalContext.current
    val lines by AppLog.lines.collectAsStateWithLifecycle()

    SettingCard("App log", Icons.Rounded.Article) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    val file = AppLog.exportFile()
                    if (file != null && file.exists()) {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                        context.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                },
                                "Export log",
                            )
                        )
                    }
                },
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Export")
            }
            TextButton(onClick = { AppLog.clear() }) {
                Icon(Icons.Rounded.Delete, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Clear")
            }
        }
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp, max = 220.dp),
        ) {
            if (lines.isEmpty()) {
                Text(
                    "No log entries yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.padding(12.dp)) {
                    items(lines.takeLast(250)) { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
