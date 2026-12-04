package rbn.core

import java.time.Instant

/** One line reported by a skimmer. */
data class Spot(
    val spotter: String,
    val dx: String,
    val frequencyKhz: Double,
    val mode: String,
    val snrDb: Int,
    val speed: Int?,
    val speedUnit: String?,
    /** CQ, DX, BEACON, NCDXF B... Empty when the line carries none. */
    val type: String,
    val time: Instant,
) {
    val band: Band? get() = Band.fromKhz(frequencyKhz)
}

enum class Band(val label: String, private val range: ClosedFloatingPointRange<Double>) {
    B160("160m", 1800.0..2000.0),
    B80("80m", 3500.0..4000.0),
    B60("60m", 5250.0..5450.0),
    B40("40m", 7000.0..7300.0),
    B30("30m", 10100.0..10150.0),
    B20("20m", 14000.0..14350.0),
    B17("17m", 18068.0..18168.0),
    B15("15m", 21000.0..21450.0),
    B12("12m", 24890.0..24990.0),
    B10("10m", 28000.0..29700.0),
    B6("6m", 50000.0..54000.0),
    B4("4m", 69900.0..71000.0),
    B2("2m", 144000.0..148000.0);

    companion object {
        fun fromKhz(khz: Double): Band? = entries.firstOrNull { khz in it.range }
    }
}
