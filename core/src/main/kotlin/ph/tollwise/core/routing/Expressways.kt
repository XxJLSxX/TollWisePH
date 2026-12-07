package ph.tollwise.core.routing

import java.io.File

/**
 * Roads the user can switch off: the expressways, plus EDSA (not tolled, but under number coding). This is finer than
 * the toll systems in tolls.json: SLEX and Skyway share one fare matrix, but they are separate roads and the user may
 * want one without the other.
 *
 * [code] is the byte stored per edge in [EdgeExpressways.FILE_NAME]. 0 means "none of these". Never renumber:
 * a change means the graph must be rebuilt (or at least the `expressways` command rerun).
 */
enum class Expressway(
    val code: Int,
    val label: String,
    /** The id of its toll system in tolls.json; null where the app has no fare data (or no toll). */
    val tollSystem: String?,
    val tolled: Boolean = true,
) {
    SKYWAY(1, "Skyway", "slex"),
    SKYWAY3(2, "Skyway 3", "skyway3"),
    SLEX(3, "SLEX", "slex"),
    MCX(4, "MCX", "slex"),
    STAR(5, "STAR", "star"),
    NLEX(6, "NLEX", "nlex-sctex"),
    SCTEX(7, "SCTEX", "nlex-sctex"),
    TPLEX(8, "TPLEX", "tplex"),
    CAVITEX(9, "CAVITEX", "cavitex"),
    CALAX(10, "CALAX", "calax"),
    NAIAX(11, "NAIAX", "naiax"),
    C5LINK(12, "C5 Link", "c5-link"),
    CLLEX(13, "CLLEX", null),
    /** Epifanio de los Santos Avenue: no toll, but the main road under MMDA number coding. */
    EDSA(14, "EDSA", null, tolled = false);

    companion object {
        private val byCode = entries.associateBy { it.code }

        fun fromCode(code: Int): Expressway? = byCode[code]

        /**
         * Tolled expressways the route drives at least [minM] metres on, but whose toll system has no plaza on the
         * route: their fee is missing from the total (a plaza without a location, for example), so it is unknown.
         */
        fun missingFees(metres: Map<Expressway, Double>, systemsHit: Set<String>, minM: Double = 1000.0): List<Expressway> =
            metres.filter { (e, m) -> m >= minM && e.tollSystem != null && e.tollSystem !in systemsHit }.keys
                .sortedBy { it.ordinal }

        fun parseList(text: String?): Set<Expressway> =
            text.orEmpty().split(',').mapNotNull { s -> entries.firstOrNull { it.name == s.trim() } }.toSet()

        /** Skyway Stage 3 starts at Buendia and runs north; Stages 1 and 2 run south from there. */
        private const val SKYWAY3_MIN_LAT = 14.5625

        /**
         * Which expressway an OSM way belongs to, from its name (any separators, any case).
         * [lat] is the edge's latitude, to tell the Skyway stages apart.
         */
        fun match(name: String?, lat: Double): Expressway? {
            val n = normalize(name ?: return null)
            if (n.isEmpty()) return null
            return when {
                "skyway" in n && ("stage 3" in n || "skyway 3" in n) -> SKYWAY3
                "skyway" in n -> if (lat >= SKYWAY3_MIN_LAT) SKYWAY3 else SKYWAY
                "south luzon expressway" in n || n == "slex" -> SLEX
                "muntinlupa cavite expressway" in n || n == "mcx" || "daang hari slex link" in n -> MCX
                "southern tagalog arterial road" in n || "star tollway" in n -> STAR
                "subic clark tarlac expressway" in n || "clark spur" in n || n == "sctex" -> SCTEX
                "tarlac pangasinan la union expressway" in n || n == "tplex" -> TPLEX
                "central luzon link expressway" in n || n == "cllex" -> CLLEX
                "north luzon expressway" in n || "nlex" in n || "harbor link" in n || "tabang spur" in n -> NLEX
                // Before CAVITEX: the link is sometimes named "CAVITEX–C5 Link".
                "c5 link" in n || "c 5 link" in n || "c5 southlink" in n || "c 5 southlink" in n -> C5LINK
                "manila cavite expressway" in n || "cavitex" in n -> CAVITEX
                "cavite laguna expressway" in n || n == "calax" -> CALAX
                "naia expressway" in n || n == "naiax" -> NAIAX
                // Its flyovers and tunnels are named "EDSA-Kamuning Flyover" and the like.
                "epifanio de los santos" in n || "edsa" in n.split(' ') -> EDSA
                else -> null
            }
        }

        private fun normalize(s: String): String =
            s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    }
}

/**
 * One [Expressway.code] byte per graph edge, written by the graph builder next to the graph files.
 * The routing weighting uses it to avoid expressways, and routes use it to name the expressways they take.
 */
class EdgeExpressways(private val codes: ByteArray) {
    operator fun get(edge: Int): Expressway? =
        if (edge in codes.indices) Expressway.fromCode(codes[edge].toInt()) else null

    fun code(edge: Int): Int = if (edge in codes.indices) codes[edge].toInt() else 0

    val size: Int get() = codes.size

    companion object {
        const val FILE_NAME = "edge_expressway.bin"

        fun load(graphDir: File): EdgeExpressways? =
            File(graphDir, FILE_NAME).takeIf { it.isFile }?.let { EdgeExpressways(it.readBytes()) }
    }
}
