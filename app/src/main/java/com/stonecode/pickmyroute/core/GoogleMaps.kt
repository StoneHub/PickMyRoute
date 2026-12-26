package com.stonecode.pickmyroute.core

import java.util.Locale
import kotlin.math.roundToInt

/**
 * A Google Maps link for the drive. Google takes nine points at most and picks its own way between them,
 * so this is a hint, not the same promise the app makes.
 */
fun googleMapsLink(roads: List<Stretch>, finish: LatLon?): String {
    val total = roads.sumOf { it.meters }.coerceAtLeast(1.0)
    val slots = if (finish == null) MOST + 1 else MOST
    val spare = (slots - roads.size * 2).coerceAtLeast(0)
    val points = roads.flatMap { road ->
        val line = Line(road.points)
        val extra = (spare * line.length / total).toInt()
        val inset = minOf(200.0, line.length * 0.1)
        List(extra + 2) { line.pointAt(inset + (line.length - 2 * inset) * it / (extra + 1)) }
    }
    val kept = if (points.size <= slots) points else List(slots) { points[(it * (points.size - 1.0) / (slots - 1)).roundToInt()] }
    fun LatLon.text() = "%.5f,%.5f".format(Locale.ROOT, lat, lon)
    val end = finish ?: kept.last()
    val via = if (finish == null) kept.dropLast(1) else kept
    return "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=${end.text()}" +
        if (via.isEmpty()) "" else "&waypoints=" + via.joinToString("%7C") { it.text() }
}

private const val MOST = 9
