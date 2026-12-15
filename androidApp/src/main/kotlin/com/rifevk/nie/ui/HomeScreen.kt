package com.rifevk.nie.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rifevk.nie.MainViewModel
import com.rifevk.nie.TimelineViewModel
import com.rifevk.nie.shared.util.Fmt

@Composable
fun HomeScreen(
    vm: MainViewModel,
    timelineVm: TimelineViewModel,
    onPickVideo: () -> Unit,
    onPickTimelineVideo: () -> Unit,
    onOpenConfigure: () -> Unit,
    onOpenTimeline: () -> Unit,
    onNewComp: () -> Unit,
    onRequestAllFiles: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val allFiles = rememberAllFilesAccess()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LogoMark(size = 46)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Rymosh", style = MaterialTheme.typography.titleLarge)
                }
            }
        }

        item {
            HeroCard(
                probing = state.probing,
                pickedName = state.picked?.video?.displayName,
                onPickVideo = onPickVideo,
                onOpenConfigure = onOpenConfigure,
            )
        }

        item { TimelineCard(timelineVm = timelineVm, onOpenTimeline = onOpenTimeline, onNewComp = onNewComp, onPickVideo = onPickTimelineVideo) }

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
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Movies folder access", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Allow all files access to save into Movies/rifevulkan. Without it, videos go to the app folder.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = onRequestAllFiles) { Text("Allow") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineCard(
    timelineVm: TimelineViewModel,
    onOpenTimeline: () -> Unit,
    onNewComp: () -> Unit,
    onPickVideo: () -> Unit,
) {
    val timeline by timelineVm.state.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = colors.primaryContainer),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
        ) {
            Column {
                Surface(
                    shape = CircleShape,
                    color = colors.surface.copy(alpha = 0.55f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "DATAMOSH • GLITCH",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "Datamosh any video",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.onPrimaryContainer,
                )
                Spacer(Modifier.height(10.dp))
                if (timeline.layers.isNotEmpty()) {
                    Text(
                        "${timeline.layers.size} layers · ${Fmt.duration(timeline.durationMs)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                }
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onNewComp) { Text("New comp") }
                    FilledTonalButton(onClick = onPickVideo) { Text("Pick a video") }
                }
                if (timeline.layers.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(onClick = onOpenTimeline) { Text("Open comp") }
                }
            }
        }
    }
}

@Composable
private fun HeroCard(
    probing: Boolean,
    pickedName: String?,
    onPickVideo: () -> Unit,
    onOpenConfigure: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
        ) {
            Column {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "RIFE · VULKAN · ARM64",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "Make any video\nbuttery smooth",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(18.dp))
                if (probing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Reading video…", style = MaterialTheme.typography.labelLarge)
                    }
                } else if (pickedName != null) {
                    Column {
                        Text(
                            pickedName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenConfigure) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Configure")
                            }
                            FilledTonalButton(onClick = onPickVideo) { Text("Change") }
                        }
                    }
                } else {
                    Button(onClick = onPickVideo) {
                        Icon(Icons.Rounded.Movie, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Pick a video")
                    }
                }
            }
        }
    }
}

@Composable
fun LogoMark(size: Int) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size / 3.4).dp))
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.SlowMotionVideo,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size((size * 0.6).dp),
        )
    }
}
