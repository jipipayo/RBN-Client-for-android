package io.github.jipipayo.rbn

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.unit.sp
import rbn.core.ReceiverMap

/**
 * The receivers that heard a station, around the user. North is up and distances from the
 * centre are true. The coast is drawn from vectors, so it needs no connection.
 */
@Composable
fun ReceiverMapView(map: ReceiverMap, modifier: Modifier = Modifier) {
    val water = MaterialTheme.colorScheme.surfaceVariant
    val land = MaterialTheme.colorScheme.surface
    val coast = MaterialTheme.colorScheme.outline
    val grid = MaterialTheme.colorScheme.outlineVariant
    val dotColor = MaterialTheme.colorScheme.primary
    val meColor = MaterialTheme.colorScheme.error
    val stationColor = MaterialTheme.colorScheme.tertiary
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val ground = MaterialTheme.colorScheme.surface
    val measurer = rememberTextMeasurer()
    val label = TextStyle(color = textColor, fontSize = 11.sp)
    val me = stringResource(R.string.map_me)
    val description = stringResource(R.string.map_description)
    Canvas(modifier.fillMaxWidth().aspectRatio(1f).semantics { contentDescription = description }) {
        val radius = size.minDimension / 2 - 1.dp.toPx()
        val center = Offset(size.width / 2, size.height / 2)
        val scale = radius / map.radiusKm
        fun at(east: Double, north: Double) = Offset(center.x + (east * scale).toFloat(), center.y - (north * scale).toFloat())

        drawCircle(water, radius, center)
        val circle = Path().apply { addOval(Rect(center, radius)) }
        clipPath(circle) {
            // Every ring in one path with even-odd filling, so lakes and inland seas stay water.
            val path = Path().apply { fillType = PathFillType.EvenOdd }
            for (line in map.coast) {
                for (i in 0 until line.size / 2) {
                    val p = at(line[2 * i], line[2 * i + 1])
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                path.close()
            }
            drawPath(path, land, style = Fill)
            drawPath(path, coast, style = Stroke(width = 1.dp.toPx()))
        }
        val dashes = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
        for (km in listOf(map.radiusKm / 4, map.radiusKm / 2)) {
            val r = km * scale
            drawCircle(grid, r, center, style = Stroke(width = 1.dp.toPx(), pathEffect = dashes))
            // On the south side of the ring, where the receivers are rarely, and over a backing so it stays readable.
            val text = measurer.measure("$km km", label)
            val corner = Offset(center.x - text.size.width / 2, center.y + r - text.size.height / 2)
            drawRect(water.copy(alpha = 0.85f), corner, text.size.toSize())
            drawText(text, topLeft = corner)
        }
        drawCircle(coast, radius, center, style = Stroke(width = 1.dp.toPx()))
        val north = measurer.measure("N", label)
        drawText(north, topLeft = Offset(center.x - north.size.width / 2, center.y - radius + 2.dp.toPx()))

        // Weaker receivers first, so the strong ones stay on top.
        val dots = map.dots.sortedBy { it.snrDb }
        // The signal goes from the station to each receiver.
        val origin = map.station?.let { at(it.east, it.north) } ?: center
        for (dot in dots) {
            drawLine(dotColor.copy(alpha = 0.35f), origin, at(dot.east, dot.north), strokeWidth = 1.dp.toPx())
        }
        for (dot in dots) {
            val r = (2.5f + dot.snrDb / 10f).coerceIn(3f, 8f).dp.toPx()
            val p = at(dot.east, dot.north)
            drawCircle(dotColor, r, p)
            drawCircle(ground, r, p, style = Stroke(width = 1.dp.toPx()))
        }
        // Labels never cover each other: the station and "Tú" come first, then the strongest receivers
        // that still fit, so a dot can be matched to the list below.
        val taken = ArrayList<Rect>()
        val stationAt = map.station?.let { at(it.east, it.north) }
        val stationText = map.station?.let { measurer.measure(it.callsign, label.copy(fontWeight = FontWeight.Bold)) }
        val stationCorner = if (stationAt != null && stationText != null) {
            Offset(
                (stationAt.x - stationText.size.width / 2f).coerceIn(0f, size.width - stationText.size.width),
                (stationAt.y - 7.dp.toPx() - stationText.size.height).coerceAtLeast(0f),
            )
        } else {
            null
        }
        if (stationCorner != null && stationText != null) taken.add(Rect(stationCorner, stationText.size.toSize()))
        val meText = measurer.measure(me, label)
        val meCorner = Offset(center.x + 8.dp.toPx(), center.y + 4.dp.toPx())
        taken.add(Rect(meCorner, meText.size.toSize()))
        var labelled = 0
        for (dot in dots.asReversed()) {
            if (labelled == LABELLED) break
            val text = measurer.measure(dot.callsign.substringBefore('-'), label)
            val p = at(dot.east, dot.north)
            val corner = Offset(
                (p.x + 8.dp.toPx()).coerceAtMost(size.width - text.size.width.toFloat()),
                p.y - text.size.height / 2f,
            )
            val box = Rect(corner, text.size.toSize())
            if (taken.any { it.overlaps(box) }) continue
            taken.add(box)
            labelled++
            drawRect(water.copy(alpha = 0.8f), corner, text.size.toSize())
            drawText(text, topLeft = corner)
        }
        if (stationAt != null && stationText != null && stationCorner != null) {
            val r = 7.dp.toPx()
            val diamond = Path().apply {
                moveTo(stationAt.x, stationAt.y - r)
                lineTo(stationAt.x + r, stationAt.y)
                lineTo(stationAt.x, stationAt.y + r)
                lineTo(stationAt.x - r, stationAt.y)
                close()
            }
            drawPath(diamond, stationColor)
            drawPath(diamond, ground, style = Stroke(width = 1.5.dp.toPx()))
            drawRect(water.copy(alpha = 0.8f), stationCorner, stationText.size.toSize())
            drawText(stationText, topLeft = stationCorner)
        }
        drawCircle(meColor, 5.dp.toPx(), center)
        drawCircle(ground, 5.dp.toPx(), center, style = Stroke(width = 1.5.dp.toPx()))
        drawText(meText, topLeft = meCorner)
    }
}

private const val LABELLED = 4
