package ph.tollwise.ui

import java.text.NumberFormat
import java.util.Locale

private val peso: NumberFormat = NumberFormat.getNumberInstance(Locale.US).apply {
    minimumFractionDigits = 0
    maximumFractionDigits = 2
}

fun formatPeso(amount: Double): String = "₱" + peso.format(amount)

fun formatDuration(ms: Long): String {
    val minutes = (ms / 60_000.0).let { kotlin.math.round(it).toLong() }.coerceAtLeast(1)
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}

fun formatDistance(m: Double): String =
    if (m < 1000) "${(m / 10).toInt() * 10} m" else if (m < 10_000) "%.1f km".format(Locale.US, m / 1000) else "${(m / 1000).toInt()} km"
