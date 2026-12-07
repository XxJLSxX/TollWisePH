package ph.tollwise.core.routing

import com.graphhopper.GraphHopper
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

/**
 * Car weighting for the three [RouteProfile]s. It mirrors what GraphHopper's CustomWeighting computes:
 * weight = seconds / priority + distance * distanceInfluence.
 */
class TollWiseWeighting(private val profile: RouteProfile, em: EncodingManager) : Weighting {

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
        val prio = priority(edge, reverse)
        if (prio == 0.0) return Double.POSITIVE_INFINITY
        val s = seconds(edge, reverse)
        if (s.isInfinite()) return Double.POSITIVE_INFINITY
        return s / prio + edge.distance * DISTANCE_INFLUENCE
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
    }
}

/** GraphHopper that uses [TollWiseWeighting] for every profile. Use this class on both the PC and the phone. */
open class TollWiseHopper : GraphHopper() {
    override fun createWeightingFactory(): WeightingFactory =
        WeightingFactory { profile, _, _ -> TollWiseWeighting(RouteProfile.fromId(profile.name), encodingManager) }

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
