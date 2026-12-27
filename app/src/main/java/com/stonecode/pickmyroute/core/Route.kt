package com.stonecode.pickmyroute.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** [type] is Valhalla's maneuver number. */
@Serializable
data class Turn(
    val type: Int,
    val at: Double,
    val seconds: Double,
    val text: String,
    val road: String?,
    val soon: String,
    val now: String,
    val after: String?,
)

/** Where a picked road lies on the finished route. [followed] is the share of it the route really drives. */
@Serializable
data class RoadSpan(val road: Stretch, val from: Double, val to: Double, val followed: Double)

class Route(val line: Line, val turns: List<Turn>, val roads: List<RoadSpan>) {
    val meters get() = line.length
    val seconds = turns.sumOf { it.seconds }
    val missed get() = roads.filter { it.followed < GOOD_ENOUGH }

    fun secondsLeft(at: Double): Double {
        var left = 0.0
        turns.forEachIndexed { i, t ->
            val end = turns.getOrNull(i + 1)?.at ?: line.length
            left += when {
                t.at >= at -> t.seconds
                end > at && end > t.at -> t.seconds * (end - at) / (end - t.at)
                else -> 0.0
            }
        }
        return left
    }

    companion object {
        const val GOOD_ENOUGH = 0.97
    }
}

private const val START_MAX = 3
private val DESTINATION = 4..6

/** Glues Valhalla answers, each starting where the last one ended, into one line and one list of turns. */
fun joinTrips(answers: List<JsonObject>): Pair<Line, List<Turn>> {
    val points = ArrayList<LatLon>()
    val turns = ArrayList<Pair<Int, Turn>>()
    val legs = answers.flatMap { it.getValue("trip").jsonObject.getValue("legs").jsonArray }
    legs.forEachIndexed { l, leg ->
        val shape = decodePolyline6(leg.jsonObject.getValue("shape").jsonPrimitive.content)
        val offset = if (points.isEmpty()) 0 else points.size - 1
        points.addAll(if (points.isEmpty()) shape else shape.drop(1))
        for (m in leg.jsonObject.getValue("maneuvers").jsonArray) {
            val o = m.jsonObject
            fun text(key: String) = o[key]?.jsonPrimitive?.contentOrNull
            val type = o.getValue("type").jsonPrimitive.int
            val seconds = o.getValue("time").jsonPrimitive.double
            val seam = (type <= START_MAX && l > 0) || (type in DESTINATION && l < legs.lastIndex)
            if (seam) {
                // The driver never stops here, so give the time to the turn before.
                turns.lastOrNull()?.let { (i, t) -> turns[turns.lastIndex] = i to t.copy(seconds = t.seconds + seconds) }
                continue
            }
            val said = text("instruction").orEmpty()
            turns += offset + o.getValue("begin_shape_index").jsonPrimitive.int to Turn(
                type = type,
                at = 0.0,
                seconds = seconds,
                text = said,
                road = names(o["begin_street_names"]) ?: names(o["street_names"]),
                soon = text("verbal_transition_alert_instruction") ?: said,
                now = text("verbal_pre_transition_instruction") ?: said,
                after = text("verbal_post_transition_instruction"),
            )
        }
    }
    val line = Line(points)
    return line to turns.map { (i, t) -> t.copy(at = line.along[i.coerceAtMost(points.lastIndex)]) }
}

private fun names(value: Any?): String? =
    (value as? JsonArray)?.take(2)?.joinToString(" / ") { it.jsonPrimitive.content }?.ifEmpty { null }
