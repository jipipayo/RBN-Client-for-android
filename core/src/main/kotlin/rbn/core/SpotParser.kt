package rbn.core

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset

object SpotParser {
    private val LINE = Regex(
        """^DX de\s+([A-Z0-9/]+)(?:-\d+)*(?:-#)?:\s*(\d+(?:\.\d+)?)\s+([A-Z0-9/]+)\s+""" +
            """([A-Z0-9]+)\s+([+-]?\s?\d+)\s*dB(?:\s+(\d+)\s*(WPM|BPS))?(.*?)\s*\b(\d{4})Z.*$"""
    )

    /** Returns null when the line is not a spot that we understand. */
    fun parse(line: String, now: Instant = Instant.now()): Spot? {
        val m = LINE.find(line.trim()) ?: return null
        val (spotter, freq, dx, mode, snr, speed, unit, type, hhmm) = m.destructured
        val hour = hhmm.substring(0, 2).toInt()
        val minute = hhmm.substring(2).toInt()
        if (hour > 23 || minute > 59) return null
        return Spot(
            spotter = spotter,
            dx = dx,
            frequencyKhz = freq.toDouble(),
            mode = mode,
            snrDb = snr.replace(" ", "").toIntOrNull() ?: return null,
            speed = speed.toIntOrNull(),
            speedUnit = unit.ifEmpty { null },
            type = type.trim().replace(Regex("""\s+"""), " "),
            time = resolveTime(LocalTime.of(hour, minute), now),
        )
    }

    /** Spots only carry HHMM (UTC): pick the date that puts them closest to [now]. */
    private fun resolveTime(time: LocalTime, now: Instant): Instant {
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        return (-1L..1L)
            .map { today.plusDays(it).atTime(time).toInstant(ZoneOffset.UTC) }
            .minBy { Duration.between(now, it).abs() }
    }
}
