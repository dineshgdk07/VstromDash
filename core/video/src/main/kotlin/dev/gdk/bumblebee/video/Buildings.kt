package dev.gdk.bumblebee.video

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** Where a building tile came from, for the video's credits. */
enum class BuildingData(val credit: String) {
    OVERTURE("Overture Maps Foundation"),
    OPENFREEMAP("OpenFreeMap, OpenMapTiles"),
}

/** A web-mercator tile. */
data class TileId(val z: Int, val x: Int, val y: Int)

/** What fetching one building tile gave. */
sealed interface TileFetch {
    /** A vector tile, possibly a lower-zoom parent of the tile asked for ([at]). */
    class Data(val bytes: ByteArray, val at: TileId, val source: BuildingData) : TileFetch

    /** The source has nothing there: open country. */
    data object Empty : TileFetch

    /** Couldn't be had: offline, or the source failed. */
    data object Failed : TileFetch
}

/** Fetches building tiles, in the order asked; may block, so call it off the main thread. */
fun interface BuildingSource {
    fun fetch(tiles: List<TileId>): List<TileFetch>
}

/**
 * One building, in the plan's local metres: its outline counter-clockwise ([xs], [ys]), its
 * [heightM] (from the data when [measured], otherwise a steady estimate) and a 0..1 [seed] for its
 * paint, the same in every video. [satellite] marks a height measured from satellite images
 * rather than mapped.
 */
class BuildingFootprint(
    val xs: DoubleArray,
    val ys: DoubleArray,
    val heightM: Double,
    val measured: Boolean,
    val seed: Float,
    val satellite: Boolean = false,
) {
    val area: Double get() = abs(signedArea(xs, ys))
}

/** The buildings along a route and the sources they came from. */
class BuildingLayer(val footprints: List<BuildingFootprint>, val sources: Set<BuildingData>) {
    val credit: String get() = "Buildings © OpenStreetMap contributors" + sources.sortedBy { it.ordinal }.joinToString("") { " · " + it.credit } +
        if (footprints.any { it.satellite }) " · " + OpenBuildings.CREDIT else ""
    val estimatedShare: Double get() = if (footprints.isEmpty()) 0.0 else footprints.count { !it.measured }.toDouble() / footprints.size
}

/** The buildings found, or null with a plain [note] on why the video shows terrain only. */
class BuildingResult(val layer: BuildingLayer?, val note: String?, val tilesAsked: Int = 0, val tilesFailed: Int = 0)

/** Finds the buildings for a route; the app wraps [Buildings.load] so the preview can reuse a result. */
fun interface BuildingLoader {
    fun load(route: List<Vec3>, frame: LocalFrame, cap: Int): BuildingResult
}

/**
 * Buildings in a strip along the route, from vector tiles. Footprints are clipped to their own
 * tile so a building cut by a tile edge doesn't overlap itself, sit at least [ROAD_CLEAR_M] off
 * the line, and are capped by size and closeness to the route. Too few, or too many failed tiles,
 * and the layer is dropped so the video falls back to terrain.
 */
object Buildings {
    const val ZOOM = 14
    const val STRIP_M = 400.0
    const val ROAD_CLEAR_M = 8.0
    const val MAX_TILES = 160
    const val MIN_BUILDINGS = 20
    const val FLOOR_M = 3.2
    const val EXPORT_CAP = 30_000
    const val PREVIEW_CAP = 15_000

    /** Layer names that hold building footprints: OpenMapTiles' and Overture's. */
    fun isBuildingLayer(name: String) = name == "building" || name == "buildings"

    fun loader(source: BuildingSource, heights: HeightSource? = null) = BuildingLoader { route, frame, cap ->
        val r = load(route, frame, source, cap)
        val layer = r.layer
        if (heights == null || layer == null) r else BuildingResult(withHeights(layer, frame, heights), r.note, r.tilesAsked, r.tilesFailed)
    }

    /**
     * The layer with satellite-measured heights where the map gave none; buildings the
     * measurements don't cover keep their estimate.
     */
    fun withHeights(layer: BuildingLayer, frame: LocalFrame, source: HeightSource): BuildingLayer {
        val todo = layer.footprints.indices.filter { !layer.footprints[it].measured }
        if (todo.isEmpty()) return layer
        val h = runCatching { OpenBuildings.heights(todo.map { layer.footprints[it] }, frame, source) }.getOrNull() ?: return layer
        val out = layer.footprints.toMutableList()
        for ((k, i) in todo.withIndex()) {
            val v = h[k]
            if (v.isNaN()) continue
            val fp = out[i]
            out[i] = BuildingFootprint(fp.xs, fp.ys, v + 0.3, true, fp.seed, satellite = true)
        }
        return BuildingLayer(out, layer.sources)
    }

    fun load(route: List<Vec3>, frame: LocalFrame, source: BuildingSource, cap: Int = EXPORT_CAP): BuildingResult {
        if (route.size < 2) return BuildingResult(null, NOTE_NONE)
        var strip = STRIP_M
        var tiles = tilesAlong(route, frame, strip)
        if (tiles.size > MAX_TILES) {
            strip = STRIP_M / 2
            tiles = tilesAlong(route, frame, strip)
        }
        if (tiles.size > MAX_TILES) tiles = List(MAX_TILES) { tiles[it * tiles.size / MAX_TILES] }
        val near = RouteIndex(route, strip)
        // A parent tile serves several children, so keep the last few decoded; never all of them.
        val decoded = object : LinkedHashMap<Pair<TileId, BuildingData>, VectorTile>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<TileId, BuildingData>, VectorTile>?) = size > DECODED_KEEP
        }
        val sources = HashSet<BuildingData>()
        val found = ArrayList<Pair<BuildingFootprint, Double>>()
        val failed = fetchInBatches(source, tiles) { t, f ->
            if (f !is TileFetch.Data) return@fetchInBatches
            val vt = decoded.getOrPut(f.at to f.source) { VectorTile.decode(f.bytes, ::isBuildingLayer) }
            for (layer in vt.layers) for (feature in layer.features) {
                if (!feature.isPolygon) continue
                for (ring in feature.outerRings()) {
                    val fp = footprint(ring, layer.extent, f.at, t, frame, feature.tags) ?: continue
                    val (cx, cy) = centroid(fp.xs, fp.ys)
                    val d = near.distance(cx, cy)
                    if (d > strip || d < ROAD_CLEAR_M) continue
                    found += fp to d
                    sources += f.source
                }
            }
            // A long ride finds far more than it can keep; trim as it goes so the list stays small.
            if (found.size > cap * 2) trimTo(found, cap)
        }
        if (failed * 2 > tiles.size) return BuildingResult(null, NOTE_OFFLINE, tiles.size, failed)
        if (found.size < MIN_BUILDINGS) return BuildingResult(null, NOTE_NONE, tiles.size, failed)
        if (found.size > cap) trimTo(found, cap)
        val kept = found.map { it.first }
        return BuildingResult(BuildingLayer(kept, sources), null, tiles.size, failed)
    }

    /** Keeps the [cap] buildings that matter most: big ones, near the road. */
    private fun trimTo(found: ArrayList<Pair<BuildingFootprint, Double>>, cap: Int) {
        val best = found.sortedByDescending { (fp, d) -> fp.area / (1 + d / 150) }.take(cap)
        found.clear()
        found.addAll(best)
    }

    /**
     * Fetches [tiles] [FETCH_BATCH] at a time and hands each to [use] in order, so only one batch
     * of tile bytes is held at once however long the ride. Returns how many failed.
     */
    fun fetchInBatches(source: BuildingSource, tiles: List<TileId>, use: (TileId, TileFetch) -> Unit): Int {
        var failed = 0
        for (batch in tiles.chunked(FETCH_BATCH)) {
            val fetched = source.fetch(batch)
            for ((i, t) in batch.withIndex()) {
                val f = fetched.getOrNull(i) ?: TileFetch.Failed
                if (f is TileFetch.Failed) failed++
                use(t, f)
            }
        }
        return failed
    }

    const val FETCH_BATCH = 16
    private const val DECODED_KEEP = 8

    /** Zoom-[ZOOM] tiles touching a [strip]-wide band along the route, in route order. */
    fun tilesAlong(route: List<Vec3>, frame: LocalFrame, strip: Double): List<TileId> {
        val out = LinkedHashSet<TileId>()
        val step = 150.0
        var acc = step
        for (i in route.indices) {
            if (i > 0) acc += (route[i] - route[i - 1]).flatLength
            if (acc < step && i != route.lastIndex) continue
            acc = 0.0
            val p = route[i]
            val b = LatLngBounds(frame.lat(p.y - strip), frame.lng(p.x - strip), frame.lat(p.y + strip), frame.lng(p.x + strip))
            Terrarium.tilesFor(b, ZOOM).forEach { (z, x, y) -> out += TileId(z, x, y) }
        }
        return out.toList()
    }

    /**
     * One outer ring of a feature in tile [at], clipped to the part inside tile [want] (the same
     * tile, or a child when [at] is a lower-zoom parent), as a footprint in local metres.
     */
    fun footprint(ring: DoubleArray, extent: Int, at: TileId, want: TileId, frame: LocalFrame, tags: Map<String, Any>): BuildingFootprint? {
        val scale = 1 shl (want.z - at.z).coerceAtLeast(0)
        val cx = want.x - at.x * scale
        val cy = want.y - at.y * scale
        if (cx !in 0 until scale || cy !in 0 until scale) return null
        val e = extent.toDouble()
        val clipped = clip(ring, e * cx / scale, e * cy / scale, e * (cx + 1) / scale, e * (cy + 1) / scale) ?: return null
        val n = clipped.size / 2
        var xs = DoubleArray(n)
        var ys = DoubleArray(n)
        for (k in 0 until n) {
            val lng = Terrarium.xToLng(at.x + clipped[k * 2] / e, at.z)
            val lat = Terrarium.yToLat(at.y + clipped[k * 2 + 1] / e, at.z)
            xs[k] = frame.x(lng)
            ys[k] = frame.y(lat)
        }
        val tidy = tidy(xs, ys) ?: return null
        xs = tidy.first
        ys = tidy.second
        val area = signedArea(xs, ys)
        if (abs(area) < MIN_AREA_M2) return null
        if (area < 0) {
            xs.reverse()
            ys.reverse()
        }
        val (mx, my) = centroid(xs, ys)
        val seed = seedAt(mx, my)
        val tagged = heightFromTags(tags)
        val h = tagged ?: estimate(abs(area), seed)
        return BuildingFootprint(xs, ys, h, tagged != null, seed)
    }

    /** A building's height from its tags: metres first, then floors; null when it gives none. */
    fun heightFromTags(tags: Map<String, Any>): Double? {
        fun num(key: String): Double? = when (val v = tags[key]) {
            is Number -> v.toDouble()
            is String -> Regex("""^\s*(\d+(?:\.\d+)?)""").find(v)?.groupValues?.get(1)?.toDoubleOrNull()
            else -> null
        }?.takeIf { it > 0 }
        num("height")?.let { return it.coerceIn(2.0, 400.0) }
        // OpenMapTiles fills render_height with 5 when it knows nothing, so 5 means unknown.
        num("render_height")?.takeIf { it != 5.0 }?.let { return it.coerceIn(2.0, 400.0) }
        (num("num_floors") ?: num("building:levels") ?: num("levels"))?.let { return (it * FLOOR_M + 0.6).coerceIn(2.0, 400.0) }
        return null
    }

    /** One to three floors, chosen steadily from the building's place; bigger footprints a floor more. */
    fun estimate(areaM2: Double, seed: Float): Double {
        val floors = when {
            areaM2 < 50 -> 1
            else -> 1 + (seed * 3).toInt().coerceIn(0, 2) + if (areaM2 > 600) 1 else 0
        }
        return floors * FLOOR_M + 0.6
    }

    /** 0..1 from a place rounded to the metre, so the same building gets the same value every time. */
    fun seedAt(x: Double, y: Double): Float {
        var h = floor(x).toLong() * 73_856_093L xor floor(y).toLong() * 19_349_663L
        h = h xor (h ushr 17)
        h *= -0x40a7b892e31b1a47L
        h = h xor (h ushr 31)
        return ((h ushr 40) and 0xFFFFFF).toFloat() / 0x1000000
    }

    /** Sutherland–Hodgman clip of x, y pairs to a box; null when nothing is left. */
    fun clip(xy: DoubleArray, x0: Double, y0: Double, x1: Double, y1: Double): DoubleArray? {
        var pts = xy.toList().chunked(2).map { it[0] to it[1] }
        if (pts.size > 1 && pts.first() == pts.last()) pts = pts.dropLast(1)
        fun pass(inside: (Pair<Double, Double>) -> Boolean, cut: (Pair<Double, Double>, Pair<Double, Double>) -> Pair<Double, Double>) {
            if (pts.isEmpty()) return
            val out = ArrayList<Pair<Double, Double>>()
            var prev = pts.last()
            for (cur in pts) {
                val ci = inside(cur)
                val pi = inside(prev)
                if (ci) {
                    if (!pi) out += cut(prev, cur)
                    out += cur
                } else if (pi) {
                    out += cut(prev, cur)
                }
                prev = cur
            }
            pts = out
        }
        fun atX(x: Double) = { a: Pair<Double, Double>, b: Pair<Double, Double> -> x to a.second + (b.second - a.second) * (x - a.first) / (b.first - a.first) }
        fun atY(y: Double) = { a: Pair<Double, Double>, b: Pair<Double, Double> -> a.first + (b.first - a.first) * (y - a.second) / (b.second - a.second) to y }
        pass({ it.first >= x0 }, atX(x0))
        pass({ it.first <= x1 }, atX(x1))
        pass({ it.second >= y0 }, atY(y0))
        pass({ it.second <= y1 }, atY(y1))
        if (pts.size < 3) return null
        return DoubleArray(pts.size * 2) { if (it % 2 == 0) pts[it / 2].first else pts[it / 2].second }
    }

    /** Drops repeated and near-repeated points and straight-through corners; null if under 3 remain. */
    private fun tidy(xs: DoubleArray, ys: DoubleArray): Pair<DoubleArray, DoubleArray>? {
        val px = ArrayList<Double>()
        val py = ArrayList<Double>()
        for (i in xs.indices) {
            if (px.isNotEmpty() && abs(xs[i] - px.last()) < 0.3 && abs(ys[i] - py.last()) < 0.3) continue
            px += xs[i]
            py += ys[i]
        }
        while (px.size > 1 && abs(px.first() - px.last()) < 0.3 && abs(py.first() - py.last()) < 0.3) {
            px.removeAt(px.lastIndex)
            py.removeAt(py.lastIndex)
        }
        var changed = true
        while (changed && px.size > 3) {
            changed = false
            var i = 0
            while (i < px.size && px.size > 3) {
                val a = (i - 1 + px.size) % px.size
                val c = (i + 1) % px.size
                val cross = (px[i] - px[a]) * (py[c] - py[a]) - (py[i] - py[a]) * (px[c] - px[a])
                val len = sqrt((px[c] - px[a]) * (px[c] - px[a]) + (py[c] - py[a]) * (py[c] - py[a]))
                if (len > 0 && abs(cross) / len < 0.15) {
                    px.removeAt(i)
                    py.removeAt(i)
                    changed = true
                } else {
                    i++
                }
            }
        }
        if (px.size < 3) return null
        return px.toDoubleArray() to py.toDoubleArray()
    }

    fun centroid(xs: DoubleArray, ys: DoubleArray): Pair<Double, Double> = xs.average() to ys.average()

    /** Quick nearest-distance to a route from points spaced a few metres apart, bucketed in a grid. */
    private class RouteIndex(route: List<Vec3>, val reach: Double) {
        private val cell = max(reach, 50.0)
        private val buckets = HashMap<Long, MutableList<Vec3>>()

        init {
            for (i in route.indices) {
                add(route[i])
                if (i == 0) continue
                val a = route[i - 1]
                val b = route[i]
                val len = (b - a).flatLength
                val n = (len / 10).toInt()
                for (k in 1 until n) add(a + (b - a) * (k.toDouble() / n))
            }
        }

        private fun key(cx: Int, cy: Int) = cx.toLong() shl 32 or (cy.toLong() and 0xFFFFFFFFL)

        private fun add(p: Vec3) {
            buckets.getOrPut(key(floor(p.x / cell).toInt(), floor(p.y / cell).toInt())) { ArrayList() } += p
        }

        fun distance(x: Double, y: Double): Double {
            val cx = floor(x / cell).toInt()
            val cy = floor(y / cell).toInt()
            var best = Double.MAX_VALUE
            for (dx in -1..1) for (dy in -1..1) {
                val list = buckets[key(cx + dx, cy + dy)] ?: continue
                for (p in list) {
                    val d = (p.x - x) * (p.x - x) + (p.y - y) * (p.y - y)
                    if (d < best) best = d
                }
            }
            return sqrt(best)
        }
    }

    private const val MIN_AREA_M2 = 10.0
    const val NOTE_OFFLINE = "Couldn't get building data (offline?), so this video shows terrain only."
    const val NOTE_NONE = "No building data along this route, so this video shows terrain only."
}

internal fun signedArea(xs: DoubleArray, ys: DoubleArray): Double {
    var s = 0.0
    for (i in xs.indices) {
        val j = (i + 1) % xs.size
        s += xs[i] * ys[j] - xs[j] * ys[i]
    }
    return s / 2
}
