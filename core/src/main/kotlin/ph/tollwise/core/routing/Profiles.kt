package ph.tollwise.core.routing

import com.graphhopper.config.CHProfile
import com.graphhopper.config.LMProfile
import com.graphhopper.config.Profile

/**
 * The three routing profiles. The PC graph builder and the app must use exactly the same
 * definitions: GraphHopper refuses to load a graph whose profiles differ from the ones it was built with.
 * Every profile is prepared with Contraction Hierarchies (CH), so routing on the phone takes milliseconds.
 *
 * Profiles use [TollWiseWeighting], a hand-written weighting, not GraphHopper custom models. Custom models
 * are compiled to JVM bytecode at runtime (Janino), which Android cannot load.
 */
enum class RouteProfile(val id: String, val label: String) {
    FASTEST("fastest", "Fastest"),
    EXPRESSWAY("expressway", "Expressway"),
    NO_TOLL("no_toll", "No toll");

    companion object {
        fun fromId(id: String): RouteProfile =
            entries.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown profile '$id'")
    }
}

object Profiles {
    /** Encoded values stored in the graph. Changing this list means the graph must be rebuilt. */
    const val ENCODED_VALUES =
        "car_access, car_average_speed, road_class, road_class_link, road_environment, toll, max_speed"

    fun graphHopperProfiles(): List<Profile> =
        // Profile(name) starts with an empty custom model. GraphHopper's import reads it, so it stays;
        // TollWiseHopper relaxes the check that forbids a custom model on a non-custom weighting.
        RouteProfile.entries.map { Profile(it.id).setWeighting(TollWiseWeighting.NAME) }

    fun chProfiles(): List<CHProfile> = RouteProfile.entries.map { CHProfile(it.id) }

    /**
     * Landmarks (LM) for requests that can't use CH, i.e. routes that avoid an expressway.
     * One preparation (fastest) is shared by all profiles: that is valid because the other profiles only ever make
     * edges more expensive, never cheaper, so fastest-based estimates still never overestimate.
     */
    fun lmProfiles(): List<LMProfile> = RouteProfile.entries.map { p ->
        LMProfile(p.id).apply { if (p != RouteProfile.FASTEST) setPreparationProfile(RouteProfile.FASTEST.id) }
    }

    /** Fewer landmarks keep the LM data (nodes × landmarks × 4 bytes) small enough to ship in the APK. */
    const val LANDMARKS = 8
}
