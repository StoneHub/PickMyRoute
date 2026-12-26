package com.stonecode.pickmyroute.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Place
import com.stonecode.pickmyroute.core.Roads
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.core.Stretch
import com.stonecode.pickmyroute.core.shownDistance
import com.stonecode.pickmyroute.core.shownTime
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
fun PlanOverlay(plan: PlanState, model: PlanModel, map: MapHandle) {
    var showDrives by rememberSaveable { mutableStateOf(false) }
    var showSave by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.watchLocation() }
    val permissions = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    LaunchedEffect(Unit) { if (!model.hasGps) ask.launch(permissions) }

    // Open on the drive if there is one, otherwise on where you are.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(map.ready, plan.here != null) {
        if (!map.ready || placed) return@LaunchedEffect
        val points = plan.route?.line?.points ?: plan.drive.roads.flatMap { it.points }
        if (points.isNotEmpty()) map.fit(points) else plan.here?.let { map.look(it, 12.0) }
        placed = points.isNotEmpty() || plan.here != null
    }
    BackHandler(plan.drawing || plan.selected != null || plan.place != null) {
        if (plan.drawing) model.toggleDrawing() else model.select(null)
    }

    Box(Modifier.fillMaxSize()) {
        plan.road?.let { Handles(it, model, map) }
        if (plan.drawing) DrawingPad(model, map)

        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TopBar(plan, model, map, onDrives = { showDrives = true })
            Box(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Tools(plan, model)
                Box(Modifier.weight(1f))
                Surface(shape = CircleShape, shadowElevation = 4.dp) {
                    IconButton(
                        onClick = { if (!model.hasGps) ask.launch(permissions) else plan.here?.let { map.look(it, 13.0) } ?: model.say("Waiting for GPS") },
                        modifier = Modifier.size(56.dp),
                    ) { Icon(Icons.Rounded.MyLocation, "Where I am") }
                }
            }
            Text(
                "© OpenStreetMap contributors · OpenFreeMap", Modifier.padding(top = 4.dp), fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Message(plan, model)
            Sheet(plan, model, map, onSave = { showSave = true })
        }
    }

    if (showDrives) Drives(plan, model, onClose = { showDrives = false }, onOpen = { model.open(it); map.fit(it.roads.flatMap { r -> r.points }) })
    if (showSave) SaveDialog(plan, onClose = { showSave = false }) { name, keepMap -> model.save(name, keepMap) }
}

@Composable
private fun TopBar(plan: PlanState, model: PlanModel, map: MapHandle, onDrives: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    Surface(
        Modifier.padding(12.dp).widthIn(max = 640.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp), shadowElevation = 4.dp,
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = text,
                    onValueChange = { text = it; model.search(it, map.center) },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Find a road or place") },
                    leadingIcon = {
                        if (plan.searching) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Icon(Icons.Rounded.Search, null)
                    },
                    trailingIcon = {
                        if (text.isNotEmpty()) IconButton(onClick = { text = ""; model.search("", null); focus.clearFocus() }) { Icon(Icons.Rounded.Close, "Clear") }
                    },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                IconButton(onClick = onDrives, modifier = Modifier.padding(end = 6.dp).size(48.dp)) { Icon(Icons.Rounded.Star, "Saved drives") }
            }
            if (plan.found.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(plan.found) { found ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                model.open(found)
                                map.look(found.at, if (found.isRoad) 11.0 else 14.0)
                                text = ""
                                focus.clearFocus()
                            }.padding(horizontal = 20.dp, vertical = 12.dp),
                        ) {
                            Text(found.name, fontWeight = FontWeight.SemiBold)
                            if (found.detail.isNotEmpty()) Text(found.detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tools(plan: PlanState, model: PlanModel) = Surface(shape = RoundedCornerShape(28.dp), shadowElevation = 4.dp) {
    @Composable
    fun Tool(icon: ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Surface(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(22.dp),
        color = if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = when {
            on -> MaterialTheme.colorScheme.onSecondaryContainer
            enabled -> MaterialTheme.colorScheme.onSurface
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
    ) {
        Column(Modifier.widthIn(min = 64.dp).padding(horizontal = 10.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(24.dp))
            Text(label, fontSize = 12.sp)
        }
    }
    Row(Modifier.padding(4.dp)) {
        Tool(Icons.Rounded.Gesture, "Draw", on = plan.drawing, onClick = model::toggleDrawing)
        Tool(Icons.Rounded.Loop, "Loop", on = plan.drive.loop, onClick = model::toggleLoop)
        Tool(Icons.AutoMirrored.Rounded.Undo, "Undo", enabled = plan.canUndo, onClick = model::undo)
    }
}

@Composable
private fun Message(plan: PlanState, model: PlanModel) {
    val text = plan.message ?: return
    LaunchedEffect(text) {
        delay(5000)
        model.say(null)
    }
    Snackbar(Modifier.padding(horizontal = 12.dp).widthIn(max = 640.dp)) { Text(text) }
}

@Composable
private fun Sheet(plan: PlanState, model: PlanModel, map: MapHandle, onSave: () -> Unit) = Surface(
    Modifier.padding(12.dp).widthIn(max = 640.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp), shadowElevation = 8.dp,
) {
    Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val side = Modifier.padding(horizontal = 18.dp)
        val road = plan.road
        when {
            plan.drawing -> Hint("Draw along the roads you want", "Lift your finger and the line snaps to them. Zoom first; the map stays still while you draw.", side)
            plan.place != null -> PlaceCard(plan.place, plan, model, map, side)
            road != null -> RoadCard(road, plan.route, model, map, side)
            plan.drive.isEmpty -> Hint("Tap a road you want to drive", "Or use Draw to trace a few in one go. Hold the map to drop a finish.", side)
            else -> DriveCard(plan, model, map, onSave)
        }
    }
}

@Composable
private fun Hint(title: String, text: String, modifier: Modifier) = Column(modifier) {
    Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PlaceCard(place: Place, plan: PlanState, model: PlanModel, map: MapHandle, modifier: Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(place.name, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        IconButton(onClick = model::closePlace) { Icon(Icons.Rounded.Close, "Close") }
    }
    if (plan.placeIsRoad) {
        Button(
            onClick = { map.openView()?.let { model.tap(place.at, map.roads(), reach = map.metersPerDp() * 60, view = it) } },
            Modifier.fillMaxWidth().height(52.dp),
        ) { Text("Pick this road") }
        Text("Zoom out first to pick more of it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { model.finishAt(place) }, Modifier.weight(1f).height(52.dp)) { Text("Finish here") }
        OutlinedButton(onClick = { model.startAt(place) }, Modifier.weight(1f).height(52.dp)) { Text("Start here") }
    }
    if (plan.drive.start != null || plan.drive.finish != null) Row {
        if (plan.drive.start != null) TextButton(onClick = model::clearStart) { Text("Start from where I am") }
        if (plan.drive.finish != null) TextButton(onClick = model::clearFinish) { Text("Clear finish") }
    }
}

@Composable
private fun RoadCard(road: Stretch, route: Route?, model: PlanModel, map: MapHandle, modifier: Modifier) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(road.name.ifEmpty { "This road" }, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${shownDistance(road.meters)}  ·  drag the ends to change it", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { model.select(null) }) { Icon(Icons.Rounded.Close, "Done") }
        }
        route?.missed?.firstOrNull { it.road.id == road.id }?.let { Missed(it.followed) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val even = Modifier.weight(1f).height(52.dp)
            val tight = PaddingValues(horizontal = 8.dp)
            OutlinedButton(onClick = { model.wholeRoad(map.roads()) }, even, contentPadding = tight) { Text("Whole road", maxLines = 1) }
            OutlinedButton(onClick = { model.flip(road.id) }, even, contentPadding = tight) { Text("Flip", maxLines = 1) }
            OutlinedButton(onClick = { model.remove(road.id) }, even, contentPadding = tight) { Text("Remove", maxLines = 1) }
        }
    }

@Composable
private fun Missed(followed: Double) = Text(
    "Only ${(followed * 100).roundToInt()}% of it can be driven this way. Part may be closed or one-way: try Flip, or pull the ends in.",
    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
)

@Composable
private fun DriveCard(plan: PlanState, model: PlanModel, map: MapHandle, onSave: () -> Unit) {
    val context = LocalContext.current
    val drive = plan.drive
    val side = Modifier.padding(horizontal = 18.dp)
    Column(side) {
        val route = plan.route
        if (drive.name.isNotEmpty()) Text(drive.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull(
                when (drive.roads.size) { 0 -> null; 1 -> "1 road"; else -> "${drive.roads.size} roads" },
                route?.let { shownDistance(it.meters) }, route?.let { shownTime(it.seconds) },
            ).joinToString("  ·  "),
            fontSize = 20.sp, fontWeight = FontWeight.Bold,
        )
        val finish = when { drive.loop -> "and back"; drive.finish != null -> "to ${drive.finish.name}"; else -> "to the end of the last road" }
        Text(
            if (plan.planning) "Finding the way…" else plan.trouble ?: "From ${drive.start?.name ?: if (plan.here == null) "the first road" else "here"} $finish",
            color = if (plan.trouble == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        route?.missed?.firstOrNull()?.let { Text("Can't follow all of ${shortName(it.road.name)}. Tap it for details.", color = MaterialTheme.colorScheme.primary) }
        plan.saving?.let { Text("Saving the map, ${it.second}%", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (drive.roads.isNotEmpty()) RoadChips(drive, model, map)
    Row(side, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (plan.trouble != null) Button(onClick = model::tryAgain, modifier = Modifier.weight(1f).height(56.dp)) { Text("Try again", fontSize = 18.sp) }
        else Button(onClick = model::drive, enabled = plan.route != null && !plan.planning, modifier = Modifier.weight(1f).height(56.dp)) {
            Icon(Icons.Rounded.Navigation, null)
            Text("Drive", Modifier.padding(start = 8.dp), fontSize = 18.sp)
        }
        IconButton(onClick = onSave, enabled = !plan.planning) { Icon(Icons.Rounded.StarBorder, "Save drive") }
        IconButton(
            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(model.googleMapsLink()))) } },
            enabled = plan.route != null,
        ) { Icon(Icons.Rounded.Map, "Open in Google Maps. It may choose its own roads.") }
        IconButton(onClick = model::clear) { Icon(Icons.Rounded.Delete, "Clear drive") }
    }
}

@Composable
private fun RoadChips(drive: Drive, model: PlanModel, map: MapHandle) {
    // A local copy, so chips slide while dragging and the route is only worked out on drop.
    val order = remember(drive.roads.map { it.id }) { mutableStateListOf(*drive.roads.map { it.id }.toTypedArray()) }
    val byId = drive.roads.associateBy { it.id }
    val list = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(list) { from, to -> order.add(to.index, order.removeAt(from.index)) }
    LazyRow(
        state = list, contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(order, key = { it }) { id ->
            val road = byId[id] ?: return@items
            ReorderableItem(reorder, key = id) { lifted ->
                Surface(
                    onClick = { model.select(id); map.fit(road.points) },
                    shape = RoundedCornerShape(24.dp), shadowElevation = if (lifted) 8.dp else 0.dp,
                    color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Row(Modifier.height(48.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.DragIndicator, "Move ${road.name}",
                            Modifier.draggableHandle(onDragStopped = { model.reorder(order.toList()) }).padding(horizontal = 10.dp, vertical = 12.dp),
                        )
                        Text(shortName(road.name), Modifier.widthIn(max = 190.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(shownDistance(road.meters), Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

/** The two round grips at the ends of the selected road. */
@Composable
private fun BoxScope.Handles(road: Stretch, model: PlanModel, map: MapHandle) {
    map.moves // Read so the grips follow the camera.
    val current by rememberUpdatedState(road)
    for (first in listOf(true, false)) {
        val end = if (first) road.points.first() else road.points.last()
        val spot = map.screen(end) ?: continue
        var finger by remember(road.id, first) { mutableStateOf<Offset?>(null) }
        val at = finger ?: spot
        Box(
            Modifier.align(Alignment.TopStart)
                .offset { IntOffset((at.x - 28.dp.toPx()).roundToInt(), (at.y - 28.dp.toPx()).roundToInt()) }
                .size(56.dp)
                .semantics { contentDescription = if (first) "Start of ${road.name}" else "End of ${road.name}" }
                .pointerInput(road.id, first) {
                    var roads: Roads? = null
                    var original: Stretch? = null
                    fun move(done: Boolean) {
                        val ground = finger?.let(map::ground) ?: return
                        model.dragEnd(first, ground, roads ?: return, original ?: return, done)
                    }
                    detectDragGestures(
                        onDragStart = {
                            original = current
                            roads = map.roads()
                            finger = map.screen(if (first) current.points.first() else current.points.last())
                        },
                        onDragEnd = { move(done = true); finger = null },
                        onDragCancel = { move(done = true); finger = null },
                    ) { change, by ->
                        change.consume()
                        finger = finger?.plus(by)
                        move(done = false)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(Modifier.size(26.dp), shape = CircleShape, color = Color.White, border = androidx.compose.foundation.BorderStroke(5.dp, Picked), shadowElevation = 4.dp) {}
        }
    }
}

@Composable
private fun DrawingPad(model: PlanModel, map: MapHandle) {
    val stroke = remember { mutableStateListOf<Offset>() }
    Canvas(
        Modifier.fillMaxSize().semantics { contentDescription = "Draw on the map" }.pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { stroke.clear(); stroke.add(it) },
                onDragCancel = { stroke.clear() },
                onDragEnd = {
                    val line: List<LatLon> = stroke.mapNotNull(map::ground)
                    stroke.clear()
                    model.drew(line, map.roads(), tolerance = map.metersPerDp() * 20)
                },
            ) { change, _ ->
                change.consume()
                stroke.add(change.position)
            }
        },
    ) {
        if (stroke.size > 1) {
            val path = Path().apply {
                moveTo(stroke[0].x, stroke[0].y)
                stroke.forEach { lineTo(it.x, it.y) }
            }
            drawPath(path, Ink.copy(alpha = 0.45f), style = Stroke(20.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Drives(plan: PlanState, model: PlanModel, onClose: () -> Unit, onOpen: (Drive) -> Unit) = ModalBottomSheet(onDismissRequest = onClose) {
    Text("Saved drives", Modifier.padding(horizontal = 24.dp), fontSize = 24.sp, fontWeight = FontWeight.Bold)
    if (plan.drives.isEmpty()) Text("Plan a drive, then tap the star to keep it.", Modifier.padding(24.dp))
    LazyColumn(Modifier.navigationBarsPadding().padding(vertical = 8.dp)) {
        items(plan.drives, key = { it.id }) { drive ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(drive); onClose() }.padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(drive.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        drive.roads.joinToString(", ") { shortName(it.name) }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                var sure by remember { mutableStateOf(false) }
                if (sure) TextButton(onClick = { model.delete(drive) }) { Text("Delete?") }
                else IconButton(onClick = { sure = true }) { Icon(Icons.Rounded.Delete, "Delete ${drive.name}") }
            }
        }
    }
    Text(
        if (model.hasRoadPack) "Road pack on this phone: routes work with no signal." else "No road pack: finding routes needs a signal.",
        Modifier.padding(horizontal = 24.dp, vertical = 12.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SaveDialog(plan: PlanState, onClose: () -> Unit, onSave: (String, Boolean) -> Unit) {
    var name by rememberSaveable { mutableStateOf(plan.drive.name.ifEmpty { plan.drive.roads.take(2).joinToString(" and ") { shortName(it.name) } }) }
    var keepMap by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Save this drive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Keep its map for places with no signal", Modifier.weight(1f))
                    Switch(keepMap, { keepMap = it })
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(name.trim(), keepMap); onClose() }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}
