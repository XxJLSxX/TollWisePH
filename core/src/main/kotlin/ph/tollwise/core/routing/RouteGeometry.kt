package ph.tollwise.core.routing

import com.graphhopper.ResponsePath
import com.graphhopper.util.Instruction
import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon
import ph.tollwise.core.nav.NavStep
import ph.tollwise.core.nav.Maneuver

/** Path details to request with every route, so [RouteGeometry.from] can mark toll roads and expressways. */
val ROUTE_PATH_DETAILS = listOf("street_ref", "toll", "road_class", "edge_id")

/**
 * A route's points and, per segment (point i to i+1), whether it runs on a toll road and on which [Expressway].
 * Also the turn-by-turn [steps], whose point indices refer to [points].
 */
class RouteGeometry(
    val points: List<LatLon>,
    val onTollRoad: BooleanArray,
    /** [Expressway.code] per segment, 0 where the segment isn't on a known expressway. */
    val expresswayCodes: ByteArray,
    val steps: List<NavStep>,
) {
    /** Expressways in the order the route uses them. */
    val expressways: List<Expressway>
        get() = expresswayCodes.asSequence().map { it.toInt() }.filter { it != 0 }.distinct()
            .mapNotNull { Expressway.fromCode(it) }.toList()

    /**
     * Metres driven on each road of [Expressway]. Tolled expressways count only where the segment is on a toll road:
     * some stretches named "South Luzon Expressway" are free.
     */
    val expresswayMetres: Map<Expressway, Double>
        get() {
            val out = HashMap<Expressway, Double>()
            for (i in expresswayCodes.indices) {
                val e = Expressway.fromCode(expresswayCodes[i].toInt()) ?: continue
                if (e.tolled && !onTollRoad[i]) continue
                out[e] = (out[e] ?: 0.0) + Geo.distanceM(points[i], points[i + 1])
            }
            return out
        }

    companion object {
        fun from(path: ResponsePath, edges: EdgeExpressways? = null): RouteGeometry {
            val pl = path.points
            val points = List(pl.size()) { LatLon(pl.getLat(it), pl.getLon(it)) }
            val segments = (points.size - 1).coerceAtLeast(0)
            val flags = BooleanArray(segments)
            // Expressways are motorways; some tolled sections lack the motorway class but carry toll=yes.
            for (key in listOf("toll", "road_class")) {
                for (d in path.pathDetails[key].orEmpty()) {
                    val v = d.value?.toString()?.lowercase() ?: continue
                    if (v == "all" || v == "motorway") {
                        for (i in d.first until minOf(d.last, segments)) flags[i] = true
                    }
                }
            }
            val codes = ByteArray(segments)
            if (edges != null) {
                for (d in path.pathDetails["edge_id"].orEmpty()) {
                    val code = (d.value as? Number)?.let { edges.code(it.toInt()) } ?: 0
                    if (code != 0) for (i in d.first until minOf(d.last, segments)) codes[i] = code.toByte()
                }
            }
            return RouteGeometry(points, flags, codes, steps(path, codes, flags))
        }

        /** GraphHopper's instructions, as steps that start at a point index of the route. */
        private fun steps(path: ResponsePath, codes: ByteArray, onToll: BooleanArray): List<NavStep> {
            val instructions = path.instructions ?: return emptyList()
            val tr = instructions.tr
            val out = mutableListOf<NavStep>()
            var index = 0
            for (ins in instructions) {
                val start = index
                val end = (index + ins.length).coerceAtMost(onToll.size)
                // Mark the step during which the route gets onto a toll road (the toll section usually starts at a
                // plaza partway along the ramp), so the guidance can say so.
                val tollStart = (start until end).firstOrNull { onToll[it] && (it == 0 || !onToll[it - 1]) }
                var text = ins.getTurnDescription(tr).replaceFirstChar { it.uppercase() }
                if (tollStart != null && ins.sign != Instruction.FINISH) {
                    val expressway = (tollStart until end).asSequence()
                        .mapNotNull { Expressway.fromCode(codes.getOrNull(it)?.toInt() ?: 0) }.firstOrNull { it.tolled }
                    text += if (expressway != null) " (${expressway.label}, toll)" else " (toll road)"
                }
                out += NavStep(
                    maneuver = Maneuver.fromSign(ins.sign),
                    text = text,
                    street = ins.name.orEmpty(),
                    pointIndex = index,
                    distanceM = ins.distance,
                    timeMs = ins.time,
                    onExpressway = start < onToll.size && onToll[start],
                )
                // An instruction's points run from its maneuver up to (not including) the next maneuver.
                index += ins.length
            }
            return out
        }
    }
}
