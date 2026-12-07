package ph.tollwise.core.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteProgressTest {
    // About 11.1 km due north along longitude 121.0.
    private val route = (0..10).map { LatLon(14.5 + it * 0.01, 121.0) }
    private val progress = RouteProgress(route)

    @Test fun `length matches the haversine distance`() {
        assertEquals(11_119.0, progress.lengthM, 20.0)
    }

    @Test fun `position on the route projects to its distance from the start`() {
        val p = progress.locate(LatLon(14.555, 121.0))
        assertEquals(6_116.0, p.alongM, 20.0)
        assertTrue(p.offRouteM < 1.0)
    }

    @Test fun `off-route distance is reported`() {
        val p = progress.locate(LatLon(14.55, 121.002)) // about 215 m east
        assertEquals(215.0, p.offRouteM, 10.0)
    }

    @Test fun `hint stops a looping route from jumping back`() {
        // Out to the north end and back again along the same line.
        val loop = RouteProgress(route + route.reversed().drop(1))
        val returning = loop.locate(LatLon(14.52, 121.0), hintAlongM = 18_000.0)
        assertTrue("should be on the return leg, was ${returning.alongM}", returning.alongM > 11_119.0)
    }
}
