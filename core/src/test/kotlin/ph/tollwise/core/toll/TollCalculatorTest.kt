package ph.tollwise.core.toll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ph.tollwise.core.geo.LatLon

/** Synthetic data: a straight north-south road along longitude 121.0. */
class TollCalculatorTest {

    private val barrier = TollSystem(
        id = "test-open", expressway = "OPEN", rfid = "Easytrip", type = SystemType.BARRIER,
        plazas = listOf(Plaza("b1", "Barrier One", 14.60, 121.0)),
        barrierFees = mapOf("b1" to listOf(100.0, 200.0, 300.0)),
    )
    private val closed = TollSystem(
        id = "test-closed", expressway = "CLOSED", rfid = "Autosweep", type = SystemType.CLOSED,
        plazas = listOf(
            Plaza("a", "Alpha", 14.70, 121.0),
            Plaza("b", "Bravo", 14.80, 121.0),
            Plaza("c", "Charlie", 14.90, 121.0),
        ),
        matrix = listOf(
            MatrixFare("a", "b", listOf(50.0, 100.0, 150.0)),
            MatrixFare("a", "c", listOf(90.0, 180.0, 270.0)),
        ),
    )
    private val calc = TollCalculator(TollDataset(updated = "2026-12-04", systems = listOf(barrier, closed)))

    private fun northbound(fromLat: Double, toLat: Double, lon: Double = 121.0) =
        (0..100).map { LatLon(fromLat + (toLat - fromLat) * it / 100.0, lon) }

    @Test fun `route far from every plaza costs nothing`() {
        val result = calc.calculate(northbound(14.55, 14.95, lon = 121.2), VehicleClass.CLASS_1)
        assertEquals(0.0, result.total, 0.0)
        assertTrue(result.charges.isEmpty())
    }

    @Test fun `barrier plus closed trip uses first and last closed plaza`() {
        val result = calc.calculate(northbound(14.55, 14.95), VehicleClass.CLASS_1)
        // Barrier One (100) + Alpha→Charlie (90). Bravo is passed in between and ignored.
        assertEquals(190.0, result.total, 0.001)
        assertEquals(listOf("OPEN", "CLOSED"), result.expressways)
        assertEquals("Alpha → Charlie", result.charges[1].description)
        assertEquals(mapOf("Easytrip" to 100.0, "Autosweep" to 90.0), result.totalByRfid)
    }

    @Test fun `vehicle class selects the right fee`() {
        val result = calc.calculate(northbound(14.55, 14.95), VehicleClass.CLASS_3)
        assertEquals(300.0 + 270.0, result.total, 0.001)
    }

    @Test fun `reverse direction uses the reverse matrix pair`() {
        val result = calc.calculate(northbound(14.85, 14.65), VehicleClass.CLASS_2)
        assertEquals("Bravo → Alpha", result.charges.single().description)
        assertEquals(100.0, result.total, 0.001)
    }

    @Test fun `missing pair is reported as unknown, not zero`() {
        val result = calc.calculate(northbound(14.75, 14.95), VehicleClass.CLASS_1) // Bravo → Charlie not in matrix
        assertNull(result.charges.single().fee)
        assertTrue(result.hasUnknownFees)
    }

    @Test fun `plaza with several booths matches any of them`() {
        val twoBooths = barrier.copy(plazas = listOf(
            Plaza("b1", "Barrier One", 14.60, 121.0005, booths = listOf(listOf(14.60, 121.01), listOf(14.60, 121.0)))
        ))
        val c = TollCalculator(TollDataset(updated = "x", systems = listOf(twoBooths)))
        assertEquals(100.0, c.calculate(northbound(14.55, 14.65), VehicleClass.CLASS_1).total, 0.001)
    }

    @Test fun `plazas are ignored on segments that are not toll roads`() {
        val route = northbound(14.55, 14.95)
        val notToll = BooleanArray(route.size - 1) // all false: e.g. a surface road under an elevated expressway
        assertTrue(calc.calculate(route, VehicleClass.CLASS_1, notToll).charges.isEmpty())
    }

    @Test fun `single plaza next to another system's plaza is a junction, not an unknown fee`() {
        // Barrier One (open system) at 14.60 and a closed system whose only plaza on the route is 300 m away.
        val junction = closed.copy(plazas = listOf(Plaza("j", "Junction", 14.6027, 121.0), closed.plazas[2]))
        val c = TollCalculator(TollDataset(updated = "x", systems = listOf(barrier, junction)))
        val result = c.calculate(northbound(14.55, 14.65), VehicleClass.CLASS_1)
        assertEquals(listOf("OPEN"), result.expressways)
        assertTrue(!result.hasUnknownFees)
    }

    @Test fun `stops are the barrier plus the closed entry and exit, not the ramps passed in between`() {
        val result = calc.calculate(northbound(14.55, 14.95), VehicleClass.CLASS_1)
        assertEquals(4, result.plazas.size) // Barrier One, Alpha, Bravo, Charlie
        assertEquals(listOf("Barrier One", "Alpha", "Charlie"), result.stops.map { it.hit.plaza.name })
        assertEquals(listOf(StopRole.BARRIER, StopRole.ENTRY, StopRole.EXIT), result.stops.map { it.role })
        assertEquals(90.0, result.stops.last().charge.fee!!, 0.001)
    }

    @Test fun `plaza just outside radius is not counted`() {
        // About 100 m east of the barrier plaza, outside the default 60 m radius.
        val result = calc.calculate(northbound(14.55, 14.65, lon = 121.00093), VehicleClass.CLASS_1)
        assertTrue(result.plazas.isEmpty())
    }
}
