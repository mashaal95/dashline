package app.dashline

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.dashline.diag.Diagnostics
import app.dashline.nav.NavigationState
import app.dashline.ride.Ride
import app.dashline.settings.Settings
import app.dashline.ui.DashlineTheme
import app.dashline.ui.HomeActions
import app.dashline.ui.HomeModel
import app.dashline.ui.HomeScreen
import app.dashline.ui.PhoneSetup
import app.dashline.ui.SettingsActions
import app.dashline.ui.SettingsScreen
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    /** Bumped on every resume so setup checks re-read what the user changed in system settings. */
    private val resumeTick = mutableIntStateOf(0)
    private val visible = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent { DashlineTheme { DashlineApp(resumeTick.intValue, visible.value) } }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        visible.value = true
        Ride.previewWanted = true
    }

    override fun onPause() {
        visible.value = false
        Ride.previewWanted = false
        super.onPause()
    }
}

private enum class Screen { HOME, SETTINGS }

@Composable
private fun DashlineApp(resumeTick: Int, visible: Boolean) {
    val context = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var permissionTick by remember { mutableIntStateOf(0) }
    var startAfterGrant by remember { mutableStateOf(false) }
    val setup = remember(resumeTick, permissionTick) { PhoneSetup.read(context) }

    val running by Ride.running.collectAsState()
    val bike by Ride.bike.collectAsState()
    val aa by Ride.aa.collectAsState()
    val frame by Ride.preview.collectAsState()
    val nav by NavigationState.snapshot.collectAsState()

    // Probe the head unit server while the app is open and no ride is using it.
    var serverUp by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(visible, running) {
        if (!visible || running) return@LaunchedEffect
        while (true) {
            serverUp = PhoneSetup.headUnitServerUp()
            delay(10_000)
        }
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionTick++
        if (startAfterGrant && PhoneSetup.read(context).bluetoothPermission) Ride.start(context)
        startAfterGrant = false
    }
    val grant = { permissions.launch(PhoneSetup.runtimePermissions) }

    BackHandler(screen == Screen.SETTINGS) { screen = Screen.HOME }

    AnimatedContent(
        screen,
        transitionSpec = {
            val spec = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)
            if (targetState == Screen.SETTINGS) {
                (slideInHorizontally(spec) { it } + fadeIn(tween(250))) togetherWith (scaleOut(targetScale = 0.94f) + fadeOut(tween(200)))
            } else {
                (fadeIn(tween(300))) togetherWith (slideOutHorizontally(spec) { it } + fadeOut(tween(250)))
            }
        },
        label = "screen",
    ) { target ->
        when (target) {
            Screen.HOME -> HomeScreen(
                HomeModel(running, bike, aa, nav, frame, setup, serverUp),
                HomeActions(
                    toggleRide = {
                        when {
                            running -> Ride.stop(context)
                            !setup.bluetoothPermission -> { startAfterGrant = true; grant() }
                            else -> {
                                if (!setup.notifications) grant()
                                Ride.start(context)
                            }
                        }
                    },
                    openSettings = { screen = Screen.SETTINGS },
                    grantPermissions = grant,
                    openBluetooth = { PhoneSetup.openBluetooth(context) },
                    openAndroidAuto = { PhoneSetup.openAndroidAuto(context) },
                    openNotificationAccess = { PhoneSetup.openNotificationAccess(context) },
                ),
            )
            Screen.SETTINGS -> SettingsScreen(
                frame, running, setup,
                SettingsActions(
                    back = { screen = Screen.HOME },
                    enableAutoStart = { on ->
                        Settings.autoStart.set(on)
                        if (on && !setup.batteryUnrestricted) PhoneSetup.requestBatteryExemption(context)
                    },
                    openAndroidAuto = { PhoneSetup.openAndroidAuto(context) },
                    openNotificationAccess = { PhoneSetup.openNotificationAccess(context) },
                    openBatterySettings = { PhoneSetup.requestBatteryExemption(context) },
                    shareLogs = { Diagnostics.share(context) },
                ),
            )
        }
    }
}
