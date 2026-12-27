package com.stonecode.pickmyroute.core

import kotlinx.serialization.Serializable

/** A stretch of road the driver picked. Points run in the direction it will be driven. */
@Serializable
data class Stretch(
    val id: String,
    val name: String,
    val roadClass: String,
    val points: List<LatLon>,
) {
    val meters get() = Line(points).length
    fun flipped() = copy(points = points.reversed())
}

@Serializable
data class Place(val name: String, val at: LatLon)

/** What the driver asked for: these roads, in this order. A null [start] means "from where I am". */
@Serializable
data class Drive(
    val id: String,
    val name: String = "",
    val start: Place? = null,
    val roads: List<Stretch> = emptyList(),
    val finish: Place? = null,
    val loop: Boolean = false,
) {
    /** Whether a route made for [other] suits this drive too. Names don't change where it goes. */
    fun goesLike(other: Drive): Boolean {
        fun Drive.bare() = Triple(start?.at, roads.map { it.points }, finish?.at) to loop
        return bare() == other.bare()
    }

    val isEmpty get() = roads.isEmpty() && finish == null

    /** Slots a new road in where it adds the least distance. Never changes the order of the others. */
    fun adding(road: Stretch, here: LatLon?): Drive {
        val from = start?.at ?: here
        val end = if (loop) from else finish?.at
        val best = (0..roads.size).minBy { i ->
            val before = roads.getOrNull(i - 1)?.points?.last() ?: from
            val after = roads.getOrNull(i)?.points?.first() ?: end
            fun gap(a: LatLon?, b: LatLon?) = if (a == null || b == null) 0.0 else meters(a, b)
            minOf(
                gap(before, road.points.first()) + gap(road.points.last(), after),
                gap(before, road.points.last()) + gap(road.points.first(), after),
            ) - gap(before, after)
        }
        return copy(roads = roads.toMutableList().apply { add(best, road) }).facingForward(here)
    }

    /** Turns each road so the hops between them are shortest. Order stays as it is. */
    fun facingForward(here: LatLon?): Drive {
        if (roads.isEmpty()) return this
        val from = start?.at ?: here
        val end = if (loop) from else finish?.at
        // cost[k] = best total with the current road kept (0) or flipped (1)
        var cost = DoubleArray(2)
        val choice = ArrayList<IntArray>()
        fun enter(r: Stretch, k: Int) = if (k == 0) r.points.first() else r.points.last()
        fun exit(r: Stretch, k: Int) = if (k == 0) r.points.last() else r.points.first()
        roads.forEachIndexed { i, r ->
            val pick = IntArray(2)
            cost = DoubleArray(2) { k ->
                if (i == 0) {
                    from?.let { meters(it, enter(r, k)) } ?: 0.0
                } else {
                    val options = DoubleArray(2) { j -> cost[j] + meters(exit(roads[i - 1], j), enter(r, k)) }
                    pick[k] = if (options[1] < options[0]) 1 else 0
                    options[pick[k]]
                }
            }
            choice.add(pick)
        }
        if (end != null) for (k in 0..1) cost[k] += meters(exit(roads.last(), k), end)
        var k = if (cost[1] < cost[0]) 1 else 0
        val out = roads.toMutableList()
        for (i in roads.indices.reversed()) {
            if (k == 1) out[i] = roads[i].flipped()
            k = choice[i][k]
        }
        return copy(roads = out)
    }
}
