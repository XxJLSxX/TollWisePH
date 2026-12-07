package ph.tollwise.core.coding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime

class NumberCodingTest {
    // 7 December 2026 is a Monday.
    private fun monday(hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, 7, hour, minute)

    @Test fun `plate digits map to weekdays`() {
        assertEquals(DayOfWeek.MONDAY, NumberCoding.codingDay(1))
        assertEquals(DayOfWeek.MONDAY, NumberCoding.codingDay(2))
        assertEquals(DayOfWeek.TUESDAY, NumberCoding.codingDay(4))
        assertEquals(DayOfWeek.THURSDAY, NumberCoding.codingDay(7))
        assertEquals(DayOfWeek.FRIDAY, NumberCoding.codingDay(0))
    }

    @Test fun `coded only on the plate's day within the windows`() {
        assertTrue(NumberCoding.isCoded(1, monday(7)))
        assertTrue(NumberCoding.isCoded(2, monday(19, 59)))
        assertFalse(NumberCoding.isCoded(1, monday(10)))       // window ends at 10:00
        assertFalse(NumberCoding.isCoded(1, monday(12)))
        assertFalse(NumberCoding.isCoded(3, monday(8)))        // plate 3 is coded on Tuesday
        assertFalse(NumberCoding.isCoded(1, monday(8).plusDays(5))) // Saturday
    }

    @Test fun `a trip that runs into a window conflicts`() {
        val w = NumberCoding.conflict(1, monday(6, 40), monday(7, 10))
        assertEquals("7–10 AM", NumberCoding.windowLabel(w!!))
        assertNull(NumberCoding.conflict(1, monday(6, 0), monday(6, 50)))
        assertEquals("5–8 PM", NumberCoding.windowLabel(NumberCoding.conflict(2, monday(16, 55), monday(17, 5))!!))
    }
}
