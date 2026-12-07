package ph.tollwise.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ph.tollwise.core.geo.LatLon

/** A 2 km road north along longitude 121.0, a left turn at 1 km, then 1 km west. */
class NavGuideTest {
    private val north = (0..10).map { LatLon(14.5 + it * 0.0009, 121.0) }        // ~100 m apart, ~1 km
    private val west = (1..10).map { LatLon(14.509, 121.0 - it * 0.00093) }     // ~100 m apart, ~1 km
    private val points = north + west
    private val steps = listOf(
        NavStep(Maneuver.DEPART, "Continue onto Main Road", "Main Road", 0, 1000.0, 100_000, false),
        NavStep(Maneuver.LEFT, "Turn left onto Side Street", "Side Street", 10, 1000.0, 200_000, false),
        NavStep(Maneuver.ARRIVE, "Arrive at destination", "", 20, 0.0, 0, false),
    )

    @Test fun `next maneuver and distance follow progress`() {
        val g = NavGuide(points, steps)
        val s = g.status(200.0)
        assertEquals(Maneuver.LEFT, s.next!!.maneuver)
        assertEquals(g.lengthM / 2 - 200.0, s.nextInM, 15.0)
        val after = g.status(g.lengthM / 2 + 50)
        assertEquals(Maneuver.ARRIVE, after.next!!.maneuver)
    }

    @Test fun `remaining time uses per-step times`() {
        val g = NavGuide(points, steps)
        // Halfway through the slow second step: 100 s of its 200 s left.
        val s = g.status(g.lengthM * 0.75)
        assertEquals(100_000.0, s.remainingMs.toDouble(), 5_000.0)
    }

    @Test fun `each stage is announced once`() {
        val g = NavGuide(points, steps)
        val turnAt = g.lengthM / 2
        assertNull(g.announcement(g.status(turnAt - 600)))           // too early off the expressway
        val early = g.announcement(g.status(turnAt - 390))
        assertNotNull(early)
        assertTrue(early!!.startsWith("In 400 meters, turn left onto Side Street"))
        assertNull(g.announcement(g.status(turnAt - 350)))           // already said
        assertTrue(g.announcement(g.status(turnAt - 100))!!.startsWith("In 100 meters"))
        assertEquals("Turn left onto Side Street", g.announcement(g.status(turnAt - 20)))
        assertNull(g.announcement(g.status(turnAt - 10)))
    }

    @Test fun `bearing follows the road`() {
        val g = NavGuide(points, steps)
        assertEquals(0.0, g.status(100.0).routeBearing, 2.0)    // north
        assertEquals(270.0, g.status(1500.0).routeBearing, 2.0) // west
    }

    @Test fun `spoken distances are rounded`() {
        assertEquals("1 kilometer", NavGuide.spokenDistance(990.0))
        assertEquals("1.5 kilometers", NavGuide.spokenDistance(1480.0))
        assertEquals("300 meters", NavGuide.spokenDistance(320.0))
        assertEquals("50 meters", NavGuide.spokenDistance(47.0))
    }
}
