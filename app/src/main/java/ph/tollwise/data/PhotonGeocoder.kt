package ph.tollwise.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import ph.tollwise.core.geo.LatLon

data class Place(val name: String, val detail: String, val location: LatLon)

/** Place search with Photon (komoot), an OpenStreetMap geocoder. Results are limited to the Philippines. */
class PhotonGeocoder(private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun search(query: String, near: LatLon?): List<Place> = withContext(Dispatchers.IO) {
        val url = "https://photon.komoot.io/api/".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "8")
            .addQueryParameter("lang", "en")
            .addQueryParameter("bbox", PH_BBOX)
            .apply {
                if (near != null) {
                    addQueryParameter("lat", near.lat.toString())
                    addQueryParameter("lon", near.lon.toString())
                }
            }
            .build()
        val request = Request.Builder().url(url).header("User-Agent", "TollWisePH/0.1 (Android)").build()
        http.newCall(request).execute().use { rsp ->
            if (!rsp.isSuccessful) error("Search failed (HTTP ${rsp.code})")
            parse(rsp.body.string())
        }
    }

    private fun parse(body: String): List<Place> =
        json.parseToJsonElement(body).jsonObject["features"]?.jsonArray.orEmpty().mapNotNull { feature ->
            val obj = feature.jsonObject
            val coords = obj["geometry"]?.jsonObject?.get("coordinates")?.jsonArray ?: return@mapNotNull null
            val props = obj["properties"]?.jsonObject ?: JsonObject(emptyMap())
            fun prop(key: String) = props[key]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            val name = prop("name") ?: listOfNotNull(prop("housenumber"), prop("street")).joinToString(" ").ifBlank { null }
                ?: return@mapNotNull null
            val detail = listOfNotNull(prop("street").takeIf { it != name }, prop("district"), prop("city"), prop("state"))
                .distinct().joinToString(", ")
            Place(name, detail, LatLon(coords[1].jsonPrimitive.double, coords[0].jsonPrimitive.double))
        }.distinctBy { it.name to it.detail }

    private companion object {
        /** minLon,minLat,maxLon,maxLat around the Philippines. */
        const val PH_BBOX = "116.9,4.5,126.7,21.2"
    }
}
