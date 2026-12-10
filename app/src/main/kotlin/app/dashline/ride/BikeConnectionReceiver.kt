package app.dashline.ride

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.dashline.core.Logger
import app.dashline.dash.RfcommChannel
import app.dashline.settings.Settings

/** Starts a ride the moment the bike's dash connects, like the official app. */
class BikeConnectionReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        Settings.init(context)
        if (!Settings.autoStart.value || Ride.running.value) return
        val device: BluetoothDevice = (
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            ) ?: return
        val name = runCatching { device.name }.getOrNull()
        if (!RfcommChannel.isDash(name)) return
        Logger.i("auto-start: $name connected")
        // Android only allows this from the background when battery optimisation is off for us.
        runCatching { Ride.start(context, auto = true) }
            .onFailure { Logger.w("auto-start blocked by Android (battery optimisation on?)", it) }
    }
}
