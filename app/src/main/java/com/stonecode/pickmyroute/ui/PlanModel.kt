package com.stonecode.pickmyroute.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stonecode.pickmyroute.App
import com.stonecode.pickmyroute.core.Box
import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Line
import com.stonecode.pickmyroute.core.PickedRoad
import com.stonecode.pickmyroute.core.Place
import com.stonecode.pickmyroute.core.Roads
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.core.Stretch
import com.stonecode.pickmyroute.core.googleMapsLink
import com.stonecode.pickmyroute.core.meters
import com.stonecode.pickmyroute.data.Found
import com.stonecode.pickmyroute.data.Saved
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlanState(
    val drive: Drive,
    val drives: List<Drive>,
    val route: Route? = null,
    val planning: Boolean = false,
    /** Why there is no route, until there is one. */
    val trouble: String? = null,
    val here: LatLon? = null,
    val selected: String? = null,
    val drawing: Boolean = false,
    val place: Place? = null,
    /** The place came from searching for a road, so it can be picked. */
    val placeIsRoad: Boolean = false,
    val found: List<Found> = emptyList(),
    val searching: Boolean = false,
    val canUndo: Boolean = false,
    val message: String? = null,
    /** Drive id to percent, while its map is being saved. */
    val saving: Pair<String, Int>? = null,
) {
    val road get() = drive.roads.firstOrNull { it.id == selected }
}

class PlanModel(application: Application) : AndroidViewModel(application) {
    private val app = application as App
    private val initialLoad = app.store.loadResult()
    private var saved = initialLoad.saved
    private val undo = ArrayDeque<Drive>()
    private var planJob: Job? = null
    private var refreshJob: Job? = null
    private var driveJob: Job? = null
    private var plannedFrom: LatLon? = null
    private var searchJob: Job? = null
    private var gpsJob: Job? = null
    private var dragJob: Job? = null

    private val _state = MutableStateFlow(
        PlanState(
            drive = saved.draft ?: newDrive(),
            drives = saved.drives,
            message = initialLoad.unreadableBackup?.let {
                "Couldn't read saved drives. A backup was kept in ${it.name}."
            },
        ),
    )
    val state: StateFlow<PlanState> = _state.asStateFlow()
    val session get() = app.session
    val driving get() = app.session.state
    val hasGps get() = app.gps.allowed

    init {
        if (!state.value.drive.isEmpty) plan()
    }

    fun watchLocation() {
        if (gpsJob?.isActive == true || !app.gps.allowed) return
        gpsJob = viewModelScope.launch {
            app.gps.fixes(3000).collect { fix ->
                _state.update { it.copy(here = fix.at) }
                val s = _state.value
                // The first position after a while can be far off, so a plan that failed from there gets another go.
                val again = plannedFrom.let { it == null || (s.trouble != null && meters(it, fix.at) > 1000) }
                if (again && s.drive.start == null && !s.drive.isEmpty) plan()
            }
        }
    }

    fun stopWatchingLocation() {
        gpsJob?.cancel()
        gpsJob = null
    }

    // Changing the drive

    private fun change(selected: String? = _state.value.selected, edit: (Drive) -> Drive) {
        val before = _state.value.drive
        val after = edit(before)
        if (after == before) return
        undo.addLast(before)
        if (undo.size > 50) undo.removeFirst()
        set(after, selected)
    }

    private fun set(drive: Drive, selected: String?) {
        _state.update { it.copy(drive = drive, selected = selected?.takeIf { id -> drive.roads.any { r -> r.id == id } }, canUndo = undo.isNotEmpty()) }
        keep()
        plan()
    }

    fun undo() {
        undo.removeLastOrNull()?.let { set(it, null) }
    }

    fun clear() {
        change(null) { newDrive() }
        _state.update { it.copy(place = null) }
    }

    fun tap(at: LatLon, roads: Roads, reach: Double, view: Box) {
        _state.update { it.copy(place = null) }
        viewModelScope.launch {
            // A tap on a road that's already picked selects it.
            val mine = withContext(Dispatchers.Default) {
                _state.value.drive.roads.map { it to Line(it.points).nearest(at).off }
                    .filter { it.second <= reach }.minByOrNull { it.second }?.first
            }
            if (mine != null) return@launch select(mine.id)
            val road = withContext(Dispatchers.Default) { roads.pick(at, reach, view) }
            if (road != null) add(road) else select(null)
        }
    }

    fun drew(stroke: List<LatLon>, roads: Roads, tolerance: Double) {
        _state.update { it.copy(drawing = false) }
        viewModelScope.launch {
            val road = withContext(Dispatchers.Default) { roads.trace(stroke, tolerance) }
            if (road != null) add(road) else say("No road under that line. Zoom in a little and try again.")
        }
    }

    private fun add(road: PickedRoad) {
        val stretch = Stretch(UUID.randomUUID().toString(), road.name, road.roadClass, road.points)
        change(stretch.id) { it.adding(stretch, _state.value.here) }
    }

    /** Moves one end of the selected road while the finger is down; [done] on lift. */
    fun dragEnd(first: Boolean, finger: LatLon, roads: Roads, original: Stretch, done: Boolean) {
        if (dragJob?.isActive == true && !done) return
        dragJob?.cancel()
        dragJob = viewModelScope.launch {
            val moved = withContext(Dispatchers.Default) {
                roads.moveEnd(PickedRoad(original.name, original.roadClass, original.points), first, finger)
            }
            fun Drive.moved() = copy(roads = this.roads.map { if (it.id == original.id) it.copy(points = moved.points) else it })
            if (done) {
                // The live preview already changed the drive, so put the old one back for undo first.
                _state.update { s -> s.copy(drive = s.drive.copy(roads = s.drive.roads.map { if (it.id == original.id) original else it })) }
                change { it.moved() }
            } else {
                planJob?.cancel()
                _state.update { it.copy(drive = it.drive.moved(), route = null, planning = false) }
            }
        }
    }

    /** Stretches the selected road as far as the map has loaded it. */
    fun wholeRoad(roads: Roads) {
        val road = _state.value.road ?: return
        viewModelScope.launch {
            val line = Line(road.points)
            val whole = withContext(Dispatchers.Default) { roads.pick(line.pointAt(line.length / 2), 200.0, null) }
            if (whole == null || Line(whole.points).length <= line.length + 200) {
                return@launch say("That's all of it on screen. Zoom out to reach further.")
            }
            change { d ->
                d.copy(roads = d.roads.map { if (it.id == road.id) it.copy(points = whole.points) else it }).facingForward(_state.value.here)
            }
        }
    }

    fun select(id: String?) = _state.update { it.copy(selected = id, place = null) }
    fun remove(id: String) = change(null) { d -> d.copy(roads = d.roads.filterNot { it.id == id }) }
    fun flip(id: String) = change { d -> d.copy(roads = d.roads.map { if (it.id == id) it.flipped() else it }) }

    fun reorder(ids: List<String>) = change { d ->
        d.copy(roads = ids.mapNotNull { id -> d.roads.firstOrNull { it.id == id } }).facingForward(_state.value.here)
    }

    fun toggleDrawing() = _state.update { it.copy(drawing = !it.drawing, selected = null, place = null) }
    fun toggleLoop() = change { it.copy(loop = !it.loop, finish = null) }
    fun hold(at: LatLon) = _state.update { it.copy(place = Place("Dropped pin", at), placeIsRoad = false, selected = null) }
    fun closePlace() = _state.update { it.copy(place = null) }

    fun finishAt(place: Place) {
        change { it.copy(finish = place, loop = false) }
        closePlace()
    }

    fun startAt(place: Place) {
        change { it.copy(start = place).facingForward(_state.value.here) }
        closePlace()
    }

    fun clearStart() = change { it.copy(start = null) }
    fun clearFinish() = change { it.copy(finish = null) }

    // Search

    fun search(text: String, near: LatLon?) {
        searchJob?.cancel()
        if (text.length < 3) {
            _state.update { it.copy(found = emptyList(), searching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(400)
            _state.update { it.copy(searching = true) }
            try {
                val found = app.places.find(text, near)
                _state.update { it.copy(found = found, searching = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(found = emptyList(), searching = false) }
                say("Search needs a signal")
            }
        }
    }

    fun open(found: Found) = _state.update {
        it.copy(place = Place(found.name, found.at), placeIsRoad = found.isRoad, found = emptyList(), selected = null)
    }

    // Routes

    fun tryAgain() = plan(forceFresh = true)

    private fun plan(forceFresh: Boolean = false) {
        planJob?.cancel()
        refreshJob?.cancel()
        val drive = _state.value.drive
        val from = drive.start?.at ?: _state.value.here
        plannedFrom = from
        if (drive.isEmpty || (drive.roads.isEmpty() && from == null)) {
            _state.update { it.copy(route = null, planning = false, trouble = null) }
            return
        }
        // Clear any stale route from a previous drive before the async disk/network lookup runs.
        _state.update { it.copy(route = null, trouble = null) }
        planJob = viewModelScope.launch {
            if (!forceFresh) {
                val kept = app.keptRoute(drive)
                if (kept != null) {
                    applyRoute(kept, saveRoute = false)
                    val nearStart = from != null && kept.line.points.firstOrNull()?.let { meters(it, from) < 80 } == true
                    val shouldRefresh = app.network.online &&
                        (kept.missed.isNotEmpty() || (drive.start == null && from != null && !nearStart))
                    if (shouldRefresh) {
                        refreshJob = viewModelScope.launch {
                            val fresh = app.freshRoute(drive, from) ?: return@launch
                            if (driveJob?.isActive == true) return@launch
                            if (_state.value.drive.goesLike(drive)) applyRoute(fresh, saveRoute = true)
                        }
                    }
                    return@launch
                }
            }
            _state.update { it.copy(planning = true, route = null, trouble = null) }
            delay(250)
            try {
                val route = app.routeFor(drive, from, preferKept = !forceFresh)
                applyRoute(route, saveRoute = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(planning = false, trouble = e.message ?: "Couldn't find a route") }
            }
        }
    }

    private fun applyRoute(route: Route, saveRoute: Boolean) {
        _state.update { s ->
            // Roads picked while zoomed out get their names from the route.
            val named = s.drive.copy(roads = s.drive.roads.map { r -> route.roads.firstOrNull { it.road.id == r.id }?.let { r.copy(name = it.road.name) } ?: r })
            s.copy(route = route, planning = false, trouble = null, drive = named)
        }
        keep()
        if (saveRoute) keepRoute()
    }

    fun drive() {
        if (driveJob?.isActive == true) return
        val s = _state.value
        val here = s.here ?: return say("Waiting for GPS")
        val route = s.route ?: return
        refreshJob?.cancel()
        planJob?.cancel()
        driveJob = viewModelScope.launch {
            _state.update { it.copy(planning = true) }
            try {
                if (!app.drive(s.drive, route, here)) say("No route from here right now. Head for the line on the map.")
                _state.update { it.copy(selected = null, place = null, drawing = false) }
            } finally {
                _state.update { it.copy(planning = false) }
            }
        }
    }

    fun stopDriving() = app.stopDriving()

    var muted: Boolean
        get() = app.voice.muted
        set(value) { app.voice.muted = value }

    fun googleMapsLink(): String = _state.value.let { s ->
        googleMapsLink(s.drive.roads, if (s.drive.loop) s.drive.start?.at ?: s.here else s.drive.finish?.at)
    }

    // Saved drives

    fun save(name: String, keepMap: Boolean) {
        val drive = _state.value.drive.copy(name = name)
        val drives = _state.value.drives.filterNot { it.id == drive.id } + drive
        _state.update { it.copy(drive = drive, drives = drives) }
        keep()
        keepRoute()
        val line = _state.value.route?.line
        if (!keepMap || line == null) return say("Saved")
        viewModelScope.launch {
            try {
                app.offlineMap.save(drive.id, line, listOf(styleUrl(dark = false), styleUrl(dark = true))) { percent -> _state.update { it.copy(saving = drive.id to percent) } }
                say("Saved, with its map")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Drive saved, but not its map. ${e.message}")
            } finally {
                _state.update { it.copy(saving = null) }
            }
        }
    }

    fun open(drive: Drive) {
        undo.addLast(_state.value.drive)
        set(drive, null)
    }

    fun delete(drive: Drive) {
        _state.update { it.copy(drives = it.drives.filterNot { d -> d.id == drive.id }) }
        keep()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.store.dropRoute(drive) }
            app.offlineMap.remove(drive.id)
        }
    }

    private fun keep() {
        val s = _state.value
        val next = Saved(s.drive, s.drives)
        if (next == saved) return
        saved = next
        app.store.save(next)
    }

    /** Only for saved drives: they have to work with no signal. */
    private fun keepRoute() {
        val s = _state.value
        val route = s.route ?: return
        if (s.drives.none { it.id == s.drive.id && it.goesLike(s.drive) }) return
        viewModelScope.launch(Dispatchers.IO) { app.store.keepRoute(s.drive, route) }
    }

    fun say(text: String?) = _state.update { it.copy(message = text) }

    private fun newDrive() = Drive(UUID.randomUUID().toString())
}
