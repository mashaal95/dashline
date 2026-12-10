package app.dashline.ride

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.dashline.aa.AaState
import app.dashline.dash.BikeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The live ride, as the UI sees it. Written by [RideService], read by everyone. */
object Ride {
    internal val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    internal val _bike = MutableStateFlow<BikeState>(BikeState.Off)
    val bike: StateFlow<BikeState> = _bike.asStateFlow()

    internal val _aa = MutableStateFlow(AaState.OFF)
    val aa: StateFlow<AaState> = _aa.asStateFlow()

    /** The picture the dash shows (or would show), refreshed only while someone is watching. */
    internal val _preview = MutableStateFlow<ByteArray?>(null)
    val preview: StateFlow<ByteArray?> = _preview.asStateFlow()

    /** Set by the UI while it is on screen, so a pocketed phone does no preview work. */
    @Volatile var previewWanted = false

    fun start(context: Context, auto: Boolean = false) {
        val intent = Intent(context, RideService::class.java)
            .setAction(RideService.ACTION_START)
            .putExtra(RideService.EXTRA_AUTO, auto)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        context.startService(Intent(context, RideService::class.java).setAction(RideService.ACTION_STOP))
    }
}
