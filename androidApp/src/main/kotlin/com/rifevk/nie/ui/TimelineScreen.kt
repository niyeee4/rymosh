package com.rifevk.nie.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FirstPage
import androidx.compose.material.icons.rounded.LastPage
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rifevk.nie.MainViewModel
import com.rifevk.nie.RifeVkApplication
import com.rifevk.nie.DatamoshType
import com.rifevk.nie.TimelineLayer
import com.rifevk.nie.TimelineLayerKind
import com.rifevk.nie.TimelineState
import com.rifevk.nie.TimelineViewModel
import com.rifevk.nie.shared.util.Fmt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

private val PreviewFractions = listOf(
    1f to "Full",
    0.5f to "Half",
    1f / 3f to "Third",
    0.25f to "Quarter",
)

@Composable
fun TimelineScreen(vm: TimelineViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()

    // In the "Pick a video" flow, deleting the only clip returns Home.
    var hadLayer by remember { mutableStateOf(false) }
    LaunchedEffect(state.layers.isNotEmpty(), state.hideVideoTool) {
        if (state.layers.isNotEmpty()) {
            hadLayer = true
        } else if (hadLayer && state.hideVideoTool) {
            onBack()
        }
    }

    val addVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.addMedia(it, TimelineLayerKind.VIDEO) }
    }
    val addAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.addMedia(it, TimelineLayerKind.AUDIO) }
    }

    var datamoshDialog by remember { mutableStateOf(false) }
    var exportDialog by remember { mutableStateOf(false) }
    var volumeDialog by remember { mutableStateOf(false) }
    var compDialogManual by remember { mutableStateOf(false) }

    val hasComp = state.customComp || state.layers.isNotEmpty()
    // Composing requires a comp: keep the dialog up until one exists
    // (unless an import is already creating it from the video).
    val compDialogForced = !hasComp && !state.importing && !state.hideVideoTool
    val compDialog = compDialogForced || compDialogManual

    // Stop playback/preview when the screen is left or the app goes away.
    // The export status line is cleared too: it belongs to this screen and
    // must not linger after going back to the menu.
    DisposableEffect(Unit) {
        onDispose {
            vm.pause()
            vm.clearStatus()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pause() }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
            }
            Spacer(Modifier.weight(1f))
            if (state.customComp || state.layers.isNotEmpty()) {
                Text(
                    "${state.compWidth}×${state.compHeight} · ${Fmt.fpsNum(state.fps)} fps",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
            }
            // The comp settings icon stays in the normal (New comp) flow and
            // is hidden only when the video was picked outside.
            if (!state.hideVideoTool) {
                IconButton(onClick = { compDialogManual = true }) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Comp settings")
                }
            }
            IconButton(
                onClick = { exportDialog = true },
                enabled = state.layers.isNotEmpty(),
            ) {
                Icon(Icons.Rounded.FileUpload, contentDescription = "Export video")
            }
        }

        if (hasComp) {
            PreviewPanel(
                state = state,
                vm = vm,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )

            PlaybackRow(state = state, vm = vm)

            if (state.importing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            if (state.exporting || state.renderingDatamosh) {
                LinearProgressIndicator(
                    progress = { state.exportProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            state.status?.let { message ->
                Text(
                    message,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // The timeline keeps its place under the preview and grows down to
            // the bottom toolbar.
            TimelineEditor(
                vm = vm,
                state = state,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }

        BottomToolBar(
            canDelete = state.selectedId != null || state.selectedIds.isNotEmpty(),
            canVolume = state.selectedId != null || state.selectedIds.isNotEmpty(),
            onWorkArea = { vm.toggleWorkArea() },
            onVideo = if (state.hideVideoTool) null else {
                { addVideo.launch(arrayOf("video/*")) }
            },
            onAudio = { addAudio.launch(arrayOf("audio/*")) },
            onEffects = { datamoshDialog = true },
            onVolume = { volumeDialog = true },
            onDelete = { vm.deleteSelected() },
        )
    }

    if (compDialog) {
        CompDialog(
            state = state,
            onDismiss = { compDialogManual = false },
            onConfirm = { width, height, fps ->
                compDialogManual = false
                vm.setComp(width, height, fps)
            },
            dismissible = !compDialogForced,
        )
    }

    if (datamoshDialog) {
        DatamoshDialog(
            state = state,
            onDismiss = { datamoshDialog = false },
            onSwap = { blend, fadeIn, fadeOut ->
                datamoshDialog = false
                vm.applyDatamoshSwap(blend, fadeIn, fadeOut)
            },
            onMultiply = { intensity, acceleration, blend, threshold, useMap, hold, inject ->
                datamoshDialog = false
                vm.applyDatamoshMultiply(
                    intensity, acceleration, blend, threshold, useMap, hold, inject,
                )
            },
            onAddRemove = {
                datamoshDialog = false
                vm.addRemoveLayer()
            },
        )
    }

    if (exportDialog) {
        ExportDialog(
            onDismiss = { exportDialog = false },
            onConfirm = { crf, preset ->
                exportDialog = false
                vm.exportTimeline(crf, preset)
            },
        )
    }

    if (volumeDialog) {
        VolumeDialog(
            state = state,
            onDismiss = { volumeDialog = false },
            onConfirm = { volume ->
                volumeDialog = false
                vm.setVolume(volume)
            },
        )
    }
}

@Composable
private fun VolumeDialog(
    state: TimelineState,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val ids = if (state.selectedIds.size > 1) state.selectedIds else setOfNotNull(state.selectedId)
    val current = state.layers.firstOrNull { it.id in ids }?.volume ?: 100
    var volume by remember { mutableIntStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Volume") },
        text = {
            Column {
                Text(
                    "$volume%",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = volume.toFloat(),
                    onValueChange = { volume = it.roundToInt() },
                    valueRange = 0f..200f,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(volume) }) { Text("Apply") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun CompDialog(
    state: TimelineState,
    onDismiss: () -> Unit,
    onConfirm: (Int, Int, Double) -> Unit,
    dismissible: Boolean = true,
) {
    var width by remember { mutableStateOf(state.compWidth.toString()) }
    var height by remember { mutableStateOf(state.compHeight.toString()) }
    var fps by remember { mutableStateOf(Fmt.fpsNum(state.fps)) }

    AlertDialog(
        onDismissRequest = { if (dismissible) onDismiss() },
        title = { Text("Composition settings") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = width,
                        onValueChange = { width = it.filter(Char::isDigit).take(4) },
                        label = { Text("Width") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = height,
                        onValueChange = { height = it.filter(Char::isDigit).take(4) },
                        label = { Text("Height") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = fps,
                    onValueChange = { input ->
                        // Fractional rates are allowed (23.976, 29.97...).
                        val filtered = input.filter { it.isDigit() || it == '.' }
                        fps = if (filtered.count { it == '.' } > 1) {
                            filtered.dropLast(1)
                        } else {
                            filtered.take(8)
                        }
                    },
                    label = { Text("Frame rate") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(6.dp))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val w = width.toIntOrNull() ?: state.compWidth
                    val h = height.toIntOrNull() ?: state.compHeight
                    val f = fps.toDoubleOrNull()?.takeIf { it > 0 } ?: state.fps
                    onConfirm(w, h, f)
                },
            ) { Text("Apply") }
        },
        dismissButton = {
            if (dismissible) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun DatamoshDialog(
    state: TimelineState,
    onDismiss: () -> Unit,
    onSwap: (Int, Int, Int) -> Unit,
    onMultiply: (Int, Int, Int, Int, Boolean, Boolean, Boolean) -> Unit,
    onAddRemove: () -> Unit,
) {
    val editingSwap = state.layers
        .firstOrNull { it.id == state.selectedId && it.datamosh?.type == DatamoshType.SWAP }
        ?.datamosh
    val editingMultiply = state.layers
        .firstOrNull { it.id == state.selectedId && it.datamosh?.type == DatamoshType.MULTIPLY }
        ?.datamosh
    val editingRemove = state.layers
        .firstOrNull { it.id == state.selectedId && it.datamosh?.type == DatamoshType.REMOVE }

    var type by remember {
        mutableStateOf(if (editingMultiply != null) DatamoshType.MULTIPLY else DatamoshType.SWAP)
    }
    var blend by remember { mutableStateOf((editingSwap?.blend ?: 50).toString()) }
    var fadeIn by remember { mutableStateOf((editingSwap?.fadeIn ?: 0).toString()) }
    var fadeOut by remember { mutableStateOf((editingSwap?.fadeOut ?: 0).toString()) }
    var intensity by remember { mutableStateOf((editingMultiply?.intensity ?: 50).toString()) }
    var acceleration by remember { mutableStateOf((editingMultiply?.acceleration ?: 0).toString()) }
    var mulBlend by remember { mutableStateOf((editingMultiply?.blend ?: 0).toString()) }
    var threshold by remember { mutableStateOf((editingMultiply?.threshold ?: 0).toString()) }
    var useMap by remember { mutableStateOf(editingMultiply?.useMap ?: false) }
    var holdFrames by remember { mutableStateOf(editingMultiply?.holdFrames ?: false) }
    var injectFrames by remember { mutableStateOf(editingMultiply?.injectFrames ?: false) }

    fun digits(input: String, max: Int = 4): String =
        input.filter(Char::isDigit).take(max)

    fun signed(input: String, max: Int = 4): String {
        val negative = input.trimStart().startsWith("-")
        val body = input.filter(Char::isDigit).take(max)
        return if (negative) "-$body" else body
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Effects") },
        text = {
            Column {
                Text("Datamosh", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = type == DatamoshType.SWAP,
                        onClick = { type = DatamoshType.SWAP },
                        label = { Text("Swap") },
                    )
                    FilterChip(
                        selected = type == DatamoshType.MULTIPLY,
                        onClick = { type = DatamoshType.MULTIPLY },
                        label = { Text("Multiply") },
                    )
                }
                Spacer(Modifier.height(14.dp))
                if (type == DatamoshType.SWAP) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = blend,
                            onValueChange = { blend = digits(it, 3) },
                            label = { Text("Blend") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = fadeIn,
                            onValueChange = { fadeIn = digits(it) },
                            label = { Text("Fade In") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = fadeOut,
                            onValueChange = { fadeOut = digits(it) },
                            label = { Text("Fade Out") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = intensity,
                            onValueChange = { intensity = digits(it, 3) },
                            label = { Text("Intensity") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = acceleration,
                            onValueChange = { acceleration = digits(it, 3) },
                            label = { Text("Acceleration") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = mulBlend,
                            onValueChange = { mulBlend = digits(it, 3) },
                            label = { Text("Blend") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = threshold,
                            onValueChange = { threshold = signed(it) },
                            label = { Text("Threshold") },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                            ),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = holdFrames,
                            onCheckedChange = {
                                holdFrames = it
                                if (!it) injectFrames = false
                            },
                        )
                        Text("Hold frames", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(10.dp))
                        Checkbox(
                            checked = injectFrames,
                            onCheckedChange = { injectFrames = it },
                            enabled = holdFrames,
                        )
                        Text("Inject frames", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = useMap,
                            onCheckedChange = { useMap = it },
                            enabled = false,
                        )
                        Text("Use map", style = MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton(onClick = onAddRemove) { Text("Add remove layer") }
                if (editingRemove != null) {
                    Text(
                        "Selected remove layer: ${editingRemove.startFrame}..${editingRemove.endFrame}. " +
                            "It cuts those frames from the video and audio on export.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (type == DatamoshType.SWAP) {
                        onSwap(
                            blend.toIntOrNull() ?: 50,
                            fadeIn.toIntOrNull() ?: 0,
                            fadeOut.toIntOrNull() ?: 0,
                        )
                    } else {
                        onMultiply(
                            intensity.toIntOrNull() ?: 50,
                            acceleration.toIntOrNull() ?: 0,
                            mulBlend.toIntOrNull() ?: 0,
                            threshold.toIntOrNull() ?: 0,
                            useMap,
                            holdFrames,
                            injectFrames,
                        )
                    }
                },
            ) {
                Text(
                    if ((type == DatamoshType.SWAP && editingSwap != null) ||
                        (type == DatamoshType.MULTIPLY && editingMultiply != null)
                    ) "Apply" else "Create"
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun ExportDialog(
    onDismiss: () -> Unit,
    onConfirm: (Int, String) -> Unit,
) {
    var crf by remember { mutableStateOf("5") }
    var preset by remember { mutableStateOf("medium") }
    var presetMenu by remember { mutableStateOf(false) }
    val presets = listOf("medium", "slow", "slower", "veryslow")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export video") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = crf,
                        onValueChange = { crf = it.filter(Char::isDigit).take(2) },
                        label = { Text("CRF") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp),
                        singleLine = true,
                    )
                    Box {
                        TextButton(onClick = { presetMenu = true }) {
                            Text("Preset: $preset")
                        }
                        DropdownMenu(expanded = presetMenu, onDismissRequest = { presetMenu = false }) {
                            presets.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option) },
                                    onClick = {
                                        presetMenu = false
                                        preset = option
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(crf.toIntOrNull() ?: 5, preset) }) { Text("Export") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PlaybackRow(state: TimelineState, vm: TimelineViewModel) {
    var menuOpen by remember { mutableStateOf(false) }
    val resolutionLabel = PreviewFractions.firstOrNull { abs(it.first - state.previewFraction) < 0.01f }?.second ?: "Half"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .size(40.dp)
                .combinedClickable(
                    onClick = vm::togglePlayback,
                    onLongClick = vm::toggleLoopPlayback,
                ),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (state.playing) "Pause" else "Play",
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        // Long press on play toggles the repeat preview.
        if (state.loopPlayback) {
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Rounded.Repeat,
                contentDescription = "Loop preview",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "${formatTimecode(state.playhead, state.fps)} / ${formatTimecode(state.projectEnd, state.fps)}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
        )
        Spacer(Modifier.weight(1f))
        TextButton(onClick = vm::renderDatamoshPreview) { Text("Datamosh") }
        Spacer(Modifier.width(4.dp))
        Box {
            TextButton(onClick = { menuOpen = true }) {
                Text(resolutionLabel)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                PreviewFractions.forEach { (value, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        onClick = {
                            menuOpen = false
                            vm.setPreviewFraction(value)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomToolBar(
    canDelete: Boolean,
    canVolume: Boolean,
    onWorkArea: () -> Unit,
    onVideo: (() -> Unit)?,
    onAudio: () -> Unit,
    onEffects: () -> Unit,
    onVolume: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolButton("Work area", Icons.Rounded.CropFree, onWorkArea)
            onVideo?.let { ToolButton("Video", Icons.Rounded.Movie, it) }
            ToolButton("Effects", Icons.Rounded.AutoFixHigh, onEffects)
            ToolButton("Music", Icons.Rounded.MusicNote, onAudio)
            ToolButton("Volume", Icons.Rounded.VolumeUp, onVolume, enabled = canVolume)
            ToolButton("Delete", Icons.Rounded.Delete, onDelete, enabled = canDelete)
        }
    }
}

@Composable
private fun ToolButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(18.dp),
            color = if (enabled) colors.surfaceContainerHighest else colors.surfaceContainerHighest.copy(alpha = 0.4f),
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = label,
                    tint = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.35f),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.4f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PreviewPanel(
    state: TimelineState,
    vm: TimelineViewModel,
    modifier: Modifier = Modifier,
) {
    val preview by vm.preview.collectAsStateWithLifecycle()
    var widthPx by remember { mutableIntStateOf(0) }
    var heightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    val targetHeight = (heightPx * state.previewFraction).roundToInt().coerceIn(1, max(heightPx, 1))
    val targetWidth = (widthPx * state.previewFraction).roundToInt().coerceIn(1, max(widthPx, 1))

    LaunchedEffect(targetWidth, targetHeight) {
        // Keep the decoder target in sync when the quality changes mid-play,
        // even though the frame refresh itself is paused during playback.
        vm.setPreviewTarget(targetWidth, targetHeight)
    }
    LaunchedEffect(
        state.playhead, state.playing, targetWidth, targetHeight, state.layers.size, state.fps,
    ) {
        // During playback the view model pushes each frame itself; recomposing
        // first would add a whole frame of latency.
        if (!state.playing) vm.refreshPreview(targetWidth, targetHeight)
    }

    Box(
        modifier = modifier
            .aspectRatio(state.compWidth.toFloat() / state.compHeight.toFloat())
            .background(Color.Black, RoundedCornerShape(20.dp))
            .onSizeChanged {
                widthPx = it.width
                heightPx = it.height
            },
        contentAlignment = Alignment.Center,
    ) {
        val previewBitmap = preview
        if (previewBitmap != null) {
            Image(
                bitmap = previewBitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                // Bilinear/mipmap: nearest neighbour turned a slightly
                // scaled preview into a dot grid and made lower quality
                // presets look blocky.
                filterQuality = FilterQuality.Medium,
            )
        } else {
            Text(
                "No preview",
                color = Color.White.copy(alpha = 0.5f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Surface(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(10.dp),
            shape = RoundedCornerShape(8.dp),
            color = Color.Black.copy(alpha = 0.55f),
        ) {
            Text(
                "${state.layers.size} layer${if (state.layers.size == 1) "" else "s"}",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

private val RowHeight = 46.dp
private val RowGap = 6.dp
private val RulerHeight = 36.dp
private val HandleWidth = 16.dp
private val StripHeight = 22.dp
private val LayerHeaderWidth = 116.dp
private val MinHeaderWidth = 88.dp
private val MaxHeaderWidth = 240.dp
// Zoom is logarithmic: 0 is the default width, every 25 points scales the
// width by 2^(1/4). -300 is the most zoomed out (an eighth of the default
// width), +300 the most zoomed in (8x default).
private const val MinZoomPoints = -300
private const val MaxZoomPoints = 300
private const val ZoomStepPoints = 25
private const val MinFrameWidth = 1.25f
private const val MaxFrameWidth = 80f
private const val DefaultFrameWidth = 10f

private fun zoomPoints(width: Float): Int =
    (100.0 * log2((width / DefaultFrameWidth).toDouble())).roundToInt()
        .coerceIn(MinZoomPoints, MaxZoomPoints)

private fun frameWidthFor(points: Int): Float =
    (DefaultFrameWidth * 2.0.pow(points / 100.0)).toFloat()

/** Moves [steps] zoom steps (25 points each) from the current width. */
private fun zoomedWidth(width: Float, steps: Int): Float {
    val current =
        (zoomPoints(width).toDouble() / ZoomStepPoints).roundToInt() * ZoomStepPoints
    return frameWidthFor(
        (current + steps * ZoomStepPoints).toInt().coerceIn(MinZoomPoints, MaxZoomPoints),
    )
}

@Composable
private fun TimelineEditor(
    vm: TimelineViewModel,
    state: TimelineState,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 9.sp,
    )
    val clipStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
    val bodyStyle = MaterialTheme.typography.bodySmall

    var frameWidth by rememberSaveable { mutableFloatStateOf(DefaultFrameWidth) }
    // Vertical scroll of the track rows. Shared by the header column and the
    // canvas so a row stays aligned across both. Only the track area reacts
    // to vertical drags; the ruler and the bottom strip never scroll tracks.
    val trackScroll = remember { mutableFloatStateOf(0f) }
    // Width of the layer header column. Persisted in app settings so it
    // survives leaving the timeline screen, importing media or a new comp.
    val context = LocalContext.current
    val settingsRepo = remember(context) {
        (context.applicationContext as RifeVkApplication).settings
    }
    val appSettings by settingsRepo.settings.collectAsStateWithLifecycle()
    var headerWidth by rememberSaveable {
        mutableFloatStateOf(
            appSettings.timelineHeaderWidth
                .coerceIn(MinHeaderWidth.value, MaxHeaderWidth.value)
        )
    }
    var resizingHeader by remember { mutableStateOf(false) }
    // Bounded LRU: layer names are measured at many widths while trimming or
    // pinching. An unbounded cache of TextLayoutResult grows until the app is
    // killed, which is exactly what happened after long timeline gestures.
    val labelCache = remember {
        object : LinkedHashMap<String, TextLayoutResult>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, TextLayoutResult>?,
            ): Boolean = size > 96
        }
    }
    fun cachedLabel(text: String, style: androidx.compose.ui.text.TextStyle, maxWidth: Int = Int.MAX_VALUE): TextLayoutResult {
        // Quantise the width so a continuous pinch does not create a new
        // layout result for every single pixel width.
        val widthKey =
            if (maxWidth == Int.MAX_VALUE) maxWidth else (maxWidth / 32) * 32
        val key = "$text|$widthKey|${style.fontSize}"
        labelCache[key]?.let { return it }
        return textMeasurer.measure(
            text = text,
            style = style,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = widthKey.coerceAtLeast(1)),
        ).also { labelCache[key] = it }
    }

    val layerColors = listOf(colors.primary, colors.tertiary, colors.secondary, colors.error)

    // A smaller touch slop makes fast, short back-and-forth swipes start
    // panning immediately instead of being swallowed as taps.
    val baseViewConfig = androidx.compose.ui.platform.LocalViewConfiguration.current
    val touchSlop = with(density) { 3.dp.toPx() }
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalViewConfiguration provides remember(baseViewConfig, touchSlop) {
            object : androidx.compose.ui.platform.ViewConfiguration by baseViewConfig {
                override val touchSlop: Float get() = touchSlop
            }
        },
    ) {
    Column(modifier = modifier.background(colors.surfaceContainerLow)) {
        TimelineZoomBar(
            frameWidth = frameWidth,
            layers = state.layers,
            selectedId = state.selectedId,
            onSelectTrack = vm::select,
            canUndo = vm.canUndo(),
            canRedo = vm.canRedo(),
            onUndo = vm::undo,
            onRedo = vm::redo,
            onZoomOut = {
                // One press = exactly 25 zoom points.
                frameWidth = zoomedWidth(frameWidth, -1)
            },
            onZoomIn = {
                frameWidth = zoomedWidth(frameWidth, 1)
            },
        )
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LayerHeaderColumn(
                state = state,
                layerColors = layerColors,
                onSelect = vm::select,
                onToggle = vm::toggleSelection,
                onSelectRangeByIndex = vm::selectRangeByIndex,
                trackScroll = trackScroll,
                modifier = Modifier.width(headerWidth.dp),
            )
            // Draggable divider: resize the layer header panel.
            Box(
                modifier = Modifier
                    .width(16.dp)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { resizingHeader = true },
                            onDragEnd = {
                                resizingHeader = false
                                // Keep the chosen width for the next visit.
                                settingsRepo.update {
                                    it.copy(timelineHeaderWidth = headerWidth)
                                }
                            },
                            onDragCancel = {
                                resizingHeader = false
                                settingsRepo.update {
                                    it.copy(timelineHeaderWidth = headerWidth)
                                }
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                val delta = with(density) { amount.x.toDp().value }
                                headerWidth = (headerWidth + delta)
                                    .coerceIn(MinHeaderWidth.value, MaxHeaderWidth.value)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(if (resizingHeader) 4.dp else 2.dp)
                        .fillMaxHeight(0.45f)
                        .background(
                            if (resizingHeader) colors.primary else colors.outlineVariant,
                            RoundedCornerShape(2.dp),
                        ),
                )
            }
            BoxWithConstraints(
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) {
        val widthPx = with(density) { maxWidth.toPx() }
        val centerX = widthPx / 2f
        val rulerPx = with(density) { RulerHeight.toPx() }
        val rowPx = with(density) { RowHeight.toPx() }
        val gapPx = with(density) { RowGap.toPx() }
        val handlePx = with(density) { HandleWidth.toPx() }
        val topPad = with(density) { 10.dp.toPx() }

        fun frameToX(frame: Int, playhead: Int, fwPx: Float): Float =
            centerX + (frame - playhead) * fwPx

        val fwPx = with(density) { frameWidth.dp.toPx() }
        // Track rows share one vertical scroll between header and canvas.
        val trackViewportPx =
            with(density) { (maxHeight - RulerHeight - StripHeight).toPx() } - topPad
        val maxTrackScroll = max(
            0f,
            state.layers.size * (rowPx + gapPx) - trackViewportPx.coerceAtLeast(0f),
        )
        fun layerIndexAt(y: Float): Int {
            val sc = trackScroll.floatValue.coerceIn(0f, maxTrackScroll)
            return floor((y - topPad + sc) / (rowPx + gapPx)).toInt()
        }

        // Press feedback for a held clip: a small vertical pop that springs
        // back as soon as the gesture ends.
        var movingLayerId by remember { mutableStateOf<String?>(null) }
        // Long-press reorder from the empty space beside a clip.
        var reorderLayerId by remember { mutableStateOf<String?>(null) }
        var reorderIndex by remember { mutableIntStateOf(-1) }
        var reorderResidual by remember { mutableFloatStateOf(0f) }
        val movingScale by animateFloatAsState(
            targetValue = if (movingLayerId != null) 1.12f else 1f,
            animationSpec = tween(durationMillis = 120),
            label = "movingLayerScale",
        )

        Canvas(modifier = Modifier.fillMaxSize().clipToBounds()) {
            val fps = state.fps.coerceIn(1.0, 240.0)
            val fpsInt = fps.roundToInt().coerceAtLeast(1)
            // Label whole seconds (or 5/10 s), never every single frame:
            // per-frame numbers were unreadable at high zoom.
            val labelEvery = when {
                fwPx * fps >= 90f -> fpsInt
                fwPx * fps >= 40f -> fpsInt * 5
                else -> fpsInt * 10
            }
            val first = max(0, floor(state.playhead - centerX / fwPx).toInt())
            val last = ceil(state.playhead + centerX / fwPx).toInt()
            for (frame in first..last) {
                val x = frameToX(frame, state.playhead, fwPx)
                when {
                    frame % labelEvery == 0 -> {
                        drawLine(colors.onSurfaceVariant, Offset(x, rulerPx - 14.dp.toPx()), Offset(x, rulerPx), 1.dp.toPx())
                        val layout = cachedLabel(formatTimecode(frame, fps), labelStyle)
                        drawText(
                            textLayoutResult = layout,
                            topLeft = Offset(x - layout.size.width / 2f, rulerPx - 14.dp.toPx() - layout.size.height - 1.dp.toPx()),
                            color = colors.onSurfaceVariant,
                        )
                    }
                    frame % fpsInt == 0 -> drawLine(
                        colors.onSurfaceVariant.copy(alpha = 0.6f),
                        Offset(x, rulerPx - 8.dp.toPx()),
                        Offset(x, rulerPx),
                        1.dp.toPx(),
                    )
                    fwPx >= 3f -> drawLine(
                        colors.onSurfaceVariant.copy(alpha = 0.3f),
                        Offset(x, rulerPx - 4.dp.toPx()),
                        Offset(x, rulerPx),
                        1.dp.toPx(),
                    )
                }
            }
            drawLine(colors.outlineVariant, Offset(0f, rulerPx), Offset(widthPx, rulerPx), 1.dp.toPx())

            // Work area bar under the ruler, After Effects style: the ruler
            // outside the range is dimmed and the bar itself has handles.
            state.workArea?.let { work ->
                val wsx = frameToX(work.startFrame, state.playhead, fwPx)
                val wex = frameToX(work.endFrame, state.playhead, fwPx)
                val dim = colors.surface.copy(alpha = 0.55f)
                if (wsx > 0f) {
                    drawRect(
                        dim,
                        Offset(0f, 0f),
                        Size(min(wsx, widthPx), rulerPx),
                    )
                }
                if (wex < widthPx) {
                    val from = max(wex, 0f)
                    drawRect(dim, Offset(from, 0f), Size(widthPx - from, rulerPx))
                }
                val l = wsx.coerceIn(0f, widthPx)
                val r = wex.coerceIn(0f, widthPx)
                val barTop = rulerPx - 7.dp.toPx()
                val barH = 5.dp.toPx()
                if (r > l) {
                    drawRect(
                        colors.primary.copy(alpha = 0.75f),
                        Offset(l, barTop),
                        Size(r - l, barH),
                    )
                }
                for (hx in listOf(l, r)) {
                    drawRoundRect(
                        colors.primary,
                        Offset(hx - 3.dp.toPx(), barTop - 2.dp.toPx()),
                        Size(6.dp.toPx(), barH + 4.dp.toPx()),
                        CornerRadius(2.dp.toPx()),
                    )
                }
            }

            // Track rows scroll under the ruler: clip them to the track area
            // so a scrolled-up row never draws over the frame/second scale.
            clipRect(0f, rulerPx, widthPx, size.height - StripHeight.toPx()) {
            val selectedSet =
                if (state.selectedIds.isNotEmpty()) state.selectedIds
                else setOfNotNull(state.selectedId)
            state.layers.forEachIndexed { index, layer ->
                val top = rulerPx + topPad + index * (rowPx + gapPx) -
                    trackScroll.floatValue.coerceIn(0f, maxTrackScroll) +
                    if (layer.id == reorderLayerId) reorderResidual else 0f
                // Rows outside the viewport are clipped anyway; skipping them
                // keeps the draw pass cheap with many tracks.
                if (top > size.height || top + rowPx < rulerPx) return@forEachIndexed
                drawRoundRect(
                    color = colors.surfaceContainerHighest.copy(alpha = 0.5f),
                    topLeft = Offset(0f, top),
                    size = Size(widthPx, rowPx),
                    cornerRadius = CornerRadius(8.dp.toPx()),
                )

                val x0 = frameToX(layer.startFrame, state.playhead, fwPx)
                val x1 = frameToX(layer.endFrame, state.playhead, fwPx)
                if (x1 < 0f || x0 > widthPx) return@forEachIndexed
                val left = max(x0, 0f)
                val right = min(x1, widthPx)
                if (right - left < 2f) return@forEachIndexed

                val color = layerColors[index % layerColors.size]
                val selected = layer.id in selectedSet
                val armed = state.trimArmedId == layer.id && layer.id != reorderLayerId
                // A selected layer pops slightly while it is being held for a
                // move, so the gesture is acknowledged before it travels.
                val popScale = if (layer.id == movingLayerId) movingScale else 1f
                val clipH = (rowPx - 6.dp.toPx()) * popScale
                val clipTop = top + (rowPx - clipH) / 2f

                if (armed) {
                    // Outer glow makes the selected clip obvious at a glance.
                    drawRoundRect(
                        color = color.copy(alpha = 0.22f),
                        topLeft = Offset(left - 3.dp.toPx(), top + 1.dp.toPx()),
                        size = Size(right - left + 6.dp.toPx(), rowPx - 2.dp.toPx()),
                        cornerRadius = CornerRadius(11.dp.toPx()),
                        style = Stroke(5.dp.toPx()),
                    )
                }
                drawRoundRect(
                    color = color.copy(
                        alpha = when {
                            armed -> 0.55f
                            selected -> 0.42f
                            else -> 0.30f
                        },
                    ),
                    topLeft = Offset(left, clipTop),
                    size = Size(right - left, clipH),
                    cornerRadius = CornerRadius(8.dp.toPx()),
                )
                val strokeWidth = when {
                    armed -> 2.5.dp.toPx()
                    selected -> 2.dp.toPx()
                    else -> 1.5.dp.toPx()
                }
                drawRoundRect(
                    color = color.copy(
                        alpha = when {
                            armed -> 1f
                            selected -> 0.65f
                            else -> 0.30f
                        },
                    ),
                    // Inset by half the stroke: at the viewport edges a
                    // centered stroke lost its outer half, which looked like
                    // broken corners on the left and right.
                    topLeft = Offset(
                        left + strokeWidth / 2f,
                        clipTop + strokeWidth / 2f,
                    ),
                    size = Size(
                        (right - left - strokeWidth).coerceAtLeast(1f),
                        (clipH - strokeWidth).coerceAtLeast(1f),
                    ),
                    cornerRadius = CornerRadius(8.dp.toPx() - strokeWidth / 2f),
                    style = Stroke(strokeWidth),
                )

                if (armed) {
                    // Trim grips live outside the clip, clearly separate from
                    // the body: moving and trimming never look the same.
                    val hw = 11.dp.toPx()
                    val hh = rowPx - 12.dp.toPx()
                    val hy = top + 6.dp.toPx()
                    fun grip(cx: Float) {
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(cx - hw / 2f, hy),
                            size = Size(hw, hh),
                            cornerRadius = CornerRadius(5.dp.toPx()),
                        )
                        for (side in listOf(-1f, 1f)) {
                            drawLine(
                                color = colors.surface,
                                start = Offset(cx + side * 1.8.dp.toPx(), hy + hh * 0.30f),
                                end = Offset(cx + side * 1.8.dp.toPx(), hy + hh * 0.70f),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                    }
                    // Sits just outside the clip so the trim target is
                    // visually distinct from the body used for moving.
                    val leftGripX = x0 - 18.dp.toPx()
                    val rightGripX = x1 + 18.dp.toPx()
                    if (leftGripX in 0f..widthPx) grip(leftGripX)
                    if (rightGripX in 0f..widthPx) grip(rightGripX)
                }

                val layout = cachedLabel(
                    layer.name,
                    clipStyle,
                    (right - left - 24.dp.toPx()).toInt().coerceAtLeast(1),
                )
                drawText(
                    textLayoutResult = layout,
                    topLeft = Offset(left + 12.dp.toPx(), top + rowPx / 2f - layout.size.height / 2f),
                    color = if (selected) color else color.copy(alpha = 0.9f),
                )
            }
            }

            // bottom scroll strip
            run {
                val stripTop = size.height - StripHeight.toPx() + 6.dp.toPx()
                val trackLeft = 12.dp.toPx()
                val trackW = size.width - 24.dp.toPx()
                drawRoundRect(
                    color = colors.surfaceContainerHighest,
                    topLeft = Offset(trackLeft, stripTop),
                    size = Size(trackW, 8.dp.toPx()),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
                val span = max(state.projectEnd.toFloat(), 1f)
                val visible = widthPx / fwPx
                val minThumb = min(24.dp.toPx(), trackW)
                val thumbW = (visible / span * trackW).coerceIn(minThumb, max(trackW, minThumb))
                val thumbCenter = trackLeft + (state.playhead / span) * trackW
                val thumbMax = (trackLeft + trackW - thumbW).coerceAtLeast(trackLeft)
                val thumbLeft = (thumbCenter - thumbW / 2f).coerceIn(trackLeft, thumbMax)
                drawRoundRect(
                    color = colors.primary.copy(alpha = 0.6f),
                    topLeft = Offset(thumbLeft, stripTop),
                    size = Size(thumbW, 8.dp.toPx()),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }

            drawLine(
                color = colors.error,
                start = Offset(centerX, 0f),
                // Stop above the scroll strip: the thumb there stayed
                // hidden under the playhead line.
                end = Offset(centerX, size.height - StripHeight.toPx()),
                strokeWidth = 2.dp.toPx(),
            )
            drawRoundRect(
                color = colors.error,
                topLeft = Offset(centerX - 6.dp.toPx(), 0f),
                size = Size(12.dp.toPx(), 4.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
        }

        val velocityTracker = remember { VelocityTracker() }
        var dragLayer by remember { mutableStateOf<TimelineLayer?>(null) }
        var dragMode by remember { mutableIntStateOf(0) } // 0 none, 1 pan, 2 move, 3 start, 4 end
        var dragPx by remember { mutableFloatStateOf(0f) }
        var dragTotalX by remember { mutableFloatStateOf(0f) }
        var dragTotalY by remember { mutableFloatStateOf(0f) }
        var groupStarts by remember { mutableStateOf<Map<String, Int>?>(null) }
        var autoPanFrames by remember { mutableIntStateOf(0) }
        // Absolute pan origin: the view follows the finger's total travel, so
        // fast direction changes can never lose or double movement.
        var panStartX by remember { mutableFloatStateOf(0f) }
        var panStartPlayhead by remember { mutableIntStateOf(0) }

        // ruler gestures: pan one frame at a time (fractional remainder kept) + pinch zoom
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(RulerHeight)
                .pointerInput(Unit) {
                    var remainder = 0f
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        vm.beginScrub()
                        var lastX = down.position.x
                        var lastTime = down.uptimeMillis
                        var velocity = 0f
                        var pressed = true
                        // Work area hit test: only the bottom strip of the
                        // ruler, and only while a work area exists.
                        val workAtDown = vm.state.value.workArea
                        val hitZone = with(density) { 18.dp.toPx() }
                        val workMode =
                            if (workAtDown == null || down.position.y < rulerPx - hitZone) 0
                            else {
                                val fw = with(density) { frameWidth.dp.toPx() }
                                val ph = vm.state.value.playhead
                                val xs = centerX + (workAtDown.startFrame - ph) * fw
                                val xe = centerX + (workAtDown.endFrame - ph) * fw
                                val tol = with(density) { 22.dp.toPx() }
                                when {
                                    abs(down.position.x - xs) <= tol -> 1
                                    abs(down.position.x - xe) <= tol -> 2
                                    down.position.x in xs..xe -> 3
                                    else -> 0
                                }
                            }
                        val startAtDown = workAtDown?.startFrame ?: 0
                        val endAtDown = workAtDown?.endFrame ?: 0
                        val downX = down.position.x
                        var workAutoPan = 0
                        if (workMode != 0) vm.beginEdit()
                        while (pressed) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            val zoom = event.calculateZoom()
                            if (zoom != 1f) {
                                // Snap pinch zoom to the same 25 point steps
                                // as the buttons, so it never shows values
                                // like 115%.
                                val raw = frameWidth * zoom
                                val p = (
                                    100.0 * log2((raw / DefaultFrameWidth).toDouble())
                                    / ZoomStepPoints
                                    ).roundToInt() * ZoomStepPoints
                                frameWidth = frameWidthFor(
                                    p.coerceIn(MinZoomPoints, MaxZoomPoints),
                                )
                            }
                            val pan = event.calculatePan()
                            if (workMode != 0 && change != null) {
                                val fw = with(density) { frameWidth.dp.toPx() }
                                // Auto-scroll at the ruler edges: immediate
                                // and fast, scaled by the distance into the
                                // edge zone.
                                val edge = with(density) { 40.dp.toPx() }
                                val x = change.position.x
                                val depth = when {
                                    x < edge -> (edge - x) / edge
                                    x > size.width - edge -> (x - (size.width - edge)) / edge
                                    else -> 0f
                                }.coerceIn(0f, 1f)
                                val dir = when {
                                    x < edge -> -1
                                    x > size.width - edge -> 1
                                    else -> 0
                                }
                                val step = if (dir == 0) 0 else dir * (1 + (depth * 4f).roundToInt())
                                if (step != 0) {
                                    val before = vm.state.value.playhead
                                    vm.seek(before + step)
                                    workAutoPan += vm.state.value.playhead - before
                                }
                                val frameAt = { fx: Float ->
                                    vm.state.value.playhead + ((fx - centerX) / fw).roundToInt()
                                }
                                when (workMode) {
                                    1 -> vm.setWorkArea(frameAt(x), endAtDown)
                                    2 -> vm.setWorkArea(startAtDown, frameAt(x))
                                    3 -> {
                                        val delta =
                                            ((x - downX) / fw).roundToInt() + workAutoPan
                                        val maxEnd = vm.state.value.projectEnd
                                        val shift = delta.coerceIn(
                                            -startAtDown,
                                            (maxEnd - endAtDown).coerceAtLeast(0),
                                        )
                                        vm.setWorkArea(
                                            startAtDown + shift,
                                            endAtDown + shift,
                                        )
                                    }
                                }
                            } else if (pan.x != 0f) {
                                remainder += pan.x
                                val currentFw = with(density) { frameWidth.dp.toPx() }
                                val whole = (remainder / currentFw).roundToInt()
                                if (whole != 0) {
                                    remainder -= whole * currentFw
                                    vm.seek(vm.state.value.playhead - whole)
                                }
                            }
                            if (change == null) break
                            val dt = (change.uptimeMillis - lastTime).coerceAtLeast(1)
                            velocity = velocity * 0.7f + (change.position.x - lastX) / dt * 1000f * 0.3f
                            lastX = change.position.x
                            lastTime = change.uptimeMillis
                            pressed = change.pressed
                            if (change.pressed) change.consume()
                        }
                        if (workMode != 0) vm.endEdit()
                        if (workMode == 0) {
                            val currentFw = with(density) { frameWidth.dp.toPx() }
                            vm.fling(-velocity / currentFw)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { position ->
                        // A tap on the work area bar edits it, it does not
                        // move the playhead.
                        if (vm.state.value.workArea != null &&
                            position.y > rulerPx - 18.dp.toPx()
                        ) {
                            return@detectTapGestures
                        }
                        // Cancel inertia/playback first, then place the
                        // playhead exactly where the ruler was tapped.
                        vm.beginScrub()
                        val currentFw = with(density) { frameWidth.dp.toPx() }
                        vm.seek(vm.state.value.playhead + ((position.x - centerX) / currentFw).roundToInt())
                    }
                },
        )

        // one gesture surface for the whole track area: dragging a clip moves
        // or trims it, dragging anywhere else pans the timeline (with fling)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height((maxHeight - RulerHeight - StripHeight).coerceAtLeast(1.dp))
                .offset(y = RulerHeight)
                // Passive press feedback: observes without consuming, so a
                // held selected clip pops immediately and settles back on
                // release, even if it was never moved.
                .pointerInput(state.layers.size) {
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val index = layerIndexAt(down.position.y)
                        val layer = vm.state.value.layers.getOrNull(index)
                        if (layer != null && vm.isTrimArmed(layer.id)) {
                            val currentFw = with(density) { frameWidth.dp.toPx() }
                            val x0 = frameToX(layer.startFrame, vm.state.value.playhead, currentFw)
                            val x1 = frameToX(layer.endFrame, vm.state.value.playhead, currentFw)
                            if (down.position.x in (x0 + handlePx)..(x1 - handlePx)) {
                                movingLayerId = layer.id
                                var pressed = true
                                while (pressed) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    pressed = change != null && change.pressed
                                }
                                movingLayerId = null
                            }
                        }
                    }
                }
                .pointerInput(state.layers.size) {
                    detectTapGestures { position ->
                        val index = layerIndexAt(position.y)
                        val layer = vm.state.value.layers.getOrNull(index)
                        if (layer == null) {
                            vm.select(null)
                        } else {
                            val currentFw = with(density) { frameWidth.dp.toPx() }
                            val x0 = frameToX(layer.startFrame, vm.state.value.playhead, currentFw)
                            val x1 = frameToX(layer.endFrame, vm.state.value.playhead, currentFw)
                            val gripInner = 12.dp.toPx()
                            // Only the clip body selects; tapping the empty
                            // space beside it clears the selection. A long
                            // press there still reorders the track.
                            vm.select(
                                if (position.x in (x0 - gripInner)..(x1 + gripInner)) layer.id
                                else null,
                            )
                        }
                    }
                }
                .pointerInput(state.layers.size) {
                    detectDragGestures(
                        onDragStart = { position ->
                            vm.beginScrub()
                            vm.beginEdit()
                            velocityTracker.resetTracking()
                            velocityTracker.addPosition(android.os.SystemClock.uptimeMillis(), position)
                            val index = layerIndexAt(position.y)
                            val layer = vm.state.value.layers.getOrNull(index)
                            dragPx = 0f
                            panStartX = position.x
                            panStartPlayhead = vm.state.value.playhead
                            autoPanFrames = 0
                            dragLayer = null
                            dragMode = 0
                            groupStarts = null
                            if (layer != null) {
                                val currentFw = with(density) { frameWidth.dp.toPx() }
                                val x0 = frameToX(layer.startFrame, vm.state.value.playhead, currentFw)
                                val x1 = frameToX(layer.endFrame, vm.state.value.playhead, currentFw)
                                // Only an explicitly selected layer can be
                                // edited. Trim grips extend outside the clip.
                                val armed = vm.isTrimArmed(layer.id)
                                // Three clear zones per edge: body (move),
                                // inner grab area, and the outer grip itself.
                                // A 1-frame clip still gets a ~29dp body.
                                val gripOuter = 32.dp.toPx()
                                val gripInner = 12.dp.toPx()
                                val startGrip = position.x in (x0 - gripOuter)..(x0 - gripInner)
                                val endGrip = position.x in (x1 + gripInner)..(x1 + gripOuter)
                                val inBody = position.x in (x0 - gripInner)..(x1 + gripInner)
                                dragMode = when {
                                    armed && startGrip -> 3
                                    armed && endGrip -> 4
                                    inBody -> if (armed) 2 else 1
                                    else -> 1 // beside the clip: pan or scroll
                                }
                                if (dragMode in 2..4) {
                                    dragLayer = layer
                                    if (dragMode == 2) {
                                        movingLayerId = layer.id
                                        val selectedNow = vm.state.value.selectedIds
                                        if (layer.id in selectedNow && selectedNow.size > 1) {
                                            groupStarts = vm.state.value.layers
                                                .filter { it.id in selectedNow }
                                                .associate { it.id to it.startFrame }
                                        }
                                    }
                                }
                                dragTotalX = 0f
                                dragTotalY = 0f
                            } else {
                                dragMode = 1
                                dragTotalX = 0f
                                dragTotalY = 0f
                            }
                        },
                        onDrag = { change, amount ->
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            val currentFw = with(density) { frameWidth.dp.toPx() }
                            val layer = dragLayer
                            if (dragMode == 0) return@detectDragGestures
                            if (dragMode == 1) {
                                // Decide once per gesture: a mostly vertical
                                // drag scrolls the track rows, a mostly
                                // horizontal one pans the timeline. Track
                                // scrolling stays confined to the track area
                                // because this surface starts below the ruler.
                                dragTotalX += amount.x
                                dragTotalY += amount.y
                                val slop = with(density) { 10.dp.toPx() }
                                if (maxTrackScroll > 0f &&
                                    abs(dragTotalY) > slop && abs(dragTotalY) > abs(dragTotalX)
                                ) {
                                    dragMode = 5
                                }
                            }
                            if (dragMode == 5) {
                                val before = trackScroll.floatValue
                                trackScroll.floatValue = (before - amount.y)
                                    .coerceIn(0f, maxTrackScroll)
                                if (trackScroll.floatValue == before &&
                                    abs(amount.x) > abs(amount.y)
                                ) {
                                    // Scroll limit reached and the finger is
                                    // moving sideways: back to panning
                                    // instead of staying stuck.
                                    dragMode = 1
                                    dragTotalX = 0f
                                    dragTotalY = 0f
                                }
                                return@detectDragGestures
                            }
                            if (dragMode == 1 || layer == null) {
                                // Absolute mapping: playhead at the finger's
                                // position relative to where the drag began.
                                // Fast back-and-forth swipes used to cancel
                                // out in the incremental remainder.
                                val whole =
                                    ((change.position.x - panStartX) / currentFw).roundToInt()
                                vm.seek(panStartPlayhead - whole)
                                return@detectDragGestures
                            }
                            // Auto-scroll when the dragged clip reaches a
                            // view edge: immediate and fast, scaled by how
                            // deep the finger is in the edge zone.
                            val edgePx = with(density) { 56.dp.toPx() }
                            val x = change.position.x
                            val depth = when {
                                x < edgePx -> (edgePx - x) / edgePx
                                x > widthPx - edgePx -> (x - (widthPx - edgePx)) / edgePx
                                else -> 0f
                            }.coerceIn(0f, 1f)
                            val dir = when {
                                x > widthPx - edgePx -> 1
                                x < edgePx -> -1
                                else -> 0
                            }
                            val step = if (dir == 0) 0 else dir * (1 + (depth * 4f).roundToInt())
                            if (step != 0) {
                                val before = vm.state.value.playhead
                                vm.seek(before + step)
                                autoPanFrames += vm.state.value.playhead - before
                            }
                            dragPx += amount.x
                            // The layer delta must include the frames the
                            // timeline scrolled, otherwise the clip drifts
                            // away from the finger while auto-scrolling.
                            val delta = (dragPx / currentFw).roundToInt() + autoPanFrames
                            when (dragMode) {
                                2 -> {
                                    val group = groupStarts
                                    if (group != null) {
                                        vm.moveLayers(
                                            group.mapValues { (_, start) ->
                                                (start + delta).coerceAtLeast(0)
                                            },
                                        )
                                    } else {
                                        vm.moveLayer(layer.id, layer.startFrame + delta)
                                    }
                                }
                                3 -> vm.trimStart(layer.id, layer.startFrame + delta)
                                4 -> vm.trimEnd(layer.id, layer.endFrame + delta)
                            }
                        },
                        onDragEnd = {
                            when (dragMode) {
                                1 -> {
                                    val fw = with(density) { frameWidth.dp.toPx() }
                                    vm.fling(-velocityTracker.calculateVelocity().x / fw)
                                }
                                2, 3, 4 -> dragLayer?.let { vm.commitLayerEdit(it.id) }
                            }
                            vm.endEdit()
                            dragLayer = null
                            dragMode = 0
                            movingLayerId = null
                            groupStarts = null
                        },
                        onDragCancel = {
                            vm.endEdit()
                            dragLayer = null
                            dragMode = 0
                            movingLayerId = null
                            groupStarts = null
                        },
                    )
                }
                // Long press on the empty space beside a clip picks that track
                // up: it zooms (no selection ring), follows the finger and
                // swaps position live as it crosses rows.
                .pointerInput(state.layers.size) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { position ->
                            val index = layerIndexAt(position.y)
                            val layer = vm.state.value.layers.getOrNull(index)
                            if (layer != null) {
                                val currentFw = with(density) { frameWidth.dp.toPx() }
                                val x0 = frameToX(layer.startFrame, vm.state.value.playhead, currentFw)
                                val x1 = frameToX(layer.endFrame, vm.state.value.playhead, currentFw)
                                val gripInner = 12.dp.toPx()
                                val inBody = position.x in (x0 - gripInner)..(x1 + gripInner)
                                if (!inBody) {
                                    vm.beginScrub()
                                    vm.beginEdit()
                                    reorderLayerId = layer.id
                                    reorderIndex = index
                                    reorderResidual = 0f
                                    movingLayerId = layer.id
                                }
                            }
                        },
                        onDrag = { change, amount ->
                            if (reorderLayerId == null) return@detectDragGesturesAfterLongPress
                            change.consume()
                            val stride = rowPx + gapPx
                            val edge = with(density) { 56.dp.toPx() }
                            val y = change.position.y
                            val before = trackScroll.floatValue
                            if (y < edge) {
                                trackScroll.floatValue = (before - 14f)
                                    .coerceIn(0f, maxTrackScroll)
                            } else if (y > size.height - edge) {
                                trackScroll.floatValue = (before + 14f)
                                    .coerceIn(0f, maxTrackScroll)
                            }
                            reorderResidual +=
                                amount.y + (trackScroll.floatValue - before)
                            var guard = 0
                            while (reorderResidual > stride / 2 &&
                                reorderIndex < vm.state.value.layers.lastIndex && guard++ < 30
                            ) {
                                vm.reorderLayer(reorderIndex, reorderIndex + 1)
                                reorderIndex++
                                reorderResidual -= stride
                            }
                            while (reorderResidual < -stride / 2 &&
                                reorderIndex > 0 && guard++ < 30
                            ) {
                                vm.reorderLayer(reorderIndex, reorderIndex - 1)
                                reorderIndex--
                                reorderResidual += stride
                            }
                        },
                        onDragEnd = {
                            vm.endEdit()
                            reorderLayerId = null
                            reorderIndex = -1
                            reorderResidual = 0f
                            movingLayerId = null
                        },
                        onDragCancel = {
                            vm.endEdit()
                            reorderLayerId = null
                            reorderIndex = -1
                            reorderResidual = 0f
                            movingLayerId = null
                        },
                    )
                },
        )

        // bottom scroll strip: drag or fling to pan the timeline
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(StripHeight)
                .align(Alignment.BottomCenter)
                .pointerInput(state.layers.size, widthPx) {
                    val tracker = VelocityTracker()
                    var span = 1f
                    var trackW = 1f
                    var remainder = 0f
                    detectDragGestures(
                        onDragStart = { position ->
                            vm.beginScrub()
                            tracker.resetTracking()
                            tracker.addPosition(android.os.SystemClock.uptimeMillis(), position)
                            span = max(vm.state.value.projectEnd.toFloat(), 1f)
                            trackW = (size.width - 24.dp.toPx()).coerceAtLeast(1f)
                            remainder = 0f
                        },
                        onDrag = { change, amount ->
                            tracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            remainder += amount.x / trackW * span
                            val whole = remainder.toInt()
                            if (whole != 0) {
                                remainder -= whole
                                vm.seek(vm.state.value.playhead + whole)
                            }
                        },
                        onDragEnd = {
                            vm.fling(tracker.calculateVelocity().x / trackW * span)
                        },
                        onDragCancel = { },
                    )
                },
            )

            // Cut tools for the selected video clip, faint and centred just
            // above the fast-scroll strip.
            val cutLayer = state.layers.firstOrNull { it.id == state.selectedId }
            if (cutLayer?.kind == TimelineLayerKind.VIDEO) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = StripHeight + 6.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
                ) {
                    Row(modifier = Modifier.padding(horizontal = 4.dp)) {
                        IconButton(onClick = { vm.pushUndo(); vm.trimStart(cutLayer.id, state.playhead) }) {
                            Icon(
                                Icons.Rounded.FirstPage,
                                contentDescription = "Delete left of playhead",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { vm.pushUndo(); vm.splitLayerAtPlayhead(cutLayer.id) }) {
                            Icon(
                                Icons.Rounded.ContentCut,
                                contentDescription = "Split at playhead",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { vm.pushUndo(); vm.trimEnd(cutLayer.id, state.playhead) }) {
                            Icon(
                                Icons.Rounded.LastPage,
                                contentDescription = "Delete right of playhead",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            }
        }
    }
    }
}

@Composable
private fun TimelineZoomBar(
    frameWidth: Float,
    layers: List<TimelineLayer>,
    selectedId: String?,
    onSelectTrack: (String?) -> Unit,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var trackMenu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Track selection: one row per timeline track, mirroring the active
        // layer concept of the Datamosh 2 timeline panel.
        Box {
            TextButton(
                onClick = { trackMenu = true },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 6.dp,
                    vertical = 0.dp,
                ),
            ) {
                Text(
                    "Tracks",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                Icon(
                    Icons.Rounded.ArrowDropDown,
                    contentDescription = "Select track",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(expanded = trackMenu, onDismissRequest = { trackMenu = false }) {
                layers.forEachIndexed { index, layer ->
                    val selected = layer.id == selectedId
                    DropdownMenuItem(
                        text = {
                            Text(
                                "${index + 1}  ${layer.name}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                when (layer.kind) {
                                    TimelineLayerKind.VIDEO -> Icons.Rounded.Movie
                                    TimelineLayerKind.AUDIO -> Icons.Rounded.MusicNote
                                    TimelineLayerKind.ADJUSTMENT -> Icons.Rounded.Tune
                                },
                                contentDescription = null,
                            )
                        },
                        trailingIcon = if (selected) {
                            {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "Selected",
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            trackMenu = false
                            onSelectTrack(layer.id)
                        },
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onUndo, enabled = canUndo) {
            Icon(
                Icons.Rounded.Undo,
                contentDescription = "Undo",
                tint = if (canUndo) colors.onSurface
                else colors.onSurface.copy(alpha = 0.3f),
            )
        }
        IconButton(onClick = onRedo, enabled = canRedo) {
            Icon(
                Icons.Rounded.Redo,
                contentDescription = "Redo",
                tint = if (canRedo) colors.onSurface
                else colors.onSurface.copy(alpha = 0.3f),
            )
        }
        Text(
            // 0% is the default zoom; each step is 25 points.
            "${zoomPoints(frameWidth)}%",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = colors.onSurfaceVariant,
        )
        IconButton(onClick = onZoomOut, enabled = frameWidth > MinFrameWidth) {
            Icon(
                Icons.Rounded.ZoomOut,
                contentDescription = "Zoom out",
                tint = if (frameWidth > MinFrameWidth) colors.onSurface
                else colors.onSurface.copy(alpha = 0.3f),
            )
        }
        IconButton(onClick = onZoomIn, enabled = frameWidth < MaxFrameWidth) {
            Icon(
                Icons.Rounded.ZoomIn,
                contentDescription = "Zoom in",
                tint = if (frameWidth < MaxFrameWidth) colors.onSurface
                else colors.onSurface.copy(alpha = 0.3f),
            )
        }
    }
}

@Composable
private fun LayerHeaderColumn(
    state: TimelineState,
    layerColors: List<Color>,
    onSelect: (String?) -> Unit,
    onToggle: (String) -> Unit,
    onSelectRangeByIndex: (Int, Int) -> Unit,
    trackScroll: MutableFloatState,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    // Long press starts a multi-track selection; taps then add/remove rows
    // until the selection is cleared.
    var multiMode by remember { mutableStateOf(false) }
    var anchorIndex by remember { mutableIntStateOf(-1) }
    var anchorId by remember { mutableStateOf<String?>(null) }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.surfaceContainerLow)
            .padding(end = 4.dp),
    ) {
        // Drop the icon/subtitle when the panel is dragged very narrow.
        val compact = maxWidth < 108.dp
        val rowPx = with(density) { (RowHeight + RowGap).toPx() }
        val topPad = with(density) { (RulerHeight + 10.dp).toPx() }
        val stripPx = with(density) { StripHeight.toPx() }
        val viewportPx =
            (with(density) { maxHeight.toPx() } - topPad - stripPx).coerceAtLeast(0f)
        val maxScroll = max(0f, state.layers.size * rowPx - viewportPx)
        fun rowIndexAt(y: Float): Int = ((y + trackScroll.floatValue) / rowPx).toInt()
        // Track selection: keep the active track visible for single
        // selections (track menu, new layer...). A range selection manages
        // its own scrolling while dragging.
        LaunchedEffect(state.selectedId, state.layers.size, maxScroll) {
            if (state.selectedIds.size > 1) return@LaunchedEffect
            val index = state.layers.indexOfFirst { it.id == state.selectedId }
            if (index < 0 || viewportPx <= 0f) return@LaunchedEffect
            val top = index * rowPx
            val bottom = top + rowPx
            val current = trackScroll.floatValue.coerceIn(0f, maxScroll)
            trackScroll.floatValue = when {
                top < current -> top
                bottom > current + viewportPx -> (bottom - viewportPx).coerceAtMost(maxScroll)
                else -> current
            }
        }
        Column(modifier = Modifier.fillMaxSize()) {
            // Align the first header with the first track row of the canvas.
            Spacer(Modifier.height(RulerHeight + 10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds()
                    .pointerInput(state.layers.size) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { position ->
                                val index = rowIndexAt(position.y)
                                if (index in state.layers.indices) {
                                    multiMode = true
                                    anchorIndex = index
                                    anchorId = state.layers[index].id
                                    onSelectRangeByIndex(index, index)
                                }
                            },
                            onDrag = { change, amount ->
                                if (anchorIndex < 0) return@detectDragGesturesAfterLongPress
                                change.consume()
                                val edge = with(density) { 48.dp.toPx() }
                                val y = change.position.y
                                val before = trackScroll.floatValue
                                if (y < edge) {
                                    trackScroll.floatValue = (before - 18f)
                                        .coerceIn(0f, maxScroll)
                                } else if (y > size.height - edge) {
                                    trackScroll.floatValue = (before + 18f)
                                        .coerceIn(0f, maxScroll)
                                }
                                val index = (
                                    (y + trackScroll.floatValue) / rowPx
                                    ).toInt().coerceIn(0, state.layers.lastIndex)
                                onSelectRangeByIndex(anchorIndex, index)
                            },
                            onDragEnd = { anchorIndex = -1 },
                            onDragCancel = { anchorIndex = -1 },
                        )
                    }
                    .pointerInput(state.layers.size) {
                        // Plain drag: no layer movement in the header. Only
                        // the empty area below the rows scrolls the list.
                        var scrollOnly = false
                        detectDragGestures(
                            onDragStart = { position ->
                                scrollOnly = rowIndexAt(position.y) !in state.layers.indices
                            },
                            onDrag = { change, amount ->
                                if (scrollOnly) {
                                    change.consume()
                                    trackScroll.floatValue =
                                        (trackScroll.floatValue - amount.y)
                                            .coerceIn(0f, maxScroll)
                                }
                            },
                        )
                    }
                    .pointerInput(state.layers.size) {
                        detectTapGestures { position ->
                            if (rowIndexAt(position.y) !in state.layers.indices) {
                                multiMode = false
                                onSelect(null)
                            }
                        }
                    },
            ) {
                // Rows are positioned individually with the same formula as
                // the canvas (index * stride - scroll). A Column clamped to
                // the viewport used to squeeze later rows to zero height and
                // drift out of alignment with the timeline side.
                val selectedSet =
                    if (state.selectedIds.isNotEmpty()) state.selectedIds
                    else setOfNotNull(state.selectedId)
                val scroll = trackScroll.floatValue.coerceIn(0f, maxScroll)
                state.layers.forEachIndexed { index, layer ->
                    LayerHeaderRow(
                        layer = layer,
                        color = layerColors[index % layerColors.size],
                        selected = layer.id in selectedSet,
                        compact = compact,
                        onSelect = {
                            when {
                                !multiMode -> onSelect(it)
                                // Tapping the row that started the range
                                // finishes multi-select instead of
                                // removing it.
                                it == anchorId -> {
                                    multiMode = false
                                    onSelect(it)
                                }
                                else -> onToggle(it)
                            }
                        },
                        modifier = Modifier.offset {
                            IntOffset(
                                0,
                                (index * rowPx - scroll).roundToInt(),
                            )
                        },
                    )
                }
            }
            Spacer(Modifier.height(StripHeight))
        }
    }
}

@Composable
private fun LayerHeaderRow(
    layer: TimelineLayer,
    color: Color,
    selected: Boolean,
    compact: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { onSelect(layer.id) },
        shape = RoundedCornerShape(8.dp),
        color = if (selected) color.copy(alpha = 0.32f)
        else colors.surfaceContainerHighest.copy(alpha = 0.55f),
        border = if (selected) BorderStroke(2.dp, color) else null,
        modifier = modifier
            .fillMaxWidth()
            .height(RowHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(26.dp)
                    .background(color, RoundedCornerShape(2.dp)),
            )
            if (!compact) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    when (layer.kind) {
                        TimelineLayerKind.VIDEO -> Icons.Rounded.Movie
                        TimelineLayerKind.AUDIO -> Icons.Rounded.MusicNote
                        TimelineLayerKind.ADJUSTMENT -> Icons.Rounded.Tune
                    },
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(15.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    layer.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.onSurface,
                )
                if (!compact) {
                    Text(
                        when (layer.kind) {
                            TimelineLayerKind.VIDEO -> "Video"
                            TimelineLayerKind.AUDIO -> "Audio"
                            TimelineLayerKind.ADJUSTMENT ->
                                layer.datamosh?.let { config ->
                                    when (config.type) {
                                        DatamoshType.REMOVE -> "Remove"
                                        DatamoshType.MULTIPLY -> "Multiply"
                                        DatamoshType.SWAP -> {
                                            val role = config.role.name.lowercase()
                                                .replaceFirstChar { it.uppercase() }
                                            "Swap · $role"
                                        }
                                    }
                                } ?: "Datamosh"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
private fun formatTimecode(frame: Int, fps: Double): String {
    val safeFps = fps.coerceIn(1.0, 240.0)
    val fpsInt = safeFps.roundToInt().coerceAtLeast(1)
    val seconds = frame / safeFps
    val totalSeconds = seconds.toInt()
    val ff = ((seconds - totalSeconds) * fpsInt).roundToInt().coerceIn(0, fpsInt - 1)
    return String.format("%02d:%02d:%02d", totalSeconds / 60, totalSeconds % 60, ff)
}
