package ph.tollwise.core.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExpresswayTest {
    @Test fun `OSM names map to expressways`() {
        assertEquals(Expressway.SLEX, Expressway.match("South Luzon Expressway", 14.4))
        assertEquals(Expressway.NLEX, Expressway.match("North Luzon Expressway", 14.8))
        assertEquals(Expressway.SCTEX, Expressway.match("Subic-Clark-Tarlac Expressway", 15.3))
        assertEquals(Expressway.SCTEX, Expressway.match("Clark Spur Road", 15.19))
        assertEquals(Expressway.TPLEX, Expressway.match("Tarlac-Pangasinan-La Union Expressway", 15.6))
        assertEquals(Expressway.STAR, Expressway.match("Southern Tagalog Arterial Road", 14.0))
        // En dashes, as OSM writes them.
        assertEquals(Expressway.CAVITEX, Expressway.match("Manila–Cavite Expressway", 14.5))
        assertEquals(Expressway.CALAX, Expressway.match("Cavite–Laguna Expressway", 14.25))
        assertEquals(Expressway.C5LINK, Expressway.match("CAVITEX–C5 Link", 14.5))
    }

    @Test fun `Skyway stage depends on latitude`() {
        assertEquals(Expressway.SKYWAY3, Expressway.match("Skyway", 14.60))
        assertEquals(Expressway.SKYWAY, Expressway.match("Skyway", 14.50))
        assertEquals(Expressway.SKYWAY3, Expressway.match("Skyway Stage 3", 14.55))
    }

    @Test fun `ordinary roads are not expressways`() {
        assertNull(Expressway.match("EDSA", 14.55))
        assertNull(Expressway.match("East Service Road", 14.45))
        assertNull(Expressway.match(null, 14.55))
        assertNull(Expressway.match("", 14.55))
    }

    @Test fun `avoid list round-trips through the request hint`() {
        val set = setOf(Expressway.SKYWAY, Expressway.STAR)
        assertEquals(set, Expressway.parseList(set.joinToString(",") { it.name }))
        assertEquals(emptySet<Expressway>(), Expressway.parseList(""))
    }
}
