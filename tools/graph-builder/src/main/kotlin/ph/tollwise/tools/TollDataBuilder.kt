package ph.tollwise.tools

import kotlinx.serialization.json.Json
import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon
import ph.tollwise.core.toll.MatrixFare
import ph.tollwise.core.toll.Plaza
import ph.tollwise.core.toll.SystemType
import ph.tollwise.core.toll.TollDataset
import ph.tollwise.core.toll.TollSystem
import java.io.File

/**
 * Builds app/src/main/assets/tolls.json from the hand-maintained files in tools/toll-data:
 * rate files (grids or pair lists per expressway) plus plazas.txt (where each plaza is on the map).
 */
object TollDataBuilder {
    private val DATA_DIR = File("tools/toll-data")
    private val BOOTHS = File("data/osm-toll-plazas.json")
    private val OUT = File("app/src/main/assets/tolls.json")

    /** Shown in the app as "Toll rates as of …". */
    private const val RATES_AS_OF = "Feb 2026"

    private class RawSystem(val header: Map<String, String>) {
        /** (entry, exit) -> fee per class; a missing class stays null. */
        val fares = linkedMapOf<Pair<String, String>, Array<Double?>>()
    }

    private data class Booth(val name: String, val lat: Double, val lon: Double)

    fun build() {
        require(BOOTHS.exists()) { "Run the 'plazas' command first to create $BOOTHS" }
        val booths = Json.parseToJsonElement(BOOTHS.readText()).let { el ->
            (el as kotlinx.serialization.json.JsonArray).map {
                val o = it as kotlinx.serialization.json.JsonObject
                fun s(k: String) = (o[k] as kotlinx.serialization.json.JsonPrimitive).content
                Booth(s("name"), s("lat").toDouble(), s("lon").toDouble())
            }
        }
        val systems = DATA_DIR.listFiles { f -> f.extension == "txt" && f.name != "plazas.txt" }!!
            .sortedBy { it.name }.flatMap { parseRates(it) }
        val locations = parsePlazas(File(DATA_DIR, "plazas.txt"), booths)

        val out = systems.map { raw ->
            val id = raw.header.getValue("system")
            val located = locations[id].orEmpty()
            val names = raw.fares.keys.flatMap { listOf(it.first, it.second) }.distinct()
            val missing = names.filter { it !in located }
            if (missing.isNotEmpty()) println("  $id: no location for ${missing.joinToString()}")
            val plazas = names.mapNotNull { name ->
                val pts = located[name] ?: return@mapNotNull null
                Plaza(
                    id = plazaId(id, name),
                    name = name,
                    lat = pts.map { it.lat }.average(),
                    lon = pts.map { it.lon }.average(),
                    booths = pts.map { listOf(round6(it.lat), round6(it.lon)) },
                )
            }
            val matrix = raw.fares.filter { (k, _) -> k.first in located && k.second in located }.map { (k, fees) ->
                MatrixFare(plazaId(id, k.first), plazaId(id, k.second), fees.map { it ?: -1.0 })
            }
            println("  $id: ${plazas.size} plazas located, ${matrix.size}/${raw.fares.size} fares usable")
            TollSystem(
                id = id,
                expressway = raw.header.getValue("expressway"),
                rfid = raw.header.getValue("rfid"),
                type = SystemType.valueOf(raw.header.getValue("type")),
                plazas = plazas,
                matrix = matrix,
                estimated = raw.header["estimated"] == "true",
            )
        }.filter { it.plazas.size >= 2 }

        val dataset = TollDataset(
            updated = RATES_AS_OF,
            systems = out,
            sources = systems.map { "${it.header["expressway"]}: ${it.header["source"]}" },
        )
        OUT.parentFile.mkdirs()
        OUT.writeText(Json { encodeDefaults = false }.encodeToString(TollDataset.serializer(), dataset))
        println("${out.size} toll systems -> $OUT (${OUT.length() / 1024} KB)")
    }

    private fun plazaId(system: String, name: String) =
        system + ":" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun round6(v: Double) = Math.round(v * 1e6) / 1e6

    private fun parseFee(s: String): Double? = when (val t = s.trim().replace(",", "")) {
        "--", "" -> null
        "FREE" -> 0.0
        else -> t.toDouble()
    }

    private fun parseRates(file: File): List<RawSystem> {
        val systems = mutableListOf<RawSystem>()
        var header = linkedMapOf<String, String>()
        var current: RawSystem? = null
        var mode: String? = null
        var gridClass = 0
        var entries: List<String> = emptyList()

        for ((lineNo, rawLine) in file.readLines().withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            fun fail(msg: String): Nothing = error("${file.name}:${lineNo + 1}: $msg")
            when {
                mode == null && line.startsWith("system:") -> {
                    header = linkedMapOf("system" to line.substringAfter(":").trim())
                    current = null
                }
                mode == null && Regex("^[a-z]+:").containsMatchIn(line) ->
                    header[line.substringBefore(":").trim()] = line.substringAfter(":").trim()
                mode == null && (line == "pairs" || line.startsWith("grid class")) -> {
                    if (current == null) current = RawSystem(header.toMap()).also { systems += it }
                    mode = if (line == "pairs") "pairs" else "grid"
                    if (mode == "grid") gridClass = line.removePrefix("grid class").trim().toInt()
                    entries = emptyList()
                }
                line == "end" -> mode = null
                mode == "pairs" -> {
                    val p = line.split("|").map { it.trim() }
                    if (p.size != 5) fail("expected ENTRY | EXIT | c1 | c2 | c3")
                    current!!.fares[p[0] to p[1]] = arrayOf(parseFee(p[2]), parseFee(p[3]), parseFee(p[4]))
                }
                mode == "grid" && line.startsWith("entries:") ->
                    entries = line.removePrefix("entries:").split("|").map { it.trim() }
                mode == "grid" -> {
                    val p = line.split("|").map { it.trim() }
                    if (p.size != entries.size + 1) fail("row has ${p.size - 1} values, expected ${entries.size}")
                    val exit = p[0]
                    entries.forEachIndexed { i, entry ->
                        val fee = parseFee(p[i + 1]) ?: return@forEachIndexed
                        val fees = current!!.fares.getOrPut(entry to exit) { arrayOfNulls(3) }
                        fees[gridClass - 1] = fee
                    }
                }
                else -> fail("unexpected line: $line")
            }
        }
        return systems
    }

    private fun parsePlazas(file: File, booths: List<Booth>): Map<String, Map<String, List<LatLon>>> {
        val result = linkedMapOf<String, LinkedHashMap<String, List<LatLon>>>()
        var system: String? = null
        for ((lineNo, rawLine) in file.readLines().withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("[")) {
                system = line.trim('[', ']')
                continue
            }
            val name = line.substringBefore("=").trim()
            val points = line.substringAfter("=").split(";").flatMap { src -> resolve(src.trim(), booths) }
            if (points.isEmpty()) println("  WARNING plazas.txt:${lineNo + 1}: nothing found for '$name'")
            else result.getOrPut(system ?: error("plazas.txt:${lineNo + 1}: no [system] yet")) { linkedMapOf() }[name] = points
        }
        return result
    }

    private fun resolve(src: String, booths: List<Booth>): List<LatLon> {
        if (src.startsWith("!")) {
            val (lat, lon) = src.removePrefix("!").split(",").map { it.trim().toDouble() }
            return listOf(LatLon(lat, lon))
        }
        if (src.startsWith("@")) {
            val (lat, lon) = src.removePrefix("@").split(",").map { it.trim().toDouble() }
            val center = LatLon(lat, lon)
            val near = booths.filter { Geo.distanceM(center, LatLon(it.lat, it.lon)) <= 1000 }
            return if (near.isEmpty()) listOf(center) else near.map { LatLon(it.lat, it.lon) }
        }
        val name = src.substringBefore(" near ").trim()
        val near = src.substringAfter(" near ", "").takeIf { it.isNotBlank() }
            ?.split(",")?.map { it.trim().toDouble() }?.let { LatLon(it[0], it[1]) }
        return booths.filter { it.name == name }
            .filter { near == null || Geo.distanceM(near, LatLon(it.lat, it.lon)) <= 3000 }
            .map { LatLon(it.lat, it.lon) }
    }
}
