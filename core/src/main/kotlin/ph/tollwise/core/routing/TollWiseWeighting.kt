package ph.tollwise.core.routing

import com.graphhopper.GHRequest
import com.graphhopper.GraphHopper
import com.graphhopper.util.Parameters
import com.graphhopper.routing.WeightingFactory
import com.graphhopper.routing.ev.BooleanEncodedValue
import com.graphhopper.routing.ev.DecimalEncodedValue
import com.graphhopper.routing.ev.EnumEncodedValue
import com.graphhopper.routing.ev.RoadClass
import com.graphhopper.routing.ev.Toll
import com.graphhopper.routing.ev.VehicleAccess
import com.graphhopper.routing.ev.VehicleSpeed
import com.graphhopper.routing.util.EncodingManager
import com.graphhopper.routing.weighting.Weighting
import com.graphhopper.util.EdgeIteratorState
import ph.tollwise.core.geo.LatLon

/**
 * Car weighting for the three [RouteProfile]s. It mirrors what GraphHopper's CustomWeighting computes:
 * weight = seconds / priority + distance * distanceInfluence.
 */
class TollWiseWeighting(
    private val profile: RouteProfile,
    em: EncodingManager,
    /** Expressways to stay off. Needs [edgeExpressways]; only possible without CH (LM routing). */
    avoid: Set<Expressway> = emptySet(),
    private val edgeExpressways: EdgeExpressways? = null,
    /**
     * Expressways to favour, to find an alternative through them: every other road weighs [PREFER_PENALTY] times
     * more. Weights only ever grow, so the landmarks (prepared for "fastest") stay valid lower bounds.
     */
    prefer: Set<Expressway> = emptySet(),
) : Weighting {

    /** Indexed by [Expressway.code]: true if edges of that expressway are blocked. Null when nothing is avoided. */
    private val blocked: BooleanArray? =
        if (avoid.isEmpty() || edgeExpressways == null) null
        else BooleanArray(256).also { b -> avoid.forEach { b[it.code] = true } }

    /** Indexed by [Expressway.code]: true for the favoured expressways. Null when nothing is preferred. */
    private val preferred: BooleanArray? =
        if (prefer.isEmpty() || edgeExpressways == null) null
        else BooleanArray(256).also { b -> prefer.forEach { b[it.code] = true } }

    private val access: BooleanEncodedValue = em.getBooleanEncodedValue(VehicleAccess.key("car"))
    private val speed: DecimalEncodedValue = em.getDecimalEncodedValue(VehicleSpeed.key("car"))
    private val roadClass: EnumEncodedValue<RoadClass> = em.getEnumEncodedValue(RoadClass.KEY, RoadClass::class.java)
    private val toll: EnumEncodedValue<Toll> = em.getEnumEncodedValue(Toll.KEY, Toll::class.java)
    private val maxSpeedKmh = speed.maxOrMaxStorableDecimal

    private fun priority(edge: EdgeIteratorState, reverse: Boolean): Double {
        val allowed = if (reverse) edge.getReverse(access) else edge.get(access)
        if (!allowed) return 0.0
        val rc = edge.get(roadClass)
        return when (profile) {
            RouteProfile.FASTEST -> 1.0
            // Make every road that isn't an expressway look slower, so routes stay on expressways longer
            // even when a surface road is marginally quicker.
            RouteProfile.EXPRESSWAY -> if (rc == RoadClass.MOTORWAY || rc == RoadClass.TRUNK) 1.0 else 0.75
            // Philippine expressways are tolled, and OSM toll tags are incomplete, so motorways are excluded too.
            RouteProfile.NO_TOLL -> if (edge.get(toll) == Toll.ALL || rc == RoadClass.MOTORWAY) 0.0 else 1.0
        }
    }

    private fun seconds(edge: EdgeIteratorState, reverse: Boolean): Double {
        val kmh = if (reverse) edge.getReverse(speed) else edge.get(speed)
        if (kmh <= 0.0) return Double.POSITIVE_INFINITY
        return edge.distance / kmh * SPEED_CONV
    }

    override fun calcMinWeightPerDistance(): Double = 1.0 / (maxSpeedKmh / SPEED_CONV) + DISTANCE_INFLUENCE

    override fun calcEdgeWeight(edge: EdgeIteratorState, reverse: Boolean): Double {
        // Virtual edges (the snapped start and end) have ids past the array: code 0, never blocked.
        val code = if (blocked != null || preferred != null) edgeExpressways!!.code(edge.edge) else 0
        if (blocked != null && blocked[code]) return Double.POSITIVE_INFINITY
        val prio = priority(edge, reverse)
        if (prio == 0.0) return Double.POSITIVE_INFINITY
        val s = seconds(edge, reverse)
        if (s.isInfinite()) return Double.POSITIVE_INFINITY
        val weight = s / prio + edge.distance * DISTANCE_INFLUENCE
        return if (preferred != null && !preferred[code]) weight * PREFER_PENALTY else weight
    }

    override fun calcEdgeMillis(edge: EdgeIteratorState, reverse: Boolean): Long =
        Math.round(seconds(edge, reverse) * 1000)

    override fun calcTurnWeight(inEdge: Int, viaNode: Int, outEdge: Int): Double = 0.0
    override fun calcTurnMillis(inEdge: Int, viaNode: Int, outEdge: Int): Long = 0
    override fun hasTurnCosts(): Boolean = false
    override fun getName(): String = NAME

    companion object {
        const val NAME = "tollwise"
        private const val SPEED_CONV = 3.6
        /** Seconds added per metre (70 s per km), matching GraphHopper's default car distance influence. */
        private const val DISTANCE_INFLUENCE = 70.0 / 1000.0
        /** How much heavier every road except the preferred expressways is, when some are preferred. */
        val PREFER_PENALTY = System.getProperty("tollwise.preferPenalty")?.toDoubleOrNull() ?: 2.0
    }
}

/**
 * Adds the avoid and prefer lists to a request. CH can only route with the weighting it was prepared for, so a request
 * that avoids or prefers anything turns CH off and runs on landmarks (LM) instead: slower (about a second), but
 * flexible.
 */
fun GHRequest.applyAvoid(avoid: Set<Expressway>, prefer: Set<Expressway> = emptySet()): GHRequest {
    if (avoid.isEmpty() && prefer.isEmpty()) return this
    putHint(Parameters.CH.DISABLE, true)
    if (avoid.isNotEmpty()) putHint(TollWiseHopper.AVOID_HINT, avoid.joinToString(",") { it.name })
    if (prefer.isNotEmpty()) putHint(TollWiseHopper.PREFER_HINT, prefer.joinToString(",") { it.name })
    return this
}

/** GraphHopper that uses [TollWiseWeighting] for every profile. Use this class on both the PC and the phone. */
open class TollWiseHopper : GraphHopper() {

    /** Per-edge expressway ids, loaded on first use. Null for a graph built before the file existed. */
    val edgeExpressways: EdgeExpressways? by lazy { EdgeExpressways.load(java.io.File(graphHopperLocation)) }

    /**
     * Where each expressway runs: one sample point per ~2 km grid cell its edges touch. Used to find the expressways
     * near a trip, which are worth trying as alternatives. Built on first use from the per-edge ids.
     */
    val expresswaySamples: Map<Expressway, List<LatLon>> by lazy {
        val edges = edgeExpressways ?: return@lazy emptyMap()
        val graph = baseGraph
        val na = graph.nodeAccess
        val cells = HashMap<Expressway, HashMap<Long, LatLon>>()
        for (id in 0 until minOf(edges.size, graph.edges)) {
            val e = edges[id] ?: continue
            val node = graph.getEdgeIteratorState(id, Int.MIN_VALUE).baseNode
            val lat = na.getLat(node)
            val lon = na.getLon(node)
            val key = (Math.floor(lat * 50).toLong() shl 32) xor (Math.floor(lon * 50).toLong() and 0xffffffffL)
            cells.getOrPut(e) { HashMap() }.putIfAbsent(key, LatLon(lat, lon))
        }
        cells.mapValues { it.value.values.toList() }
    }

    override fun createWeightingFactory(): WeightingFactory =
        WeightingFactory { profile, hints, _ ->
            val avoid = Expressway.parseList(hints.getString(AVOID_HINT, ""))
            val prefer = Expressway.parseList(hints.getString(PREFER_HINT, ""))
            TollWiseWeighting(RouteProfile.fromId(profile.name), encodingManager, avoid,
                if (avoid.isEmpty() && prefer.isEmpty()) null else edgeExpressways, prefer)
        }

    companion object {
        /** Request hint: comma-separated [Expressway] names to avoid. Set "ch.disable" too, so the request uses LM. */
        const val AVOID_HINT = "avoid_expressways"
        /** Request hint: comma-separated [Expressway] names to favour (see [TollWiseWeighting]). Needs LM too. */
        const val PREFER_HINT = "prefer_expressways"
    }

    /**
     * GraphHopper's own check rejects a profile that has a custom model with a non-custom weighting,
     * but its import step needs the (empty) custom model. Check what matters here instead.
     */
    override fun checkProfilesConsistency() {
        require(profiles.isNotEmpty()) { "There has to be at least one profile" }
        for (profile in profiles) {
            require(profile.weighting == TollWiseWeighting.NAME) { "Profile '${profile.name}' must use the tollwise weighting" }
            RouteProfile.fromId(profile.name)
        }
        for (ch in chPreparationHandler.chProfiles) {
            require(profiles.any { it.name == ch.profile }) { "CH profile references unknown profile '${ch.profile}'" }
        }
    }
}
