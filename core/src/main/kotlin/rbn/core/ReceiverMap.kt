package rbn.core

import kotlin.math.acos
import kotlin.math.asin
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

/** A point on the map. [km] is the distance from the user, not from the centre of the map. */
data class MapDot(val callsign: String, val east: Double, val north: Double, val km: Int, val snrDb: Int)

/**
 * What the receiver map draws: the coast, the receivers that heard a station, the user and the station.
 * The map is centred on the whole set, so [east] and [north] of every dot are from that centre.
 * [station] is where the station is, only as well as its country is known.
 */
class ReceiverMap(
    val radiusKm: Int,
    val scaleKm: Int,
    val coast: List<DoubleArray>,
    val dots: List<MapDot>,
    val me: MapDot,
    val station: MapDot? = null,
    /** The way of the signal to each receiver, as flat arrays of east, north, east, north... in km. */
    val routes: List<DoubleArray> = emptyList(),
    /** Receivers that heard the station but whose position is unknown, so they are not on the map. */
    val unlocated: Int = 0,
)

/** Points along the shortest way over the Earth between two places. */
object GreatCircle {
    private const val STEP_KM = 250.0
    private const val MAX_POINTS = 64

    /** From [a] to [b] with both ends included; a straight pair when the way is not defined or is very short. */
    fun between(a: LatLon, b: LatLon): List<LatLon> {
        val va = vector(a)
        val vb = vector(b)
        val dot = (va[0] * vb[0] + va[1] * vb[1] + va[2] * vb[2]).coerceIn(-1.0, 1.0)
        val angle = acos(dot)
        // Nearly the same place, or opposite sides of the globe, where every way is as short as another.
        if (angle < 1e-6 || Math.PI - angle < 1e-3) return listOf(a, b)
        val n = (angle * 6371.0 / STEP_KM).toInt().coerceIn(2, MAX_POINTS)
        return List(n + 1) { i ->
            val t = i.toDouble() / n
            val wa = sin((1 - t) * angle) / sin(angle)
            val wb = sin(t * angle) / sin(angle)
            val x = wa * va[0] + wb * vb[0]
            val y = wa * va[1] + wb * vb[1]
            val z = wa * va[2] + wb * vb[2]
            LatLon(Math.toDegrees(asin(z.coerceIn(-1.0, 1.0))), Math.toDegrees(atan2(y, x)))
        }
    }

    private fun vector(p: LatLon): DoubleArray {
        val lat = Math.toRadians(p.lat)
        val lon = Math.toRadians(p.lon)
        return doubleArrayOf(cos(lat) * cos(lon), cos(lat) * sin(lon), sin(lat))
    }
}

/** The middle of a set of points: the centre of a small circle that holds them all. */
object MapCenter {
    private fun vector(p: LatLon): DoubleArray {
        val lat = Math.toRadians(p.lat)
        val lon = Math.toRadians(p.lon)
        return doubleArrayOf(cos(lat) * cos(lon), cos(lat) * sin(lon), sin(lat))
    }

    private fun unit(v: DoubleArray): DoubleArray {
        val length = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        return if (length < 1e-9) v else doubleArrayOf(v[0] / length, v[1] / length, v[2] / length)
    }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    /** Close to the smallest circle that holds [points] (Badoiu-Clarkson), better than the average of them. */
    fun of(points: List<LatLon>): LatLon {
        if (points.size == 1) return points[0]
        val vectors = points.map(::vector)
        var c = unit(DoubleArray(3) { k -> vectors.sumOf { it[k] } })
        // A set that is spread evenly around the globe has no average: start from the first point.
        if (c[0] == 0.0 && c[1] == 0.0 && c[2] == 0.0) c = vectors[0]
        for (step in 1..ITERATIONS) {
            val farthest = vectors.minByOrNull { dot(c, it) }!!
            c = unit(DoubleArray(3) { k -> c[k] + (farthest[k] - c[k]) / (step + 1) })
        }
        return LatLon(Math.toDegrees(asin(c[2].coerceIn(-1.0, 1.0))), Math.toDegrees(atan2(c[1], c[0])))
    }

    private const val ITERATIONS = 200
}

object ReceiverMaps {
    private val RADII_KM = listOf(500, 1000, 2000, 3000, 4000, 6000, 8000, 10000, 12000, 16000, 20000)
    private val SCALES_KM = listOf(100, 200, 250, 500, 1000, 1500, 2000, 2500, 3000, 5000, 10000)

    /** The smallest radius that holds everything at [farthestKm] from the centre, with a margin for the labels. */
    fun radiusFor(farthestKm: Double): Int = RADII_KM.firstOrNull { farthestKm * 1.12 <= it } ?: RADII_KM.last()

    /** A round length, a bit under half the radius, for the scale bar. */
    fun scaleFor(radiusKm: Int): Int = SCALES_KM.lastOrNull { it <= radiusKm * 0.45 } ?: SCALES_KM.first()

    /** Null when neither a receiver of [group] nor the station itself has a known position. */
    fun of(group: SpotGroup, nodes: NodeLocations, coast: Coastline?, me: LatLon, stationAt: LatLon? = null): ReceiverMap? {
        val receivers = group.latestBySnr.mapNotNull { spot -> nodes[spot.spotter]?.let { spot to it } }
        if (receivers.isEmpty() && stationAt == null) return null
        val points = listOf(me) + receivers.map { it.second } + listOfNotNull(stationAt)
        val center = MapCenter.of(points)
        fun dot(callsign: String, at: LatLon, snrDb: Int): MapDot {
            val p = Azimuthal.project(center, at)
            return MapDot(callsign, p.east, p.north, Geo.distanceKm(me, at).roundToInt(), snrDb)
        }
        val radius = radiusFor(points.maxOf { Azimuthal.project(center, it).distanceKm })
        // The signal goes from the station to each receiver; without the station's position, from the user.
        val origin = stationAt ?: me
        val routes = receivers.map { (_, at) ->
            val points = GreatCircle.between(origin, at).map { Azimuthal.project(center, it) }
            DoubleArray(points.size * 2) { if (it % 2 == 0) points[it / 2].east else points[it / 2].north }
        }
        return ReceiverMap(
            radius,
            scaleFor(radius),
            coast?.project(center).orEmpty(),
            receivers.map { (spot, at) -> dot(spot.spotter, at, spot.snrDb) },
            dot("", me, 0),
            stationAt?.let { dot(group.dx, it, group.bestSnrDb) },
            routes,
            group.latestBySnr.size - receivers.size,
        )
    }
}
