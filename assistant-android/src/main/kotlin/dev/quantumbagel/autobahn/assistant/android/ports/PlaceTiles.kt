// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.sinh
import kotlin.math.tan

/** One square of the world map at [ZOOM], about 2 km wide in Ohio and in Rome, and narrower towards the poles. */
internal data class TileId(val x: Int, val y: Int) {
    companion object {
        /** The one at which the map's tiles hold every place. */
        const val ZOOM = 14
        const val COUNT = 1 shl ZOOM

        /** The poles have no tiles. */
        const val MOST_LATITUDE = 85.0

        fun of(latitude: Double, longitude: Double): TileId {
            val (x, y) = position(latitude, longitude)
            return TileId(floor(x).toInt().mod(COUNT), floor(y).toInt().coerceIn(0, COUNT - 1))
        }

        /** Where that is on the map, in tiles from its upper left corner. */
        fun position(latitude: Double, longitude: Double): Pair<Double, Double> {
            val lat = Math.toRadians(latitude.coerceIn(-MOST_LATITUDE, MOST_LATITUDE))
            return (longitude + 180) / 360 * COUNT to (1 - asinh(tan(lat)) / PI) / 2 * COUNT
        }

        fun latitude(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / COUNT))))

        fun longitude(x: Double): Double = x / COUNT * 360 - 180
    }
}

/**
 * A place on a map tile. [osm]: its letter and number in OpenStreetMap, such as `n365` or `w42`, null where the tile doesn't tell. [kind]:
 * OpenStreetMap's word for what it is.
 */
internal data class TilePlace(val osm: String?, val name: String?, val names: List<String>, val kind: String, val latitude: Double, val longitude: Double)

/**
 * Reads the places of a map tile in the [Mapbox Vector Tile format](https://github.com/mapbox/vector-tile-spec/tree/master/2.1), which is a small
 * Protocol Buffers message, in the [OpenMapTiles schema](https://openmaptiles.org/schema/#poi). The rest of the map is skipped unread.
 */
internal object PlaceTile {
    /** Throws an [IllegalArgumentException] or [IndexOutOfBoundsException] for what is no such tile. */
    fun read(tile: TileId, bytes: ByteArray, language: String): List<TilePlace> {
        val out = ArrayList<TilePlace>()
        Reader(bytes, 0, bytes.size).fields { field, r -> if (field == LAYER) layer(tile, r.message(), language, out) else r.skip() }
        return out
    }

    private fun layer(tile: TileId, r: Reader, language: String, out: MutableList<TilePlace>) {
        val features = ArrayList<Reader>()
        val keys = ArrayList<String>()
        val values = ArrayList<String?>()
        var name = ""
        var extent = 4096L
        r.fields { field, it ->
            when (field) {
                LAYER_NAME -> name = it.text()
                // Its name comes first. Houses and roads are most of a tile, and nobody asked for them.
                LAYER_FEATURE -> if (name.isEmpty() || name == POI) features += it.message() else it.skip()
                LAYER_KEY -> if (name == POI) keys += it.text() else it.skip()
                LAYER_VALUE -> if (name == POI) values += value(it.message()) else it.skip()
                LAYER_EXTENT -> extent = it.varint()
                else -> it.skip()
            }
        }
        if (name != POI) return
        require(extent in 1..1_000_000) { "extent" }
        for (f in features) if (out.size < MOST_PLACES) place(tile, f, keys, values, extent.toDouble(), language)?.let { out += it }
    }

    private fun place(tile: TileId, r: Reader, keys: List<String>, values: List<String?>, extent: Double, language: String): TilePlace? {
        var id = 0L
        val tags = HashMap<String, String>()
        var at: Pair<Double, Double>? = null
        r.fields { field, it ->
            when (field) {
                FEATURE_ID -> id = it.varint()
                FEATURE_TAGS -> it.message().let { t -> while (t.more) { val k = keys[t.index()]; values[t.index()]?.let { v -> tags[k] = v } } }
                FEATURE_GEOMETRY -> it.message().let { g ->
                    // A point is one "move to" and its two steps from the tile's corner.
                    if (g.varint() and 7L == MOVE_TO) at = g.step() / extent to g.step() / extent
                }

                else -> it.skip()
            }
        }
        val (x, y) = at ?: return null
        val kind = tags["subclass"] ?: tags["class"] ?: return null
        // What lies beyond the edge is on the next tile too.
        if (x < 0 || x >= 1 || y < 0 || y >= 1) return null
        val names = listOfNotNull(tags["name:$language"], tags["name"], tags["name_en"], tags["name:latin"]).map { it.trim().take(MOST_NAME) }.filter { it.isNotEmpty() }.distinct()
        return TilePlace(osm(id), names.firstOrNull(), names, kind, TileId.latitude(tile.y + y), TileId.longitude(tile.x + x))
    }

    /** Planetiler, which makes the tiles, writes ten times the number, and what it is in the last digit. */
    private fun osm(id: Long): String? = when (id % 10) {
        1L -> "n${id / 10}"
        2L -> "w${id / 10}"
        3L -> "r${id / 10}"
        else -> null
    }

    /** Only texts are read. */
    private fun value(r: Reader): String? {
        var text: String? = null
        r.fields { field, it -> if (field == VALUE_TEXT) text = it.text() else it.skip() }
        return text
    }

    private class Reader(private val bytes: ByteArray, private var at: Int, private val end: Int) {
        private var wire = 0
        val more: Boolean get() = at < end

        inline fun fields(each: (Int, Reader) -> Unit) {
            while (more) {
                val key = varint()
                wire = (key and 7).toInt()
                each((key ushr 3).toInt(), this)
            }
        }

        fun varint(): Long {
            var out = 0L
            var shift = 0
            while (true) {
                require(at < end && shift < 64) { "number" }
                val b = bytes[at++].toLong()
                out = out or ((b and 0x7f) shl shift)
                if (b >= 0) return out
                shift += 7
            }
        }

        fun index(): Int = varint().let { require(it in 0..Int.MAX_VALUE) { "index" }; it.toInt() }

        /** A step in either direction, written zigzag. */
        fun step(): Double = varint().let { (it ushr 1) xor -(it and 1) }.toDouble()

        fun message(): Reader {
            require(wire == 2) { "wire type" }
            val size = varint()
            require(size in 0..(end - at).toLong()) { "length" }
            return Reader(bytes, at, at + size.toInt()).also { at += size.toInt() }
        }

        fun text(): String = message().let { String(bytes, it.at, it.end - it.at, Charsets.UTF_8) }

        fun skip() {
            when (wire) {
                0 -> varint()
                1 -> jump(8)
                2 -> message()
                5 -> jump(4)
                else -> throw IllegalArgumentException("wire type")
            }
        }

        private fun jump(n: Int) {
            require(end - at >= n) { "length" }
            at += n
        }
    }

    private const val POI = "poi"
    private const val LAYER = 3
    private const val LAYER_NAME = 1
    private const val LAYER_FEATURE = 2
    private const val LAYER_KEY = 3
    private const val LAYER_VALUE = 4
    private const val LAYER_EXTENT = 5
    private const val FEATURE_ID = 1
    private const val FEATURE_TAGS = 2
    private const val FEATURE_GEOMETRY = 4
    private const val VALUE_TEXT = 1
    private const val MOVE_TO = 1L
    private const val MOST_PLACES = 20_000
    private const val MOST_NAME = 120
}
