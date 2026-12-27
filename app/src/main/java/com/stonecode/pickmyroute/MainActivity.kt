package com.stonecode.pickmyroute

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stonecode.pickmyroute.ui.Drawn
import com.stonecode.pickmyroute.ui.DriveOverlay
import com.stonecode.pickmyroute.ui.MapHandle
import com.stonecode.pickmyroute.ui.MapPane
import com.stonecode.pickmyroute.ui.PickMyRouteTheme
import com.stonecode.pickmyroute.ui.PlanModel
import com.stonecode.pickmyroute.ui.PlanOverlay
import com.stonecode.pickmyroute.ui.headingOf

class MainActivity : ComponentActivity() {
    private val model by viewModels<PlanModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PickMyRouteTheme { Screen() } }
    }

    @androidx.compose.runtime.Composable
    private fun Screen() {
        val plan by model.state.collectAsStateWithLifecycle()
        val driving by model.driving.collectAsStateWithLifecycle()
        val map = remember { MapHandle() }
        val now = driving

        LaunchedEffect(now != null) {
            if (now != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        LifecycleStartEffect(now != null) {
            if (now == null) model.watchLocation()
            onStopOrDispose { model.stopWatchingLocation() }
        }

        Box(Modifier.fillMaxSize()) {
            MapPane(
                handle = map,
                drawn = if (now == null) {
                    Drawn(
                        route = plan.route, roads = plan.drive.roads, selected = plan.road,
                        start = plan.drive.start?.at, finish = plan.drive.finish?.at, pin = plan.place?.at, here = plan.here,
                    )
                } else {
                    val astray = now.progress.astray
                    Drawn(
                        route = now.route,
                        here = if (astray == null) now.route.line.pointAt(now.progress.at) else now.fix?.at,
                        heading = headingOf(now),
                        wayBack = if (astray?.road != null && now.fix != null) listOf(now.fix.at, astray.back) else emptyList(),
                    )
                },
                onTap = { at ->
                    val view = map.viewFor(at)
                    if (now == null && view != null) model.tap(at, map.roads(), reach = map.metersPerDp() * 22, view = view)
                },
                onHold = { if (now == null) model.hold(it) },
                modifier = Modifier.fillMaxSize(),
            )
            if (now == null) PlanOverlay(plan, model, map) else DriveOverlay(now, model, map)
        }
    }
}
