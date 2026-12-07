package ph.tollwise.routing

import android.util.Log
import com.graphhopper.GHRequest
import com.graphhopper.GraphHopper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ph.tollwise.core.geo.LatLon
import ph.tollwise.core.routing.HopperFactory
import ph.tollwise.core.routing.ROUTE_PATH_DETAILS
import ph.tollwise.core.routing.RouteGeometry
import ph.tollwise.core.routing.RouteProfile
import java.io.File
import java.util.Locale

/** A route as GraphHopper returns it, before tolls are added. */
data class RawRoute(
    /** Profiles that produced this same route. Identical routes are merged ("Fastest · Expressway"). */
    val profiles: List<RouteProfile>,
    val points: List<LatLon>,
    /** Per segment (point i to i+1): on a toll road. Used to match toll plazas. */
    val onTollRoad: BooleanArray,
    val distanceM: Double,
    val timeMs: Long,
    /** Road refs in travel order, e.g. "E1", "AH26". */
    val roadRefs: List<String>,
)

/** On-device routing with GraphHopper. The graph is memory-mapped, so loading is quick and uses little heap. */
class RouteEngine(private val graphDir: File) {
    private val mutex = Mutex()
    private var hopper: GraphHopper? = null

    suspend fun load() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (hopper == null) {
                val t0 = System.nanoTime()
                val h = HopperFactory.create(graphDir, memoryMapped = true)
                check(h.load()) { "Routing graph not found in $graphDir" }
                hopper = h
                Log.i(TAG, "Graph loaded in ${(System.nanoTime() - t0) / 1_000_000} ms")
            }
        }
    }

    suspend fun route(from: LatLon, to: LatLon): List<RawRoute> = withContext(Dispatchers.Default) {
        val h = mutex.withLock { hopper } ?: error("Routing graph is not loaded")
        val t0 = System.nanoTime()
        val routes = RouteProfile.entries.mapNotNull { profile ->
            val rsp = h.route(
                GHRequest(from.lat, from.lon, to.lat, to.lon)
                    .setProfile(profile.id)
                    .setLocale(Locale.ENGLISH)
                    .setPathDetails(ROUTE_PATH_DETAILS)
            )
            if (rsp.hasErrors()) {
                Log.w(TAG, "${profile.id}: ${rsp.errors}")
                return@mapNotNull null
            }
            val path = rsp.best
            val geometry = RouteGeometry.from(path)
            RawRoute(
                profiles = listOf(profile),
                points = geometry.points,
                onTollRoad = geometry.onTollRoad,
                distanceM = path.distance,
                timeMs = path.time,
                roadRefs = path.pathDetails["street_ref"].orEmpty()
                    .mapNotNull { (it.value as? String)?.takeIf(String::isNotBlank) }
                    .distinct(),
            )
        }
        Log.i(TAG, "Routed ${routes.size} profiles in ${(System.nanoTime() - t0) / 1_000_000} ms")
        merge(routes)
    }

    /** Merges profiles that found the same route, so the user doesn't see duplicate cards. */
    private fun merge(routes: List<RawRoute>): List<RawRoute> {
        val merged = mutableListOf<RawRoute>()
        for (r in routes) {
            val same = merged.indexOfFirst {
                kotlin.math.abs(it.distanceM - r.distanceM) < 1.0 && kotlin.math.abs(it.timeMs - r.timeMs) < 1000
            }
            if (same >= 0) merged[same] = merged[same].copy(profiles = merged[same].profiles + r.profiles)
            else merged += r
        }
        return merged
    }

    private companion object {
        const val TAG = "RouteEngine"
    }
}
