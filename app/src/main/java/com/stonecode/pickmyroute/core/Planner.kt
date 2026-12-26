package com.stonecode.pickmyroute.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToInt

class RouteFailed(message: String, val noRoadThere: Boolean = false) : Exception(message)

/** Anything that answers a Valhalla `route` request. */
fun interface Router {
    suspend fun route(request: JsonObject): JsonObject
}

/**
 * Builds a route that really drives the picked roads.
 *
 * A single point on a road only makes the route touch it. So each road gets several points it must pass
 * *through*, facing the right way, and afterwards we measure how much of the road the route covers. Where
 * it strays, we add a point in the gap and ask again.
 */
class Planner(private val router: Router) {

    private class Must(val point: LatLon, val heading: Double?, val roadClass: String?)

    suspend fun plan(from: LatLon?, roads: List<Stretch>, finish: LatLon?, heading: Double? = null): Route {
        // Keep the first and last points clear of the junctions at the ends.
        // Where the drive starts or ends on the road itself, go right to the end of it.
        fun pinsFor(i: Int, inset: Double) = roads[i].meters.let { length ->
            val clear = minOf(inset, length * 0.1)
            sortedSetOf(
                if (i == 0 && from == null) 0.0 else clear,
                length / 2,
                if (i == roads.lastIndex && finish == null) length else length - clear,
            )
        }
        val pins = roads.indices.map { pinsFor(it, 200.0) }.toMutableList()
        var best: Route? = null
        repeat(4) { attempt ->
            val stops = buildList {
                from?.let { add(Must(it, heading, null)) }
                roads.forEachIndexed { i, road ->
                    val line = Line(road.points)
                    pins[i].forEach { add(Must(line.pointAt(it), line.bearingAt(it), road.roadClass)) }
                }
                finish?.let { add(Must(it, null, null)) }
            }
            if (stops.size < 2) throw RouteFailed("Pick a road or a finish first")
            val (line, turns) = joinTrips(ask(stops))
            val measured = measure(line, roads)
            val route = Route(line, turns, measured.map { it.first.named(turns) })
            val better = best?.let { b -> route.roads.sumOf { it.followed } > b.roads.sumOf { it.followed } } ?: true
            if (better) best = route
            if (route.missed.isEmpty()) return route
            var added = false
            measured.forEachIndexed { i, (span, gaps) ->
                if (gaps.isEmpty() && span.followed < Route.GOOD_ENOUGH) {
                    // It drives the road but doubles back somewhere, so a point sits badly. Move them.
                    pins[i] = pinsFor(i, 500.0 * (attempt + 1))
                    added = true
                }
                gaps.forEach { if (pins[i].add(it)) added = true }
            }
            if (!added) return best
        }
        return best!!
    }

    /** Fills in a road the map had no name for with the name the route drives most of it under. */
    private fun RoadSpan.named(turns: List<Turn>): RoadSpan {
        if (road.name.isNotEmpty()) return this
        val miles = HashMap<String, Double>()
        turns.forEachIndexed { i, t ->
            val end = turns.getOrNull(i + 1)?.at ?: to
            val shared = minOf(end, to) - maxOf(t.at, from)
            if (t.road != null && shared > 0) miles.merge(t.road, shared, Double::plus)
        }
        val name = miles.maxByOrNull { it.value }?.key ?: "Unnamed road"
        return copy(road = road.copy(name = name))
    }

    /** The public server takes ten points at a time, so long drives go in pieces that share a point. */
    private suspend fun ask(stops: List<Must>): List<JsonObject> {
        val answers = ArrayList<JsonObject>()
        var i = 0
        while (i < stops.lastIndex) {
            val part = stops.subList(i, minOf(i + MOST_POINTS, stops.size))
            answers += try {
                router.route(request(part, strict = true))
            } catch (e: RouteFailed) {
                if (!e.noRoadThere) throw e
                router.route(request(part, strict = false))
            }
            i += part.size - 1
        }
        return answers
    }

    private fun request(stops: List<Must>, strict: Boolean) = buildJsonObject {
        putJsonArray("locations") {
            stops.forEachIndexed { i, s ->
                addJsonObject {
                    put("lat", s.point.lat)
                    put("lon", s.point.lon)
                    put("type", if (i == 0 || i == stops.lastIndex) "break" else "through")
                    // At the last point Valhalla would read this as the way to leave, and loop back for it.
                    if (i < stops.lastIndex) s.heading?.let { put("heading", it.roundToInt() % 360) }
                    if (strict && s.roadClass != null) roadOnly(s.roadClass)
                }
            }
        }
        put("costing", "auto")
        put("units", "miles")
    }

    /** Keeps a point from landing on a driveway or ramp beside the picked road. */
    private fun JsonObjectBuilder.roadOnly(roadClass: String) {
        put("radius", 25)
        putJsonObject("search_filter") {
            put("exclude_ramp", true)
            put(
                "min_road_class",
                when (roadClass) {
                    "motorway" -> "primary"
                    "trunk" -> "secondary"
                    "primary" -> "tertiary"
                    "secondary" -> "unclassified"
                    "tertiary", "minor" -> "residential"
                    else -> "service_other"
                },
            )
        }
    }

    companion object {
        const val MOST_POINTS = 10
        private const val ON_ROAD = 60.0

        /** For each road: where it sits on the route, and the middle of every part the route misses. */
        internal fun measure(route: Line, roads: List<Stretch>): List<Pair<RoadSpan, List<Double>>> {
            var cursor = 0.0
            return roads.map { road ->
                val line = Line(road.points)
                var from = firstPass(route, line.points.first(), cursor) ?: route.nearest(line.points.first(), cursor).at
                val half = minOf(from + line.length / 2, route.length)
                val to = firstPass(route, line.points.last(), half) ?: route.nearest(line.points.last(), half).at
                // The route may come by the start once, turn round, and only then set off along the road.
                while (true) {
                    from = firstPass(route, line.points.first(), from + 3 * ON_ROAD)
                        ?.takeIf { to - it > line.length * 0.9 } ?: break
                }
                cursor = to
                val step = (line.length / 400).coerceIn(25.0, 150.0)
                val samples = generateSequence(step / 2) { it + step }.takeWhile { it < line.length }.toList()
                    .ifEmpty { listOf(line.length / 2) }
                val hit = samples.map {
                    route.nearest(line.pointAt(it), maxOf(0.0, from - ON_ROAD), minOf(route.length, to + ON_ROAD)).off < ON_ROAD
                }
                var followed = hit.count { it }.toDouble() / hit.size
                // Covering the road by driving up and down it does not count.
                if (to - from > line.length * 1.25 + 400) followed = minOf(followed, line.length / (to - from))
                val gaps = ArrayList<Double>()
                var start = -1
                for (i in 0..hit.size) {
                    val miss = i < hit.size && !hit[i]
                    if (miss && start < 0) start = i
                    if (!miss && start >= 0) {
                        if ((i - start) * step > 200) gaps.add((samples[start] + samples[i - 1]) / 2)
                        start = -1
                    }
                }
                RoadSpan(road, from, to, followed) to gaps
            }
        }

        /** The first time after [from] that the route comes by [p]; it may pass the same spot again later. */
        private fun firstPass(route: Line, p: LatLon, from: Double): Double? {
            var at = from
            while (at < route.length) {
                val end = minOf(at + 500, route.length)
                val spot = route.nearest(p, at, end)
                if (spot.off < ON_ROAD) {
                    return route.nearest(p, at, minOf(spot.at + 2 * ON_ROAD, route.length)).at
                }
                at = end
            }
            return null
        }
    }
}
