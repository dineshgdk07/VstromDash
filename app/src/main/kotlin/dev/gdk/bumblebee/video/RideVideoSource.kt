package dev.gdk.bumblebee.video

import android.content.Context
import dev.gdk.bumblebee.DashApp
import androidx.compose.ui.graphics.toArgb
import dev.gdk.bumblebee.R
import dev.gdk.bumblebee.data.local.toRecord
import dev.gdk.bumblebee.ride.FuelEventType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Gathers a saved ride into a [RideVideoInput]: track, breaks, refuels, name and places. */
object RideVideoSource {
    suspend fun load(app: DashApp, rideId: Long): RideVideoInput? {
        val ride = app.capture.rideById(rideId) ?: return null
        val track = app.capture.trackForRide(rideId)
        if (track.size < 2) return null
        val segments = app.capture.segmentsFor(rideId).sortedBy { it.startTs }
        // A break is the gap between one segment's end and the next one's start.
        val stops = segments.zipWithNext().mapNotNull { (a, b) ->
            val end = a.endTs ?: return@mapNotNull null
            val gapS = ((b.startTs - end) / 1000).toInt()
            if (gapS > 0) end to gapS else null
        }
        val refuels = app.capture.fuelEventsForRide(rideId).filter { it.type == FuelEventType.REFUEL }.map { it.ts }
        val zone = ZoneId.systemDefault()
        val title = ride.name?.takeIf { it.isNotBlank() }
            ?: ride.endPlace?.let { "To $it" }
            ?: DEFAULT_TITLE.format(Instant.ofEpochMilli(ride.startTs).atZone(zone))
        return RideVideoInput(
            track = track,
            stops = stops,
            refuelTs = refuels,
            title = title,
            fromPlace = ride.startPlace,
            toPlace = ride.endPlace,
            startTs = ride.startTs,
            movingSec = ride.movingSec,
            zone = zone,
            places = placesAlong(app, track),
            rideNumber = app.capture.rideNumber(rideId),
            weather = ride.weatherTempC?.let { t ->
                val label = ride.weatherCode?.let(dev.gdk.bumblebee.weather.WmoCode::label)?.takeUnless { it == "—" }
                listOfNotNull("${t.toInt()}°C", label).joinToString(" · ")
            },
            sunTag = sunTag(ride.startTs, ride.endTs ?: ride.startTs, track, zone),
            fuelBars = fuelBars(app, rideId),
            photos = VideoPhotoStore(app).list(rideId),
            music = MusicStore(app).track(),
            records = if (ride.isDemo) emptyList() else runCatching { records(app, ride) }.getOrDefault(emptyList()),
        )
    }

    /**
     * Where this ride stands among the rider's others, for the closing card: the same rides every
     * record badge in the app is judged against (finished, not demo, not merged), and for the
     * same-road line, the route groups over the latest 50 rides.
     */
    private suspend fun records(app: DashApp, ride: dev.gdk.bumblebee.data.local.RideEntity): List<String> {
        val rides = app.capture.finishedRides().filter { !it.isDemo && it.mergedIntoId == null }
        val others = rides.filter { it.id != ride.id }
        if (others.isEmpty()) return emptyList()
        val recent = (listOf(ride) + others).take(50).map { it.id }.distinct()
        val cluster = app.capture.routeClusters(recent)
            .filter { it.clusterId != dev.gdk.bumblebee.ride.RouteClustering.UNTRACKED }
            .firstOrNull { ride.id in it.rideIds }
        val mates = if (cluster == null) emptyList() else others.filter { it.id in cluster.rideIds }
        return ClosingRecords.lines(
            ride.toRecord(),
            others.map { it.toRecord() },
            mates.map { it.toRecord() },
            ZoneId.systemDefault(),
        )
    }

    /** "Sunrise ride", "Sunset ride" and the like, when the ride crossed one. */
    private fun sunTag(start: Long, end: Long, track: List<dev.gdk.bumblebee.ride.GpsFix>, zone: ZoneId): String? {
        val mid = track[track.size / 2]
        val date = Instant.ofEpochMilli(mid.ts).atZone(zone).toLocalDate()
        val day = dev.gdk.bumblebee.ride.SunTimes.of(date, mid.lat, mid.lng, zone)
        return dev.gdk.bumblebee.ride.SunTimes.tag(start, end, day)?.replaceFirstChar { it.uppercase() }
    }

    /** Only the moments the gauge changed. */
    private suspend fun fuelBars(app: DashApp, rideId: Long): List<Pair<Long, Int>> {
        val out = mutableListOf<Pair<Long, Int>>()
        for (s in app.capture.telemetryForRide(rideId)) {
            val bars = s.fuelBars ?: continue
            if (out.lastOrNull()?.second != bars) out += s.ts to bars
        }
        return out
    }

    /**
     * Town names along the route from the phone's geocoder: about a dozen evenly spaced samples
     * between the hidden first and last stretches, keeping each change of name. Offline or
     * without a geocoder this is simply empty.
     */
    private suspend fun placesAlong(app: DashApp, track: List<dev.gdk.bumblebee.ride.GpsFix>): List<PlaceMark> {
        val namer = dev.gdk.bumblebee.ui.share.PlaceNamer.android(app)
        val cum = DoubleArray(track.size)
        for (i in 1 until track.size) {
            cum[i] = cum[i - 1] + dev.gdk.bumblebee.ride.Geo.haversineMeters(track[i - 1].lat, track[i - 1].lng, track[i].lat, track[i].lng)
        }
        val total = cum.last()
        val margin = dev.gdk.bumblebee.ride.SharePrivacy.ZONE_M + 300
        if (total < margin * 2 + 1_000) return emptyList()
        val out = mutableListOf<PlaceMark>()
        var j = 0
        for (k in 0 until SAMPLES) {
            val want = margin + (total - margin * 2) * k / (SAMPLES - 1)
            while (j < cum.lastIndex && cum[j] < want) j++
            val fix = track[j]
            val name = namer.locality(fix.lat, fix.lng) ?: continue
            if (out.lastOrNull()?.name != name) out += PlaceMark(fix.lat, fix.lng, name)
        }
        return out
    }

    private const val SAMPLES = 12

    fun fonts(context: Context) = VideoFonts(
        display = context.resources.getFont(R.font.anton_regular),
        label = context.resources.getFont(R.font.rajdhani_semibold),
        labelBold = context.resources.getFont(R.font.rajdhani_bold),
        mono = context.resources.getFont(R.font.jetbrains_mono_medium),
    )

    /** The rider's bike in its paint, and their photos for this ride, for the overlay. */
    fun assets(context: Context, plan: RideVideoPlan, rideId: Long): VideoAssets {
        val variant = dev.gdk.bumblebee.bike.BikeProfile(context).variant
        val bike = if (plan.config.marker == MarkerStyle.BIKE_PHOTO) {
            android.graphics.BitmapFactory.decodeResource(context.resources, variant.image)
        } else {
            null
        }
        val store = VideoPhotoStore(context)
        val photos = plan.timeline.moments.mapNotNull { m -> m.photoId?.let { id -> store.bitmap(rideId, id, 1280)?.let { id to it } } }.toMap()
        return VideoAssets(bike, photos, variant.paint.toArgb() and 0xFFFFFF)
    }

    private val DEFAULT_TITLE = DateTimeFormatter.ofPattern("EEEE 'ride'", Locale.ENGLISH)
}
