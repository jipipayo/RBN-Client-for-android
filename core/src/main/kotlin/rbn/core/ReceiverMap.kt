package rbn.core

import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** A point of the map, in km east and north of its centre. */
data class MapPoint(val east: Double, val north: Double, val distanceKm: Double)

/** Azimuthal equidistant projection: distances and bearings from the centre are true. */
object Azimuthal {
    private const val EARTH_RADIUS_KM = 6371.0

    fun project(center: LatLon, p: LatLon): MapPoint {
        val lat0 = Math.toRadians(center.lat)
        val lat = Math.toRadians(p.lat)
        val dLon = Math.toRadians(p.lon - center.lon)
        val c = sin(lat0) * sin(lat) + cos(lat0) * cos(lat) * cos(dLon)
        val angle = acos(c.coerceIn(-1.0, 1.0))
        val bearing = atan2(sin(dLon) * cos(lat), cos(lat0) * sin(lat) - sin(lat0) * cos(lat) * cos(dLon))
        val d = angle * EARTH_RADIUS_KM
        return MapPoint(d * sin(bearing), d * cos(bearing), d)
    }
}

/** Coastlines as polylines of latitude and longitude. */
class Coastline(private val lines: List<List<LatLon>>) {
    /**
     * The lines projected around [center], as flat arrays of east, north, east, north... in km.
     * A line that would jump across the map near the far side of the Earth is left out: the
     * projection cannot draw it, and it is on the other side of the globe anyway.
     */
    fun project(center: LatLon): List<DoubleArray> {
        val result = ArrayList<DoubleArray>(lines.size)
        lines@ for (line in lines) {
            val out = DoubleArray(line.size * 2)
            var last: MapPoint? = null
            for ((i, p) in line.withIndex()) {
                val q = Azimuthal.project(center, p)
                if (last != null && hypot(q.east - last.east, q.north - last.north) > JUMP_KM &&
                    maxOf(q.distanceKm, last.distanceKm) > FAR_SIDE_KM
                ) {
                    continue@lines
                }
                out[2 * i] = q.east
                out[2 * i + 1] = q.north
                last = q
            }
            result.add(out)
        }
        return result
    }

    companion object {
        private const val JUMP_KM = 3000.0
        private const val FAR_SIDE_KM = 15000.0

        /** Lines of "lat,lon lat,lon ..."; lines starting with # are comments. */
        fun parse(text: String): Coastline {
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.mapNotNull { line ->
                val points = line.split(' ').mapNotNull { pair ->
                    val parts = pair.split(',')
                    val lat = parts.getOrNull(0)?.toDoubleOrNull()
                    val lon = parts.getOrNull(1)?.toDoubleOrNull()
                    if (lat == null || lon == null) null else LatLon(lat, lon)
                }
                points.takeIf { it.size > 1 }
            }.toList()
            return Coastline(lines)
        }
    }
}

/** A receiver on the map. */
data class MapDot(val callsign: String, val east: Double, val north: Double, val km: Int, val snrDb: Int)

/**
 * What the receiver map draws: the coast and the receivers that heard a station, around the user.
 * [station] is where the station is, only as well as its country is known.
 */
class ReceiverMap(val radiusKm: Int, val coast: List<DoubleArray>, val dots: List<MapDot>, val station: MapDot? = null)

object ReceiverMaps {
    private val RADII_KM = listOf(1000, 2000, 4000, 8000, 16000, 20000)

    /** The smallest radius that holds every receiver. */
    fun radiusFor(farthestKm: Double): Int = RADII_KM.firstOrNull { farthestKm * 1.05 <= it } ?: RADII_KM.last()

    /** Null when neither a receiver of [group] nor the station itself has a known position. */
    fun of(group: SpotGroup, nodes: NodeLocations, coast: Coastline?, me: LatLon, stationAt: LatLon? = null): ReceiverMap? {
        val dots = group.latestBySnr.mapNotNull { spot ->
            val position = nodes[spot.spotter] ?: return@mapNotNull null
            val p = Azimuthal.project(me, position)
            MapDot(spot.spotter, p.east, p.north, p.distanceKm.roundToInt(), spot.snrDb)
        }
        val station = stationAt?.let {
            val p = Azimuthal.project(me, it)
            MapDot(group.dx, p.east, p.north, p.distanceKm.roundToInt(), group.bestSnrDb)
        }
        val farthest = (dots + listOfNotNull(station)).maxOfOrNull { it.km } ?: return null
        return ReceiverMap(radiusFor(farthest.toDouble()), coast?.project(me).orEmpty(), dots, station)
    }
}
