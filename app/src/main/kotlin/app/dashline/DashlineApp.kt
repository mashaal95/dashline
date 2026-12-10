package app.dashline

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import app.dashline.diag.Diagnostics
import app.dashline.settings.Settings

class DashlineApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_RIDE, "Ride", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Dashline is sending the map to your dash"
                setShowBadge(false)
            },
        )
        Diagnostics.start(this)
    }

    companion object {
        const val CHANNEL_RIDE = "ride"
    }
}
