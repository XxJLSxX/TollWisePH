package ph.tollwise.core.nav

import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** What to do at a step, independent of GraphHopper so the app can pick an arrow. */
enum class Maneuver {
    DEPART, CONTINUE, SLIGHT_LEFT, LEFT, SHARP_LEFT, SLIGHT_RIGHT, RIGHT, SHARP_RIGHT,
    KEEP_LEFT, KEEP_RIGHT, U_TURN, ROUNDABOUT, ARRIVE, OTHER;

    companion object {
        /** GraphHopper `Instruction` sign values. */
        fun fromSign(sign: Int): Maneuver = when (sign) {
            0 -> CONTINUE
            -1 -> SLIGHT_LEFT
            -2 -> LEFT
            -3 -> SHARP_LEFT
            1 -> SLIGHT_RIGHT
            2 -> RIGHT
            3 -> SHARP_RIGHT
            -7 -> KEEP_LEFT
            7 -> KEEP_RIGHT
            -98, -8, 8 -> U_TURN
            6, -6 -> ROUNDABOUT
            4, 5 -> ARRIVE
            else -> OTHER
        }
    }
}

/** One turn-by-turn instruction. It starts at route point [pointIndex] and covers [distanceM] to the next one. */
data class NavStep(
    val maneuver: Maneuver,
    /** Full instruction, e.g. "Turn left onto EDSA". */
    val text: String,
    val street: String,
    val pointIndex: Int,
    val distanceM: Double,
    val timeMs: Long,
    /** True if the step starts on a toll road / expressway: announcements then come earlier. */
    val onExpressway: Boolean,
)

/** Where the driver is in the step list. */
data class NavStatus(
    /** The maneuver being approached, or null after the last one. */
    val next: NavStep?,
    val nextInM: Double,
    /** The maneuver after [next], for a "Then …" hint when they are close together. */
    val then: NavStep?,
    val remainingM: Double,
    /** From the per-step times, so slow city streets and fast expressways are weighted correctly. */
    val remainingMs: Long,
    /** Direction of travel along the route here, degrees clockwise from north. */
    val routeBearing: Double,
)

/**
 * Turn-by-turn state for one route: maps "metres travelled along the route" to the next maneuver, and decides
 * when to speak. Pure Kotlin so it can be unit-tested; the app feeds it the along-route distance from RouteProgress.
 */
class NavGuide(private val points: List<LatLon>, val steps: List<NavStep>) {
    private val cumulative = DoubleArray(points.size).also {
        for (i in 1 until points.size) it[i] = it[i - 1] + Geo.distanceM(points[i - 1], points[i])
    }
    private val stepStart = DoubleArray(steps.size) { cumulative[steps[it].pointIndex.coerceIn(0, points.size - 1)] }

    val lengthM: Double get() = cumulative.lastOrNull() ?: 0.0

    /** Announcements already made, as step index × stage, so each one is spoken once. */
    private val spoken = HashSet<Long>()

    fun status(alongM: Double): NavStatus {
        // The next maneuver is the first step that starts ahead of the driver (step 0 is the departure).
        val nextIdx = steps.indices.firstOrNull { it > 0 && stepStart[it] > alongM + 1.0 } ?: -1
        val current = if (nextIdx == -1) steps.lastIndex else nextIdx - 1
        val next = steps.getOrNull(nextIdx)
        val nextIn = if (next != null) stepStart[nextIdx] - alongM else (lengthM - alongM).coerceAtLeast(0.0)
        var remainingMs = 0L
        if (current >= 0) {
            val s = steps[current]
            val left = (stepEnd(current) - alongM).coerceAtLeast(0.0)
            remainingMs += if (s.distanceM > 0) (s.timeMs * (left / s.distanceM).coerceAtMost(1.0)).toLong() else 0L
            for (i in current + 1 until steps.size) remainingMs += steps[i].timeMs
        }
        return NavStatus(
            next = next,
            nextInM = nextIn,
            then = steps.getOrNull(nextIdx + 1)?.takeIf { next != null && stepStart[nextIdx + 1] - stepStart[nextIdx] < 300 },
            remainingM = (lengthM - alongM).coerceAtLeast(0.0),
            remainingMs = remainingMs,
            routeBearing = bearingAt(alongM),
        )
    }

    private fun stepEnd(i: Int): Double = if (i + 1 < steps.size) stepStart[i + 1] else lengthM

    /**
     * What to say now, or null. Each maneuver is announced up to three times: early (1 km on expressways,
     * 400 m elsewhere), close (300 m / 120 m) and at the turn (about 40 m).
     */
    fun announcement(status: NavStatus): String? {
        val next = status.next ?: return null
        val idx = steps.indexOf(next)
        val approachOnExpressway = steps.getOrNull(idx - 1)?.onExpressway == true
        val early = if (approachOnExpressway) 1000.0 else 400.0
        val close = if (approachOnExpressway) 300.0 else 120.0
        val now = if (approachOnExpressway) 80.0 else 40.0
        val d = status.nextInM
        val stage = when {
            d <= now -> 2
            d <= close -> 1
            d <= early -> 0
            else -> return null
        }
        // A later stage also counts the earlier ones as done, so a short step doesn't stack three prompts.
        val key = idx.toLong() * 4 + stage
        if (key in spoken) return null
        for (s in 0..stage) spoken += idx.toLong() * 4 + s
        // Straight-on steps are only worth one prompt, when the road changes name.
        if (next.maneuver == Maneuver.CONTINUE && stage != 1) return null
        val phrase = spokenText(next)
        return when (stage) {
            2 -> if (status.then != null) "$phrase, then ${spokenText(status.then).replaceFirstChar { it.lowercase() }}" else phrase
            else -> "In ${spokenDistance(d)}, ${phrase.replaceFirstChar { it.lowercase() }}"
        }
    }

    /** Forget what was said, e.g. after a reroute builds a new guide. */
    fun reset() = spoken.clear()

    private fun spokenText(step: NavStep): String =
        if (step.maneuver == Maneuver.ARRIVE) "You will arrive at your destination" else step.text

    private fun bearingAt(alongM: Double): Double {
        if (points.size < 2) return 0.0
        var i = cumulative.indexOfFirst { it > alongM }.let { if (it <= 0) 1 else it }
        // Look a little ahead, so a tiny kink in the polyline doesn't swing the map.
        while (i < points.size - 1 && cumulative[i] - alongM < 30) i++
        return bearing(points[i - 1], points[i])
    }

    companion object {
        fun spokenDistance(m: Double): String = when {
            m >= 950 -> {
                val km = (m / 100).roundToInt() / 10.0
                if (km % 1.0 == 0.0) "${km.toInt()} kilometer${if (km.toInt() == 1) "" else "s"}" else "$km kilometers"
            }
            m >= 100 -> "${(m / 100).roundToInt() * 100} meters"
            else -> "${((m / 10).roundToInt() * 10).coerceAtLeast(10)} meters"
        }

        fun bearing(a: LatLon, b: LatLon): Double {
            val la1 = Math.toRadians(a.lat)
            val la2 = Math.toRadians(b.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val y = sin(dLon) * cos(la2)
            val x = cos(la1) * sin(la2) - sin(la1) * cos(la2) * cos(dLon)
            return (Math.toDegrees(atan2(y, x)) + 360) % 360
        }
    }
}
