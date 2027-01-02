package dev.gdk.bumblebee.video

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Road kinds as the map names them, with a width in metres; [major] roads get edge lines and lights. */
enum class RoadKind(val widthM: Double, val major: Boolean) {
    MOTORWAY(16.0, true),
    TRUNK(13.0, true),
    PRIMARY(11.0, true),
    SECONDARY(9.0, true),
    TERTIARY(8.0, false),
    MINOR(6.0, false),
    SERVICE(4.0, false),
    TRACK(3.0, false),
    ;

    companion object {
        /** From OpenMapTiles' transportation classes; null for what isn't drawn (paths, rail, ferries). */
        fun of(cls: String?): RoadKind? = when (cls) {
            "motorway" -> MOTORWAY
            "trunk" -> TRUNK
            "primary" -> PRIMARY
            "secondary" -> SECONDARY
            "tertiary" -> TERTIARY
            "minor", "residential", "unclassified", "living_street" -> MINOR
            "service", "busway" -> SERVICE
            "track" -> TRACK
            else -> null
        }
    }
}

/** A road's centre line in local metres. */
class Road(val xs: DoubleArray, val ys: DoubleArray, val kind: RoadKind)

/** What an area tints the ground with. */
enum class AreaKind { GREEN, WATER, URBAN }

/** A polygon (outer ring, then holes) in local metres, tinting the ground by [strength] 0..1. */
class GroundArea(val rings: List<Pair<DoubleArray, DoubleArray>>, val kind: AreaKind, val strength: Float)

/** Roads to draw as strips on the terrain, and areas to tint it, from OpenStreetMap vector tiles. */
/** What a landmark is, for its label's look. */
enum class LandmarkKind { WORSHIP, LAKE, PEAK }

/** A named place worth pinning, in the plan's local metres; [eleM] for peaks that give one. */
class Landmark(val name: String, val x: Double, val y: Double, val kind: LandmarkKind, val eleM: Int? = null)

class GroundMap(val roads: List<Road>, val areas: List<GroundArea>, val landmarks: List<Landmark> = emptyList()) {
    val credit: String get() = CREDIT

    companion object {
        const val CREDIT = "Map © OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors"
    }
}

class GroundResult(val map: GroundMap?, val note: String?)

/** Finds the ground map for a route; the app wraps [Ground.load] so the preview can reuse a result. */
fun interface GroundLoader {
    /** [area] is the region the ground can be tinted over, usually the sharp terrain grid. */
    fun load(route: List<Vec3>, frame: LocalFrame, area: LatLngBounds): GroundResult
}

/**
 * The ground under a ride: roads from zoom-14 tiles along the route, and water, green and built-up
 * areas from those and from zoom-12 tiles over the wider [area]. Everything is clipped to its own
 * tile so neighbouring tiles don't draw a feature twice.
 */
object Ground {
    const val ROAD_ZOOM = 14
    const val AREA_ZOOM = 12
    const val MAX_AREA_TILES = 30
    const val MAX_ROAD_POINTS = 250_000

    /** Most outline points kept for water, green and built-up areas, whatever the ride's length. */
    const val MAX_AREA_POINTS = 400_000
    const val NOTE_OFFLINE = "Couldn't get map data (offline?), so the ground shows no roads."
    const val NOTE_NONE = "No map data around this route, so the ground shows no roads."

    fun loader(source: BuildingSource) = GroundLoader { route, frame, area -> load(route, frame, area, source) }

    fun load(route: List<Vec3>, frame: LocalFrame, area: LatLngBounds, source: BuildingSource): GroundResult {
        if (route.size < 2) return GroundResult(null, NOTE_NONE)
        var near = Buildings.tilesAlong(route, frame, Buildings.STRIP_M)
        if (near.size > Buildings.MAX_TILES) near = List(Buildings.MAX_TILES) { near[it * near.size / Buildings.MAX_TILES] }
        var wide = Terrarium.tilesFor(area, AREA_ZOOM).map { (z, x, y) -> TileId(z, x, y) }
        if (wide.size > MAX_AREA_TILES) {
            // Keep the wide tiles nearest the route's middle.
            val mid = route[route.size / 2]
            val mx = Terrarium.lngToX(frame.lng(mid.x), AREA_ZOOM)
            val my = Terrarium.latToY(frame.lat(mid.y), AREA_ZOOM)
            wide = wide.sortedBy { (it.x + 0.5 - mx) * (it.x + 0.5 - mx) + (it.y + 0.5 - my) * (it.y + 0.5 - my) }.take(MAX_AREA_TILES)
        }
        val tiles = near + wide
        val roads = ArrayList<Road>()
        val areas = ArrayList<GroundArea>()
        val landmarks = ArrayList<Landmark>()
        var points = 0
        var areaPoints = 0
        // A batch at a time, so a long ride never holds all its tiles at once.
        val failed = Buildings.fetchInBatches(source, tiles) { t, fetched ->
            val f = fetched as? TileFetch.Data ?: return@fetchInBatches
            val vt = VectorTile.decode(f.bytes) { it in LAYERS }
            for (layer in vt.layers) {
                val ex = layer.extent.toDouble()
                val (bx0, by0, bx1, by1) = box(f.at, t, ex)
                for (feature in layer.features) {
                    val cls = feature.tags["class"] as? String
                    when (layer.name) {
                        "poi", "mountain_peak", "water_name" -> {
                            if (!feature.isPoint) continue
                            val kind = landmarkOf(layer.name, cls) ?: continue
                            val name = nameOf(feature.tags) ?: continue
                            val pts = feature.points()
                            var k = 0
                            while (k + 1 < pts.size) {
                                val px = pts[k]
                                val py = pts[k + 1]
                                k += 2
                                // Points are kept by the tile they fall in, so no landmark comes twice.
                                if (px < bx0 || py < by0 || px >= bx1 || py >= by1) continue
                                val (xs, ys) = toLocal(doubleArrayOf(px, py), ex, f.at, frame)
                                val ele = (feature.tags["ele"] as? Number)?.toInt()
                                landmarks += Landmark(name, xs[0], ys[0], kind, ele)
                            }
                        }
                        "transportation" -> {
                            if (t.z != ROAD_ZOOM || !feature.isLine) continue
                            if (feature.tags["brunnel"] == "tunnel") continue
                            val kind = RoadKind.of(cls) ?: continue
                            for (line in feature.lines()) for (piece in clipLine(line, bx0, by0, bx1, by1)) {
                                if (points > MAX_ROAD_POINTS) break
                                val (xs, ys) = toLocal(piece, ex, f.at, frame)
                                points += xs.size
                                roads += Road(xs, ys, kind)
                            }
                        }
                        "waterway" -> {
                            if (!feature.isLine) continue
                            val w = when (cls) { "river" -> 16.0; "canal" -> 10.0; "stream" -> 4.0; else -> 2.5 }
                            for (line in feature.lines()) for (piece in clipLine(line, bx0, by0, bx1, by1)) {
                                val (xs, ys) = toLocal(piece, ex, f.at, frame)
                                strip(xs, ys, w).forEach { areas += GroundArea(listOf(it), AreaKind.WATER, 1f) }
                            }
                        }
                        else -> {
                            if (!feature.isPolygon) continue
                            val (kind, strength) = areaOf(layer.name, cls) ?: continue
                            for (poly in feature.polygons()) {
                                if (areaPoints > MAX_AREA_POINTS) break
                                val rings = poly.mapNotNull { r -> Buildings.clip(r, bx0, by0, bx1, by1)?.let { toLocal(it, ex, f.at, frame) } }
                                areaPoints += rings.sumOf { it.first.size }
                                if (rings.isNotEmpty()) areas += GroundArea(rings, kind, strength)
                            }
                        }
                    }
                }
            }
        }
        if (failed * 2 > tiles.size) return GroundResult(null, NOTE_OFFLINE)
        if (roads.isEmpty() && areas.isEmpty()) return GroundResult(null, NOTE_NONE)
        return GroundResult(GroundMap(roads, areas, landmarks.distinctBy { "${it.name}|${(it.x / 200).toInt()}|${(it.y / 200).toInt()}" }), null)
    }

    private val LAYERS = setOf("transportation", "water", "waterway", "landcover", "landuse", "park", "poi", "mountain_peak", "water_name")

    /** Which point features are landmarks: places of worship, lakes, and peaks. */
    fun landmarkOf(layer: String, cls: String?): LandmarkKind? = when (layer) {
        "poi" -> if (cls == "place_of_worship") LandmarkKind.WORSHIP else null
        "mountain_peak" -> if (cls == null || cls == "peak" || cls == "volcano") LandmarkKind.PEAK else null
        "water_name" -> if (cls == null || cls == "lake") LandmarkKind.LAKE else null
        else -> null
    }

    /** A name the video's fonts can show: the English or Latin form first, else the local one if it's Latin script. */
    fun nameOf(tags: Map<String, Any>): String? {
        for (k in listOf("name:en", "name_en", "name:latin", "name_int", "name")) {
            val v = (tags[k] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (v.all { it.code < 0x0250 || !it.isLetter() }) return v.take(40)
        }
        return null
    }

    /** How an area layer and class tint the ground, or null to leave it out. */
    fun areaOf(layer: String, cls: String?): Pair<AreaKind, Float>? = when (layer) {
        "water" -> AreaKind.WATER to 1f
        "park" -> AreaKind.GREEN to 0.8f
        "landcover" -> when (cls) {
            "wood" -> AreaKind.GREEN to 1f
            "grass" -> AreaKind.GREEN to 0.7f
            "wetland" -> AreaKind.GREEN to 0.55f
            "farmland" -> AreaKind.GREEN to 0.35f
            else -> null
        }
        "landuse" -> when (cls) {
            "residential", "suburb", "neighbourhood", "quarter" -> AreaKind.URBAN to 0.55f
            "commercial", "retail", "industrial", "railway" -> AreaKind.URBAN to 0.85f
            "school", "university", "college", "hospital" -> AreaKind.URBAN to 0.45f
            "cemetery", "pitch", "playground", "stadium", "garden" -> AreaKind.GREEN to 0.6f
            else -> null
        }
        else -> null
    }

    /** The part of tile [at] (tile units of [e]) that is tile [want], as x0, y0, x1, y1. */
    private fun box(at: TileId, want: TileId, e: Double): List<Double> {
        if (want.z <= at.z) return listOf(0.0, 0.0, e, e)
        val scale = 1 shl (want.z - at.z)
        val cx = (want.x - at.x * scale).coerceIn(0, scale - 1)
        val cy = (want.y - at.y * scale).coerceIn(0, scale - 1)
        return listOf(e * cx / scale, e * cy / scale, e * (cx + 1) / scale, e * (cy + 1) / scale)
    }

    private fun toLocal(xy: DoubleArray, extent: Double, at: TileId, frame: LocalFrame): Pair<DoubleArray, DoubleArray> {
        val n = xy.size / 2
        val xs = DoubleArray(n)
        val ys = DoubleArray(n)
        for (k in 0 until n) {
            xs[k] = frame.x(Terrarium.xToLng(at.x + xy[k * 2] / extent, at.z))
            ys[k] = frame.y(Terrarium.yToLat(at.y + xy[k * 2 + 1] / extent, at.z))
        }
        return xs to ys
    }

    /** Liang–Barsky clip of a polyline to a box: the pieces inside, each with at least two points. */
    fun clipLine(xy: DoubleArray, x0: Double, y0: Double, x1: Double, y1: Double): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        var cur = ArrayList<Double>()
        fun flush() {
            if (cur.size >= 4) out += cur.toDoubleArray()
            cur = ArrayList()
        }
        for (k in 0 until xy.size / 2 - 1) {
            val ax = xy[k * 2]
            val ay = xy[k * 2 + 1]
            val bx = xy[k * 2 + 2]
            val by = xy[k * 2 + 3]
            var t0 = 0.0
            var t1 = 1.0
            val dx = bx - ax
            val dy = by - ay
            var keep = true
            for ((p, q) in listOf(-dx to ax - x0, dx to x1 - ax, -dy to ay - y0, dy to y1 - ay)) {
                if (p == 0.0) {
                    if (q < 0) { keep = false; break }
                } else {
                    val r = q / p
                    if (p < 0) { if (r > t1) { keep = false; break }; if (r > t0) t0 = r }
                    else { if (r < t0) { keep = false; break }; if (r < t1) t1 = r }
                }
            }
            if (!keep) { flush(); continue }
            val sx = ax + dx * t0
            val sy = ay + dy * t0
            val ex = ax + dx * t1
            val ey = ay + dy * t1
            if (cur.isEmpty() || abs(cur[cur.size - 2] - sx) > 1e-6 || abs(cur[cur.size - 1] - sy) > 1e-6) {
                flush()
                cur += sx; cur += sy
            }
            cur += ex; cur += ey
            if (t1 < 1.0) flush()
        }
        flush()
        return out
    }

    /** A line as one polygon per segment, [widthM] wide, for painting rivers into the ground. */
    private fun strip(xs: DoubleArray, ys: DoubleArray, widthM: Double): List<Pair<DoubleArray, DoubleArray>> {
        val out = ArrayList<Pair<DoubleArray, DoubleArray>>()
        val h = widthM / 2
        for (k in 0 until xs.size - 1) {
            val dx = xs[k + 1] - xs[k]
            val dy = ys[k + 1] - ys[k]
            val len = sqrt(dx * dx + dy * dy)
            if (len <= 0) continue
            val nx = -dy / len * h
            val ny = dx / len * h
            out += doubleArrayOf(xs[k] + nx, xs[k + 1] + nx, xs[k + 1] - nx, xs[k] - nx) to doubleArrayOf(ys[k] + ny, ys[k + 1] + ny, ys[k + 1] - ny, ys[k] - ny)
        }
        return out
    }

    /**
     * The areas painted into a [size] × [size] RGBA image over [x0], [y0] (south-west) to
     * [x0] + [w], [y0] + [h]: red is green cover, green is water, blue is built-up, each 0..255.
     * Row 0 is the south edge. Each polygon fills by even-odd, so holes stay clear.
     */
    fun raster(map: GroundMap, x0: Double, y0: Double, w: Double, h: Double, size: Int): ByteArray {
        val px = ByteArray(size * size * 4)
        for (i in 0 until size * size) px[i * 4 + 3] = 0xFF.toByte()
        val sx = size / w
        val sy = size / h
        for (a in map.areas) {
            val channel = when (a.kind) { AreaKind.GREEN -> 0; AreaKind.WATER -> 1; AreaKind.URBAN -> 2 }
            val v = (a.strength * 255).toInt().coerceIn(0, 255)
            fill(px, size, a.rings.map { (xs, ys) -> DoubleArray(xs.size) { (xs[it] - x0) * sx } to DoubleArray(ys.size) { (ys[it] - y0) * sy } }, channel, v)
        }
        return px
    }

    private fun fill(px: ByteArray, size: Int, rings: List<Pair<DoubleArray, DoubleArray>>, channel: Int, v: Int) {
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for ((_, ys) in rings) for (y in ys) { lo = min(lo, y); hi = max(hi, y) }
        val r0 = max(0, floor(lo).toInt())
        val r1 = min(size - 1, ceil(hi).toInt())
        val xsAt = ArrayList<Double>()
        for (row in r0..r1) {
            val yc = row + 0.5
            xsAt.clear()
            for ((xs, ys) in rings) {
                var j = xs.lastIndex
                for (i in xs.indices) {
                    if ((ys[i] > yc) != (ys[j] > yc)) xsAt += xs[i] + (yc - ys[i]) * (xs[j] - xs[i]) / (ys[j] - ys[i])
                    j = i
                }
            }
            if (xsAt.size < 2) continue
            xsAt.sort()
            var k = 0
            while (k + 1 < xsAt.size) {
                val c0 = max(0, ceil(xsAt[k] - 0.5).toInt())
                val c1 = min(size - 1, floor(xsAt[k + 1] - 0.5).toInt())
                for (c in c0..c1) {
                    val o = (row * size + c) * 4 + channel
                    if ((px[o].toInt() and 0xFF) < v) px[o] = v.toByte()
                }
                k += 2
            }
        }
    }
}

/**
 * Roads as flat strips laid on the terrain, a little above it. Each vertex has [FLOATS] floats:
 * position (x, y, z), across the road (-1 left edge to 1 right edge), the road kind's ordinal and
 * the distance along the road in metres. Lines are cut every [STEP_M] so they follow the ground.
 */
class RoadMesh(val vertices: FloatArray, val indices: IntArray) {
    val vertexCount get() = vertices.size / FLOATS

    companion object {
        const val FLOATS = 6
        const val STEP_M = 15.0
        const val LIFT_M = 1.5

        fun build(map: GroundMap, land: Elevation, exaggeration: Double): RoadMesh {
            val v = FloatList(map.roads.size * 64)
            val idx = IntList(map.roads.size * 96)
            var vi = 0
            for (road in map.roads) {
                // Resample so the strip follows the ground between the map's points.
                val xs = ArrayList<Double>()
                val ys = ArrayList<Double>()
                for (k in road.xs.indices) {
                    if (k > 0) {
                        val dx = road.xs[k] - road.xs[k - 1]
                        val dy = road.ys[k] - road.ys[k - 1]
                        val n = ceil(sqrt(dx * dx + dy * dy) / STEP_M).toInt()
                        for (s in 1 until n) {
                            xs += road.xs[k - 1] + dx * s / n
                            ys += road.ys[k - 1] + dy * s / n
                        }
                    }
                    xs += road.xs[k]
                    ys += road.ys[k]
                }
                if (xs.size < 2) continue
                val half = road.kind.widthM / 2
                var along = 0.0
                val start = vi
                for (k in xs.indices) {
                    if (k > 0) along += sqrt((xs[k] - xs[k - 1]) * (xs[k] - xs[k - 1]) + (ys[k] - ys[k - 1]) * (ys[k] - ys[k - 1]))
                    // The left normal, averaged over the segments meeting here, with a limited miter.
                    var nx = 0.0
                    var ny = 0.0
                    for (s in listOf(k - 1, k)) {
                        if (s < 0 || s + 1 >= xs.size) continue
                        val dx = xs[s + 1] - xs[s]
                        val dy = ys[s + 1] - ys[s]
                        val len = sqrt(dx * dx + dy * dy)
                        if (len > 0) { nx += -dy / len; ny += dx / len }
                    }
                    val nl = sqrt(nx * nx + ny * ny)
                    if (nl < 1e-6) { nx = 0.0; ny = 1.0 } else { nx /= nl; ny /= nl }
                    val miter = run {
                        if (k == 0 || k == xs.lastIndex) 1.0 else {
                            val dx = xs[k + 1] - xs[k]
                            val dy = ys[k + 1] - ys[k]
                            val len = sqrt(dx * dx + dy * dy)
                            val c = if (len > 0) abs(nx * (-dy / len) + ny * (dx / len)) else 1.0
                            (1 / max(c, 0.5))
                        }
                    }
                    val z = (land.heightAt(xs[k], ys[k]) * exaggeration + LIFT_M).toFloat()
                    for (side in listOf(-1, 1)) {
                        v += (xs[k] - side * nx * half * miter).toFloat()
                        v += (ys[k] - side * ny * half * miter).toFloat()
                        v += z
                        v += side.toFloat()
                        v += road.kind.ordinal.toFloat()
                        v += along.toFloat()
                    }
                    vi += 2
                }
                for (k in 0 until xs.size - 1) {
                    val a = start + k * 2
                    idx += a; idx += a + 1; idx += a + 3
                    idx += a; idx += a + 3; idx += a + 2
                }
            }
            return RoadMesh(v.toArray(), idx.toArray())
        }
    }
}

/** A growable float array without boxing. */
internal class FloatList(capacity: Int) {
    private var a = FloatArray(maxOf(16, capacity))
    var size = 0
        private set
    operator fun plusAssign(f: Float) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = f
    }
    fun toArray(): FloatArray = a.copyOf(size)
}

/** A growable int array without boxing. */
internal class IntList(capacity: Int) {
    private var a = IntArray(maxOf(16, capacity))
    var size = 0
        private set
    operator fun plusAssign(i: Int) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = i
    }
    fun toArray(): IntArray = a.copyOf(size)
}
