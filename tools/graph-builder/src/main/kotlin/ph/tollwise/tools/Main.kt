package ph.tollwise.tools

import com.graphhopper.GHRequest
import com.graphhopper.reader.ReaderNode
import com.graphhopper.reader.osm.OSMInputFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.graphhopper.routing.ev.RoadClass
import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon
import com.graphhopper.routing.ev.Toll
import ph.tollwise.core.routing.EdgeExpressways
import ph.tollwise.core.routing.Expressway
import ph.tollwise.core.routing.HopperFactory
import ph.tollwise.core.routing.ROUTE_PATH_DETAILS
import ph.tollwise.core.routing.RouteGeometry
import ph.tollwise.core.routing.TollWiseHopper
import ph.tollwise.core.routing.applyAvoid
import java.util.Locale
import ph.tollwise.core.toll.TollCalculator
import ph.tollwise.core.toll.TollDataset
import ph.tollwise.core.toll.VehicleClass
import ph.tollwise.core.routing.RouteProfile
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

/*
 * Usage (from the repository root, after `. .\env.ps1`):
 *   .\gradlew :graph-builder:run --args="build"     build data/graph from the OSM extract, then zip it into data/app-assets
 *   .\gradlew :graph-builder:run --args="plazas"    list OSM toll booths in data/osm-toll-plazas.json
 *   .\gradlew :graph-builder:run --args="route LAT1 LON1 LAT2 LON2"   test-route all profiles on the PC, with tolls
 *   .\gradlew :graph-builder:run --args="tolls"     build app/src/main/assets/tolls.json from tools/toll-data
 *   .\gradlew :graph-builder:run --args="roads PROFILE LAT1 LON1 LAT2 LON2"   where a route changes road/toll status
 *   .\gradlew :graph-builder:run --args="tags"      how expressway-ref roads are tagged in OSM
 */

private val PBF = File("data/philippines-latest.osm.pbf")
private val GRAPH_DIR = File("data/graph")
/** The app build adds data/app-assets to the APK's assets, so the zip ships inside the app. */
private val GRAPH_ZIP = File("data/app-assets/graph.zip")

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "build" -> build()
        "expressways" -> expressways()
        "plazas" -> plazas()
        "route" -> route(
            args.drop(1).filterNot { it.startsWith("avoid=") || it.startsWith("track=") || it == "steps" }.map { it.toDouble() },
            Expressway.parseList(args.firstOrNull { it.startsWith("avoid=") }?.removePrefix("avoid=")),
            showSteps = "steps" in args,
            trackFile = args.firstOrNull { it.startsWith("track=") }?.removePrefix("track=")?.let(::File),
        )
        "tags" -> expresswayTags()
        "tolls" -> TollDataBuilder.build()
        "roads" -> roadChanges(RouteProfile.fromId(args[1]), args.drop(2).map { it.toDouble() })
        else -> {
            System.err.println("Commands: build | plazas | route LAT1 LON1 LAT2 LON2")
            exitProcess(1)
        }
    }
}

fun build() {
    require(PBF.exists()) { "Missing $PBF – download https://download.geofabrik.de/asia/philippines-latest.osm.pbf" }
    GRAPH_DIR.deleteRecursively()
    val start = System.currentTimeMillis()
    val hopper = HopperFactory.create(GRAPH_DIR, osmFile = PBF)
    hopper.importOrLoad()
    println("Graph built in ${(System.currentTimeMillis() - start) / 1000}s: " +
        "${hopper.baseGraph.nodes} nodes, ${hopper.baseGraph.edges} edges")
    writeEdgeExpressways(hopper)
    hopper.close()
    zipGraph()
}

/** Re-classifies the edges of the existing graph (after changing [Expressway.match]) and re-zips it. */
fun expressways() {
    val hopper = HopperFactory.create(GRAPH_DIR)
    check(hopper.load()) { "No graph in $GRAPH_DIR – run the build command first" }
    writeEdgeExpressways(hopper, verbose = true)
    hopper.close()
    zipGraph()
}

/**
 * Writes [EdgeExpressways.FILE_NAME]: one [Expressway.code] byte per edge, from the edge's OSM name. Only
 * expressway-like edges (motorway, trunk, their links, or tolled) are classified, so a city street that happens to
 * share a name is never blocked.
 */
fun writeEdgeExpressways(hopper: TollWiseHopper, verbose: Boolean = false) {
    val graph = hopper.baseGraph
    val na = graph.nodeAccess
    val roadClass = hopper.encodingManager.getEnumEncodedValue(RoadClass.KEY, RoadClass::class.java)
    val toll = hopper.encodingManager.getEnumEncodedValue(Toll.KEY, Toll::class.java)
    val codes = ByteArray(graph.edges)
    val km = DoubleArray(256)
    val unmatched = HashMap<String, Double>()
    val iter = graph.allEdges
    while (iter.next()) {
        val rc = iter.get(roadClass)
        if (rc != RoadClass.MOTORWAY && rc != RoadClass.TRUNK && iter.get(toll) != Toll.ALL) continue
        val lat = (na.getLat(iter.baseNode) + na.getLat(iter.adjNode)) / 2
        val name = iter.name
        val e = Expressway.match(name, lat)
        if (e != null) {
            codes[iter.edge] = e.code.toByte()
            km[e.code] += iter.distance / 1000
        } else if (!name.isNullOrBlank() && (rc == RoadClass.MOTORWAY || iter.get(toll) == Toll.ALL) && rc != RoadClass.OTHER) {
            unmatched.merge("$name [${rc.toString().lowercase()}]", iter.distance / 1000, Double::plus)
        }
    }
    File(GRAPH_DIR, EdgeExpressways.FILE_NAME).writeBytes(codes)
    println("Expressway edges (km of edge, both directions counted once):")
    Expressway.entries.forEach { println("  %-10s %7.1f km".format(it.label, km[it.code])) }
    if (verbose) {
        println("Largest unmatched expressway-like roads:")
        unmatched.entries.sortedByDescending { it.value }.take(40)
            .forEach { (n, k) -> println("  %7.1f km  %s".format(k, n)) }
    }
}

/** The app unpacks this zip to its own storage on first launch. */
fun zipGraph() {
    GRAPH_ZIP.parentFile.mkdirs()
    ZipOutputStream(GRAPH_ZIP.outputStream().buffered()).use { zip ->
        GRAPH_DIR.listFiles()!!.filter { it.isFile }.forEach { f ->
            zip.putNextEntry(ZipEntry(f.name))
            f.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
    val dirMb = GRAPH_DIR.listFiles()!!.sumOf { it.length() } / 1_048_576
    val zipMb = GRAPH_ZIP.length() / 1_048_576
    println("Graph folder: $dirMb MB, zip: $zipMb MB -> $GRAPH_ZIP")
}

/** Writes every OSM node tagged barrier=toll_booth, to help curate app/src/main/assets/tolls.json. */
fun plazas() {
    val booths = mutableListOf<ReaderNode>()
    OSMInputFile(PBF).setWorkerThreads(4).open().use { input ->
        while (true) {
            val element = input.next ?: break
            if (element is ReaderNode && element.getTag("barrier", "") == "toll_booth") booths += element
        }
    }
    val json = buildJsonArray {
        booths.sortedWith(compareBy({ it.getTag("operator", "") }, { it.getTag("name", "") })).forEach { n ->
            add(buildJsonObject {
                put("osmId", n.id)
                put("name", n.getTag("name", ""))
                put("operator", n.getTag("operator", ""))
                put("lat", n.lat)
                put("lon", n.lon)
            })
        }
    }
    val out = File("data/osm-toll-plazas.json")
    out.writeText(Json { prettyPrint = true }.encodeToString(JsonArray.serializer(), json))
    println("${booths.size} toll booths -> $out (${booths.count { it.getTag("name", "").isNotEmpty() }} named)")
}

/** Diagnostic: how ways with expressway refs (E1, E2 …) are tagged, to tune the no-toll profile. */
fun expresswayTags() {
    val counts = sortedMapOf<String, Int>()
    OSMInputFile(PBF).setWorkerThreads(4).open().use { input ->
        while (true) {
            val e = input.next ?: break
            if (e !is com.graphhopper.reader.ReaderWay) continue
            val ref = e.getTag("ref", "")
            val hw = e.getTag("highway", "")
            if (hw.isEmpty()) continue
            val eRef = ref.split(';', ',').map { it.trim() }.firstOrNull { it.matches(Regex("E\\d+")) }
            val toll = e.getTag("toll", "-")
            if (eRef != null || toll == "yes") {
                val name = e.getTag("name", "").take(40)
                val key = "${eRef ?: "-"} | $hw | toll=$toll" + if (eRef == null || toll != "yes") " | $name" else ""
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
    }
    counts.forEach { (k, v) -> println("%5d  %s".format(v, k)) }
}

/** Resamples a route to points about [stepM] apart and writes them as "lon lat" lines. */
fun writeTrack(points: List<LatLon>, file: File, stepM: Double = 100.0) {
    val out = mutableListOf(points.first())
    var carry = 0.0
    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        val d = Geo.distanceM(a, b)
        var t = stepM - carry
        while (t <= d) {
            val f = t / d
            out += LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
            t += stepM
        }
        carry = (carry + d) % stepM
    }
    out += points.last()
    file.writeText(out.joinToString("\n") { "%.6f %.6f".format(Locale.US, it.lon, it.lat) })
    println("            track: ${out.size} points -> $file")
}

/** Prints where a route changes road (name and ref), with coordinates: used to place virtual plazas. */
fun roadChanges(profile: RouteProfile, c: List<Double>) {
    val hopper = HopperFactory.create(GRAPH_DIR)
    check(hopper.load())
    val path = hopper.route(GHRequest(c[0], c[1], c[2], c[3]).setProfile(profile.id)
        .setPathDetails(listOf("street_name", "street_ref", "toll"))).best
    val pl = path.points
    for (key in listOf("street_name", "street_ref", "toll")) {
        println("--- $key")
        path.pathDetails[key].orEmpty().forEach { d ->
            println("  %.5f,%.5f  %s".format(pl.getLat(d.first), pl.getLon(d.first), d.value))
        }
    }
    hopper.close()
}

/**
 * @param trackFile if set, the fastest route's points about every 100 m are written there as "lon lat" lines,
 *   to replay as fake GPS on the emulator (`adb emu geo fix LON LAT`).
 */
fun route(c: List<Double>, avoid: Set<Expressway> = emptySet(), showSteps: Boolean = false, trackFile: File? = null) {
    require(c.size == 4) { "route needs LAT1 LON1 LAT2 LON2 [avoid=SKYWAY,STAR] [steps] [track=FILE]" }
    val hopper = HopperFactory.create(GRAPH_DIR)
    check(hopper.load()) { "No graph in $GRAPH_DIR – run the build command first" }
    val tollFile = File("app/src/main/assets/tolls.json")
    val calculator = if (tollFile.exists()) TollCalculator(TollDataset.parse(tollFile.readText())) else null
    if (avoid.isNotEmpty()) println("Avoiding: ${avoid.joinToString { it.label }} (LM routing)")
    for (profile in RouteProfile.entries) {
        repeat(2) { attempt -> // the first run warms up the JVM; the second gives a realistic timing
            val t0 = System.nanoTime()
            val rsp = hopper.route(
                GHRequest(c[0], c[1], c[2], c[3]).setProfile(profile.id)
                    .setLocale(Locale.ENGLISH)
                    .setPathDetails(ROUTE_PATH_DETAILS)
                    .applyAvoid(avoid)
            )
            val ms = (System.nanoTime() - t0) / 1_000_000
            if (attempt == 1) {
                if (rsp.hasErrors()) {
                    println("${profile.label}: ERROR ${rsp.errors}")
                } else {
                    val path = rsp.best
                    val refs = path.pathDetails["street_ref"].orEmpty()
                        .mapNotNull { it.value as? String }.filter { it.isNotBlank() }.distinct()
                    println("%-11s %6.1f km  %5d min  %4d ms  roads: %s".format(
                        profile.label, path.distance / 1000, path.time / 60_000, ms, refs.take(12).joinToString(" > ")))
                    val geo = RouteGeometry.from(path, hopper.edgeExpressways)
                    if (trackFile != null && profile == RouteProfile.FASTEST) writeTrack(geo.points, trackFile)
                    println("            expressways: " + geo.expressways.joinToString(" > ") { it.label })
                    if (showSteps) geo.steps.forEach { s ->
                        println("              @%-5d %6.0f m  %-12s %s".format(s.pointIndex, s.distanceM, s.maneuver, s.text))
                    }
                    if (calculator != null) {
                        val t0Toll = System.nanoTime()
                        val tolls = calculator.calculate(geo.points, VehicleClass.CLASS_1, geo.onTollRoad)
                        val tollMs = (System.nanoTime() - t0Toll) / 1_000_000
                        println("            tolls (Class 1): ₱%.0f%s  [%d ms]".format(
                            tolls.total, if (tolls.hasUnknownFees) " + unknown" else "", tollMs))
                        tolls.charges.forEach { c ->
                            println("              %-16s %-40s %s".format(c.expressway, c.description, c.fee?.let { "₱%.0f".format(it) } ?: "?"))
                        }
                        println("            stops: " + tolls.stops.joinToString { "${it.role.name.lowercase()} ${it.hit.plaza.name}" })
                    }
                }
            }
        }
    }
    hopper.close()
}
