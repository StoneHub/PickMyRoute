package com.stonecode.pickmyroute.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.ForkLeft
import androidx.compose.material.icons.rounded.ForkRight
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.RoundaboutRight
import androidx.compose.material.icons.rounded.Straight
import androidx.compose.material.icons.rounded.TurnLeft
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material.icons.rounded.TurnSharpLeft
import androidx.compose.material.icons.rounded.TurnSharpRight
import androidx.compose.material.icons.rounded.TurnSlightLeft
import androidx.compose.material.icons.rounded.TurnSlightRight
import androidx.compose.material.icons.rounded.UTurnLeft
import androidx.compose.material.icons.rounded.UTurnRight
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stonecode.pickmyroute.core.Turn
import com.stonecode.pickmyroute.core.Driving
import com.stonecode.pickmyroute.core.shownDistance
import com.stonecode.pickmyroute.core.shownTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** A road's first name: "Cherohala Skyway / NC 143" is too long to read at 55 mph. */
fun shortName(name: String) = name.substringBefore(" / ").ifEmpty { "Road" }

/** What's at the turn. The map service words the last one "You have arrived", which is wrong until you're there. */
fun turnName(turn: Turn) = if (turn.type in 4..6) "The finish" else turn.road?.let(::shortName) ?: turn.text.trimEnd('.')

fun turnIcon(type: Int): ImageVector = when (type) {
    9 -> Icons.Rounded.TurnSlightRight
    10 -> Icons.Rounded.TurnRight
    11 -> Icons.Rounded.TurnSharpRight
    12 -> Icons.Rounded.UTurnRight
    13 -> Icons.Rounded.UTurnLeft
    14 -> Icons.Rounded.TurnSharpLeft
    15 -> Icons.Rounded.TurnLeft
    16 -> Icons.Rounded.TurnSlightLeft
    18, 20, 23 -> Icons.Rounded.ForkRight
    19, 21, 24 -> Icons.Rounded.ForkLeft
    25, 37, 38 -> Icons.AutoMirrored.Rounded.CallMerge
    26, 27 -> Icons.Rounded.RoundaboutRight
    4, 5, 6 -> Icons.Rounded.Flag
    else -> Icons.Rounded.Straight
}

@Composable
fun DriveOverlay(now: Driving, model: PlanModel, map: MapHandle) {
    var following by remember { mutableStateOf(true) }
    var seenTouch by remember { mutableIntStateOf(map.touched) }
    var muted by remember { mutableStateOf(model.muted) }
    LaunchedEffect(map.touched) {
        if (map.touched != seenTouch) following = false
        seenTouch = map.touched
    }
    LaunchedEffect(now.fix, following, map.ready) {
        if (following && map.ready) map.track(now)
    }

    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
        if (now.progress.astray?.road == null) NextTurn(now, Modifier.align(Alignment.TopCenter).widthIn(max = 640.dp))
        Column(
            Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                FilledTonalIconButton(
                    onClick = { muted = !muted; model.muted = muted },
                    modifier = Modifier.size(64.dp),
                ) {
                    Icon(
                        if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        if (muted) "Turn voice on" else "Turn voice off", Modifier.size(30.dp),
                    )
                }
                if (!following) {
                    Button(onClick = { following = true }, modifier = Modifier.height(64.dp)) {
                        Icon(Icons.Rounded.MyLocation, null)
                        Spacer(Modifier.size(8.dp))
                        Text("Re-center", fontSize = 18.sp)
                    }
                }
            }
            if (now.progress.astray?.road != null) OffLine(now, model) else Ahead(now, model)
        }
    }
}

/** Along the line when we're on it, because GPS headings wobble at low speed. */
fun headingOf(now: Driving): Double =
    if (now.progress.astray == null) now.route.line.bearingAt(now.progress.at + 10, 12.0) else now.fix?.bearing ?: 0.0

fun drawnWhile(now: Driving): Drawn {
    val astray = now.progress.astray
    return Drawn(
        route = now.route,
        here = if (astray == null) now.route.line.pointAt(now.progress.at) else now.fix?.at,
        heading = headingOf(now),
        wayBack = if (astray?.road != null && now.fix != null) listOf(now.fix.at, astray.back) else emptyList(),
    )
}

/** Follows the car, or shows it together with the line when there's a way back to find. */
fun MapHandle.track(now: Driving) {
    val astray = now.progress.astray
    val at = if (astray == null) now.route.line.pointAt(now.progress.at) else now.fix?.at ?: return
    if (astray != null && (astray.road != null || now.trouble != null)) {
        fit(listOf(at, astray.back), topDp = if (astray.road == null) 200 else 80, bottomDp = 360)
    } else {
        follow(at, headingOf(now), now.fix?.speed ?: 0.0)
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) = Surface(
    modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), shadowElevation = 6.dp,
    color = MaterialTheme.colorScheme.surface, content = content,
)

@Composable
private fun NextTurn(now: Driving, modifier: Modifier) = Card(modifier) {
    val p = now.progress
    val turn = p.turn
    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
        // Off the line and no way to get a new route: the next turn would be a lie.
        if (p.astray != null && now.trouble != null) {
            Column {
                Text(shownDistance(p.astray.meters), fontSize = 40.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
                Text("Head for the line on the map", fontSize = 24.sp, lineHeight = 28.sp)
            }
            return@Row
        }
        if (p.arrived || turn == null) {
            Icon(Icons.Rounded.Flag, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Text("You've arrived", Modifier.padding(start = 14.dp), fontSize = 30.sp, fontWeight = FontWeight.Bold)
            return@Row
        }
        // A long way to go: what matters is staying put.
        val stay = p.toTurn > 3200 && p.current != null
        Icon(
            if (stay) Icons.Rounded.Straight else turnIcon(turn.type), null, Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.padding(start = 14.dp)) {
            Text(shownDistance(p.toTurn), fontSize = 40.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
            Text(
                if (stay) "Stay on ${shortName(p.current.road.name)}" else turnName(turn),
                fontSize = 24.sp, lineHeight = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Ahead(now: Driving, model: PlanModel) = Card {
    val p = now.progress
    Row(Modifier.padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val left = now.route.roads.count { it.to - 30 > p.at }
            if (now.totalRoads > 1 && left > 0) {
                Text("Road ${now.totalRoads - left + 1} of ${now.totalRoads}", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                when {
                    now.replanning -> "Finding the way…"
                    p.next != null -> (if (p.current == null) "To " else "Then ") + shortName(p.next.road.name)
                    p.current != null -> "Last road"
                    else -> "To the finish"
                },
                fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val eta = LocalTime.now().plusSeconds(p.secondsLeft.toLong()).format(DateTimeFormatter.ofPattern("h:mm a"))
            Text(
                "${shownDistance(p.metersLeft)}  ·  ${shownTime(p.secondsLeft)}  ·  $eta",
                fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            now.trouble?.let { Text(it, fontSize = 17.sp, color = MaterialTheme.colorScheme.primary) }
        }
        FilledTonalIconButton(onClick = model::stopDriving, modifier = Modifier.size(64.dp)) {
            Icon(Icons.Rounded.Close, "End drive", Modifier.size(30.dp))
        }
    }
}

@Composable
private fun OffLine(now: Driving, model: PlanModel) = Card {
    val astray = now.progress.astray ?: return@Card
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column {
            Text("Off your line", fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text(
                if (now.replanning) "Finding the way…" else now.trouble ?: "${shortName(astray.road?.name.orEmpty())} is ${shownDistance(astray.meters)} back",
                fontSize = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(onClick = model.session::takeMeBack, enabled = !now.replanning, modifier = Modifier.fillMaxWidth().height(72.dp)) {
            Text("Take me back", fontSize = 24.sp)
        }
        OutlinedButton(onClick = model.session::skipRoad, enabled = !now.replanning, modifier = Modifier.fillMaxWidth().height(72.dp)) {
            Text("Skip this road", fontSize = 24.sp)
        }
    }
}
