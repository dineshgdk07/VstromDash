package dev.gdk.bumblebee.video

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Google Open Buildings 2.5D building heights (CC BY 4.0), read from Google's public storage
 * bucket with range requests: no key or account. The list of rasters for a UTM zone comes from
 * the dataset's manifests and is kept for two months; the pieces of rasters read for a ride are
 * kept on disk, so a second export of the same area needs no network. Blocking; call from a
 * background thread.
 */
class OpenBuildingsTiles(context: Context, private val maxBytes: Long = 150L * 1024 * 1024) : HeightSource {
    private val root = File(context.applicationContext.cacheDir, "heights")
    private val lists = ConcurrentHashMap<Int, List<HeightRaster>>()

    override fun rasters(epsg: Int): List<HeightRaster>? {
        lists[epsg]?.let { return it }
        val file = File(root, "index-$epsg.tsv")
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < INDEX_TTL_MS
        val list = (if (fresh) readIndex(file) else null)
            ?: download(epsg)?.also { writeIndex(file, it) }
            ?: (if (file.exists()) readIndex(file) else null)
            ?: return null
        lists[epsg] = list
        return list
    }

    override fun read(uri: String, offset: Long, length: Int): ByteArray? {
        val file = File(root, "blocks/${hash(uri)}-$offset-$length.bin")
        if (file.exists()) {
            file.setLastModified(System.currentTimeMillis())
            runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size == length }?.let { return it }
        }
        val bytes = BuildingTiles.range(uri, offset, length) ?: return null
        file.parentFile?.mkdirs()
        if (bytes.size == length) {
            runCatching { file.writeBytes(bytes) }
            runCatching { trim() }
        }
        return bytes
    }

    /** The rasters of every manifest for [epsg] in the newest year, or null when the list can't be read. */
    private fun download(epsg: Int): List<HeightRaster>? {
        val glob = "v1/manifests/*_EPSG_${epsg}_${YEAR}_06_30.json"
        val names = mutableListOf<String>()
        var page: String? = null
        do {
            val url = "$API?prefix=v1/manifests/&matchGlob=${enc(glob)}&fields=items(name),nextPageToken" +
                (page?.let { "&pageToken=${enc(it)}" } ?: "")
            val json = BuildingTiles.get(url)?.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8) ?: return null
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            o.optJSONArray("items")?.let { a -> for (i in 0 until a.length()) names += a.getJSONObject(i).getString("name") }
            page = o.optString("nextPageToken").takeIf { it.isNotEmpty() }
        } while (page != null && names.size < 50)
        val out = mutableListOf<HeightRaster>()
        for (name in names) {
            if (!name.startsWith("v1/manifests/")) continue
            val text = BuildingTiles.get("$STORAGE/$name")?.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8) ?: return null
            out += runCatching { parse(text) }.getOrNull() ?: return null
        }
        return out
    }

    private fun parse(text: String): List<HeightRaster> {
        val m = JSONObject(text)
        val prefix = m.getString("uriPrefix")
        require(prefix.startsWith(BUCKET_GS)) { "Unexpected raster location" }
        val base = STORAGE + "/" + prefix.removePrefix("gs://")
        val out = mutableListOf<HeightRaster>()
        val sets = m.getJSONArray("tilesets")
        for (i in 0 until sets.length()) {
            val sources = sets.getJSONObject(i).getJSONArray("sources")
            for (j in 0 until sources.length()) {
                val s = sources.getJSONObject(j)
                val uri = s.getJSONArray("uris").getString(0)
                if (uri.contains("..") || uri.contains("://")) continue
                val a = s.getJSONObject("affineTransform")
                val d = s.getJSONObject("dimensions")
                out += HeightRaster(
                    uri = base + uri,
                    x0 = a.getDouble("translateX"),
                    yTop = a.getDouble("translateY"),
                    pixelM = a.getDouble("scaleX"),
                    width = d.getInt("width"),
                    height = d.getInt("height"),
                )
            }
        }
        return out
    }

    private fun readIndex(file: File): List<HeightRaster>? = runCatching {
        file.readLines().filter { it.isNotBlank() }.map { line ->
            val p = line.split('\t')
            HeightRaster(p[0], p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), p[4].toInt(), p[5].toInt())
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun writeIndex(file: File, list: List<HeightRaster>) {
        if (list.isEmpty()) return
        file.parentFile?.mkdirs()
        runCatching {
            file.writeText(list.joinToString("\n") { "${it.uri}\t${it.x0}\t${it.yTop}\t${it.pixelM}\t${it.width}\t${it.height}" })
        }
    }

    /** Drops the least recently used raster pieces until the cache is under three quarters of its limit. */
    fun trim() {
        val files = File(root, "blocks").listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes * 3 / 4) break
            total -= f.length()
            f.delete()
        }
    }

    fun clear() {
        lists.clear()
        root.deleteRecursively()
    }

    private companion object {
        const val STORAGE = "https://storage.googleapis.com"
        const val BUCKET_GS = "gs://open-buildings-temporal-data/"
        const val API = "$STORAGE/storage/v1/b/open-buildings-temporal-data/o"

        /** The newest year of the dataset (heights as of 30 June). */
        const val YEAR = 2023
        const val INDEX_TTL_MS = 60L * 24 * 3600 * 1000

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        fun hash(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
    }
}
