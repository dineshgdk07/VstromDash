package dev.gdk.bumblebee

import android.app.Application
import dev.gdk.bumblebee.ble.ConnectionState
import dev.gdk.bumblebee.ble.android.BikePrefs
import dev.gdk.bumblebee.data.local.BumblebeeDb
import dev.gdk.bumblebee.data.local.RideCaptureRepository
import dev.gdk.bumblebee.protocol.TelemetryFrame
import dev.gdk.bumblebee.ride.GpsFix
import dev.gdk.bumblebee.weather.WeatherRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class DashApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database: BumblebeeDb by lazy { BumblebeeDb.create(this) }
    val prefs: BikePrefs by lazy { BikePrefs(this) }
    val capture: RideCaptureRepository by lazy { RideCaptureRepository(database) }
    val connection = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val latestTelemetry = MutableStateFlow<TelemetryFrame?>(null)
    val latestGps = MutableStateFlow<GpsFix?>(null)
    val phoneBattery = MutableStateFlow<Int?>(null)
    val weather = WeatherRepository()

    /** Crashes saved on the phone for Advanced to show and share. Never sent anywhere by the app. */
    val crashLog: dev.gdk.bumblebee.dev.CrashLog by lazy {
        dev.gdk.bumblebee.dev.CrashLog(java.io.File(filesDir, "crashes")) {
            "Bumblebee ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})${if (BuildConfig.DEBUG) " debug" else ""}\n" +
                "Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}), " +
                "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        }
    }

    /** Set before opening the Ride tab to show that ride. The Ride screen clears it. */
    val pendingRideId = MutableStateFlow<Long?>(null)

    override fun onCreate() {
        super.onCreate()
        dev.gdk.bumblebee.dev.CrashLog.install(crashLog)
        dev.gdk.bumblebee.bike.BikeProfile(this).applyAccent()
        dev.gdk.bumblebee.dev.DevLog.frames = dev.gdk.bumblebee.dev.AdvancedPrefs(this).logFrames
        dev.gdk.bumblebee.dev.DevLog.d("app", "started")
        dev.gdk.bumblebee.journey.JourneyTracker.start(this, appScope)
        appScope.launch {
            capture.restoreFuelDetector()
            capture.recoverUnfinishedRides()
            capture.lastParked()?.let { weather.maybeRefresh(it.lat, it.lng) }
            // Map previews for rides from before they existed, a batch at a time in the background.
            runCatching { dev.gdk.bumblebee.upkeep.Upkeep.buildPreviews(this@DashApp) }
        }
        runCatching { dev.gdk.bumblebee.upkeep.UpkeepJobService.schedule(this) }
    }
}
