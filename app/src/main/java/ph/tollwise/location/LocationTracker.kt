package ph.tollwise.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import ph.tollwise.core.geo.LatLon

/** One GPS fix. [bearing] and [speedMps] are null when the device doesn't know them (e.g. standing still). */
data class Fix(
    val position: LatLon,
    val bearing: Float?,
    val speedMps: Float?,
    val accuracyM: Float?,
    val timeMs: Long,
)

private fun Location.toFix() = Fix(
    position = LatLon(latitude, longitude),
    bearing = if (hasBearing()) bearing else null,
    speedMps = if (hasSpeed()) speed else null,
    accuracyM = if (hasAccuracy()) accuracy else null,
    timeMs = time,
)

/** GPS fixes from the Fused Location Provider while someone is collecting the flow. */
class LocationTracker(private val context: Context) {
    private val client = LocationServices.getFusedLocationProviderClient(context)

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Emits the position about once a second. Call only after the location permission is granted. */
    @SuppressLint("MissingPermission")
    fun updates(): Flow<Fix> = callbackFlow {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { trySend(it.toFix()) }
            }
        }
        client.lastLocation.addOnSuccessListener { loc -> loc?.let { trySend(it.toFix()) } }
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        awaitClose { client.removeLocationUpdates(callback) }
    }
}
