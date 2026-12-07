package ph.tollwise.core.routing

import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon

/**
 * More route options than the three profiles give. The profiles often agree (all take CAVITEX to Imus, say), while a
 * driver may also go by Skyway and SLEX. So for each tolled expressway near the trip, a route that favours it is
 * tried ([TollWiseWeighting] prefer); the ones that really use it, are not much slower and take a new combination of
 * expressways are offered too.
 */
object RouteAlternatives {
    /** At most this many extra options. */
    const val MAX_EXTRA = 4

    /** An expressway is near the trip if going there is at most this much longer than the straight line, plus [SLACK_M]. */
    private const val DETOUR = 1.3
    private const val SLACK_M = 5_000.0

    /**
     * Along the trip's direction, the stretch of an expressway near the trip must cover at least this share of the
     * trip (and [MIN_PROGRESS_M]): Skyway helps from Makati to Alabang, not from Makati to Baguio, although it starts
     * close by.
     */
    private const val MIN_PROGRESS_SHARE = 0.15
    private const val MIN_PROGRESS_M = 3_000.0

    /** At most this many expressways are tried, the ones covering most of the trip first. */
    const val MAX_CANDIDATES = 6

    /** An alternative may take at most this much longer than the fastest route (factor and minutes). */
    private const val MAX_TIME_FACTOR = 1.5
    private const val MAX_EXTRA_MS = 15 * 60_000L

    /**
     * Tolled expressways worth trying: not switched off ([avoid]), not already used by the routes found ([used]),
     * near the trip and heading the same way.
     */
    fun candidates(
        hopper: TollWiseHopper,
        from: LatLon,
        to: LatLon,
        avoid: Set<Expressway>,
        used: Set<Expressway> = emptySet(),
    ): List<Expressway> {
        val direct = Geo.distanceM(from, to)
        val limit = direct * DETOUR + SLACK_M
        // A flat projection around the start is plenty for "how far along the trip is this point".
        val cosLat = Math.cos(Math.toRadians(from.lat))
        fun x(p: LatLon) = (p.lon - from.lon) * cosLat * 111_320.0
        fun y(p: LatLon) = (p.lat - from.lat) * 110_540.0
        val dx = x(to) / direct
        val dy = y(to) / direct
        val needed = maxOf(MIN_PROGRESS_M, direct * MIN_PROGRESS_SHARE)
        return hopper.expresswaySamples
            .filterKeys { it.tolled && it !in avoid && it !in used }
            .mapValues { (_, samples) ->
                val along = samples
                    .filter { Geo.distanceM(from, it) + Geo.distanceM(it, to) <= limit }
                    .map { x(it) * dx + y(it) * dy }
                    .filter { it in 0.0..direct }
                if (along.isEmpty()) 0.0 else along.max() - along.min()
            }
            .filterValues { it >= needed }
            .entries.sortedByDescending { it.value }
            .take(MAX_CANDIDATES)
            .map { it.key }
    }

    /** Too slow to offer next to the fastest route. */
    fun tooSlow(timeMs: Long, fastestMs: Long): Boolean =
        timeMs > minOf((fastestMs * MAX_TIME_FACTOR).toLong(), fastestMs + MAX_EXTRA_MS).coerceAtLeast(fastestMs + 5 * 60_000L)

    /** What makes two options different for the driver: the tolled expressways they use. */
    fun key(expressways: Collection<Expressway>): Set<Expressway> = expressways.filter { it.tolled }.toSet()
}
