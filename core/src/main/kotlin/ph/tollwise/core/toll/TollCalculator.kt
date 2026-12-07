package ph.tollwise.core.toll

import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon

/** A toll plaza the route passes, and how far along the route (metres from the start) it is. */
data class PlazaHit(val system: TollSystem, val plaza: Plaza, val alongRouteM: Double)

/** One fee on the trip: a barrier plaza, or one entry→exit trip through a closed system. */
data class TollCharge(
    val expressway: String,
    val rfid: String,
    /** "Balintawak" for a barrier plaza, "Mindanao Ave → Dau" for a closed-system trip. */
    val description: String,
    /** Null when the fee for this plaza or pair is not in the dataset. */
    val fee: Double?,
    val estimated: Boolean,
    val alongRouteM: Double,
)

/** How a plaza figures in the trip. In a closed system you take a ticket (or tap) at entry and pay at exit. */
enum class StopRole { BARRIER, ENTRY, EXIT }

/** A plaza where the driver actually stops or is charged, with the charge it belongs to. */
data class TollStop(val hit: PlazaHit, val role: StopRole, val charge: TollCharge)

data class TollBreakdown(
    val charges: List<TollCharge>,
    /** Every plaza within reach of the route, including ramps of a closed system that the route only drives past. */
    val plazas: List<PlazaHit>,
    /** Only the plazas that matter to the driver: barriers, and the entry and exit of each closed system. */
    val stops: List<TollStop> = emptyList(),
) {
    val total: Double get() = charges.sumOf { it.fee ?: 0.0 }
    val hasUnknownFees: Boolean get() = charges.any { it.fee == null }
    val hasEstimates: Boolean get() = charges.any { it.estimated }
    val expressways: List<String> get() = charges.map { it.expressway }.distinct()

    /** Fee total per RFID system, for checking Easytrip/Autosweep balances. */
    val totalByRfid: Map<String, Double>
        get() = charges.groupBy { it.rfid }.mapValues { (_, c) -> c.sumOf { it.fee ?: 0.0 } }
}

class TollCalculator(private val data: TollDataset) {
    private companion object {
        /** Plazas of two systems this close along the route are treated as one junction. */
        const val HANDOVER_M = 1000.0
    }

    /**
     * @param onTollRoad optional, one flag per route segment (point i to i+1): true where the segment is on a toll
     *   road. Plazas are then only matched on those segments, so a surface road under an elevated expressway
     *   doesn't "pass" its plazas.
     */
    fun calculate(route: List<LatLon>, vehicle: VehicleClass, onTollRoad: BooleanArray? = null): TollBreakdown {
        if (route.size < 2) return TollBreakdown(emptyList(), emptyList())
        val hits = findPlazas(route, onTollRoad)
        val stops = mutableListOf<TollStop>()
        val charges = hits.groupBy { it.system.id }.flatMap { (_, systemHits) ->
            val system = systemHits.first().system
            when (system.type) {
                SystemType.BARRIER -> systemHits.map { hit ->
                    TollCharge(
                        expressway = system.expressway,
                        rfid = system.rfid,
                        description = hit.plaza.name,
                        fee = system.barrierFees[hit.plaza.id]?.getOrNull(vehicle.index)?.takeIf { it >= 0 },
                        estimated = system.estimated,
                        alongRouteM = hit.alongRouteM,
                    ).also { stops += TollStop(hit, StopRole.BARRIER, it) }
                }

                SystemType.CLOSED -> {
                    // Entry is the first plaza passed and exit the last. Ramps passed in between are ignored,
                    // which also filters out plazas near the mainline that the route doesn't actually use.
                    val entry = systemHits.first()
                    val exit = systemHits.last()
                    // One plaza right next to another system's plaza is a shared booth at a junction
                    // (e.g. Buendia, used by Skyway 1 and Skyway 3): the other system charges for it.
                    if (entry === exit && hits.any {
                            it.system.id != system.id && kotlin.math.abs(it.alongRouteM - entry.alongRouteM) < HANDOVER_M
                        }) {
                        emptyList()
                    } else if (entry === exit) {
                        val charge = TollCharge(system.expressway, system.rfid, "${entry.plaza.name} (exit not detected)",
                            null, system.estimated, entry.alongRouteM)
                        stops += TollStop(entry, StopRole.ENTRY, charge)
                        listOf(charge)
                    } else {
                        val charge = TollCharge(
                            expressway = system.expressway,
                            rfid = system.rfid,
                            description = "${entry.plaza.name} → ${exit.plaza.name}",
                            fee = closedFare(system, entry.plaza.id, exit.plaza.id, vehicle),
                            estimated = system.estimated,
                            alongRouteM = entry.alongRouteM,
                        )
                        stops += TollStop(entry, StopRole.ENTRY, charge)
                        stops += TollStop(exit, StopRole.EXIT, charge)
                        listOf(charge)
                    }
                }
            }
        }.sortedBy { it.alongRouteM }
        return TollBreakdown(charges, hits, stops.sortedBy { it.hit.alongRouteM })
    }

    private fun closedFare(system: TollSystem, from: String, to: String, vehicle: VehicleClass): Double? {
        val fare = system.matrix.firstOrNull { it.from == from && it.to == to }
            ?: system.matrix.firstOrNull { it.from == to && it.to == from }
        // A negative fee marks a class the source matrix has no fare for.
        return fare?.fees?.getOrNull(vehicle.index)?.takeIf { it >= 0 }
    }

    /** Every plaza within its radius of the route, ordered by distance along the route. */
    fun findPlazas(route: List<LatLon>, onTollRoad: BooleanArray? = null): List<PlazaHit> {
        // Cumulative distance at each route point.
        val cumulative = DoubleArray(route.size)
        for (i in 1 until route.size) cumulative[i] = cumulative[i - 1] + Geo.distanceM(route[i - 1], route[i])

        // Bounding box of the route with a margin, to skip far-away plazas cheaply.
        val margin = 0.01 // about 1.1 km
        val minLat = route.minOf { it.lat } - margin
        val maxLat = route.maxOf { it.lat } + margin
        val minLon = route.minOf { it.lon } - margin
        val maxLon = route.maxOf { it.lon } + margin

        val hits = mutableListOf<PlazaHit>()
        for (system in data.systems) for (plaza in system.plazas) {
            var best = Double.MAX_VALUE
            var bestAlong = 0.0
            for ((lat, lon) in plaza.boothPoints()) {
                if (lat !in minLat..maxLat || lon !in minLon..maxLon) continue
                val p = LatLon(lat, lon)
                for (i in 0 until route.size - 1) {
                    if (onTollRoad != null && !onTollRoad[i]) continue
                    val (d, t) = Geo.distanceToSegmentM(p, route[i], route[i + 1])
                    if (d < best) {
                        best = d
                        bestAlong = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
                    }
                }
            }
            if (best <= plaza.radiusM) hits += PlazaHit(system, plaza, bestAlong)
        }
        return hits.sortedBy { it.alongRouteM }
    }
}
