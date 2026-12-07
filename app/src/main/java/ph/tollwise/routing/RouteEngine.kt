package ph.tollwise.routing

import android.util.Log
import com.graphhopper.GHRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon
import ph.tollwise.core.nav.NavStep
import ph.tollwise.core.routing.Expressway
import ph.tollwise.core.routing.HopperFactory
import ph.tollwise.core.routing.ROUTE_PATH_DETAILS
import ph.tollwise.core.routing.RouteAlternatives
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
    /** Metres on each expressway (tolled ones only where tolled), to spot fees missing from the toll data. */
    val expresswayMetres: Map<Expressway, Double> = emptyMap(),
    /** Where the route is on EDSA, as metres from the start: first entry and last exit. Null if it isn't. */
    val edsaAlongM: ClosedFloatingPointRange<Double>? = null,
    /** For an alternative: the expressway it was found by favouring. A reroute favours it again. */
    val prefer: Set<Expressway> = emptySet(),
) {
    /** Tolled expressways in travel order, e.g. "Skyway → SLEX → MCX". */
    val via: String get() = expressways.filter { it.tolled }.joinToString(" → ") { it.label }
}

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
        prefer: Set<Expressway> = emptySet(),
    ): List<RawRoute> = withContext(Dispatchers.Default) {
        val h = mutex.withLock { hopper } ?: error("Routing graph is not loaded")
        val t0 = System.nanoTime()
        val profiles = only?.let { listOf(it) } ?: RouteProfile.entries
        // The profiles are independent, and GraphHopper queries are thread-safe: run them in parallel.
        val routes = profiles.map { profile -> async { routeOne(h, profile, from, to, avoid, prefer) } }
            .awaitAll().filterNotNull()
        Log.i(TAG, "Routed ${routes.size} profiles in ${(System.nanoTime() - t0) / 1_000_000} ms" +
            if (avoid.isEmpty()) "" else " avoiding ${avoid.joinToString { it.label }}")
        merge(routes)
    }

    /**
     * Extra options through other expressways near the trip (see [RouteAlternatives]), for example Skyway and SLEX
     * next to CAVITEX. Each try is an LM query, so this takes a few seconds on a phone: call it after showing [found].
     */
    suspend fun alternatives(from: LatLon, to: LatLon, avoid: Set<Expressway>, found: List<RawRoute>): List<RawRoute> =
        withContext(Dispatchers.Default) {
            val h = mutex.withLock { hopper } ?: return@withContext emptyList()
            if (found.isEmpty()) return@withContext emptyList()
            val t0 = System.nanoTime()
            val candidates = RouteAlternatives.candidates(h, from, to, avoid, found.flatMap { it.expressways }.toSet())
            val tries = candidates.map { e ->
                async { e to routeOne(h, RouteProfile.FASTEST, from, to, avoid, setOf(e)) }
            }.awaitAll()
            val fastestMs = found.minOf { it.timeMs }
            val seen = found.map { RouteAlternatives.key(it.expressways) }.toMutableSet()
            val out = mutableListOf<RawRoute>()
            for ((e, r) in tries) {
                if (r == null || e !in r.expressways || RouteAlternatives.tooSlow(r.timeMs, fastestMs)) continue
                if (!seen.add(RouteAlternatives.key(r.expressways))) continue
                out += r
            }
            Log.i(TAG, "Alternatives: tried ${candidates.joinToString { it.label }}, kept ${out.size} " +
                "in ${(System.nanoTime() - t0) / 1_000_000} ms")
            out.sortedBy { it.timeMs }.take(RouteAlternatives.MAX_EXTRA)
        }

    private fun routeOne(
        h: TollWiseHopper,
        profile: RouteProfile,
        from: LatLon,
        to: LatLon,
        avoid: Set<Expressway>,
        prefer: Set<Expressway> = emptySet(),
    ): RawRoute? {
        val rsp = h.route(
            GHRequest(from.lat, from.lon, to.lat, to.lon)
                .setProfile(profile.id)
                .setLocale(Locale.ENGLISH)
                .setPathDetails(ROUTE_PATH_DETAILS)
                .applyAvoid(avoid, prefer)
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
            expresswayMetres = geometry.expresswayMetres,
            edsaAlongM = edsaRange(geometry),
            prefer = prefer,
        )
    }

    private fun edsaRange(g: RouteGeometry): ClosedFloatingPointRange<Double>? {
        var along = 0.0
        var first = -1.0
        var last = -1.0
        for (i in g.expresswayCodes.indices) {
            val d = Geo.distanceM(g.points[i], g.points[i + 1])
            if (g.expresswayCodes[i].toInt() == Expressway.EDSA.code) {
                if (first < 0) first = along
                last = along + d
            }
            along += d
        }
        return if (first < 0) null else first..last
    }

    /** Merges profiles that found the same route, so the user doesn't see duplicate cards. */
    private fun merge(routes: List<RawRoute>): List<RawRoute> {
        val merged = mutableListOf<RawRoute>()
        for (r in routes) {
            val same = merged.indexOfFirst {
                // Same tolled expressways, within 2% (at least 100 m) and a minute: the same trip for the user,
                // even if a few city streets differ.
                kotlin.math.abs(it.distanceM - r.distanceM) < maxOf(100.0, 0.02 * r.distanceM) &&
                    kotlin.math.abs(it.timeMs - r.timeMs) < 60_000 &&
                    RouteAlternatives.key(it.expressways) == RouteAlternatives.key(r.expressways) && it.prefer == r.prefer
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
