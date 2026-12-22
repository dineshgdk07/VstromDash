package dev.gdk.bumblebee.transfer

import dev.gdk.bumblebee.BuildConfig
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.data.local.SnapshotArchive
import dev.gdk.bumblebee.garage.GarageSnapshot
import dev.gdk.bumblebee.snapshot.SnapshotWidget
import java.io.File

/** The app's pack and bring-in, for the Transfer screen and the weekly backup alike. */
fun appTransferRepository(app: DashApp): TransferRepository {
    val widget = object : WidgetStore {
        override fun read(): SnapshotWidget {
            val snap = GarageSnapshot.read(app)
            return SnapshotWidget(
                fuelBars = snap.fuelBars,
                rangeKm = snap.rangeKm,
                serviceDueKm = snap.serviceDueKm,
                alert = snap.alert,
                todayKm = snap.todayKm,
                lastRideKm = snap.lastRideKm,
                lastRideLabel = snap.lastRideLabel,
                linked = snap.linked,
                open = snap.open,
                atMs = snap.atMs,
            )
        }

        override fun write(widget: SnapshotWidget) {
            GarageSnapshot.write(
                app,
                widget.fuelBars,
                widget.rangeKm,
                widget.serviceDueKm,
                widget.alert,
                widget.todayKm,
                widget.lastRideKm,
                widget.lastRideLabel,
                widget.linked,
                widget.open,
            )
        }
    }
    return TransferRepository(
        SnapshotArchive(app.database, File(app.filesDir, "garage")),
        app.prefs,
        widget,
        BuildConfig.BUILD_TYPE,
        spoolDir = File(app.cacheDir, "import-scans"),
        extras = dev.gdk.bumblebee.transfer.AndroidAppExtras(app),
    )
}
