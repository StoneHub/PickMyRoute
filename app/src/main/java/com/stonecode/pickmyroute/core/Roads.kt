package com.stonecode.pickmyroute.core

import java.util.PriorityQueue
import kotlin.math.floor
import kotlin.math.hypot

/** One piece of road as the map draws it. A real road arrives as many of these. */
data class RoadLine(
    val points: List<LatLon>,
    val roadClass: String,
    val name: String? = null,
    val ref: String? = null,
    val network: String? = null,
    val bridge: Boolean = false,
) {
    val label: String?
        get() = name ?: ref?.let { shield ->
            when {
                network == "us-interstate" -> "I-$shield"
                network == "us-highway" -> "US $shield"
                network?.startsWith("us-") == true && shield.all(Char::isDigit) -> "Route $shield"
                else -> shield
            }
        }

    /** Highways change name from town to town but keep their number, and scenic roads do the opposite. */
    fun sameRoad(other: RoadLine) =
        (name != null && name == other.name) || (ref != null && ref == other.ref && network == other.network)
}

/** What a tap or a finger stroke turned into. A blank [name] means the map doesn't say; the router will. */
data class PickedRoad(val name: String, val roadClass: String, val points: List<LatLon>)

/**
 * Turns the road pieces on screen into whole roads.
 *
 * The map draws every road in [streets], but only names the bigger ones in [names] until you zoom in.
 * [detail] is how many metres the map's own rounding can move a point at the current zoom.
 */
class Roads(streets: List<RoadLine>, names: List<RoadLine>, private val detail: Double) {
    private val streets = streets.filter(::sharp)
    private val names = names.filter(::sharp)

    /** The street layer has short holes that the name layer covers, so walk on both. */
    private val all = this.streets + this.names

    /**
     * The map also hands over shapes from tiles meant for further out, which cut corners by a hundred metres.
     * They give themselves away by being bigger than one of today's tiles (4096 roundings wide).
     */
    private fun sharp(road: RoadLine): Boolean {
        val tile = detail * 4096 * 1.15
        val (south, north) = road.points.minOf { it.lat } to road.points.maxOf { it.lat }
        val (west, east) = road.points.minOf { it.lon } to road.points.maxOf { it.lon }
        return meters(LatLon(south, west), LatLon(north, west)) < tile && meters(LatLon(south, west), LatLon(south, east)) < tile
    }

    /** Driveways lose to a real road close by. */
    private fun List<RoadLine>.closest(p: LatLon, reach: Double) = map { it to Line(it.points).nearest(p) }
        .minByOrNull { (road, spot) -> spot.off + if (road.roadClass in SMALL) reach / 2 else 0.0 }

    /** The road under a tap, as far as it runs inside [view], or as far as the map has loaded. */
    fun pick(tap: LatLon, reach: Double, view: Box?): PickedRoad? {
        val street = streets.closest(tap, reach)
        val named = names.closest(tap, reach)
        val off = minOf(street?.second?.off ?: Double.MAX_VALUE, named?.second?.off ?: Double.MAX_VALUE)
        if (off > reach) return null
        return if (named != null && named.second.off <= off + maxOf(10.0, detail * 2)) {
            byName(named.first, named.second.point, view)
        } else {
            byShape(street!!.first, street.second.point, view)
        }
    }

    private fun byName(hit: RoadLine, tap: LatLon, view: Box?): PickedRoad? {
        val same = names.filter { it.sameRoad(hit) }
        val graph = Graph(same, tap, detail, spacing = maxOf(100.0, detail * 4))
        val home = graph.nearestNode(tap)
        fun leaves(n: Int) = view != null && graph.point(n) !in view
        val out = graph.explore(home, stopAt = ::leaves)
        val pathOut = graph.path(out, graph.farEnd(out, ::leaves) ?: return null)

        // The other way: anything that isn't the same tarmac we just walked.
        val apart = maxOf(80.0, detail * 3)
        val gone = Line(pathOut.map(graph::point))
        val back = graph.explore(home, stopAt = ::leaves, blocked = { n ->
            val p = graph.point(n)
            n == pathOut.getOrNull(1) || (n != home && meters(p, tap) > apart && gone.nearest(p).off < apart)
        })
        val other = graph.farEnd(back, ::leaves)?.takeIf { it != home }?.let { graph.path(back, it) }.orEmpty()
        val road = picked(hit.label.orEmpty(), hit.roadClass, other.drop(1).reversed() + pathOut, graph)
        return road?.copy(name = nameFor(road.points, same, most = 1).ifEmpty { road.name })
    }

    /** No name to go by, so keep going straight on along the same class of road. */
    private fun byShape(hit: RoadLine, tap: LatLon, view: Box?): PickedRoad? {
        val same = all.filter { it.roadClass == hit.roadClass }
        val graph = Graph(same, tap, detail, spacing = maxOf(100.0, detail * 4))
        val home = graph.nearestNode(tap)
        fun leaves(n: Int) = view != null && graph.point(n) !in view
        val seen = hashSetOf(home)
        val ahead = graph.straightOn(home, seen, ::leaves)
        val behind = graph.straightOn(home, seen, ::leaves)
        return picked("", hit.roadClass, behind.drop(1).reversed() + ahead, graph)
    }

    private fun picked(name: String, roadClass: String, nodes: List<Int>, graph: Graph): PickedRoad? =
        simplify(nodes.map(graph::point), 2.0).takeIf { it.size > 1 }?.let { PickedRoad(name, roadClass, it) }

    /** Snaps a finger stroke to the roads under it. [tolerance] is how far off the finger can be, in metres. */
    fun trace(stroke: List<LatLon>, tolerance: Double): PickedRoad? {
        if (stroke.size < 2) return null
        val drawn = Line(simplify(stroke, tolerance / 4))
        if (drawn.length < tolerance * 2) return null
        val near = all.filter { line ->
            val l = Line(line.points)
            generateSequence(0.0) { it + tolerance }.takeWhile { it < l.length }
                .plus(l.length).any { drawn.nearest(l.pointAt(it)).off < tolerance * 2 }
        }
        if (near.isEmpty()) return null
        val graph = Graph(near, stroke.first(), detail, spacing = tolerance / 2) { mid, road ->
            val off = drawn.nearest(mid).off / tolerance
            val rough = when (road.roadClass) { "track" -> 1.6; "service" -> 2.0; else -> 1.0 }
            rough * (1 + 8 * off * off)
        }

        // Walk the stroke in short hops, stopping at every sharp turn, so that loops and out-and-backs survive.
        val hop = tolerance * 5
        val turns = drawn.points.indices.toList().drop(1).dropLast(1).filter { i ->
            val (a, b, c) = drawn.points.subList(i - 1, i + 2)
            bearingGap(bearing(a, b), bearing(b, c)) > 100
        }.map { drawn.along[it] }
        val stops = (generateSequence(0.0) { it + hop }.takeWhile { it < drawn.length - hop / 2 } + turns + drawn.length)
            .toSortedSet().toList()
        fun near(at: Double) = graph.nodesNear(drawn.pointAt(at), tolerance * 1.5, 8)
            .map { (n, d) -> n to STRAY * d * d / tolerance }
        var paths = near(0.0).associate { (n, stray) -> n to (stray to listOf(n)) }
        for ((last, stop) in stops.zipWithNext()) {
            val target = near(stop)
            val next = HashMap<Int, Pair<Double, List<Int>>>()
            for ((from, sofar) in paths) {
                val seen = graph.explore(from, limit = (stop - last + tolerance * 2) * 12)
                for ((n, stray) in target) {
                    val cost = seen.cost[n] + sofar.first + stray
                    if (cost < (next[n]?.first ?: Double.MAX_VALUE)) {
                        next[n] = cost to sofar.second + graph.path(seen, n).drop(1)
                    }
                }
            }
            // No road under this bit of the stroke: carry on from what we have.
            if (next.isNotEmpty()) paths = next
        }
        val walked = paths.values.minByOrNull { it.first }?.second ?: return null
        val corners = turns.map(drawn::pointAt)
        val nodes = withoutSpurs(walked) { apex -> corners.any { meters(it, graph.point(apex)) < tolerance * 3 } }
        val points = simplify(nodes.map(graph::point), 2.0)
        if (points.size < 2) return null
        return PickedRoad(nameFor(points, names, most = 2), roughestClass(points, near), points)
    }

    /** A finger passing close to a side road can pull the line down it and back. Keep that only where [meant]. */
    private fun withoutSpurs(nodes: List<Int>, meant: (Int) -> Boolean): List<Int> {
        val out = ArrayList<Int>()
        for (n in nodes) {
            if (out.size > 1 && out[out.size - 2] == n && !meant(out.last())) out.removeAt(out.lastIndex) else out.add(n)
        }
        return out
    }

    /** Drags one end of a road to [finger], following the same road where it can. */
    fun moveEnd(road: PickedRoad, first: Boolean, finger: LatLon): PickedRoad {
        val self = RoadLine(road.points, road.roadClass, SELF)
        val match = names.filter { it.label == road.name }
        val same = (match + names.filter { l -> match.any { it.sameRoad(l) } }).distinct().ifEmpty { all }
        val graph = Graph(same + self, finger, detail, spacing = maxOf(50.0, detail * 2)) { _, line ->
            if (line.name == SELF || same !== all) 1.0 else 3.0
        }
        val fixed = graph.nearestNode(if (first) road.points.last() else road.points.first())
        val seen = graph.explore(fixed)
        val end = graph.nearestNode(finger) { seen.cost[it] < Double.MAX_VALUE && it != fixed }
        val path = simplify(graph.path(seen, end).map(graph::point), 2.0)
        if (path.size < 2) return road
        return road.copy(points = if (first) path.reversed() else path)
    }

    /** "US 129" or "US 129, NC 143": the one or two names that cover most of the line. */
    private fun nameFor(points: List<LatLon>, names: List<RoadLine>, most: Int): String {
        val line = Line(points)
        val named = names.map { it.label!! to Line(it.points) }
        val step = maxOf(100.0, line.length / 60)
        val counts = generateSequence(step / 2) { it + step }.takeWhile { it < line.length }.mapNotNull { at ->
            val p = line.pointAt(at)
            named.map { (n, l) -> n to l.nearest(p).off }.minByOrNull { it.second }
                ?.takeIf { it.second < maxOf(30.0, detail * 2) }?.first
        }.groupingBy { it }.eachCount()
        val total = counts.values.sum()
        return counts.entries.sortedByDescending { it.value }.filter { it.value * 4 >= total }
            .take(most).joinToString(", ") { it.key }
    }

    private fun roughestClass(points: List<LatLon>, near: List<RoadLine>): String {
        val line = Line(points)
        val used = near.filter { l ->
            val mid = Line(l.points)
            line.nearest(mid.pointAt(mid.length / 2)).off < maxOf(15.0, detail)
        }
        return used.maxByOrNull { ROAD_CLASSES.indexOf(it.roadClass).let { i -> if (i < 0) 99 else i } }?.roadClass
            ?: "minor"
    }

    private companion object {
        /** How strongly a drawn line is held to the finger, against finding a shorter way. */
        const val STRAY = 12.0
        val SMALL = setOf("service", "track")
        const val SELF = "\u0000self"
    }
}

/** Biggest first, in the map's words. */
val ROAD_CLASSES = listOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service", "track")

/** Joins road pieces where they touch, so we can walk along them. */
internal class Graph(
    lines: List<RoadLine>,
    origin: LatLon,
    detail: Double,
    spacing: Double,
    private val weight: (LatLon, RoadLine) -> Double = { _, _ -> 1.0 },
) {
    /** [opens] and [closes] mark the two ends of a whole line. */
    private class Piece(
        val line: Int, val ax: Double, val ay: Double, val bx: Double, val by: Double,
        val opens: Boolean, val closes: Boolean,
    ) {
        val cuts = ArrayList<Double>()
    }

    private val flat = Flat(origin)
    private val merge = maxOf(3.0, detail * 1.5)

    /** Two map tiles can cut the same road a few metres apart, so loose ends reach a little further. */
    private val gap = maxOf(12.0, detail * 4)
    private val xs = ArrayList<Double>()
    private val ys = ArrayList<Double>()
    private val edges = ArrayList<ArrayList<Edge>>()
    private val grid = HashMap<Long, ArrayList<Int>>()

    class Edge(val to: Int, val cost: Double)
    class Seen(val cost: DoubleArray, val from: IntArray, val order: List<Int>)

    init {
        val pieces = lines.flatMapIndexed { i, l ->
            List(l.points.size - 1) { k ->
                val a = l.points[k]
                val b = l.points[k + 1]
                Piece(i, flat.x(a), flat.y(a), flat.x(b), flat.y(b), k == 0, k == l.points.size - 2)
            }
        }
        cross(pieces, lines)
        for (p in pieces) {
            val length = hypot(p.bx - p.ax, p.by - p.ay)
            val stops = (p.cuts + 0.0 + 1.0).sorted()
            var last = node(p.ax, p.ay)
            for ((s, e) in stops.zipWithNext()) {
                val parts = maxOf(1, kotlin.math.ceil((e - s) * length / spacing).toInt())
                for (k in 1..parts) {
                    val t = s + (e - s) * k / parts
                    val n = node(p.ax + (p.bx - p.ax) * t, p.ay + (p.by - p.ay) * t)
                    if (n != last) link(last, n, lines[p.line])
                    last = n
                }
            }
        }
        for (p in pieces) {
            if (p.opens) tie(node(p.ax, p.ay), lines[p.line])
            if (p.closes) tie(node(p.bx, p.by), lines[p.line])
        }
    }

    /** Joins a loose end to whatever it nearly touches. */
    private fun tie(n: Int, road: RoadLine) {
        if (edges[n].size != 1) return
        val own = edges[n][0].to
        xs.indices.filter { it != n && it != own }.minByOrNull { hypot(xs[it] - xs[n], ys[it] - ys[n]) }
            ?.takeIf { hypot(xs[it] - xs[n], ys[it] - ys[n]) <= gap }?.let { link(n, it, road) }
    }

    private fun key(cx: Int, cy: Int) = cx.toLong() shl 32 or (cy.toLong() and 0xffffffffL)

    /** Marks where pieces of different lines cross or touch. */
    private fun cross(pieces: List<Piece>, lines: List<RoadLine>) {
        val size = 400.0
        val cells = HashMap<Long, ArrayList<Int>>()
        pieces.forEachIndexed { i, p ->
            for (cx in floor((minOf(p.ax, p.bx) - gap) / size).toInt()..floor((maxOf(p.ax, p.bx) + gap) / size).toInt())
                for (cy in floor((minOf(p.ay, p.by) - gap) / size).toInt()..floor((maxOf(p.ay, p.by) + gap) / size).toInt())
                    cells.getOrPut(key(cx, cy)) { ArrayList() }.add(i)
        }
        fun touch(p: Piece, x: Double, y: Double, reach: Double) {
            val t = closestOnSegment(x, y, p.ax, p.ay, p.bx, p.by)
            if (t > 0 && t < 1 && hypot(p.ax + (p.bx - p.ax) * t - x, p.ay + (p.by - p.ay) * t - y) <= reach) p.cuts.add(t)
        }
        val done = HashSet<Long>()
        for (cell in cells.values) for (i in cell.indices) for (j in i + 1 until cell.size) {
            val a = pieces[cell[i]]
            val b = pieces[cell[j]]
            if (a.line == b.line || !done.add(key(cell[i], cell[j]))) continue
            touch(a, b.ax, b.ay, if (b.opens) gap else merge)
            touch(a, b.bx, b.by, if (b.closes) gap else merge)
            touch(b, a.ax, a.ay, if (a.opens) gap else merge)
            touch(b, a.bx, a.by, if (a.closes) gap else merge)
            val la = lines[a.line]
            val lb = lines[b.line]
            // An overpass is not a junction.
            if (la.bridge != lb.bridge || (la.roadClass == "motorway") != (lb.roadClass == "motorway")) continue
            val rx = a.bx - a.ax
            val ry = a.by - a.ay
            val sx = b.bx - b.ax
            val sy = b.by - b.ay
            val d = rx * sy - ry * sx
            if (d == 0.0) continue
            val t = ((b.ax - a.ax) * sy - (b.ay - a.ay) * sx) / d
            val u = ((b.ax - a.ax) * ry - (b.ay - a.ay) * rx) / d
            if (t in 0.0..1.0 && u in 0.0..1.0) {
                a.cuts.add(t)
                b.cuts.add(u)
            }
        }
    }

    private fun node(x: Double, y: Double): Int {
        val cx = floor(x / merge).toInt()
        val cy = floor(y / merge).toInt()
        for (i in cx - 1..cx + 1) for (j in cy - 1..cy + 1)
            grid[key(i, j)]?.firstOrNull { hypot(xs[it] - x, ys[it] - y) <= merge }?.let { return it }
        xs.add(x)
        ys.add(y)
        edges.add(ArrayList(2))
        grid.getOrPut(key(cx, cy)) { ArrayList(1) }.add(xs.lastIndex)
        return xs.lastIndex
    }

    private fun link(a: Int, b: Int, road: RoadLine) {
        val cost = hypot(xs[a] - xs[b], ys[a] - ys[b]) * weight(flat.back((xs[a] + xs[b]) / 2, (ys[a] + ys[b]) / 2), road)
        if (edges[a].any { it.to == b && it.cost <= cost }) return
        edges[a].add(Edge(b, cost))
        edges[b].add(Edge(a, cost))
    }

    fun point(n: Int) = flat.back(xs[n], ys[n])

    fun nearestNode(p: LatLon, allowed: (Int) -> Boolean = { true }): Int {
        val x = flat.x(p)
        val y = flat.y(p)
        return xs.indices.filter(allowed).minBy { hypot(xs[it] - x, ys[it] - y) }
    }

    /** Up to [most] nodes with their distance. */
    fun nodesNear(p: LatLon, reach: Double, most: Int): List<Pair<Int, Double>> {
        val x = flat.x(p)
        val y = flat.y(p)
        return xs.indices.map { it to hypot(xs[it] - x, ys[it] - y) }.filter { it.second <= reach }
            .sortedBy { it.second }.take(most)
    }

    fun explore(
        start: Int,
        limit: Double = Double.MAX_VALUE,
        stopAt: (Int) -> Boolean = { false },
        blocked: (Int) -> Boolean = { false },
    ): Seen {
        val cost = DoubleArray(xs.size) { Double.MAX_VALUE }
        val from = IntArray(xs.size) { -1 }
        val order = ArrayList<Int>()
        val queue = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        cost[start] = 0.0
        queue.add(0.0 to start)
        while (queue.isNotEmpty()) {
            val (c, n) = queue.poll()!!
            if (c > cost[n]) continue
            order.add(n)
            if (c > limit || (n != start && stopAt(n))) continue
            for (e in edges[n]) {
                if (c + e.cost < cost[e.to] && !blocked(e.to)) {
                    cost[e.to] = c + e.cost
                    from[e.to] = n
                    queue.add(cost[e.to] to e.to)
                }
            }
        }
        return Seen(cost, from, order)
    }

    /** Walks from [start], taking the straightest way at each junction, until the road ends or turns off. */
    fun straightOn(start: Int, seen: HashSet<Int>, leaves: (Int) -> Boolean): List<Int> {
        val path = arrayListOf(start)
        while (path.size < xs.size) {
            val here = path.last()
            if (here != start && leaves(here)) break
            val open = edges[here].map { it.to }.filter { it !in seen }
            // Look back a little, so rounding at one point doesn't look like a bend.
            val from = path[maxOf(0, path.size - 3)]
            fun bend(n: Int) = if (from == here) 0.0 else bearingGap(bearing(point(from), point(here)), bearing(point(here), point(n)))
            val next = open.minByOrNull(::bend) ?: break
            if (edges[here].size > 2 && bend(next) > 60) break
            seen.add(next)
            path.add(next)
        }
        return path
    }

    /** The farthest place where the road really ends or leaves the view. A loop has none, so take its far side. */
    fun farEnd(seen: Seen, leaves: (Int) -> Boolean): Int? =
        seen.order.lastOrNull { edges[it].size == 1 || leaves(it) } ?: seen.order.lastOrNull()

    fun path(seen: Seen, to: Int): List<Int> {
        if (seen.cost[to] == Double.MAX_VALUE) return emptyList()
        return generateSequence(to) { seen.from[it].takeIf { f -> f >= 0 } }.toList().reversed()
    }
}
