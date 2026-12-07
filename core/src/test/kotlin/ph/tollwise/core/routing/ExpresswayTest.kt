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

    @Test fun `EDSA is matched but not tolled`() {
        assertEquals(Expressway.EDSA, Expressway.match("Epifanio de los Santos Avenue", 14.55))
        assertEquals(Expressway.EDSA, Expressway.match("EDSA-Kamuning Flyover", 14.63))
        assertEquals(Expressway.EDSA, Expressway.match("EDSA", 14.55))
        assertEquals(false, Expressway.EDSA.tolled)
    }

    @Test fun `ordinary roads are not expressways`() {
        assertNull(Expressway.match("Shaw Boulevard", 14.58))
        assertNull(Expressway.match("East Service Road", 14.45))
        assertNull(Expressway.match(null, 14.55))
        assertNull(Expressway.match("", 14.55))
    }

    @Test fun `a tolled expressway without any plaza hit has a missing fee`() {
        val metres = mapOf(Expressway.NAIAX to 3_000.0, Expressway.CAVITEX to 8_000.0, Expressway.EDSA to 5_000.0,
            Expressway.SLEX to 400.0)
        // CAVITEX plazas were found; NAIAX's weren't. EDSA has no toll, and 400 m of SLEX is too little to count.
        assertEquals(listOf(Expressway.NAIAX), Expressway.missingFees(metres, setOf("cavitex")))
    }

    @Test fun `avoid list round-trips through the request hint`() {
        val set = setOf(Expressway.SKYWAY, Expressway.STAR)
        assertEquals(set, Expressway.parseList(set.joinToString(",") { it.name }))
        assertEquals(emptySet<Expressway>(), Expressway.parseList(""))
    }
}
