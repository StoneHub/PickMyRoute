package com.stonecode.pickmyroute.data

import android.content.Context
import com.stonecode.pickmyroute.core.Line
import com.stonecode.pickmyroute.core.simplify
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.maplibre.android.offline.OfflineGeometryRegionDefinition
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Keeps the map along one drive on the phone.
 *
 * OpenFreeMap allows this when the driver asks for it, up to 3,000 tiles and 50 MB a time, through MapLibre's
 * own downloader. A day's drive is a few hundred tiles; the limits below stop anything bigger.
 */
class OfflineMap(
    private val context: Context,
    private val online: () -> Boolean = { true },
) {
    private val manager by lazy { OfflineManager.getInstance(context) }

    /** Saves every look in [styles] concurrently, so day and night share cached tiles cleanly. */
    suspend fun save(driveId: String, route: Line, styles: List<String>, onProgress: (Int) -> Unit) {
        if (styles.isEmpty()) return
        if (!online()) throw IllegalStateException("Saving a map needs a signal")
        remove(driveId)
        val perStyle = AtomicIntegerArray(styles.size)
        try {
            coroutineScope {
                styles.mapIndexed { i, style ->
                    async {
                        saveOne(driveId, route, style) { percent ->
                            perStyle.set(i, percent.coerceIn(0, 100))
                            var sum = 0
                            for (idx in 0 until styles.size) sum += perStyle.get(idx)
                            onProgress(sum / styles.size)
                        }
                    }
                }.awaitAll()
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) { remove(driveId) }
            throw e
        }
    }

    private suspend fun saveOne(driveId: String, route: Line, style: String, onProgress: (Int) -> Unit) {
        val shape = LineString.fromLngLats(simplify(route.points, 100.0).map { Point.fromLngLat(it.lon, it.lat) })
        val density = context.resources.displayMetrics.density
        val area = OfflineGeometryRegionDefinition(style, shape, 6.0, 14.0, density)
        val region = suspendCancellableCoroutine { done ->
            manager.createOfflineRegion(
                area, driveId.toByteArray(),
                object : OfflineManager.CreateOfflineRegionCallback {
                    override fun onCreate(offlineRegion: OfflineRegion) = done.resume(offlineRegion)
                    override fun onError(error: String) = done.resumeWithException(IllegalStateException(error))
                },
            )
        }
        suspendCancellableCoroutine { done ->
            var lastCompleted = 0L
            var connectionErrors = 0
            fun finish(problem: String?) {
                region.setObserver(null)
                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                if (!done.isActive) return
                if (problem == null) done.resume(Unit) else done.resumeWithException(IllegalStateException(problem))
            }
            region.setObserver(object : OfflineRegion.OfflineRegionObserver {
                override fun onStatusChanged(status: OfflineRegionStatus) {
                    if (status.completedResourceCount > lastCompleted) {
                        lastCompleted = status.completedResourceCount
                        connectionErrors = 0
                    }
                    if (status.completedResourceSize > MOST_BYTES || status.completedTileCount > MOST_TILES) return finish("This drive is too long to save in one go")
                    if (status.requiredResourceCount > 0) {
                        onProgress((100 * status.completedResourceCount / status.requiredResourceCount).toInt())
                    }
                    if (status.isComplete) finish(null)
                }

                override fun onError(error: OfflineRegionError) {
                    if (error.reason == OfflineRegionError.REASON_CONNECTION) connectionErrors++
                    val terminal = offlineErrorMessage(
                        reason = error.reason,
                        message = error.message,
                        consecutiveConnectionErrors = connectionErrors,
                        isOnline = online(),
                    )
                    if (terminal != null) finish(terminal)
                }

                override fun mapboxTileCountLimitExceeded(limit: Long) = finish("This drive is too long to save in one go")
            })
            region.setDownloadState(OfflineRegion.STATE_ACTIVE)
            done.invokeOnCancellation {
                region.setObserver(null)
                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
            }
        }
    }

    suspend fun remove(driveId: String) {
        val old = suspendCancellableCoroutine { done ->
            manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) =
                    done.resume(offlineRegions.orEmpty().filter { it.metadata.decodeToString() == driveId })

                override fun onError(error: String) = done.resume(emptyList())
            })
        }
        for (region in old) suspendCancellableCoroutine { done ->
            region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() = done.resume(Unit)
                override fun onError(error: String) = done.resume(Unit)
            })
        }
    }

    internal companion object {
        const val MOST_TILES = 3000L
        const val MOST_BYTES = 50_000_000L
        const val MAX_CONNECTION_ERRORS = 3

        /** Returns a user-facing error when a tile failure is terminal or repeated connection retries are exhausted. */
        internal fun offlineErrorMessage(
            reason: String,
            message: String,
            consecutiveConnectionErrors: Int,
            isOnline: Boolean,
        ): String? = when (reason) {
            OfflineRegionError.REASON_CONNECTION -> when {
                !isOnline -> "Saving a map needs a signal"
                consecutiveConnectionErrors >= MAX_CONNECTION_ERRORS -> "Lost connection while saving the map"
                else -> null
            }
            OfflineRegionError.REASON_NOT_FOUND -> "Some map tiles aren't available right now"
            OfflineRegionError.REASON_SERVER -> "The map server had a problem"
            else -> message.ifBlank { "Couldn't save the map" }
        }
    }
}
