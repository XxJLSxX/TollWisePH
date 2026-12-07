package ph.tollwise.core.toll

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Vehicle classes as defined by the Toll Regulatory Board (TRB). */
enum class VehicleClass(val index: Int, val label: String) {
    CLASS_1(0, "Class 1 – cars, SUVs, vans"),
    CLASS_2(1, "Class 2 – buses, light trucks"),
    CLASS_3(2, "Class 3 – heavy trucks"),
}

@Serializable
data class TollDataset(
    /** Date the fees were last checked, ISO yyyy-MM-dd. Shown in the app. */
    val updated: String,
    val currency: String = "PHP",
    val systems: List<TollSystem>,
    val sources: List<String> = emptyList(),
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): TollDataset = json.decodeFromString(serializer(), text)
    }
}

/**
 * One toll collection system. A single expressway may have more than one,
 * for example NLEX has an open (barrier) section and a closed section.
 */
@Serializable
data class TollSystem(
    val id: String,
    /** Display name, e.g. "NLEX". */
    val expressway: String,
    /** RFID system: "Easytrip" or "Autosweep". */
    val rfid: String,
    val type: SystemType,
    val plazas: List<Plaza>,
    /** BARRIER systems: fee per plaza id, as [class1, class2, class3]. */
    val barrierFees: Map<String, List<Double>> = emptyMap(),
    /** CLOSED systems: fees per entry→exit pair. Lookups also try the reverse pair. */
    val matrix: List<MatrixFare> = emptyList(),
    /** True if any fee in this system is not yet confirmed against a published matrix. */
    val estimated: Boolean = false,
)

@Serializable
enum class SystemType {
    /** Pay a fixed fee each time you pass a plaza. */
    BARRIER,

    /** Fee depends on the entry plaza and the exit plaza (distance-based). */
    CLOSED,
}

@Serializable
data class Plaza(
    val id: String,
    val name: String,
    /** Representative position, for labels on the map. */
    val lat: Double,
    val lon: Double,
    /** How close (metres) the route must pass to a booth to count as going through this plaza. */
    val radiusM: Double = 60.0,
    /**
     * Individual toll booth positions as [lat, lon] pairs. A plaza often has separate booths per ramp or
     * direction. Empty means use [lat]/[lon].
     */
    val booths: List<List<Double>> = emptyList(),
) {
    fun boothPoints(): List<Pair<Double, Double>> =
        if (booths.isEmpty()) listOf(lat to lon) else booths.map { it[0] to it[1] }
}

@Serializable
data class MatrixFare(val from: String, val to: String, val fees: List<Double>)
