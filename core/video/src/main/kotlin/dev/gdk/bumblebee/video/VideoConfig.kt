package dev.gdk.bumblebee.video

/** What rides the route: a glowing dot, or the rider's own bike in its paint. */
enum class MarkerStyle(val label: String) { DOT("Glow dot"), BIKE("3D bike"), BIKE_PHOTO("Bike photo") }

/** How the live readouts look: clean numbers, or panels styled on the bike's own dash. */
enum class HudStyle(val label: String) { CLASSIC("Classic"), CLUSTER("Cluster") }

/** A named starting point in the Studio; any change after picking one makes it [CUSTOM]. */
enum class VideoPreset(val label: String, val blurb: String) {
    CINEMATIC("Cinematic", "Balanced: real light, soft glow, the full story"),
    ADVENTURE("Adventure", "Bolder hills, closer camera, brighter trail"),
    DATA("Data", "Contours and every readout, clearer air"),
    MINIMAL("Minimal", "Just the land and the line"),
    CUSTOM("Custom", "Your own mix"),
}

/**
 * Every choice the rider can make about a ride video. Ranges are enforced by [clamped], so a
 * stored or hand-edited value can't break a render. New options get a default here, and old
 * saved configs simply pick it up.
 */
data class VideoConfig(
    val preset: VideoPreset = VideoPreset.CINEMATIC,
    // Size and time
    val shape: VideoShape = VideoShape.VERTICAL,
    /** Null for the recommended length. */
    val lengthS: Int? = null,
    // Story
    val title: String? = null,
    val titleCard: Boolean = true,
    val places: Boolean = true,
    val moments: Boolean = true,
    val finishCard: Boolean = true,
    /** A short teaser of the best moment before the title. */
    val coldOpen: Boolean = true,
    /** Named acts (the climb, the twisties, after the break) with a card as each begins. */
    val chapters: Boolean = true,
    /** The finale climbs to a top-down view and redraws the whole route in light. */
    val mapReveal: Boolean = true,
    // Overlays
    val hud: Boolean = true,
    val clock: Boolean = true,
    val elevationStrip: Boolean = true,
    val hudStyle: HudStyle = HudStyle.CLASSIC,
    /** Ride number, weather and sunrise/sunset on the title and closing cards. */
    val tags: Boolean = true,
    // Personal
    val marker: MarkerStyle = MarkerStyle.BIKE,
    /** Marker size, × the default. */
    val markerSize: Double = 1.0,
    /** A rider on the 3D bike. */
    val rider: Boolean = true,
    /** The rider's own photos from the ride, as postcards where they were taken. */
    val photos: Boolean = true,
    // Camera
    /** Chase height and distance, × the automatic value. */
    val cameraDistance: Double = 1.0,
    /** Null for automatic height exaggeration. */
    val exaggeration: Double? = null,
    /** A different camera move for each kind of moment, rather than one orbit for all. */
    val momentShots: Boolean = true,
    /** How much the camera leans into turns, 0 (level) to 1. */
    val bank: Double = 0.6,
    /** Rise to a near top-down view over hairpins. */
    val hairpinView: Boolean = true,
    /** A lower, closer chase camera, nearer the road. */
    val lowCamera: Boolean = false,
    /** The view widens and the edges blur a little when the ride is fast. */
    val speedFeel: Boolean = true,
    /** Pauses on the hardest corner, the quickest pull-away and the longest straight, from the GPS. */
    val highlights: Boolean = true,
    /** Records on the closing card, like "Your 3rd longest ride" or a quicker time on a usual route. */
    val records: Boolean = true,
    // Look
    val pathWidth: Double = 1.0,
    val glow: Double = 1.0,
    /** Haze toward the horizon, × the default. */
    val haze: Double = 1.0,
    val contours: Boolean = true,
    // World
    /** Light follows the ride's own clock: a sunset ride gets darker as it goes. */
    val timeOfDay: Boolean = true,
    /** Cloud cover, 0 (clear) to 1 (overcast); clouds drift and cast shadows. */
    val clouds: Double = 0.3,
    /** Lakes, reservoirs and sea found in the terrain, with reflections. */
    val water: Boolean = true,
    /**
     * 3D buildings along the route from open map data, on top of the terrain. When none can be
     * had for an area, the video shows terrain only.
     */
    val buildings: Boolean = false,
    /** Roads, rivers, lakes, parks and built-up areas from open map data, drawn on the ground. */
    val streets: Boolean = false,
    /** The sun casts shadows from buildings and hills. */
    val shadows: Boolean = true,
    /** Simple trees in parks and woods near the route; needs [streets]. */
    val trees: Boolean = true,
    /** Names of temples, lakes and peaks near the route, pinned in 3D; needs [streets]. */
    val landmarks: Boolean = true,
    /** Towns along the route, pinned in 3D as they come into view. */
    val placeLabels: Boolean = true,
    val vignette: Boolean = true,
    val grain: Boolean = true,
    // Motion
    /** What colours the ridden trail. */
    val trailColor: TrailColor = TrailColor.SPEED,
    /** A small key to the trail's colours, top left. */
    val trailLegend: Boolean = true,
    /** Titles that type themselves on letter by letter, and numbers that count up. */
    val kineticType: Boolean = true,
    /** A burst of light and a big number at each round distance or height. */
    val milestones: Boolean = true,
    // Music
    /** Play the rider's chosen track, when there is one. */
    val music: Boolean = true,
    val musicVolume: Double = 0.9,
    /** Where in the track to start, in seconds; null to start so the drop lands as the ride begins. */
    val musicStartS: Double? = null,
    /** Fade in and out, seconds. */
    val musicFadeS: Double = 1.5,
    /** Cuts land on the beat: the cold open, the title and the dive-in are timed to whole beats. */
    val beatSync: Boolean = true,
    /** How much the trail and marker pulse on each beat, 0 (not at all) to 1. */
    val beatPulse: Double = 0.6,
) {
    fun clamped(): VideoConfig = copy(
        lengthS = lengthS?.coerceIn(5, VideoLength.MAX_S),
        title = title?.trim()?.take(40)?.ifBlank { null },
        cameraDistance = cameraDistance.coerceIn(0.5, 2.0),
        exaggeration = exaggeration?.coerceIn(1.0, 4.0),
        bank = bank.coerceIn(0.0, 1.0),
        clouds = clouds.coerceIn(0.0, 1.0),
        markerSize = markerSize.coerceIn(0.5, 2.0),
        pathWidth = pathWidth.coerceIn(0.5, 2.5),
        glow = glow.coerceIn(0.0, 2.0),
        haze = haze.coerceIn(0.2, 2.0),
        musicVolume = musicVolume.coerceIn(0.0, 1.0),
        musicStartS = musicStartS?.coerceIn(0.0, 3600.0),
        musicFadeS = musicFadeS.coerceIn(0.0, 5.0),
        beatPulse = beatPulse.coerceIn(0.0, 1.0),
    )

    /** Applies a preset's look and story choices, keeping size, length and title. */
    fun withPreset(p: VideoPreset): VideoConfig {
        val base = when (p) {
            VideoPreset.CINEMATIC, VideoPreset.CUSTOM -> VideoConfig()
            VideoPreset.ADVENTURE -> VideoConfig(cameraDistance = 0.8, exaggeration = 2.4, pathWidth = 1.3, glow = 1.5, haze = 0.8, bank = 1.0, clouds = 0.45)
            VideoPreset.DATA -> VideoConfig(cameraDistance = 1.2, haze = 0.5, pathWidth = 1.1, glow = 0.8, grain = false, clouds = 0.0, hudStyle = HudStyle.CLUSTER, trailColor = TrailColor.CLIMB)
            VideoPreset.MINIMAL -> VideoConfig(
                hud = false, clock = false, elevationStrip = false, moments = false, places = false,
                contours = false, grain = false, pathWidth = 0.8, glow = 0.7,
                coldOpen = false, chapters = false, bank = 0.3, clouds = 0.0, placeLabels = false,
                tags = false, marker = MarkerStyle.DOT,
                trailColor = TrailColor.ACCENT, trailLegend = false, milestones = false, beatPulse = 0.0,
                speedFeel = false, highlights = false, records = false, landmarks = false,
            )
        }
        // Music is the rider's own, not part of a look; buildings are a choice of map data.
        return base.copy(
            preset = p, shape = shape, lengthS = lengthS, title = title, buildings = buildings, streets = streets,
            music = music, musicVolume = musicVolume, musicStartS = musicStartS, musicFadeS = musicFadeS, beatSync = beatSync,
        )
    }

    /** A plain key=value form for storing and passing between components. */
    fun encode(): String = listOf(
        "preset" to preset.name,
        "shape" to shape.name,
        "length" to (lengthS?.toString() ?: ""),
        "title" to (title ?: "").replace(";", ",").replace("=", "-"),
        "titleCard" to titleCard,
        "places" to places,
        "moments" to moments,
        "finishCard" to finishCard,
        "coldOpen" to coldOpen,
        "chapters" to chapters,
        "mapReveal" to mapReveal,
        "momentShots" to momentShots,
        "bank" to bank,
        "hairpinView" to hairpinView,
        "lowCamera" to lowCamera,
        "speedFeel" to speedFeel,
        "highlights" to highlights,
        "records" to records,
        "hud" to hud,
        "clock" to clock,
        "strip" to elevationStrip,
        "hudStyle" to hudStyle.name,
        "tags" to tags,
        "marker" to marker.name,
        "markerSize" to markerSize,
        "rider" to rider,
        "photos" to photos,
        "camera" to cameraDistance,
        "exag" to (exaggeration?.toString() ?: ""),
        "pathWidth" to pathWidth,
        "glow" to glow,
        "haze" to haze,
        "contours" to contours,
        "timeOfDay" to timeOfDay,
        "clouds" to clouds,
        "water" to water,
        "buildings" to buildings,
        "streets" to streets,
        "shadows" to shadows,
        "trees" to trees,
        "landmarks" to landmarks,
        "placeLabels" to placeLabels,
        "vignette" to vignette,
        "grain" to grain,
        "trailColor" to trailColor.name,
        "trailLegend" to trailLegend,
        "kinetic" to kineticType,
        "milestones" to milestones,
        "music" to music,
        "musicVolume" to musicVolume,
        "musicStart" to (musicStartS?.toString() ?: ""),
        "musicFade" to musicFadeS,
        "beatSync" to beatSync,
        "beatPulse" to beatPulse,
    ).joinToString(";") { (k, v) -> "$k=$v" }

    companion object {
        /** Reads [encode]'s form; unknown or bad entries keep their defaults. */
        fun decode(s: String?): VideoConfig {
            if (s.isNullOrBlank()) return VideoConfig()
            val m = s.split(';').mapNotNull { e -> e.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            val d = VideoConfig()
            fun b(k: String, def: Boolean) = m[k]?.toBooleanStrictOrNull() ?: def
            fun n(k: String, def: Double) = m[k]?.toDoubleOrNull() ?: def
            return VideoConfig(
                preset = m["preset"]?.let { v -> VideoPreset.entries.firstOrNull { it.name == v } } ?: d.preset,
                shape = m["shape"]?.let { v -> VideoShape.entries.firstOrNull { it.name == v } } ?: d.shape,
                lengthS = m["length"]?.toIntOrNull(),
                title = m["title"]?.ifBlank { null },
                titleCard = b("titleCard", d.titleCard),
                places = b("places", d.places),
                moments = b("moments", d.moments),
                finishCard = b("finishCard", d.finishCard),
                coldOpen = b("coldOpen", d.coldOpen),
                chapters = b("chapters", d.chapters),
                mapReveal = b("mapReveal", d.mapReveal),
                momentShots = b("momentShots", d.momentShots),
                bank = n("bank", d.bank),
                hairpinView = b("hairpinView", d.hairpinView),
                lowCamera = b("lowCamera", d.lowCamera),
                speedFeel = b("speedFeel", d.speedFeel),
                highlights = b("highlights", d.highlights),
                records = b("records", d.records),
                hud = b("hud", d.hud),
                clock = b("clock", d.clock),
                elevationStrip = b("strip", d.elevationStrip),
                hudStyle = m["hudStyle"]?.let { v -> HudStyle.entries.firstOrNull { it.name == v } } ?: d.hudStyle,
                tags = b("tags", d.tags),
                marker = m["marker"]?.let { v -> MarkerStyle.entries.firstOrNull { it.name == v } } ?: d.marker,
                markerSize = n("markerSize", d.markerSize),
                rider = b("rider", d.rider),
                photos = b("photos", d.photos),
                cameraDistance = n("camera", d.cameraDistance),
                exaggeration = m["exag"]?.toDoubleOrNull(),
                pathWidth = n("pathWidth", d.pathWidth),
                glow = n("glow", d.glow),
                haze = n("haze", d.haze),
                contours = b("contours", d.contours),
                timeOfDay = b("timeOfDay", d.timeOfDay),
                clouds = n("clouds", d.clouds),
                water = b("water", d.water),
                buildings = b("buildings", d.buildings),
                streets = b("streets", d.streets),
                shadows = b("shadows", d.shadows),
                trees = b("trees", d.trees),
                landmarks = b("landmarks", d.landmarks),
                placeLabels = b("placeLabels", d.placeLabels),
                vignette = b("vignette", d.vignette),
                grain = b("grain", d.grain),
                trailColor = m["trailColor"]?.let { v -> TrailColor.entries.firstOrNull { it.name == v } } ?: d.trailColor,
                trailLegend = b("trailLegend", d.trailLegend),
                kineticType = b("kinetic", d.kineticType),
                milestones = b("milestones", d.milestones),
                music = b("music", d.music),
                musicVolume = n("musicVolume", d.musicVolume),
                musicStartS = m["musicStart"]?.toDoubleOrNull(),
                musicFadeS = n("musicFade", d.musicFadeS),
                beatSync = b("beatSync", d.beatSync),
                beatPulse = n("beatPulse", d.beatPulse),
            ).clamped()
        }
    }
}
