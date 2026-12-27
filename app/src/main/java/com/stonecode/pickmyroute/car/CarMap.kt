package com.stonecode.pickmyroute.car

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stonecode.pickmyroute.ui.Drawn
import com.stonecode.pickmyroute.ui.MapPane
import com.stonecode.pickmyroute.ui.drawnWhile
import com.stonecode.pickmyroute.ui.track

@Composable
internal fun CarMap(car: CarSession) {
    val driving by car.app.session.state.collectAsStateWithLifecycle()
    val here by car.here.collectAsStateWithLifecycle()
    val map = car.map
    val now = driving
    val looking = car.looking

    LaunchedEffect(map.ready, map.open, now?.fix, now?.route) { if (map.ready && now != null) map.track(now) }
    LaunchedEffect(map.ready, map.open, now == null, looking, here == null) {
        if (!map.ready || now != null) return@LaunchedEffect
        val (drive, route) = looking ?: return@LaunchedEffect map.fit(listOfNotNull(here))
        map.fit(route?.line?.points ?: drive.roads.flatMap { it.points })
    }

    Box(Modifier.fillMaxSize()) {
        MapPane(
            handle = map,
            drawn = when {
                now != null -> drawnWhile(now)
                looking != null -> looking.let { (drive, route) -> Drawn(route = route, roads = drive.roads, finish = drive.finish?.at, here = here) }
                else -> Drawn(here = here)
            },
            modifier = Modifier.fillMaxSize(),
            dark = car.dark,
            flat = true,
        )
        // The map's makers ask for this wherever it's shown.
        BasicText(
            "© OpenStreetMap contributors · OpenFreeMap",
            Modifier.layout { text, limits ->
                val placed = text.measure(limits.copy(minWidth = 0, minHeight = 0))
                layout(limits.maxWidth, limits.maxHeight) {
                    val open = map.open
                    placed.place((open?.right ?: limits.maxWidth) - placed.width - 8.dp.roundToPx(), (open?.bottom ?: limits.maxHeight) - placed.height - 4.dp.roundToPx())
                }
            },
            TextStyle(color = if (car.dark) Color(0xFFBAC2CD) else Color(0xFF4A525E), fontSize = 8.sp),
        )
    }
}
