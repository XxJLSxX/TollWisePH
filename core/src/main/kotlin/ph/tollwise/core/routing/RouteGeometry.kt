package ph.tollwise.core.routing

import com.graphhopper.ResponsePath
import ph.tollwise.core.geo.LatLon

/** Path details to request with every route, so [RouteGeometry.from] can mark toll-road segments. */
val ROUTE_PATH_DETAILS = listOf("street_ref", "toll", "road_class")

/** A route's points, and for each segment (point i to i+1) whether it runs on a toll road. */
class RouteGeometry(val points: List<LatLon>, val onTollRoad: BooleanArray) {
    companion object {
        fun from(path: ResponsePath): RouteGeometry {
            val pl = path.points
            val points = List(pl.size()) { LatLon(pl.getLat(it), pl.getLon(it)) }
            val flags = BooleanArray((points.size - 1).coerceAtLeast(0))
            // Expressways are motorways; some tolled sections lack the motorway class but carry toll=yes.
            for (key in listOf("toll", "road_class")) {
                for (d in path.pathDetails[key].orEmpty()) {
                    val v = d.value?.toString()?.lowercase() ?: continue
                    if (v == "all" || v == "motorway") {
                        for (i in d.first until minOf(d.last, flags.size)) flags[i] = true
                    }
                }
            }
            return RouteGeometry(points, flags)
        }
    }
}
