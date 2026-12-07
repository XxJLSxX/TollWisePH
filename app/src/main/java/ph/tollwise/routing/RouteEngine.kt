package ph.tollwise.routing

import android.util.Log
import com.graphhopper.GHRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ph.tollwise.core.geo.LatLon
import ph.tollwise.core.nav.NavStep
import ph.tollwise.core.routing.Expressway
import ph.tollwise.core.routing.HopperFactory
import ph.tollwise.core.routing.ROUTE_PATH_DETAILS
import ph.tollwise.core.routing.RouteGeometry
import ph.tollwise.core.routing.RouteProfile
import ph.tollwise.core.routing.TollWiseHopper
import ph.tollwise.core.routing.applyAvoid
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
    /** Expressways in travel order, for the avoid chips. */
    val expressways: List<Expressway>,
    /** Turn-by-turn instructions. */
    val steps: List<NavStep>,
)

/** On-device routing with GraphHopper. The graph is memory-mapped, so loading is quick and uses little heap. */
class RouteEngine(private val graphDir: File) {
    private val mutex = Mutex()
    private var hopper: TollWiseHopper? = null

    /** False for a graph built before per-edge expressway ids existed: then nothing can be avoided. */
    val canAvoid: Boolean get() = hopper?.edgeExpressways != null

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
        warmUp()
    }

    /**
     * The first query on a fresh process is slow (class loading, JIT, memory-mapped pages faulting in).
     * A short throwaway route per profile right after loading moves that cost off the user's first search.
     */
    private suspend fun warmUp() = withContext(Dispatchers.Default) {
        val t0 = System.nanoTime()
        // Makati to Quezon City: short, but crosses the dense Metro Manila part of the graph.
        runCatching { route(LatLon(14.5547, 121.0244), LatLon(14.6760, 121.0437)) }
        Log.i(TAG, "Warm-up done in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    /**
     * Routes every profile (or only [only]) in parallel. With a non-empty [avoid] the requests skip CH and use
     * landmarks, which takes up to a few seconds on a phone instead of milliseconds.
     */
    suspend fun route(
        from: LatLon,
        to: LatLon,
        avoid: Set<Expressway> = emptySet(),
        only: RouteProfile? = null,
    ): List<RawRoute> = withContext(Dispatchers.Default) {
        val h = mutex.withLock { hopper } ?: error("Routing graph is not loaded")
        val t0 = System.nanoTime()
        val profiles = only?.let { listOf(it) } ?: RouteProfile.entries
        // The profiles are independent, and GraphHopper queries are thread-safe: run them in parallel.
        val routes = profiles.map { profile -> async { routeOne(h, profile, from, to, avoid) } }
            .awaitAll().filterNotNull()
        Log.i(TAG, "Routed ${routes.size} profiles in ${(System.nanoTime() - t0) / 1_000_000} ms" +
            if (avoid.isEmpty()) "" else " avoiding ${avoid.joinToString { it.label }}")
        merge(routes)
    }

    private fun routeOne(h: TollWiseHopper, profile: RouteProfile, from: LatLon, to: LatLon, avoid: Set<Expressway>): RawRoute? {
        val rsp = h.route(
            GHRequest(from.lat, from.lon, to.lat, to.lon)
                .setProfile(profile.id)
                .setLocale(Locale.ENGLISH)
                .setPathDetails(ROUTE_PATH_DETAILS)
                .applyAvoid(avoid)
        )
        if (rsp.hasErrors()) {
            Log.w(TAG, "${profile.id}: ${rsp.errors}")
            return null
        }
        val path = rsp.best
        val geometry = RouteGeometry.from(path, h.edgeExpressways)
        return RawRoute(
            profiles = listOf(profile),
            points = geometry.points,
            onTollRoad = geometry.onTollRoad,
            distanceM = path.distance,
            timeMs = path.time,
            roadRefs = path.pathDetails["street_ref"].orEmpty()
                .mapNotNull { (it.value as? String)?.takeIf(String::isNotBlank) }
                .distinct(),
            expressways = geometry.expressways,
            steps = geometry.steps,
        )
    }

    /** Merges profiles that found the same route, so the user doesn't see duplicate cards. */
    private fun merge(routes: List<RawRoute>): List<RawRoute> {
        val merged = mutableListOf<RawRoute>()
        for (r in routes) {
            val same = merged.indexOfFirst {
                // Same roads, within 0.5% (at least 100 m) and a minute: the same trip for the user,
                // even if a ramp or a service road differs.
                kotlin.math.abs(it.distanceM - r.distanceM) < maxOf(100.0, 0.005 * r.distanceM) &&
                    kotlin.math.abs(it.timeMs - r.timeMs) < 60_000 &&
                    it.roadRefs.toSet() == r.roadRefs.toSet()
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
