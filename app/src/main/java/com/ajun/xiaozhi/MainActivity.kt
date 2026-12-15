package com.ajun.xiaozhi

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ajun.xiaozhi.ui.HomeScreen
import com.ajun.xiaozhi.ui.SettingsScreen
import com.ajun.xiaozhi.ui.SetupScreen
import com.ajun.xiaozhi.ui.theme.XiaoZhiTheme
import com.ajun.xiaozhi.viewmodel.AssistantViewModel
import com.ajun.xiaozhi.viewmodel.Phase

private enum class Screen { HOME, SETTINGS }

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: AssistantViewModel = viewModel()
            AppRoot(vm)
        }
    }
}

@Composable
private fun AppRoot(vm: AssistantViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val bind by vm.bind.collectAsStateWithLifecycle()
    val selfCheck by vm.selfCheck.collectAsStateWithLifecycle()

    var screen by remember { mutableStateOf(Screen.HOME) }
    var askedPermission by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.refreshWake()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.onEnterForeground()
                Lifecycle.Event.ON_STOP -> vm.onLeaveForeground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val needSetup = !settings.bound && !settings.hasMqtt && settings.manualWsUrl.isBlank()

    XiaoZhiTheme(themeMode = settings.theme) {
        if (needSetup) {
            SetupScreen(
                bind = bind,
                settings = settings,
                selfCheck = selfCheck,
                onRunSelfCheck = { vm.runSelfCheck() },
                onDismissSelfCheck = { vm.clearSelfCheck() },
                onStartActivation = { vm.startActivation() },
                onEnterApp = { vm.onEnterForeground() },
                onSaveOta = { vm.setOtaUrl(it) },
                onSaveManual = { url, token -> vm.setManualWs(url, token) }
            )
        } else {
            LaunchedEffect(Unit) {
                if (!vm.hasMicPermission() && !askedPermission) {
                    askedPermission = true
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }

            BackHandler(enabled = screen == Screen.SETTINGS) { screen = Screen.HOME }

            AnimatedContent(
                targetState = screen,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "screen"
            ) { target ->
                when (target) {
                    Screen.HOME -> HomeScreen(
                        ui = ui,
                        settings = settings,
                        onOpenSettings = { screen = Screen.SETTINGS },
                        onPressStart = { vm.startVoice("manual") },
                        onPressEnd = { vm.stopVoice() },
                        onToggleTalk = {
                            if (ui.phase == Phase.LISTENING) vm.stopVoice() else vm.startVoice("manual")
                        },
                        onInterrupt = { vm.interrupt() },
                        onSendText = { vm.sendText(it) },
                        onToggleMute = { vm.toggleMute() },
                        onDismissError = { vm.clearError() }
                    )

                    Screen.SETTINGS -> SettingsScreen(
                        vm = vm,
                        settings = settings,
                        ui = ui,
                        onBack = { screen = Screen.HOME }
                    )
                }
            }
        }
    }
}
