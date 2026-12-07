package ph.tollwise.core.coding

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * MMDA number coding (Unified Vehicular Volume Reduction Program) on EDSA: on weekdays, cars whose plate ends in the
 * day's two digits may not use the road from 7 to 10 AM and from 5 to 8 PM.
 *
 * Monday 1 and 2, Tuesday 3 and 4, Wednesday 5 and 6, Thursday 7 and 8, Friday 9 and 0. Holidays (coding is lifted)
 * and exemptions are not modelled.
 */
object NumberCoding {
    /** The coding windows, start inclusive, end exclusive. */
    val WINDOWS: List<Pair<LocalTime, LocalTime>> = listOf(
        LocalTime.of(7, 0) to LocalTime.of(10, 0),
        LocalTime.of(17, 0) to LocalTime.of(20, 0),
    )

    /** The weekday a plate ending in [digit] is coded. */
    fun codingDay(digit: Int): DayOfWeek {
        require(digit in 0..9) { "A plate's last digit is 0–9, not $digit" }
        return when (digit) {
            1, 2 -> DayOfWeek.MONDAY
            3, 4 -> DayOfWeek.TUESDAY
            5, 6 -> DayOfWeek.WEDNESDAY
            7, 8 -> DayOfWeek.THURSDAY
            else -> DayOfWeek.FRIDAY
        }
    }

    /** True if a car with plate ending in [digit] may not be on EDSA at [time]. */
    fun isCoded(digit: Int, time: LocalDateTime): Boolean =
        time.dayOfWeek == codingDay(digit) && WINDOWS.any { (start, end) -> time.toLocalTime().let { it >= start && it < end } }

    /**
     * The coding window a trip on EDSA from [enter] to [leave] runs into, or null if none. Checked every minute,
     * so a short stretch that starts just before a window still counts.
     */
    fun conflict(digit: Int, enter: LocalDateTime, leave: LocalDateTime): Pair<LocalTime, LocalTime>? {
        var t = enter
        while (!t.isAfter(leave)) {
            if (isCoded(digit, t)) return WINDOWS.first { (start, end) -> t.toLocalTime().let { it >= start && it < end } }
            t = t.plusMinutes(1)
        }
        return if (isCoded(digit, leave)) WINDOWS.first { (s, e) -> leave.toLocalTime().let { it >= s && it < e } } else null
    }

    /** "Monday", for "1 and 2 on Monday". */
    fun dayName(day: DayOfWeek): String = day.name.lowercase().replaceFirstChar { it.uppercase() }

    /** "7–10 AM" or "5–8 PM". */
    fun windowLabel(window: Pair<LocalTime, LocalTime>): String {
        fun h(t: LocalTime) = ((t.hour + 11) % 12 + 1).toString()
        return "${h(window.first)}–${h(window.second)} ${if (window.first.hour < 12) "AM" else "PM"}"
    }
}
