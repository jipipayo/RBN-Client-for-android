package rbn.core

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLon(val lat: Double, val lon: Double)

object Maidenhead {
    private val FORMAT = Regex("[A-R]{2}[0-9]{2}([A-X]{2})?", RegexOption.IGNORE_CASE)

    /** Four or six characters, like IN80 or IN80dm. */
    fun isValid(locator: String) = FORMAT.matches(locator.trim())

    /** The centre of the square, or null when [locator] is not valid. */
    fun toLatLon(locator: String): LatLon? {
        val s = locator.trim().uppercase()
        if (!FORMAT.matches(s)) return null
        var lon = (s[0] - 'A') * 20.0 - 180 + (s[2] - '0') * 2.0
        var lat = (s[1] - 'A') * 10.0 - 90 + (s[3] - '0')
        if (s.length == 6) {
            lon += (s[4] - 'A') * (2.0 / 24) + 1.0 / 24
            lat += (s[5] - 'A') * (1.0 / 24) + 0.5 / 24
        } else {
            lon += 1.0
            lat += 0.5
        }
        return LatLon(lat, lon)
    }
}

object Geo {
    private const val EARTH_RADIUS_KM = 6371.0

    /** Great-circle distance. */
    fun distanceKm(a: LatLon, b: LatLon): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val h = sin((p2 - p1) / 2).let { it * it } +
            cos(p1) * cos(p2) * sin(Math.toRadians(b.lon - a.lon) / 2).let { it * it }
        return 2 * EARTH_RADIUS_KM * asin(sqrt(h))
    }
}

/** Where the receivers of the Reverse Beacon Network are, by callsign. */
class NodeLocations(private val byCall: Map<String, LatLon>) {
    val size: Int get() = byCall.size

    operator fun get(callsign: String): LatLon? = byCall[callsign.uppercase()]

    companion object {
        /**
         * One node per line: "CALLSIGN LOCATOR". Lines starting with # are comments and lines that
         * cannot be read are skipped. A numbered node (AC0C-1) is also known by its plain callsign,
         * because that is how the spots name it.
         */
        fun parse(text: String): NodeLocations {
            val map = HashMap<String, LatLon>()
            val numbered = ArrayList<Pair<String, LatLon>>()
            text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                val parts = line.split(Regex("\\s+"))
                val position = parts.getOrNull(1)?.let(Maidenhead::toLatLon) ?: return@forEach
                val call = parts[0].uppercase()
                map[call] = position
                if ('-' in call) numbered.add(call.substringBefore('-') to position)
            }
            numbered.forEach { (call, position) -> map.putIfAbsent(call, position) }
            return NodeLocations(map)
        }
    }
}

/** A receiver close to the user, and its latest report of a signal. */
data class Near(val spot: Spot, val distanceKm: Int)

object NearbySpotters {
    /** The latest report of each receiver within [radiusKm] of [me], closest first. */
    fun of(group: SpotGroup, nodes: NodeLocations, me: LatLon, radiusKm: Int): List<Near> =
        group.spots.asReversed().distinctBy { it.spotter }.mapNotNull { spot ->
            val position = nodes[spot.spotter] ?: return@mapNotNull null
            val km = Geo.distanceKm(me, position)
            if (km <= radiusKm) Near(spot, km.roundToInt()) else null
        }.sortedBy { it.distanceKm }
}
