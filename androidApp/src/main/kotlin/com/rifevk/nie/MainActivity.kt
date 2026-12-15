package com.rifevk.nie

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rifevk.nie.core.AppLog
import com.rifevk.nie.core.TaskExitService
import com.rifevk.nie.ui.RifeVkApp
import com.rifevk.nie.ui.theme.RifeVkTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            val vm: MainViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            RifeVkTheme(settings = settings) {
                RifeVkApp(vm = vm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Lets the service report task removal (swipe from recents).
        startService(Intent(this, TaskExitService::class.java))
    }

    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations) {
            // Explicit exit: back out of the app or close the task.
            AppLog.clear()
            stopService(Intent(this, TaskExitService::class.java))
        }
        super.onDestroy()
    }
}
