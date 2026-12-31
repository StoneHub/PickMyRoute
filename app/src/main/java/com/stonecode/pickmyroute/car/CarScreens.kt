package com.stonecode.pickmyroute.car

import android.Manifest
import androidx.activity.OnBackPressedCallback
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Straight
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.Driving
import com.stonecode.pickmyroute.core.METERS_PER_MILE
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.core.meters
import com.stonecode.pickmyroute.core.shownDistance
import com.stonecode.pickmyroute.core.shownTime
import com.stonecode.pickmyroute.ui.shortName
import com.stonecode.pickmyroute.ui.turnIcon
import com.stonecode.pickmyroute.ui.turnName
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The app's orange, light enough for Android Auto's cards, which are dark day and night. */
private val ORANGE = CarColor.createCustom(0xFFFF9A5C.toInt(), 0xFFFF9A5C.toInt())

private fun Drive.title() = name.ifEmpty { roads.take(2).joinToString(" and ") { shortName(it.name) } }.ifEmpty { finish?.name ?: "Your drive" }

/** Saved drives, and whatever is on the phone's map. Picking roads is for the phone, before you set off. */
class DrivesScreen(private val car: CarSession) : Screen(car.carContext) {
    private var notifiedUnreadable = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                car.looking = null
                invalidate()
            }
        })
    }

    override fun onGetTemplate(): Template =
        MapWithContentTemplate.Builder().setContentTemplate(if (car.app.gps.allowed) drives() else askForLocation()).build()

    private fun header() = Header.Builder().setTitle("PickMyRoute").setStartHeaderAction(Action.APP_ICON).build()

    private fun drives(): ListTemplate {
        val loaded = car.app.store.loadResult()
        if (loaded.unreadableBackup != null && !notifiedUnreadable) {
            notifiedUnreadable = true
            CarToast.makeText(carContext, "Couldn't read saved drives. Kept backup on phone.", CarToast.LENGTH_LONG).show()
        }
        val saved = loaded.saved
        val onPhone = saved.draft?.takeIf { d -> !d.isEmpty && saved.drives.none { it.id == d.id } }
        val most = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val list = ItemList.Builder().setNoItemsMessage("Pick some roads on your phone first. They'll show up here.")
        (listOfNotNull(onPhone) + saved.drives).take(most).forEach { drive ->
            list.addItem(
                Row.Builder().setTitle(drive.title())
                    .addText(if (drive === onPhone) "On your phone's map now" else roadsOf(drive))
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(LookScreen(car, drive)) }
                    .build(),
            )
        }
        return ListTemplate.Builder().setHeader(header()).setSingleList(list.build()).build()
    }

    private fun askForLocation() = MessageTemplate.Builder("PickMyRoute needs your location to guide you.")
        .setHeader(header())
        .addAction(
            Action.Builder().setTitle("Allow on phone").setOnClickListener(
                ParkedOnlyOnClickListener.create {
                    carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { _, _ ->
                        car.watchLocation()
                        invalidate()
                    }
                },
            ).build(),
        ).build()
}

private fun roadsOf(drive: Drive) = when (drive.roads.size) {
    0 -> "To ${drive.finish?.name ?: "the finish"}"
    1 -> "1 road"
    else -> "${drive.roads.size} roads"
}

/** One drive, drawn on the map, with a big Drive button. */
class LookScreen(private val car: CarSession, private val drive: Drive) : Screen(car.carContext) {
    private var route: Route? = null
    private var trouble: String? = null
    private var findJob: Job? = null
    private var refreshJob: Job? = null
    private var driveJob: Job? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                car.looking = drive to route
            }
        })
        find()
    }

    private fun find() {
        if (findJob?.isActive == true) return
        refreshJob?.cancel()
        trouble = null
        findJob = lifecycleScope.launch {
            try {
                // Offline-first: show the kept route immediately without waiting on GPS or Valhalla.
                val kept = car.app.keptRoute(drive)
                if (kept != null) {
                    route = kept
                    car.looking = drive to kept
                    invalidate()
                    refreshFromHereIfNeeded(kept)
                    return@launch
                }
                val here = withTimeoutOrNull(8000) { car.here.filterNotNull().first() }
                route = car.app.routeFor(drive, here, preferKept = false)
                car.looking = drive to route
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trouble = e.message ?: "Couldn't find a route"
            }
            invalidate()
        }
    }

    private fun refreshFromHereIfNeeded(kept: Route) {
        if (!car.app.network.online) return
        val needsMissedRefresh = kept.missed.isNotEmpty()
        if (drive.start != null && !needsMissedRefresh) return
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val here = if (drive.start == null) {
                car.here.value ?: withTimeoutOrNull(8000) { car.here.filterNotNull().first() }
            } else {
                null
            }
            val nearStart = here != null && kept.line.points.firstOrNull()?.let { meters(it, here) < 80 } == true
            if (!needsMissedRefresh && (here == null || nearStart)) return@launch
            val fresh = car.app.freshRoute(drive, here) ?: return@launch
            if (driveJob?.isActive == true) return@launch
            route = fresh
            car.looking = drive to fresh
            invalidate()
        }
    }

    private fun go(route: Route) {
        val here = car.here.value ?: return CarToast.makeText(carContext, "Waiting for GPS", CarToast.LENGTH_SHORT).show()
        if (driveJob?.isActive == true) return
        refreshJob?.cancel()
        driveJob = lifecycleScope.launch {
            // CarSession opens the driving screen once the drive is on.
            if (!car.app.drive(drive, route, here)) CarToast.makeText(carContext, "No route from here. Head for the line on the map.", CarToast.LENGTH_LONG).show()
        }
    }

    override fun onGetTemplate(): Template {
        val route = route
        val trouble = trouble
        val pane = Pane.Builder()
        if (route != null) {
            val eta = LocalTime.now().plusSeconds(route.seconds.toLong()).format(DateTimeFormatter.ofPattern("h:mm a"))
            pane.addRow(Row.Builder().setTitle("${shownDistance(route.meters)}  ·  ${shownTime(route.seconds)}").addText("Done by $eta").build())
            if (drive.roads.isNotEmpty()) pane.addRow(Row.Builder().setTitle(roadsOf(drive)).addText(drive.roads.joinToString(", ") { shortName(it.name) }).build())
            pane.addAction(
                Action.Builder().setTitle("Drive").setBackgroundColor(ORANGE).setFlags(Action.FLAG_PRIMARY)
                    .setOnClickListener { go(route) }.build(),
            )
        } else if (trouble != null) {
            pane.addRow(Row.Builder().setTitle("No route").addText(trouble).build())
            pane.addAction(Action.Builder().setTitle("Try again").setOnClickListener { find(); invalidate() }.build())
        } else {
            pane.setLoading(true)
        }
        return MapWithContentTemplate.Builder().setContentTemplate(
            PaneTemplate.Builder(pane.build())
                .setHeader(Header.Builder().setTitle(drive.title()).setStartHeaderAction(Action.BACK).build()).build(),
        ).build()
    }
}

/** Turn cards while driving, and the choice when you leave a road you picked. */
class DrivingScreen(private val car: CarSession) : Screen(car.carContext) {
    private val app = car.app
    private val navigation = carContext.getCarService(NavigationManager::class.java)
    private var shown: Any? = null

    init {
        // Back must not leave a drive running unseen. End does that.
        carContext.onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = Unit
        })
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                navigation.setNavigationManagerCallback(object : NavigationManagerCallback {
                    // Another app started guiding.
                    override fun onStopNavigation() = app.stopDriving()
                })
                navigation.navigationStarted()
                owner.lifecycleScope.launch { app.session.state.filterNotNull().collect(::update) }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                navigation.navigationEnded()
                navigation.clearNavigationManagerCallback()
            }
        })
    }

    /** GPS ticks every second, but the card only changes when what it says does. */
    private fun update(now: Driving) {
        val p = now.progress
        val next = listOf(
            p.turn, shownDistance(p.toTurn), p.astray?.road?.id, p.astray?.let { shownDistance(it.meters) }, p.arrived, p.current?.road?.id,
            shownDistance(p.metersLeft), shownTime(p.secondsLeft), now.replanning, now.trouble,
        )
        if (next == shown) return
        shown = next
        step(now)?.let { navigation.updateTrip(Trip.Builder().addStep(it, estimate(p.toTurn, null)).build()) }
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val now = app.session.state.value ?: return NavigationTemplate.Builder().setActionStrip(ActionStrip.Builder().addAction(end()).build()).build()
        val p = now.progress
        val astray = p.astray
        val step = step(now)
        val card = when {
            p.arrived -> MessageInfo.Builder("You've arrived").build()
            astray?.road != null -> MessageInfo.Builder("Off your line").setText(
                if (now.replanning) "Finding the way…" else now.trouble ?: "${shortName(astray.road.name)} is ${shownDistance(astray.meters)} back",
            ).build()
            astray != null && now.trouble != null ->
                MessageInfo.Builder("Head for the line on the map").setText("It's ${shownDistance(astray.meters)} away. ${now.trouble}.").build()
            step == null -> RoutingInfo.Builder().setLoading(true).build()
            else -> RoutingInfo.Builder().setCurrentStep(step, distance(p.toTurn)).build()
        }
        val actions = ActionStrip.Builder()
        if (astray?.road != null) {
            actions.addAction(Action.Builder().setTitle("Take me back").setFlags(Action.FLAG_IS_PERSISTENT).setOnClickListener(app.session::takeMeBack).build())
            actions.addAction(Action.Builder().setTitle("Skip this road").setFlags(Action.FLAG_IS_PERSISTENT).setOnClickListener(app.session::skipRoad).build())
        } else {
            val muted = app.voice.muted
            actions.addAction(
                Action.Builder().setIcon((if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp).forCar())
                    .setOnClickListener { app.voice.muted = !muted; invalidate() }.build(),
            )
        }
        // The time card has its own End.
        if (p.arrived) actions.addAction(end())
        val after = when {
            p.next != null -> (if (p.current == null) "To " else "Then ") + shortName(p.next.road.name)
            p.current != null -> "Last road"
            else -> "To the finish"
        }
        return NavigationTemplate.Builder().setNavigationInfo(card).setActionStrip(actions.build()).setBackgroundColor(CarColor.PRIMARY)
            .apply { if (!p.arrived) setDestinationTravelEstimate(estimate(p.metersLeft, p.secondsLeft, after)) }.build()
    }

    private fun end() = Action.Builder().setFlags(Action.FLAG_IS_PERSISTENT).setIcon(Icons.Rounded.Close.forCar()).setOnClickListener(app::stopDriving).build()

    private fun step(now: Driving): Step? {
        val p = now.progress
        val turn = p.turn ?: return null
        // A long way to go: what matters is staying put.
        val road = p.current?.road?.takeIf { p.toTurn > 3200 }
        val type = if (road != null) Maneuver.TYPE_STRAIGHT else maneuver(turn.type)
        return Step.Builder(road?.let { "Stay on ${shortName(it.name)}" } ?: turnName(turn))
            .setManeuver(Maneuver.Builder(type).setIcon((if (road != null) Icons.Rounded.Straight else turnIcon(turn.type)).forCar()).build())
            .build()
    }

    private fun estimate(meters: Double, seconds: Double?, note: String? = null) =
        TravelEstimate.Builder(distance(meters), DateTimeWithZone.create(ZonedDateTime.now().plusSeconds((seconds ?: 0.0).toLong())))
            .apply { if (seconds != null) setRemainingTime(Duration.ofSeconds(seconds.toLong())) }
            .apply { if (note != null) setTripText(androidx.car.app.model.CarText.create(note)) }.build()
}

/** The same rounding as the phone. */
private fun distance(meters: Double): Distance {
    val miles = meters.coerceAtLeast(0.0) / METERS_PER_MILE
    return when {
        miles >= 9.95 -> Distance.create(miles.roundToInt().toDouble(), Distance.UNIT_MILES)
        miles >= 0.095 -> Distance.create((miles * 10).roundToInt() / 10.0, Distance.UNIT_MILES_P1)
        else -> Distance.create((meters.coerceAtLeast(0.0) * 3.28084 / 50).roundToInt() * 50.0, Distance.UNIT_FEET)
    }
}

/** Valhalla's turn number in Android Auto's words, for the truck's own dashboard. */
private fun maneuver(type: Int) = when (type) {
    1, 2, 3 -> Maneuver.TYPE_DEPART
    4 -> Maneuver.TYPE_DESTINATION
    5 -> Maneuver.TYPE_DESTINATION_RIGHT
    6 -> Maneuver.TYPE_DESTINATION_LEFT
    9 -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
    10 -> Maneuver.TYPE_TURN_NORMAL_RIGHT
    11 -> Maneuver.TYPE_TURN_SHARP_RIGHT
    12 -> Maneuver.TYPE_U_TURN_RIGHT
    13 -> Maneuver.TYPE_U_TURN_LEFT
    14 -> Maneuver.TYPE_TURN_SHARP_LEFT
    15 -> Maneuver.TYPE_TURN_NORMAL_LEFT
    16 -> Maneuver.TYPE_TURN_SLIGHT_LEFT
    18, 20, 23 -> Maneuver.TYPE_KEEP_RIGHT
    19, 21, 24 -> Maneuver.TYPE_KEEP_LEFT
    25 -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
    37 -> Maneuver.TYPE_MERGE_RIGHT
    38 -> Maneuver.TYPE_MERGE_LEFT
    26 -> Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
    27 -> Maneuver.TYPE_ROUNDABOUT_EXIT_CCW
    else -> Maneuver.TYPE_STRAIGHT
}
