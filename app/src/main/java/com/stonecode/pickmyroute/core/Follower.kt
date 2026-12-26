package com.stonecode.pickmyroute.core

import kotlin.math.roundToInt

data class Fix(val at: LatLon, val accuracy: Double, val speed: Double, val bearing: Double?, val millis: Long)

/** Off the line. [road] is the picked road we left, or null on a connecting road the app chose. */
data class Astray(val road: Stretch?, val meters: Double, val back: LatLon)

data class Progress(
    val at: Double = 0.0,
    val turn: Turn? = null,
    val toTurn: Double = 0.0,
    val current: RoadSpan? = null,
    val next: RoadSpan? = null,
    val metersLeft: Double = 0.0,
    val secondsLeft: Double = 0.0,
    val astray: Astray? = null,
    val arrived: Boolean = false,
)

/** Follows a route from GPS fixes and says when to turn. Knows nothing about Android. */
class Follower(val route: Route) {
    private val line = route.line
    private var at = 0.0
    private var last: Fix? = null
    private var strikes = 0
    private var astray = false
    private val said = HashSet<Pair<Int, Int>>()
    var progress = describe(null)
        private set

    /** Takes a GPS fix. Returns what to say out loud, if anything. */
    fun update(fix: Fix): String? {
        val limit = 35 + fix.accuracy.coerceIn(0.0, 30.0)
        val moved = last?.let { meters(it.at, fix.at) }
        last = fix
        // Look just ahead first, so a hairpin can't jump us to its other leg.
        val near = moved?.let { line.nearest(fix.at, maxOf(0.0, at - 60), minOf(line.length, at + it * 1.5 + 120)) }
        val spot = listOfNotNull(near)
            .plus(line.nearest(fix.at, maxOf(0.0, at - 300), minOf(line.length, at + 1500)))
            .firstOrNull { it.off <= limit }
            ?: furtherOn(fix.at, limit)
        if (spot != null) {
            at = spot.at
            strikes = 0
            astray = false
        } else if (++strikes >= 3) {
            astray = true
        }
        progress = describe(fix)
        return if (astray) null else speak(fix)
    }

    /**
     * After a gap in GPS: the first place the route comes by here. Never beyond the end of the next picked
     * road, because on a loop the way home often runs back past it.
     */
    private fun furtherOn(p: LatLon, limit: Double): Line.Spot? {
        val end = route.roads.firstOrNull { at < it.to - 30 }?.to ?: line.length
        return generateSequence(at) { it + 500 }.takeWhile { it < end }
            .map { line.nearest(p, it, minOf(end, it + 500)) }.firstOrNull { it.off <= limit }
    }

    private fun describe(fix: Fix?): Progress {
        val i = nextTurn()
        val turn = route.turns.getOrNull(i)
        val current = route.roads.firstOrNull { at >= it.from - 30 && at < it.to - 30 }
        val lost = if (astray && fix != null) {
            val back = line.nearest(fix.at, maxOf(0.0, at - 100), minOf(line.length, at + METERS_PER_MILE))
            Astray(current?.road, back.off, back.point)
        } else {
            null
        }
        return Progress(
            at = at,
            turn = turn,
            toTurn = turn?.let { it.at - at } ?: 0.0,
            current = current,
            next = route.roads.firstOrNull { it.from - 30 > at },
            metersLeft = line.length - at,
            secondsLeft = route.secondsLeft(at),
            astray = lost,
            arrived = !astray && line.length - at < 40,
        )
    }

    private fun nextTurn() = route.turns.indexOfFirst { it.at > at + 8 }

    private fun speak(fix: Fix): String? {
        val i = nextTurn()
        val turn = route.turns.getOrNull(i)
        val passed = route.turns.getOrNull(if (i < 0) route.turns.lastIndex else i - 1)
        val left = turn?.let { it.at - at } ?: return null
        fun once(kind: Int) = said.add(i to kind)
        if (left < (fix.speed * 9).coerceIn(60.0, 350.0)) {
            once(SOON)
            return if (once(NOW)) turn.now else null
        }
        if (left < (fix.speed * 40).coerceIn(300.0, 1600.0)) {
            return if (once(SOON)) "In ${spokenDistance(left)}, ${turn.soon.replaceFirstChar(Char::lowercase)}" else null
        }
        // Just turned onto a long piece: say how long.
        if (passed?.after != null && left > 1200 && at - passed.at in 30.0..400.0 && once(AFTER)) return passed.after
        return null
    }

    private companion object {
        const val SOON = 1
        const val NOW = 2
        const val AFTER = 3
    }
}

fun spokenDistance(meters: Double): String {
    val miles = meters / METERS_PER_MILE
    return when {
        miles >= 0.95 -> miles.roundToInt().let { if (it == 1) "1 mile" else "$it miles" }
        miles >= 0.65 -> "three quarters of a mile"
        miles >= 0.4 -> "half a mile"
        miles >= 0.2 -> "a quarter mile"
        else -> "${maxOf(1, (meters * 3.28084 / 100).roundToInt()) * 100} feet"
    }
}

fun shownDistance(meters: Double): String {
    val miles = meters / METERS_PER_MILE
    return when {
        miles >= 9.95 -> "${miles.roundToInt()} mi"
        miles >= 0.095 -> "${(miles * 10).roundToInt() / 10.0} mi".replace(".0 mi", " mi")
        else -> "${(meters * 3.28084 / 50).roundToInt() * 50} ft"
    }
}

fun shownTime(seconds: Double): String {
    val minutes = (seconds / 60).roundToInt()
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}
