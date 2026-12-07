package ph.tollwise

import android.app.Application
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import ph.tollwise.core.toll.TollCalculator
import ph.tollwise.core.toll.TollDataset
import ph.tollwise.data.GraphInstaller
import ph.tollwise.data.PhotonGeocoder
import ph.tollwise.data.SettingsStore
import ph.tollwise.location.LocationTracker
import ph.tollwise.nav.TollAlerts
import ph.tollwise.nav.VoiceGuide
import ph.tollwise.routing.RouteEngine
import java.util.concurrent.TimeUnit

class TollWiseApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        container = AppContainer(this)
    }
}

/** Manual dependency container. The app is small enough not to need a DI framework. */
class AppContainer(app: Application) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    val graphInstaller = GraphInstaller(app)
    val routeEngine = RouteEngine(graphInstaller.graphDir)
    val tollData: TollDataset by lazy {
        TollDataset.parse(app.assets.open("tolls.json").bufferedReader().use { it.readText() })
    }
    val tollCalculator: TollCalculator by lazy { TollCalculator(tollData) }
    val geocoder = PhotonGeocoder(http)
    val settings = SettingsStore(app)
    val location = LocationTracker(app)
    val voice = VoiceGuide(app)
    val tollAlerts = TollAlerts(app)
}
