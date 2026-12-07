package ph.tollwise.core.routing

import com.graphhopper.GraphHopperConfig
import java.io.File

/** Builds a configured [TollWiseHopper]. The PC graph builder and the app both use this, so their settings match. */
object HopperFactory {

    /** Highway types cars can't use. Leaving them out keeps the graph small enough for a phone. */
    private const val IGNORED_HIGHWAYS =
        "footway,cycleway,path,pedestrian,steps,bridleway,track,corridor,platform,construction,proposed,bus_guideway,escape,raceway"

    /**
     * @param graphDir folder holding the built graph
     * @param osmFile the OSM extract to import, or null to only load an existing graph
     * @param memoryMapped true on the phone: the graph files are memory-mapped, not copied into the Java heap
     */
    fun create(graphDir: File, osmFile: File? = null, memoryMapped: Boolean = false): TollWiseHopper {
        val config = GraphHopperConfig()
            .putObject("graph.location", graphDir.absolutePath)
            .putObject("graph.encoded_values", Profiles.ENCODED_VALUES)
            .putObject("import.osm.ignored_highways", IGNORED_HIGHWAYS)
            .putObject("prepare.min_network_size", 200)
            .putObject("graph.dataaccess.default_type", if (memoryMapped) "MMAP" else "RAM_STORE")
            .setProfiles(Profiles.graphHopperProfiles())
            .setCHProfiles(Profiles.chProfiles())
            .setLMProfiles(Profiles.lmProfiles())
            .putObject("prepare.lm.landmarks", Profiles.LANDMARKS)
        if (osmFile != null) config.putObject("datareader.file", osmFile.absolutePath)
        return TollWiseHopper().apply { init(config) }
    }
}
