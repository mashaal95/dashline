package app.dashline.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.core.content.ContextCompat
import app.dashline.core.Logger
import app.dashline.dash.RfcommChannel
import app.dashline.nav.MapsNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/** Everything the phone needs before a ride, read fresh whenever the app comes to the front. */
data class SetupStatus(
    val bluetoothPermission: Boolean,
    val bluetoothOn: Boolean,
    val bikeName: String?,
    val notifications: Boolean,
    val androidAutoInstalled: Boolean,
    val batteryUnrestricted: Boolean,
    val turnBackup: Boolean,
) {
    val bikePaired get() = bikeName != null
    val ready get() = bluetoothPermission && bluetoothOn && bikePaired && androidAutoInstalled
}

object PhoneSetup {
    const val ANDROID_AUTO = "com.google.android.projection.gearhead"

    val runtimePermissions: Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    @SuppressLint("MissingPermission")
    fun read(context: Context): SetupStatus {
        val btGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(context, Manifest.permission.BLUETOOTH_CONNECT)
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val bike = if (btGranted && adapter != null) {
            runCatching { RfcommChannel.pairedDashes(adapter).firstOrNull()?.name }.getOrNull()
        } else null
        val notif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(context, Manifest.permission.POST_NOTIFICATIONS)
        val aa = runCatching { context.packageManager.getPackageInfo(ANDROID_AUTO, 0); true }.getOrDefault(false)
        val battery = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
        val listener = ComponentName(context, MapsNotificationListener::class.java)
        val backup = runCatching { context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(listener) }.getOrDefault(false)
        return SetupStatus(btGranted, adapter?.isEnabled == true, bike, notif, aa, battery, backup)
    }

    /**
     * Whether Android Auto's head unit server is listening. A bare connect and close: the server
     * waits for a version request before doing anything, so this is invisible to it.
     */
    suspend fun headUnitServerUp(): Boolean = withContext(Dispatchers.IO) {
        runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", 5277), 400) }; true }.getOrDefault(false)
    }

    fun openAndroidAuto(context: Context) {
        val pm = context.packageManager
        val candidates = listOfNotNull(
            Intent("com.google.android.projection.gearhead.SETTINGS").setPackage(ANDROID_AUTO),
            pm.getLaunchIntentForPackage(ANDROID_AUTO),
            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$ANDROID_AUTO")),
        )
        launchFirst(context, candidates)
    }

    fun openBluetooth(context: Context) = launchFirst(context, listOf(Intent(AndroidSettings.ACTION_BLUETOOTH_SETTINGS)))

    fun openNotificationAccess(context: Context) = launchFirst(
        context,
        listOf(
            Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(AndroidSettings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, MapsNotificationListener::class.java).flattenToString()),
            Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
        ),
    )

    @SuppressLint("BatteryLife") // a personal app whose core feature (auto-start) needs it
    fun requestBatteryExemption(context: Context) = launchFirst(
        context,
        listOf(
            Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        ),
    )

    fun openAppSettings(context: Context) = launchFirst(
        context,
        listOf(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))),
    )

    private fun launchFirst(context: Context, intents: List<Intent>) {
        for (intent in intents) {
            if (intent.resolveActivity(context.packageManager) == null) continue
            val ok = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Logger.w("could not open ${intent.action ?: intent.`package`}", it) }
                .isSuccess
            if (ok) return
        }
    }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
