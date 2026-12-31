package com.stonecode.pickmyroute.data

import android.content.Context
import android.os.SystemClock
import com.stonecode.pickmyroute.core.Line
import com.stonecode.pickmyroute.core.simplify
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.NonCancellable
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
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val manager by lazy { OfflineManager.getInstance(context) }

    /**
     * Saves every look in [styles] sequentially so shared vector tiles are fetched once and served
     * from MapLibre's local tile cache for the second style. Replaces previous regions only after
     * the new download succeeds so a failed re-save never wipes an already-downloaded offline map.
     */
    suspend fun save(driveId: String, route: Line, styles: List<String>, onProgress: (Int) -> Unit) {
        if (styles.isEmpty()) return
        if (!online()) throw IllegalStateException("Saving a map needs a signal")
        val previousRegions = regionsFor(driveId)
        val createdRegions = mutableListOf<OfflineRegion>()
        try {
            styles.forEachIndexed { i, style ->
                val region = createRegion(driveId, route, style)
                createdRegions += region
                downloadRegion(region) { percent ->
                    onProgress((100 * i + percent.coerceIn(0, 100)) / styles.size)
                }
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) { deleteRegions(createdRegions) }
            throw e
        }
        deleteRegions(previousRegions)
    }

    private suspend fun createRegion(driveId: String, route: Line, style: String): OfflineRegion {
        val shape = LineString.fromLngLats(simplify(route.points, 100.0).map { Point.fromLngLat(it.lon, it.lat) })
        val density = context.resources.displayMetrics.density
        val area = OfflineGeometryRegionDefinition(style, shape, 6.0, 14.0, density)
        return suspendCancellableCoroutine { done ->
            manager.createOfflineRegion(
                area, driveId.toByteArray(),
                object : OfflineManager.CreateOfflineRegionCallback {
                    override fun onCreate(offlineRegion: OfflineRegion) = done.resume(offlineRegion)
                    override fun onError(error: String) = done.resumeWithException(IllegalStateException(error))
                },
            )
        }
    }

    private suspend fun downloadRegion(region: OfflineRegion, onProgress: (Int) -> Unit) {
        suspendCancellableCoroutine { done ->
            var lastCompleted = 0L
            var lastProgressAt = nowMillis()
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
                        lastProgressAt = nowMillis()
                    }
                    if (status.completedResourceSize > MOST_BYTES || status.completedTileCount > MOST_TILES) return finish("This drive is too long to save in one go")
                    if (status.requiredResourceCount > 0) {
                        onProgress((100 * status.completedResourceCount / status.requiredResourceCount).toInt())
                    }
                    if (status.isComplete) finish(null)
                }

                override fun onError(error: OfflineRegionError) {
                    val terminal = offlineErrorMessage(
                        reason = error.reason,
                        message = error.message,
                        stalledMillis = (nowMillis() - lastProgressAt).coerceAtLeast(0L),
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
        deleteRegions(regionsFor(driveId))
    }

    private suspend fun regionsFor(driveId: String): List<OfflineRegion> = suspendCancellableCoroutine { done ->
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) =
                done.resume(offlineRegions.orEmpty().filter { it.metadata.decodeToString() == driveId })

            override fun onError(error: String) = done.resume(emptyList())
        })
    }

    private suspend fun deleteRegions(regions: List<OfflineRegion>) {
        for (region in regions) suspendCancellableCoroutine { done ->
            region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() = done.resume(Unit)
                override fun onError(error: String) = done.resume(Unit)
            })
        }
    }

    internal companion object {
        const val MOST_TILES = 3000L
        const val MOST_BYTES = 50_000_000L
        const val STALL_TIMEOUT_MILLIS = 45_000L
        const val REASON_RATE_LIMIT = "REASON_RATE_LIMIT"

        /**
         * Returns a user-facing error only when a tile failure is truly terminal (`REASON_OTHER`),
         * the device lost connectivity, or retryable errors (`CONNECTION`, `SERVER`, rate limit)
         * stall download progress past [STALL_TIMEOUT_MILLIS]. `REASON_NOT_FOUND` is skipped by MapLibre.
         */
        internal fun offlineErrorMessage(
            reason: String,
            message: String,
            stalledMillis: Long,
            isOnline: Boolean,
        ): String? = when (reason) {
            OfflineRegionError.REASON_NOT_FOUND -> null
            OfflineRegionError.REASON_CONNECTION,
            OfflineRegionError.REASON_SERVER,
            REASON_RATE_LIMIT -> when {
                !isOnline -> "Saving a map needs a signal"
                stalledMillis >= STALL_TIMEOUT_MILLIS ->
                    if (reason == OfflineRegionError.REASON_CONNECTION) {
                        "Lost connection while saving the map"
                    } else {
                        "The map server took too long to respond"
                    }
                else -> null
            }
            else -> message.ifBlank { "Couldn't save the map" }
        }
    }
}
