package com.stonecode.pickmyroute.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

const val METERS_PER_MILE = 1609.344
private const val METERS_PER_DEGREE = 111_195.0

@Serializable
data class LatLon(val lat: Double, val lon: Double)

data class Box(val south: Double, val west: Double, val north: Double, val east: Double) {
    operator fun contains(p: LatLon) = p.lat in south..north && p.lon in west..east
}

/** Flat metres around one spot. Good to well under 1% across the size of a day's drive. */
class Flat(private val origin: LatLon) {
    private val kx = METERS_PER_DEGREE * cos(origin.lat * PI / 180)
    fun x(p: LatLon) = (p.lon - origin.lon) * kx
    fun y(p: LatLon) = (p.lat - origin.lat) * METERS_PER_DEGREE
    fun back(x: Double, y: Double) = LatLon(origin.lat + y / METERS_PER_DEGREE, origin.lon + x / kx)
}

fun meters(a: LatLon, b: LatLon): Double {
    val dx = (a.lon - b.lon) * METERS_PER_DEGREE * cos((a.lat + b.lat) / 2 * PI / 180)
    return hypot(dx, (a.lat - b.lat) * METERS_PER_DEGREE)
}

/** Compass direction from [a] to [b], 0 to 360. */
fun bearing(a: LatLon, b: LatLon): Double {
    val dx = (b.lon - a.lon) * cos((a.lat + b.lat) / 2 * PI / 180)
    return (atan2(dx, b.lat - a.lat) * 180 / PI + 360) % 360
}

fun bearingGap(a: Double, b: Double): Double = abs((a - b + 540) % 360 - 180)

/** Where along segment a→b (0..1) the point is closest. */
fun closestOnSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
    val dx = bx - ax
    val dy = by - ay
    val l2 = dx * dx + dy * dy
    return if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
}

/** A polyline you can measure along. */
class Line(val points: List<LatLon>) {
    init {
        require(points.isNotEmpty())
    }

    val along = DoubleArray(points.size).also { d ->
        for (i in 1 until points.size) d[i] = d[i - 1] + meters(points[i - 1], points[i])
    }
    val length get() = along.last()

    data class Spot(val at: Double, val off: Double, val point: LatLon)

    private fun indexAt(at: Double): Int {
        val i = along.binarySearch(at)
        return (if (i >= 0) i else -i - 2).coerceIn(0, maxOf(0, points.size - 2))
    }

    fun pointAt(at: Double): LatLon {
        if (points.size == 1 || at <= 0) return points.first()
        if (at >= length) return points.last()
        val i = indexAt(at)
        val step = along[i + 1] - along[i]
        val t = if (step == 0.0) 0.0 else (at - along[i]) / step
        val a = points[i]
        val b = points[i + 1]
        return LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
    }

    fun bearingAt(at: Double, reach: Double = 30.0) = bearing(pointAt(at - reach), pointAt(at + reach))

    /** Closest spot to [p] between two distances along the line. */
    fun nearest(p: LatLon, from: Double = 0.0, to: Double = length): Spot {
        val flat = Flat(p)
        var best = Spot(from, meters(p, pointAt(from)), pointAt(from))
        if (points.size == 1) return best
        for (i in indexAt(from)..indexAt(to)) {
            val ax = flat.x(points[i])
            val ay = flat.y(points[i])
            val bx = flat.x(points[i + 1])
            val by = flat.y(points[i + 1])
            val length = along[i + 1] - along[i]
            val free = closestOnSegment(0.0, 0.0, ax, ay, bx, by)
            val at = (along[i] + free * length).coerceIn(from, to)
            val t = if (length == 0.0) 0.0 else ((at - along[i]) / length).coerceIn(0.0, 1.0)
            val x = ax + (bx - ax) * t
            val y = ay + (by - ay) * t
            val off = hypot(x, y)
            if (off < best.off) best = Spot(at, off, flat.back(x, y))
        }
        return best
    }

    fun slice(from: Double, to: Double): List<LatLon> {
        val a = from.coerceIn(0.0, length)
        val b = to.coerceIn(a, length)
        return buildList {
            add(pointAt(a))
            for (i in points.indices) if (along[i] > a && along[i] < b) add(points[i])
            add(pointAt(b))
        }
    }
}

/** Drops points that sit within [tolerance] metres of the line through their neighbours. */
fun simplify(points: List<LatLon>, tolerance: Double): List<LatLon> {
    if (points.size < 3) return points
    val flat = Flat(points.first())
    val xs = DoubleArray(points.size) { flat.x(points[it]) }
    val ys = DoubleArray(points.size) { flat.y(points[it]) }
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.lastIndex] = true
    val stack = ArrayDeque(listOf(0 to points.lastIndex))
    while (stack.isNotEmpty()) {
        val (a, b) = stack.removeLast()
        var far = -1
        var farthest = tolerance
        for (i in a + 1 until b) {
            val t = closestOnSegment(xs[i], ys[i], xs[a], ys[a], xs[b], ys[b])
            val dx = xs[a] + (xs[b] - xs[a]) * t - xs[i]
            val dy = ys[a] + (ys[b] - ys[a]) * t - ys[i]
            val d = sqrt(dx * dx + dy * dy)
            if (d > farthest) {
                farthest = d
                far = i
            }
        }
        if (far > 0) {
            keep[far] = true
            stack.addLast(a to far)
            stack.addLast(far to b)
        }
    }
    return points.filterIndexed { i, _ -> keep[i] }
}

/** Valhalla's six-digit encoded polyline. */
fun decodePolyline6(text: String): List<LatLon> {
    val out = ArrayList<LatLon>()
    var i = 0
    var lat = 0
    var lon = 0
    fun next(): Int {
        var shift = 0
        var value = 0
        do {
            val b = text[i++].code - 63
            value = value or ((b and 31) shl shift)
            shift += 5
        } while (b >= 32)
        return if (value and 1 == 1) (value shr 1).inv() else value shr 1
    }
    while (i < text.length) {
        lat += next()
        lon += next()
        out.add(LatLon(lat / 1e6, lon / 1e6))
    }
    return out
}
