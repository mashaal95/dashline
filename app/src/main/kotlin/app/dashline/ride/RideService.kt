package app.dashline.ride

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import app.dashline.DashlineApp
import app.dashline.MainActivity
import app.dashline.R
import app.dashline.aa.AaState
import app.dashline.aa.AndroidAutoLink
import app.dashline.core.Logger
import app.dashline.dash.BikeState
import app.dashline.dash.DashEngine
import app.dashline.dash.RfcommChannel
import app.dashline.nav.NavigationState
import app.dashline.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that owns a ride: the Android Auto projection and the Bluetooth link to the
 * dash. Lives until the rider stops it (or, when auto-started, the bike has been gone a while).
 */
class RideService : Service() {
    private var scope: CoroutineScope? = null
    private var engine: DashEngine? = null
    private var androidAuto: AndroidAutoLink? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var aclReceiver: BroadcastReceiver? = null
    private var autoStopJob: Job? = null
    private var thermal: ThermalMonitor? = null
    private var autoStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRide()
                return START_NOT_STICKY
            }
            else -> startRide(intent?.getBooleanExtra(EXTRA_AUTO, false) ?: false)
        }
        return START_NOT_STICKY
    }

    private fun startRide(auto: Boolean) {
        if (engine != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            Logger.w("ride: Bluetooth permission missing; not starting")
            stopSelf()
            return
        }
        try {
            val notification = notification("Starting…")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (t: Throwable) {
            Logger.e("ride: cannot go foreground", t)
            stopSelf()
            return
        }
        autoStarted = auto
        Logger.i("ride: start (auto=$auto)")
        acquireWakeLock()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = s
        val heat = ThermalMonitor(this).also { it.start() }
        thermal = heat
        val aa = AndroidAutoLink(this, maxFps = heat::fps)
        androidAuto = aa
        val card = TurnCardSource(idleMessage = { idleMessage(aa.state.value) })
        val source = DashFrameSource(aa, card)
        val channel = RfcommChannel { name -> engine?.dashName = name }
        val e = DashEngine(channel, source, maxFps = heat::fps, pipelining = { Settings.pipelining.value })
        engine = e
        Ride._running.value = true
        s.launch { e.state.collect { Ride._bike.value = it } }
        s.launch { aa.state.collect { Ride._aa.value = it } }
        s.launch {
            combine(e.state, aa.state, NavigationState.snapshot) { bike, aaState, nav ->
                statusLine(bike, aaState, nav.active, nav.nextRoadName)
            }.distinctUntilChanged().collect { updateNotification(it) }
        }
        // The in-app preview: the same picture the dash gets, only while the app is on screen.
        s.launch {
            while (isActive) {
                if (Ride.previewWanted) Ride._preview.value = source.latestFrame()
                delay(PREVIEW_MS)
            }
        }
        e.start(s)
        watchBike()
    }

    private fun stopRide() {
        Logger.i("ride: stop")
        engine?.stop()
        engine = null
        androidAuto?.stop()
        androidAuto = null
        thermal?.stop()
        thermal = null
        autoStopJob?.cancel()
        aclReceiver?.let { runCatching { unregisterReceiver(it) } }
        aclReceiver = null
        scope?.cancel()
        scope = null
        releaseWakeLock()
        Ride._running.value = false
        Ride._bike.value = BikeState.Off
        Ride._aa.value = AaState.OFF
        Ride._preview.value = null
        NavigationState.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (engine != null) stopRide()
        super.onDestroy()
    }

    /** Ends an auto-started ride once the bike has been switched off for a while. */
    private fun watchBike() {
        val receiver = object : BroadcastReceiver() {
            @SuppressLint("MissingPermission")
            override fun onReceive(context: Context, intent: Intent) {
                val device = intentDevice(intent) ?: return
                if (!RfcommChannel.isDash(runCatching { device.name }.getOrNull())) return
                when (intent.action) {
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> if (autoStarted && Settings.autoStop.value) {
                        autoStopJob?.cancel()
                        autoStopJob = scope?.launch {
                            delay(AUTO_STOP_MS)
                            Logger.i("ride: bike gone for ${AUTO_STOP_MS / 1000}s; ending the auto-started ride")
                            launch(Dispatchers.Main) { stopRide() }
                        }
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED -> autoStopJob?.cancel()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        aclReceiver = receiver
    }

    private fun idleMessage(aa: AaState): String = when (aa) {
        AaState.NO_SERVER -> "Android Auto: start the head unit server"
        AaState.CONNECTING, AaState.OFF -> "Connecting to Android Auto…"
        AaState.WAITING_FOR_VIDEO -> "Android Auto connected · waiting for the map"
        AaState.PROJECTING -> "Start a route in Google Maps"
    }

    private fun statusLine(bike: BikeState, aa: AaState, navigating: Boolean, road: String): String {
        val bikeText = when (bike) {
            BikeState.Off -> "Off"
            is BikeState.Searching -> bike.reason ?: "Looking for the bike"
            is BikeState.Handshaking -> "Connecting to ${bike.dash}"
            is BikeState.Live -> "Live on ${bike.dash}"
            is BikeState.Paused -> "Dash showing another screen"
        }
        val aaText = when (aa) {
            AaState.NO_SERVER -> "start Android Auto's head unit server"
            AaState.PROJECTING -> if (navigating && road.isNotBlank()) "→ $road" else "Maps ready"
            else -> "Android Auto connecting"
        }
        return "$bikeText · $aaText"
    }

    @SuppressLint("MissingPermission")
    private fun intentDevice(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RideService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, DashlineApp.CHANNEL_RIDE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Dashline")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(0xFFFF6A1A.toInt())
            .addAction(Notification.Action.Builder(null, "Stop ride", stop).build())
            .build()
    }

    private fun updateNotification(text: String) {
        if (engine == null) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dashline:ride").apply {
                setReferenceCounted(false)
                acquire(MAX_RIDE_MS)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "app.dashline.action.START"
        const val ACTION_STOP = "app.dashline.action.STOP"
        const val EXTRA_AUTO = "auto"
        private const val NOTIF_ID = 1
        private const val PREVIEW_MS = 120L
        private const val AUTO_STOP_MS = 90_000L
        private const val MAX_RIDE_MS = 6L * 60 * 60 * 1000
    }
}
