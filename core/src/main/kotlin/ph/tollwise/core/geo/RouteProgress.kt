package ph.tollwise.core.geo

/** Where the user is relative to a route polyline. */
data class Progress(
    /** Metres travelled along the route to the point nearest the user. */
    val alongM: Double,
    /** Distance from the user to the route, used to detect that they left it. */
    val offRouteM: Double,
)

/** Projects positions onto a route. The cumulative distances are computed once per route. */
class RouteProgress(private val route: List<LatLon>) {
    private val cumulative = DoubleArray(route.size).also {
        for (i in 1 until route.size) it[i] = it[i - 1] + Geo.distanceM(route[i - 1], route[i])
    }

    val lengthM: Double get() = cumulative.lastOrNull() ?: 0.0

    /**
     * The part of the route already driven: the points up to [alongM], ending at the exact spot.
     * Its segment k lies on route segment k (the last one only partly), so per-segment flags can be copied for
     * k in 0 until [Driven.segments].
     */
    fun driven(alongM: Double): Driven {
        if (route.isEmpty()) return Driven(emptyList(), 0)
        val i = cumulative.indexOfFirst { it > alongM }
        if (i <= 0) return if (i == 0) Driven(listOf(route[0]), 0) else Driven(route, route.size - 1)
        val t = (alongM - cumulative[i - 1]) / (cumulative[i] - cumulative[i - 1])
        val a = route[i - 1]
        val b = route[i]
        val end = LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
        return Driven(route.subList(0, i) + end, i)
    }

    data class Driven(val points: List<LatLon>, val segments: Int)

    /**
     * Projects [position] onto the route. [hintAlongM] is the previous progress: only segments from about
     * 200 m before it are searched, so a route that passes the same place twice (a U-turn, a loop) doesn't jump back.
     */
    fun locate(position: LatLon, hintAlongM: Double = 0.0): Progress {
        if (route.size < 2) return Progress(0.0, route.firstOrNull()?.let { Geo.distanceM(it, position) } ?: 0.0)
        val minAlong = (hintAlongM - 200.0).coerceAtLeast(0.0)
        var best = Double.MAX_VALUE
        var bestAlong = 0.0
        for (i in 0 until route.size - 1) {
            if (cumulative[i + 1] < minAlong) continue
            val (d, t) = Geo.distanceToSegmentM(position, route[i], route[i + 1])
            if (d < best) {
                best = d
                bestAlong = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
            }
        }
        return Progress(bestAlong, best)
    }
}
