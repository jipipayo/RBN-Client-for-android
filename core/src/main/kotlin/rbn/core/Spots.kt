package rbn.core

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/** Empty sets exclude nothing, so unknown modes and entities are shown by default. */
data class SpotFilter(
    val hiddenBands: Set<Band> = emptySet(),
    val hiddenModes: Set<String> = emptySet(),
    val hiddenDxContinents: Set<String> = emptySet(),
    val hiddenSpotterContinents: Set<String> = emptySet(),
    /** Speed limits only apply to CW spots. */
    val minWpm: Int = 0,
    val maxWpm: Int = Int.MAX_VALUE,
    /** When not empty, only reports from these spotters are shown. */
    val onlySpotters: Set<String> = emptySet(),
) {
    fun matches(spot: Spot, continentOf: (String) -> String?): Boolean =
        spot.band !in hiddenBands &&
            (onlySpotters.isEmpty() || spot.spotter in onlySpotters) &&
            spot.mode !in hiddenModes &&
            (spot.mode != "CW" || spot.speed == null || spot.speed in minWpm..maxWpm) &&
            (hiddenDxContinents.isEmpty() || continentOf(spot.dx) !in hiddenDxContinents) &&
            (hiddenSpotterContinents.isEmpty() || continentOf(spot.spotter) !in hiddenSpotterContinents)
}

/** Several reports of the same signal. */
data class SpotGroup(
    val dx: String,
    val mode: String,
    val frequencyKhz: Double,
    val lastTime: Instant,
    val spots: List<Spot>,
) {
    val spotterCount: Int get() = spots.distinctBy { it.spotter }.size
    val bestSnrDb: Int get() = spots.maxOf { it.snrDb }

    /** The latest report of each spotter, strongest first; equal strengths keep the newest first. */
    val latestBySnr: List<Spot>
        get() = spots.asReversed().distinctBy { it.spotter }.sortedByDescending { it.snrDb }
}

/** Station lookups on top of the filters. Portable calls (F/CALL, CALL/P) are split at the slashes. */
object StationMatch {
    /** True when [dx] is the station [call], whatever prefix or suffix either of them carries. */
    fun isStation(dx: String, call: String): Boolean {
        val base = call.trim().uppercase().split('/').maxByOrNull { it.length }.orEmpty()
        return base.isNotEmpty() && dx.uppercase().split('/').any { it == base }
    }

    /** True when [dx], or one of its parts, starts with [query]. A blank query matches everything. */
    fun startsWith(dx: String, query: String): Boolean {
        val q = query.trim().uppercase()
        val call = dx.uppercase()
        return call.startsWith(q) || call.split('/').any { it.startsWith(q) }
    }
}

object SpotGrouper {
    private const val MAX_KHZ_DIFFERENCE = 0.5
    private val WINDOW: Duration = Duration.ofMinutes(3)

    /** [spots] in arrival order; the result has the most recently heard signal first. */
    fun group(spots: List<Spot>): List<SpotGroup> {
        val open = HashMap<Pair<String, String>, MutableList<Building>>()
        val all = ArrayList<Building>()
        spots.forEachIndexed { index, spot ->
            val candidates = open.getOrPut(spot.dx to spot.mode) { mutableListOf() }
            val match = candidates.lastOrNull {
                abs(it.spots.last().frequencyKhz - spot.frequencyKhz) <= MAX_KHZ_DIFFERENCE &&
                    Duration.between(it.spots.last().time, spot.time).abs() <= WINDOW
            }
            val target = match ?: Building().also { candidates.add(it); all.add(it) }
            target.spots.add(spot)
            target.lastIndex = index
        }
        return all.sortedByDescending { it.lastIndex }.map { b ->
            val last = b.spots.last()
            SpotGroup(last.dx, last.mode, last.frequencyKhz, last.time, b.spots)
        }
    }

    private class Building {
        val spots = mutableListOf<Spot>()
        var lastIndex = 0
    }
}
