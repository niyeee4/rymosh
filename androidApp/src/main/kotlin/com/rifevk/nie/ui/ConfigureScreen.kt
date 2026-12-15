package com.rifevk.nie.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowDropUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rifevk.nie.JobOptions
import com.rifevk.nie.MainViewModel
import com.rifevk.nie.shared.model.InterpolationFactor
import com.rifevk.nie.core.ModelEntry
import com.rifevk.nie.shared.util.Fmt
import kotlin.math.roundToInt

@Composable
fun ConfigureScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onStart: (JobOptions) -> Unit,
    onRequestAllFiles: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val models by vm.models.collectAsStateWithLifecycle()
    val picked = state.picked
    if (picked == null) {
        EmptyState(
            icon = Icons.Rounded.Movie,
            title = "No video selected",
            text = "Pick a video from the home screen first.",
            modifier = Modifier.fillMaxSize(),
            action = { Button(onClick = onBack) { Text("Go back") } },
        )
        return
    }
    val info = picked.info

    var outputName by rememberSaveable(picked.video.path) {
        mutableStateOf(picked.video.displayName.substringBeforeLast('.').ifBlank { "video" })
    }
    var factor by rememberSaveable { mutableIntStateOf(settings.defaultFactor) }
    var modelId by rememberSaveable { mutableStateOf(settings.defaultModelId) }
    var crf by rememberSaveable { mutableIntStateOf(settings.defaultCrf) }
    var tta by rememberSaveable { mutableStateOf(settings.tta) }
    var uhd by rememberSaveable { mutableStateOf(settings.uhd) }
    var threads by rememberSaveable { mutableIntStateOf(settings.threads) }
    var gpuId by rememberSaveable { mutableIntStateOf(settings.gpuId) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var fp16 by rememberSaveable { mutableStateOf(settings.fp16Arithmetic) }
    var streaming by rememberSaveable { mutableStateOf(settings.streaming) }
    var speedMode by rememberSaveable { mutableStateOf(settings.speedMode) }

    val model = models.firstOrNull { it.id == modelId } ?: ModelEntry.BuiltIn46
    val maxThreads = remember { Runtime.getRuntime().availableProcessors().coerceAtLeast(2) }
    val gpus = state.gpuDevices
    val allFiles = rememberAllFilesAccess()
    val newFps = info.fps * factor

    LaunchedEffect(model) {
        if (!model.supportsAnyFactor && factor == 6) factor = 4
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${model.label} · ${factor}× · ${newFps.roundToInt()} fps",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Movie,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                picked.video.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                MetaChip(Icons.Rounded.HighQuality, info.resolution)
                                MetaChip(Icons.Rounded.Speed, Fmt.fps(info.fpsNum, info.fpsDen))
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                MetaChip(Icons.Rounded.Schedule, Fmt.duration(info.durationMs))
                                if (info.hasAudio) MetaChip(Icons.Rounded.GraphicEq, info.audioCodec)
                            }
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = outputName,
                    onValueChange = { outputName = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Output name") },
                    singleLine = true,
                    suffix = { Text("_x$factor.${picked.video.extension}") },
                    shape = MaterialTheme.shapes.medium,
                    leadingIcon = { Icon(Icons.Rounded.Movie, contentDescription = null) },
                )
            }

            item {
                Column {
                    SectionHeader("Multiplier")
                    Spacer(Modifier.height(10.dp))
                    FactorSelector(
                        factor = factor,
                        supportsAll = model.supportsAnyFactor,
                        onFactor = { factor = it },
                    )
                    if (!model.supportsAnyFactor) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "6× needs RIFE 4.6 (arbitrary timestep support).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Column {
                    SectionHeader("Model")
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        models.forEach { m ->
                            ModelRow(model = m, selected = m == model, onClick = { modelId = m.id })
                        }
                    }
                }
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Quality", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        LabeledSlider(
                            title = "CRF",
                            value = crf.toFloat(),
                            range = 5f..25f,
                            steps = 19,
                            onChange = { crf = it.roundToInt() },
                            supporting = "Lower is better quality and a bigger file, ignored by encoders without CRF",
                        )
                    }
                }
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "Advanced",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { advanced = !advanced }) {
                                Text(if (advanced) "Hide" else "Show")
                                Icon(
                                    if (advanced) Icons.Rounded.ArrowDropUp else Icons.Rounded.ArrowDropDown,
                                    contentDescription = null,
                                )
                            }
                        }
                        AnimatedVisibility(visible = advanced) {
                            Column(modifier = Modifier.padding(horizontal = 6.dp)) {
                                SwitchRow(
                                    icon = Icons.Rounded.Bolt,
                                    title = "FP16 arithmetic",
                                    subtitle = "Faster RIFE on supported GPUs, may slightly change output",
                                    checked = fp16 && gpuId >= 0,
                                    onChecked = { fp16 = it },
                                    enabled = gpuId >= 0,
                                )
                                SwitchRow(
                                    icon = Icons.Rounded.Speed,
                                    title = "Speed mode",
                                    subtitle = "Interpolate at half resolution, then Lanczos x2 upscale",
                                    checked = speedMode,
                                    onChecked = { speedMode = it },
                                )
                                SwitchRow(
                                    icon = Icons.Rounded.Layers,
                                    title = "Streaming pipeline",
                                    subtitle = "Decode → RIFE → encode without PNG temp files",
                                    checked = streaming,
                                    onChecked = { streaming = it },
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
                                    value = threads.toFloat(),
                                    range = 1f..maxThreads.toFloat(),
                                    steps = (maxThreads - 2).coerceAtLeast(0),
                                    onChange = { threads = it.roundToInt() },
                                    valueText = { "${it.roundToInt()}" },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text("Processing device", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = gpuId >= 0,
                                        onClick = { gpuId = 0 },
                                        label = {
                                            Text(
                                                if (gpus.isEmpty()) "GPU" else "GPU · ${gpus.first()}",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    )
                                    FilterChip(
                                        selected = gpuId < 0,
                                        onClick = { gpuId = -1 },
                                        label = { Text("CPU") },
                                        leadingIcon = { Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    )
                                }
                                if (gpus.isEmpty()) {
                                    Text(
                                        "No Vulkan device was detected. The CPU path is much slower.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!allFiles) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Storage access", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Allow all files access to write into Movies/rifevulkan.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            TextButton(onClick = onRequestAllFiles) { Text("Allow") }
                        }
                    }
                }
            }
        }

        Surface(
            tonalElevation = 3.dp,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Button(
                    onClick = {
                        onStart(
                            JobOptions(
                                outputName = outputName,
                                factor = factor,
                                model = model,
                                crf = crf,
                                tta = tta,
                                uhd = uhd,
                                threads = threads,
                                gpuId = gpuId,
                                fp16Arithmetic = fp16,
                                streaming = streaming,
                                speedMode = speedMode,
                            )
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    enabled = !state.running && outputName.isNotBlank(),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Text("Start interpolation", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
