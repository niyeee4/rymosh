package com.rifevk.nie.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.rifevk.nie.MainViewModel
import com.rifevk.nie.TimelineLayerKind
import com.rifevk.nie.TimelineViewModel
import java.io.File

private data class NavItem(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val bottomItems = listOf(
    NavItem("home", "Home", Icons.Rounded.Home),
    NavItem("history", "History", Icons.Rounded.History),
    NavItem("settings", "Settings", Icons.Rounded.Settings),
)

private val bottomRoutes = bottomItems.map { it.route }.toSet()

private fun NavHostController.goHome() {
    if (!popBackStack("home", false)) {
        navigate("home") { launchSingleTop = true }
    }
}

/**
 * Deterministic tab navigation. The previous saveState/restoreState pattern got
 * confused when a tab was reached with a plain navigate() (e.g. "See all"), so
 * pressing Home could keep the History entry on screen.
 */
private fun NavHostController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { inclusive = false }
        launchSingleTop = true
    }
}

@Composable
fun RifeVkApp(vm: MainViewModel) {
    val timelineVm: TimelineViewModel = viewModel()
    val nav = rememberNavController()
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val updateProgress by vm.updateProgress.collectAsStateWithLifecycle()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "home"

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { vm.pickVideo(it) }
    }
    // "Pick a video" on the datamosh card: import straight into the timeline
    // and open it, skipping the comp step (the comp follows the video).
    val timelinePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            // Picking a video starts a fresh project: whatever was built with
            // New comp is discarded and the comp follows this video.
            timelineVm.resetProject()
            timelineVm.addMedia(it, TimelineLayerKind.VIDEO)
            timelineVm.setHideVideoTool(true)
            nav.navigate("timeline") { launchSingleTop = true }
        }
    }
    val storageAccess = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { }
    val legacyStorage = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    val requestAllFiles: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 30) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
            runCatching { storageAccess.launch(intent) }.onFailure {
                runCatching {
                    storageAccess.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        } else {
            legacyStorage.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    val openOutput: (String) -> Unit = { path ->
        runCatching {
            val file = File(path)
            require(file.exists()) { "File not found" }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            context.startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "video/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        }.onFailure {
            Toast.makeText(context, it.message ?: "Cannot open video", Toast.LENGTH_SHORT).show()
        }
    }

    val shareOutput: (String) -> Unit = { path ->
        runCatching {
            val file = File(path)
            require(file.exists()) { "File not found" }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "video/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Share video",
                )
            )
        }.onFailure {
            Toast.makeText(context, it.message ?: "Cannot share video", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        vm.openConfigure.collect { nav.navigate("configure") }
    }

    LaunchedEffect(Unit) {
        // Silent: nothing is shown when there is no update or no network.
        vm.checkForUpdates()
    }

    if (!rememberAllFilesAccess()) {
        StoragePermissionGate(onRequest = requestAllFiles)
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            Column {
                if (state.running && route != "running") {
                    MiniJobBar(progress = state.progress) {
                        nav.navigate("running") { launchSingleTop = true }
                    }
                }
                if (route in bottomRoutes) {
                    NavigationBar {
                        bottomItems.forEach { item ->
                            val selected = backStack?.destination?.hierarchy?.any { it.route == item.route } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { nav.navigateToTab(item.route) },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label) },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = "home",
            modifier = Modifier
                .padding(padding)
                .background(MaterialTheme.colorScheme.background),
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
        ) {
            composable("home") {
                HomeScreen(
                    vm = vm,
                    timelineVm = timelineVm,
                    onPickVideo = { picker.launch(arrayOf("video/*")) },
                    onPickTimelineVideo = { timelinePicker.launch(arrayOf("video/*")) },
                    onOpenConfigure = { nav.navigate("configure") },
                    onOpenTimeline = {
                        nav.navigate("timeline") { launchSingleTop = true }
                    },
                    onNewComp = {
                        timelineVm.resetProject()
                        nav.navigate("timeline") { launchSingleTop = true }
                    },
                    onRequestAllFiles = requestAllFiles,
                )
            }
            composable("timeline") {
                TimelineScreen(
                    vm = timelineVm,
                    onBack = { nav.popBackStack() },
                )
            }
            composable("configure") {
                ConfigureScreen(
                    vm = vm,
                    onBack = { nav.popBackStack() },
                    onStart = { options ->
                        vm.startJob(options)
                        nav.navigate("running")
                    },
                    onRequestAllFiles = requestAllFiles,
                )
            }
            composable("running") {
                RunningScreen(
                    vm = vm,
                    onNewJob = {
                        vm.clearPicked()
                        nav.goHome()
                    },
                    onOpenOutput = openOutput,
                    onShareOutput = shareOutput,
                    onBack = { nav.goHome() },
                )
            }
            composable("history") {
                HistoryScreen(vm = vm, onOpenOutput = openOutput)
            }
            composable("settings") {
                SettingsScreen(
                    vm = vm,
                    onRequestAllFiles = requestAllFiles,
                    onOpenLicenses = { nav.navigate("licenses") { launchSingleTop = true } },
                )
            }
            composable("licenses") {
                LicensesScreen(onBack = { nav.popBackStack() })
            }
        }
    }

    val pendingUpdate = update
    if (pendingUpdate != null) {
        AlertDialog(
            onDismissRequest = { vm.closeUpdate() },
            title = { Text("Update available") },
            text = {
                Column {
                    Text("Rymosh ${pendingUpdate.version}")
                    val progress = updateProgress
                    if (progress != null) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (pendingUpdate.apkUrl != null) {
                            vm.downloadAndInstallUpdate()
                        } else {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(pendingUpdate.pageUrl)),
                                )
                            }
                        }
                    },
                    enabled = updateProgress == null,
                ) { Text("Update") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.skipUpdate() }) { Text("Skip") }
                    TextButton(onClick = { vm.dismissUpdate() }) { Text("Never") }
                }
            },
        )
    }
}

@Composable
private fun StoragePermissionGate(onRequest: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LogoMark(size = 88)
        Spacer(Modifier.height(24.dp))
        Text(
            "Storage access required",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onRequest,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(10.dp))
            Text("Grant access")
        }
    }
}
