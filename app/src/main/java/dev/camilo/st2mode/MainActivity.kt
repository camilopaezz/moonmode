package dev.camilo.st2mode

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import dev.camilo.st2mode.ble.St2GattClient
import dev.camilo.st2mode.live.St2LiveStatus
import dev.camilo.st2mode.ui.HomeScreen
import dev.camilo.st2mode.ui.SettingsScreen
import dev.camilo.st2mode.ui.TuningScreen
import dev.camilo.st2mode.ui.common.predictiveBackPreview
import dev.camilo.st2mode.ui.common.screenTransform
import dev.camilo.st2mode.ui.theme.St2ModeTheme
import dev.camilo.st2mode.widget.St2ModeWidget
import dev.camilo.st2mode.widget.St2WidgetRefresh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Home is the root; Tuning and Settings each sit one level below it. */
private enum class Screen { Home, Tuning, Settings }

class MainActivity : ComponentActivity() {
    private lateinit var client: St2GattClient
    private var sessionHeld = false
    private var foregroundHeld = false
    private var bluetoothAllowed by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        bluetoothAllowed = client.hasPermissions()
        val ok = grants[Manifest.permission.BLUETOOTH_CONNECT] == true &&
            grants[Manifest.permission.BLUETOOTH_SCAN] == true
        if (ok) {
            client.refreshBonded()
        } else {
            // refreshBonded reports permission denied
            client.refreshBonded()
        }
    }

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { lifecycleScope.launch { St2LiveStatus.sync(this@MainActivity) } }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        St2WidgetRefresh.sync(this@MainActivity)
        client = St2Session.acquire(this)
        bluetoothAllowed = client.hasPermissions()
        sessionHeld = true
        enableEdgeToEdge()
        if (client.hasPermissions()) {
            client.refreshBonded()
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN,
                ),
            )
        }
        val settings = AppSettings(this)
        val connectOnOpen = settings.state.value.connectOnOpen
        setContent {
            val preferences by settings.state.collectAsState()
            var screen by rememberSaveable { mutableStateOf(Screen.Home) }
            St2ModeTheme(preferences) {
                val lightBars = MaterialTheme.colorScheme.surface.luminance() > 0.5f
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = lightBars
                        isAppearanceLightNavigationBars = lightBars
                    }
                }
                val ui by client.state.collectAsState()
                LaunchedEffect(ui.selectedAddress, bluetoothAllowed) {
                    St2Session.connectOnOpenIfNeeded(connectOnOpen)
                }
                // Predictive back shrinks the pushed screen with the gesture; committing plays the
                // backward screen transition from that preview.
                val back = remember { Animatable(0f) }
                var backEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
                val scope = rememberCoroutineScope()
                val motion = MaterialTheme.motionScheme
                val settle = motion.defaultSpatialSpec<Float>()
                LaunchedEffect(screen) { if (screen != Screen.Home) back.snapTo(0f) }
                PredictiveBackHandler(enabled = screen != Screen.Home) { progress ->
                    try {
                        progress.collect { event ->
                            backEdge = event.swipeEdge
                            back.snapTo(event.progress)
                        }
                        screen = Screen.Home
                    } catch (cancelled: CancellationException) {
                        scope.launch { back.animateTo(0f, settle) }
                        throw cancelled
                    }
                }
                AnimatedContent(
                    screen,
                    modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    transitionSpec = { screenTransform(motion, forward = targetState != Screen.Home) },
                    label = "screen",
                ) { shown ->
                    when (shown) {
                        Screen.Tuning -> Box(Modifier.predictiveBackPreview({ back.value }, backEdge)) {
                            TuningScreen(ui, onBack = { screen = Screen.Home }, onEq = client::setEq)
                        }
                        Screen.Settings -> Box(Modifier.predictiveBackPreview({ back.value }, backEdge)) {
                            SettingsScreen(ui, preferences, bluetoothAllowed,
                                onBack = { screen = Screen.Home }, onSelect = {
                                    client.select(it)
                                }, onReset = {
                                    client.resetSelectedEndpoint()
                                    screen = Screen.Home
                                }, onUpdate = {
                                    val enablingLiveStatus = it.liveStatus && !preferences.liveStatus
                                    settings.update(it)
                                    St2WidgetRefresh.sync(this@MainActivity)
                                    if (enablingLiveStatus && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                        PackageManager.PERMISSION_GRANTED) {
                                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        lifecycleScope.launch { St2LiveStatus.sync(this@MainActivity) }
                                    }
                                })
                        }
                        Screen.Home -> HomeScreen(
                            state = ui,
                            onSettings = { screen = Screen.Settings },
                            onConnect = {
                                if (client.hasPermissions()) {
                                    St2LiveStatus.userConnected()
                                    client.connect()
                                    lifecycleScope.launch { St2LiveStatus.sync(this@MainActivity) }
                                } else {
                                    permissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.BLUETOOTH_CONNECT,
                                            Manifest.permission.BLUETOOTH_SCAN,
                                        ),
                                    )
                                }
                            },
                            onDisconnect = {
                                St2LiveStatus.userDisconnected(this@MainActivity)
                                client.disconnect()
                            },
                            onEndpoint = client::confirmEndpoint,
                            onMode = client::setMode,
                            onTuning = { screen = Screen.Tuning },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::client.isInitialized) {
            if (!foregroundHeld) {
                St2Session.activityResumed()
                foregroundHeld = true
            }
            bluetoothAllowed = client.hasPermissions()
            St2Session.setPolling(SessionOwner.Activity, true)
            if (client.hasPermissions()) client.refreshBonded()
            lifecycleScope.launch { St2LiveStatus.sync(this@MainActivity) }
        }
    }

    override fun onPause() {
        if (foregroundHeld) {
            St2Session.activityPaused()
            foregroundHeld = false
        }
        if (::client.isInitialized) St2Session.setPolling(SessionOwner.Activity, false)
        St2ModeWidget.updateAll(this)
        super.onPause()
    }

    override fun onDestroy() {
        if (sessionHeld) {
            St2Session.release()
            sessionHeld = false
        }
        super.onDestroy()
    }
}
