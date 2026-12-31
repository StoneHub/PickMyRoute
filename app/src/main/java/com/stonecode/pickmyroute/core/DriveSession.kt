package com.stonecode.pickmyroute.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class Driving(
    val drive: Drive,
    val route: Route,
    val progress: Progress,
    val fix: Fix? = null,
    val totalRoads: Int = drive.roads.size,
    val replanning: Boolean = false,
    val trouble: String? = null,
)

/**
 * One drive, from Drive to the finish.
 *
 * The rule: a connecting road is ours to change, a picked road is not. Leave a connecting road and we
 * quietly find another way to the next picked road. Leave a picked road and the driver decides.
 */
class DriveSession(
    private val planner: Planner,
    private val scope: CoroutineScope,
    private val online: () -> Boolean = { true },
    private val say: (String) -> Unit,
) {
    private val _state = MutableStateFlow<Driving?>(null)
    val state: StateFlow<Driving?> = _state.asStateFlow()
    private val retryLock = Any()
    @Volatile private var follower: Follower? = null
    private var job: Job? = null
    private var lastTry = 0L
    private var consecutiveFailures = 0
    private var wasOffline = false
    private var toldAstray = false

    fun start(drive: Drive, route: Route) {
        job?.cancel()
        val f = Follower(route)
        follower = f
        synchronized(retryLock) {
            lastTry = 0L
            consecutiveFailures = 0
            wasOffline = false
        }
        toldAstray = false
        _state.value = Driving(drive, route, f.progress)
    }

    fun stop() {
        job?.cancel()
        follower = null
        synchronized(retryLock) {
            lastTry = 0L
            consecutiveFailures = 0
            wasOffline = false
        }
        _state.value = null
    }

    fun onFix(fix: Fix) {
        val f = follower ?: return
        val words = f.update(fix)
        _state.update { it?.copy(progress = f.progress, fix = fix, trouble = if (f.progress.astray == null) null else it.trouble) }
        val astray = f.progress.astray
        if (astray == null) {
            toldAstray = false
            synchronized(retryLock) {
                lastTry = 0L
                consecutiveFailures = 0
                wasOffline = false
            }
            words?.let(say)
        } else if (astray.road != null) {
            if (!toldAstray) say("You're off ${astray.road.name}.")
            toldAstray = true
        } else if (job?.isActive != true) {
            if (!online()) {
                synchronized(retryLock) { wasOffline = true }
                _state.update { it?.copy(trouble = it.trouble ?: NO_SIGNAL_MESSAGE) }
                return
            }
            val shouldReplan = synchronized(retryLock) {
                val recoveredSignal = wasOffline
                if (recoveredSignal) {
                    wasOffline = false
                    consecutiveFailures = 0
                }
                val waitMillis = retryDelayMillis(consecutiveFailures)
                val readyAfterRecovery = recoveredSignal && (lastTry == 0L || fix.millis - lastTry >= RETRY_MILLIS)
                readyAfterRecovery || fix.millis - lastTry > waitMillis
            }
            if (shouldReplan) {
                replan(keepCurrent = true)
            }
        }
    }

    /** Back to the picked road. No heading, because the way back is usually behind you. */
    fun takeMeBack() {
        synchronized(retryLock) { consecutiveFailures = 0 }
        replan(keepCurrent = true, turnAround = true)
    }

    /** Drop the road we left, or the next one, and carry on with the rest. */
    fun skipRoad() {
        synchronized(retryLock) { consecutiveFailures = 0 }
        replan(keepCurrent = false)
    }

    private fun replan(keepCurrent: Boolean, turnAround: Boolean = false) {
        val now = _state.value ?: return
        val fix = now.fix ?: return
        val left = remaining(now, keepCurrent)
        val goesOn = now.drive.finish != null || now.drive.loop
        // Skipped the last road and there was nowhere else to be.
        if (left.isEmpty() && !goesOn && !keepCurrent) return stop()
        if (!online()) {
            synchronized(retryLock) { wasOffline = true }
            _state.update { it?.copy(replanning = false, trouble = NO_SIGNAL_MESSAGE) }
            return
        }
        synchronized(retryLock) { lastTry = fix.millis }
        val finish = now.route.line.points.last()
        job?.cancel()
        job = scope.launch {
            _state.update { it?.copy(replanning = true) }
            try {
                val end = if (goesOn || left.isEmpty()) finish else null
                val route = planner.plan(fix.at, left, end, fix.bearing.takeIf { fix.speed > 3 && !turnAround })
                currentCoroutineContext().ensureActive()
                val f = Follower(route)
                follower = f
                toldAstray = false
                synchronized(retryLock) {
                    consecutiveFailures = 0
                    wasOffline = false
                }
                _state.update { it?.copy(route = route, progress = f.progress, replanning = false, trouble = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                synchronized(retryLock) { consecutiveFailures++ }
                _state.update { it?.copy(replanning = false, trouble = e.message ?: "Couldn't find a way") }
            }
        }
    }

    companion object {
        internal const val RETRY_MILLIS = 15_000L
        internal const val MAX_RETRY_MILLIS = 60_000L
        internal const val NO_SIGNAL_MESSAGE = "Finding a new route needs a signal"

        /** Exponential backoff (15 s -> 30 s -> 60 s cap) for dead-zone replans. */
        internal fun retryDelayMillis(consecutiveFailures: Int): Long {
            val shift = consecutiveFailures.coerceIn(0, 3)
            return minOf(RETRY_MILLIS shl shift, MAX_RETRY_MILLIS)
        }

        /** The picked roads still to drive, with the current one cut to the part that's left. */
        internal fun remaining(now: Driving, keepCurrent: Boolean): List<Stretch> {
            // Rejoin at the closest spot just ahead of where we left, not at the exact spot behind it.
            val at = now.progress.at.let { left ->
                if (now.progress.astray == null || now.fix == null) return@let left
                val line = now.route.line
                line.nearest(now.fix.at, left, minOf(line.length, left + METERS_PER_MILE)).at
            }
            val ahead = now.route.roads.filter { it.to - 30 > at }.mapNotNull { span ->
                if (at <= span.from) return@mapNotNull span.road
                val line = Line(span.road.points)
                val here = line.nearest(now.route.line.pointAt(at)).at
                span.road.copy(points = line.slice(here, line.length)).takeIf { line.length - here > 100 }
            }
            return if (keepCurrent) ahead else ahead.drop(1)
        }
    }
}
