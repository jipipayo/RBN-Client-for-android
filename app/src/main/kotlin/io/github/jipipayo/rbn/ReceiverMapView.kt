package io.github.jipipayo.rbn

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import rbn.core.ReceiverMap

// Okabe-Ito colors, chosen so that the three stay apart for the usual kinds of color blindness.
private val ME_COLOR = Color(0xFFD55E00)
private val STATION_COLOR = Color(0xFF009E73)
private val RECEIVER_COLOR_LIGHT = Color(0xFF0072B2)
// A soft blue sea; the land stays the surface color, so the coast reads in both themes.
private val WATER_COLOR_LIGHT = Color(0xFFD6E9F8)
private val WATER_COLOR_DARK = Color(0xFF1F3446)
private val RECEIVER_COLOR_DARK = Color(0xFF56B4E9)

/**
 * The user, the receivers that heard a station and the station, on a map centred on all of them.
 * North is up. Distances are only true from the centre, which is why there is a scale bar and no rings.
 * The coast is drawn from vectors, so it needs no connection.
 */
@Composable
fun ReceiverMapView(map: ReceiverMap, modifier: Modifier = Modifier) {
    val water = if (isSystemInDarkTheme()) WATER_COLOR_DARK else WATER_COLOR_LIGHT
    val land = MaterialTheme.colorScheme.surface
    val coast = MaterialTheme.colorScheme.outline
    val receiverColor = if (isSystemInDarkTheme()) RECEIVER_COLOR_DARK else RECEIVER_COLOR_LIGHT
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
        clipPath(Path().apply { addOval(Rect(center, radius)) }) {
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
        drawCircle(coast, radius, center, style = Stroke(width = 1.dp.toPx()))

        // Labels never cover each other: the scale, the user and the station come first, then the
        // strongest receivers that still fit, so a dot can be matched to the list below.
        val taken = ArrayList<Rect>()
        val north = measurer.measure("N", label)
        val northCorner = Offset(center.x - north.size.width / 2, center.y - radius + 2.dp.toPx())
        drawRect(water.copy(alpha = 0.85f), northCorner, north.size.toSize())
        drawText(north, topLeft = northCorner)
        taken.add(Rect(northCorner, north.size.toSize()))

        val barLength = (map.scaleKm * scale)
        val barY = center.y + radius - 24.dp.toPx()
        val barStart = center.x - barLength / 2
        val ink = textColor
        drawLine(ink, Offset(barStart, barY), Offset(barStart + barLength, barY), strokeWidth = 2.dp.toPx())
        drawLine(ink, Offset(barStart, barY - 4.dp.toPx()), Offset(barStart, barY + 4.dp.toPx()), strokeWidth = 2.dp.toPx())
        drawLine(ink, Offset(barStart + barLength, barY - 4.dp.toPx()), Offset(barStart + barLength, barY + 4.dp.toPx()), strokeWidth = 2.dp.toPx())
        val scaleText = measurer.measure("${map.scaleKm} km", label)
        val scaleCorner = Offset(center.x - scaleText.size.width / 2, barY - 6.dp.toPx() - scaleText.size.height)
        drawRect(water.copy(alpha = 0.85f), scaleCorner, scaleText.size.toSize())
        drawText(scaleText, topLeft = scaleCorner)
        taken.add(Rect(Offset(barStart, scaleCorner.y), Size(barLength.coerceAtLeast(scaleText.size.width.toFloat()), scaleText.size.height + 14.dp.toPx())))

        val mePoint = at(map.me.east, map.me.north)
        val meText = measurer.measure(me, label.copy(fontWeight = FontWeight.Bold))
        val meCorner = Offset(
            (mePoint.x + 9.dp.toPx()).coerceIn(0f, size.width - meText.size.width),
            (mePoint.y + 3.dp.toPx()).coerceIn(0f, size.height - meText.size.height),
        )
        taken.add(Rect(meCorner, meText.size.toSize()))

        val stationPoint = map.station?.let { at(it.east, it.north) }
        val stationText = map.station?.let { measurer.measure(it.callsign, label.copy(fontWeight = FontWeight.Bold)) }
        val stationCorner = if (stationPoint != null && stationText != null) {
            Offset(
                (stationPoint.x - stationText.size.width / 2f).coerceIn(0f, size.width - stationText.size.width),
                (stationPoint.y - 8.dp.toPx() - stationText.size.height).coerceAtLeast(0f),
            )
        } else {
            null
        }
        if (stationCorner != null && stationText != null) taken.add(Rect(stationCorner, stationText.size.toSize()))

        // The way of the signal, from the station (or the user) to each receiver, as the arcs they are on the globe.
        val dots = map.dots.sortedBy { it.snrDb }
        for (route in map.routes) {
            val path = Path()
            for (i in 0 until route.size / 2) {
                val p = at(route[2 * i], route[2 * i + 1])
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(path, receiverColor.copy(alpha = 0.4f), style = Stroke(width = 1.dp.toPx()))
        }
        // Weaker receivers first, so the strong ones stay on top.
        for (dot in dots) {
            val r = (2.5f + dot.snrDb / 10f).coerceIn(3f, 8f).dp.toPx()
            val p = at(dot.east, dot.north)
            drawCircle(receiverColor, r, p)
            drawCircle(ground, r, p, style = Stroke(width = 1.dp.toPx()))
        }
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
        if (stationPoint != null && stationText != null && stationCorner != null) {
            val r = 8.dp.toPx()
            val diamond = Path().apply {
                moveTo(stationPoint.x, stationPoint.y - r)
                lineTo(stationPoint.x + r, stationPoint.y)
                lineTo(stationPoint.x, stationPoint.y + r)
                lineTo(stationPoint.x - r, stationPoint.y)
                close()
            }
            drawPath(diamond, STATION_COLOR)
            drawPath(diamond, ground, style = Stroke(width = 1.5.dp.toPx()))
            drawRect(water.copy(alpha = 0.8f), stationCorner, stationText.size.toSize())
            drawText(stationText, topLeft = stationCorner)
        }
        drawCircle(ME_COLOR, 6.dp.toPx(), mePoint)
        drawCircle(ground, 6.dp.toPx(), mePoint, style = Stroke(width = 2.dp.toPx()))
        drawRect(water.copy(alpha = 0.8f), meCorner, meText.size.toSize())
        drawText(meText, topLeft = meCorner)
    }
}

private const val LABELLED = 4
