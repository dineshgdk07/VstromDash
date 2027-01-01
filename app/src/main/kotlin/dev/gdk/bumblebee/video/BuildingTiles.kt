package dev.gdk.bumblebee.video

import android.content.Context
import dev.gdk.bumblebee.dev.DevLog
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Building tiles for ride videos, kept on disk so a second export of the same area needs no
 * network. Each tile comes from Overture Maps' buildings archive (OpenStreetMap plus machine-traced
 * footprints, which fill the gaps OSM has in Indian towns), read by HTTP range requests, or from
 * OpenFreeMap's OpenStreetMap tiles when Overture can't serve it. Neither needs a key. Blocking;
 * call from a background thread.
 */
class BuildingTiles(context: Context, private val maxBytes: Long = 150L * 1024 * 1024) : BuildingSource {
    private val root = File(context.applicationContext.cacheDir, "buildings")
    private val memory = ConcurrentHashMap<String, ByteArray>()
    private val overture = Overture()
    private val openFreeMap = OpenFreeMap()

    override fun fetch(tiles: List<TileId>): List<TileFetch> {
        if (tiles.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(PARALLEL)
        try {
            val jobs = tiles.map { t -> pool.submit(Callable { one(t) }) }
            return jobs.map { runCatching { it.get(60, TimeUnit.SECONDS) }.getOrDefault(TileFetch.Failed) }
        } finally {
            pool.shutdownNow()
            runCatching { trim() }
        }
    }

    /**
     * OpenFreeMap's OpenStreetMap tiles alone, for the map drawn on the ground (roads, water,
     * parks); Overture's archive has buildings only. Shares the disk cache with building tiles.
     */
    fun mapTiles(tiles: List<TileId>): List<TileFetch> {
        if (tiles.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(PARALLEL)
        try {
            val jobs = tiles.map { t -> pool.submit(Callable { openFreeMap.tile(t) }) }
            return jobs.map { runCatching { it.get(60, TimeUnit.SECONDS) }.getOrDefault(TileFetch.Failed) }
        } finally {
            pool.shutdownNow()
            runCatching { trim() }
        }
    }

    private fun one(t: TileId): TileFetch {
        val o = overture.tile(t)
        if (o !is TileFetch.Failed) return o
        return openFreeMap.tile(t)
    }

    /** Reads a cached tile: the bytes, [TileFetch.Empty] for a marked empty tile, or null when not cached. */
    private fun cached(dir: String, t: TileId, source: BuildingData): TileFetch? {
        val key = "$dir/${t.z}/${t.x}/${t.y}"
        memory[key]?.let { return TileFetch.Data(it, t, source) }
        val file = File(root, "$key.mvt")
        if (file.exists()) {
            file.setLastModified(System.currentTimeMillis())
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
            memory[key] = bytes
            return TileFetch.Data(bytes, t, source)
        }
        if (File(root, "$key.none").exists()) return TileFetch.Empty
        return null
    }

    private fun store(dir: String, t: TileId, bytes: ByteArray?) {
        val key = "$dir/${t.z}/${t.x}/${t.y}"
        val file = File(root, if (bytes == null) "$key.none" else "$key.mvt")
        file.parentFile?.mkdirs()
        runCatching { if (bytes == null) file.writeBytes(ByteArray(0)) else file.writeBytes(bytes) }
        if (bytes != null) memory[key] = bytes
    }

    /** Size of the cache on disk, in bytes. */
    fun bytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Drops the least recently used tiles until the cache is under three quarters of its limit. */
    fun trim() {
        val files = root.walkTopDown().filter { it.isFile && (it.name.endsWith(".mvt") || it.name.endsWith(".none")) }.toList()
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes * 3 / 4) break
            total -= f.length()
            f.delete()
        }
    }

    fun clear() {
        memory.clear()
        root.deleteRecursively()
    }

    /** Stops asking a source once it has failed several times without one success, as when offline. */
    private class Health {
        private val fails = AtomicInteger()
        private val oks = AtomicInteger()
        val dead get() = oks.get() == 0 && fails.get() >= MAX_FAILURES
        fun ok() = oks.incrementAndGet()
        fun fail() = fails.incrementAndGet()
    }

    /**
     * Overture's buildings archive for its newest release, found from the release list and
     * remembered for a week; the release this was written against when the list can't be read.
     */
    private inner class Overture {
        private val health = Health()
        private val dir = File(root, "overture")
        private var archive: Archive? = null
        private var tried = false
        private val leaves = ConcurrentHashMap<Long, List<PmTiles.Entry>>()

        private inner class Archive(val release: String, val header: PmTiles.Header, val rootDir: List<PmTiles.Entry>) {
            val url = "$BASE/tiles/$release/buildings.pmtiles"
        }

        fun tile(t: TileId): TileFetch {
            val a = archive() ?: return TileFetch.Failed
            // The archive may stop short of zoom 14; a parent tile then serves, clipped later.
            val z = minOf(t.z, a.header.maxZoom)
            if (z < a.header.minZoom) return TileFetch.Empty
            val at = TileId(z, t.x shr (t.z - z), t.y shr (t.z - z))
            val tag = "overture/${a.release}"
            cached(tag, at, BuildingData.OVERTURE)?.let { return it }
            if (health.dead) return TileFetch.Failed
            val r = runCatching { read(a, at) }.getOrNull()
            return when {
                r == null -> { health.fail(); TileFetch.Failed }
                r.isEmpty() -> { health.ok(); store(tag, at, null); TileFetch.Empty }
                else -> { health.ok(); store(tag, at, r); TileFetch.Data(r, at, BuildingData.OVERTURE) }
            }
        }

        /** The tile's bytes, empty when the archive has none there, or null on failure. */
        private fun read(a: Archive, at: TileId): ByteArray? {
            val id = PmTiles.tileId(at.z, at.x, at.y)
            var entries = a.rootDir
            repeat(4) {
                val e = PmTiles.find(entries, id) ?: return ByteArray(0)
                if (e.runLength > 0) {
                    val raw = range(a.url, a.header.tileDataOffset + e.offset, e.length) ?: return null
                    return PmTiles.decompress(raw, a.header.tileCompression)?.let { if (PmTiles.isGzip(it)) PmTiles.decompress(it, PmTiles.COMPRESSION_GZIP) else it }
                }
                val at2 = a.header.leafOffset + e.offset
                entries = leaves[at2] ?: run {
                    val raw = range(a.url, at2, e.length) ?: return null
                    val dirBytes = PmTiles.decompress(raw, a.header.internalCompression) ?: return null
                    PmTiles.directory(dirBytes).also { leaves[at2] = it }
                }
            }
            return null
        }

        @Synchronized
        private fun archive(): Archive? {
            archive?.let { return it }
            if (tried) return null
            tried = true
            dir.mkdirs()
            val known = File(dir, "release.txt")
            val fresh = known.exists() && System.currentTimeMillis() - known.lastModified() < RELEASE_TTL_MS
            val listed = if (fresh) null else latestRelease()
            val candidates = buildList {
                listed?.let { add(it) }
                if (known.exists()) runCatching { known.readText().trim() }.getOrNull()?.let { add(it) }
                add(PINNED_RELEASE)
            }.filter { RELEASE.matches(it) }.distinct()
            for (release in candidates) {
                val a = open(release) ?: continue
                // Only a release read from the list starts a new week; otherwise look again next time.
                if (release == listed) runCatching { known.writeText(release) }
                archive = a
                DevLog.d("video", "buildings: Overture release $release, zoom ${a.header.minZoom}-${a.header.maxZoom}")
                return a
            }
            DevLog.d("video", "buildings: Overture unavailable, using OpenFreeMap")
            return null
        }

        /** Opens a release from the disk copy of its first bytes, or reads them and keeps a copy. */
        private fun open(release: String): Archive? {
            val head = File(dir, "$release.head")
            val bytes = head.takeIf { it.exists() }?.let { runCatching { it.readBytes() }.getOrNull() }
                ?: range("$BASE/tiles/$release/buildings.pmtiles", 0, PmTiles.FIRST_READ)?.also { runCatching { head.writeBytes(it) } }
                ?: return null
            val h = PmTiles.header(bytes) ?: return null.also { head.delete() }
            if (h.tileType != 1 || h.rootOffset + h.rootLength > bytes.size) return null.also { head.delete() }
            val rootRaw = bytes.copyOfRange(h.rootOffset.toInt(), (h.rootOffset + h.rootLength).toInt())
            val dirBytes = PmTiles.decompress(rootRaw, h.internalCompression) ?: return null
            val entries = runCatching { PmTiles.directory(dirBytes) }.getOrNull() ?: return null
            return Archive(release, h, entries)
        }

        /** The newest release named in Overture's public bucket, or null when it can't be listed. */
        private fun latestRelease(): String? = runCatching {
            val conn = URL("$BASE/?list-type=2&prefix=tiles/&delimiter=/").openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 8_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
                val xml = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                Regex("""<Prefix>tiles/([^/<]+)/</Prefix>""").findAll(xml).map { it.groupValues[1] }.filter { RELEASE.matches(it) }.maxOrNull()
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    /** OpenFreeMap's OpenStreetMap vector tiles; the tile address comes from its TileJSON. */
    private inner class OpenFreeMap {
        private val health = Health()
        private var template: String? = null
        private var maxZoom = 14
        private var tried = false

        fun tile(t: TileId): TileFetch {
            val z = minOf(t.z, maxZoom)
            val at = TileId(z, t.x shr (t.z - z), t.y shr (t.z - z))
            cached("openfreemap", at, BuildingData.OPENFREEMAP)?.let { return it }
            if (health.dead) return TileFetch.Failed
            val url = template() ?: return TileFetch.Failed.also { health.fail() }
            val r = runCatching { get(url.replace("{z}", "${at.z}").replace("{x}", "${at.x}").replace("{y}", "${at.y}")) }.getOrNull()
            return when {
                r == null -> { health.fail(); TileFetch.Failed }
                r.isEmpty() -> { health.ok(); store("openfreemap", at, null); TileFetch.Empty }
                else -> {
                    val bytes = if (PmTiles.isGzip(r)) PmTiles.decompress(r, PmTiles.COMPRESSION_GZIP) else r
                    if (bytes == null) {
                        health.fail()
                        TileFetch.Failed
                    } else {
                        health.ok()
                        store("openfreemap", at, bytes)
                        TileFetch.Data(bytes, at, BuildingData.OPENFREEMAP)
                    }
                }
            }
        }

        @Synchronized
        private fun template(): String? {
            template?.let { return it }
            if (tried) return null
            tried = true
            val file = File(root, "openfreemap/tilejson.json")
            val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < TILEJSON_TTL_MS
            val json = (if (fresh) runCatching { file.readText() }.getOrNull() else null)
                ?: get(OPENFREEMAP_TILEJSON)?.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8)?.also { text ->
                    file.parentFile?.mkdirs()
                    runCatching { file.writeText(text) }
                }
                ?: (if (file.exists()) runCatching { file.readText() }.getOrNull() else null)
                ?: return null
            return runCatching {
                val o = JSONObject(json)
                maxZoom = o.optInt("maxzoom", 14).coerceIn(10, 14)
                o.getJSONArray("tiles").getString(0).takeIf { it.startsWith("https://") }
            }.getOrNull()?.also { template = it }
        }
    }

    internal companion object {
        const val PARALLEL = 4
        const val MAX_FAILURES = 4
        const val BASE = "https://overturemaps-extras-us-west-2.s3.us-west-2.amazonaws.com"

        /** The Overture release this was written against, used when the release list can't be read. */
        const val PINNED_RELEASE = "2026-12-16.0"
        val RELEASE = Regex("""\d{4}-\d{2}-\d{2}\.\d+""")
        const val RELEASE_TTL_MS = 7L * 24 * 3600 * 1000
        const val OPENFREEMAP_TILEJSON = "https://tiles.openfreemap.org/planet"
        const val TILEJSON_TTL_MS = 3L * 24 * 3600 * 1000
        const val USER_AGENT = "BumblebeeDash/0.2 (dev.gdk.bumblebee; ride video buildings)"

        /** Bytes [offset] to [offset] + [length] of [url], or null unless the server sends just that range. */
        fun range(url: String, offset: Long, length: Int): ByteArray? {
            val conn = URL(url).openConnection() as HttpURLConnection
            return try {
                conn.connectTimeout = 8_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Range", "bytes=$offset-${offset + length - 1}")
                // A server that ignores the range would send the whole archive; never read that.
                if (conn.responseCode != HttpURLConnection.HTTP_PARTIAL) return null
                conn.inputStream.use { input ->
                    val out = ByteArray(length)
                    var n = 0
                    while (n < length) {
                        val r = input.read(out, n, length - n)
                        if (r < 0) break
                        n += r
                    }
                    if (n == length) out else out.copyOf(n)
                }
            } catch (e: Exception) {
                null
            } finally {
                conn.disconnect()
            }
        }

        /** A whole small resource: its bytes, empty for "nothing here" (204 or 404), null on failure. */
        fun get(url: String): ByteArray? {
            val conn = URL(url).openConnection() as HttpURLConnection
            return try {
                conn.connectTimeout = 8_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                when (conn.responseCode) {
                    HttpURLConnection.HTTP_OK -> conn.inputStream.use { it.readBytes() }
                    HttpURLConnection.HTTP_NO_CONTENT, HttpURLConnection.HTTP_NOT_FOUND -> ByteArray(0)
                    else -> null
                }
            } catch (e: Exception) {
                null
            } finally {
                conn.disconnect()
            }
        }
    }
}
