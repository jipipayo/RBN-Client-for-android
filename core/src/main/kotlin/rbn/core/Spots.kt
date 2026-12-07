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
    private const val MAX_KHZ_COPY_DIFFERENCE = 0.2
    private const val MIN_SPOTTERS_TO_DOUBT = 3
    private const val MIN_LENGTH_TO_COMPLETE_AT_START = 4
    private const val MAX_LETTERS_LOST_AT_START = 2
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

    /**
     * The callsign [group] is probably a cut-off copy of: a signal heard by a single spotter, when
     * several others report a longer callsign that starts or ends the same way on that frequency and
     * at that time. It is only a hint, as both stations may be real.
     */
    fun completionOf(group: SpotGroup, all: List<SpotGroup>): String? {
        if (group.spotterCount != 1) return null
        return all.filter {
            it.mode == group.mode &&
                it.dx.length > group.dx.length &&
                (cutAtTheEnd(group.dx, it.dx) || cutAtTheStart(group.dx, it.dx)) &&
                abs(it.frequencyKhz - group.frequencyKhz) <= MAX_KHZ_COPY_DIFFERENCE &&
                Duration.between(it.lastTime, group.lastTime).abs() <= WINDOW &&
                it.spotterCount >= MIN_SPOTTERS_TO_DOUBT
        }.maxByOrNull { it.spotterCount }?.dx
    }

    // CALL and CALL/P are the same operator, not a copying mistake.
    private fun cutAtTheEnd(short: String, long: String) = long.startsWith(short) && long[short.length] != '/'

    // Short callsigns would match too many others, and a prefix such as EA/ is another country, not a lost letter.
    private fun cutAtTheStart(short: String, long: String) =
        short.length >= MIN_LENGTH_TO_COMPLETE_AT_START &&
            long.length - short.length <= MAX_LETTERS_LOST_AT_START &&
            long.endsWith(short) &&
            long[long.length - short.length - 1] != '/'

    private class Building {
        val spots = mutableListOf<Spot>()
        var lastIndex = 0
    }
}
