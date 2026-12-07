package ph.tollwise.core.routing

import java.io.File

/**
 * Physical expressways the user can switch off. This is finer than the toll systems in tolls.json: SLEX and Skyway
 * share one fare matrix, but they are separate roads and the user may want one without the other.
 *
 * [code] is the byte stored per edge in [EdgeExpressways.FILE_NAME]. 0 means "not an expressway". Never renumber:
 * a change means the graph must be rebuilt.
 */
enum class Expressway(val code: Int, val label: String) {
    SKYWAY(1, "Skyway"),
    SKYWAY3(2, "Skyway 3"),
    SLEX(3, "SLEX"),
    MCX(4, "MCX"),
    STAR(5, "STAR"),
    NLEX(6, "NLEX"),
    SCTEX(7, "SCTEX"),
    TPLEX(8, "TPLEX"),
    CAVITEX(9, "CAVITEX"),
    CALAX(10, "CALAX"),
    NAIAX(11, "NAIAX"),
    C5LINK(12, "C5 Link"),
    CLLEX(13, "CLLEX");

    companion object {
        private val byCode = entries.associateBy { it.code }

        fun fromCode(code: Int): Expressway? = byCode[code]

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
