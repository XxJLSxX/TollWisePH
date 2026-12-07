package ph.tollwise.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ph.tollwise.AppContainer
import ph.tollwise.core.geo.LatLon
import ph.tollwise.core.geo.RouteProgress
import ph.tollwise.core.toll.PlazaHit
import ph.tollwise.core.toll.TollBreakdown
import ph.tollwise.core.toll.VehicleClass
import ph.tollwise.data.Place
import ph.tollwise.routing.RawRoute

sealed interface GraphState {
    data object Checking : GraphState
    data class Installing(val progress: Float) : GraphState
    data object Ready : GraphState
    data object Missing : GraphState
    data class Failed(val message: String) : GraphState
}

data class RouteOption(val raw: RawRoute, val toll: TollBreakdown) {
    val label: String get() = raw.profiles.joinToString(" · ") { it.label }
}

/** Live trip state while following a route. */
data class FollowState(
    val remainingM: Double,
    val remainingMs: Long,
    val nextPlaza: PlazaHit?,
    val nextPlazaInM: Double?,
    val offRoute: Boolean,
)

/** Which search box is being edited. */
enum class SearchField { FROM, TO }

data class UiState(
    val graph: GraphState = GraphState.Checking,
    val vehicle: VehicleClass = VehicleClass.CLASS_1,
    val myLocation: LatLon? = null,
    /** Null means "my location". */
    val from: Place? = null,
    val to: Place? = null,
    val editing: SearchField? = null,
    val query: String = "",
    val suggestions: List<Place> = emptyList(),
    val searching: Boolean = false,
    val routing: Boolean = false,
    val routes: List<RouteOption> = emptyList(),
    val selected: Int = 0,
    val follow: FollowState? = null,
    val message: String? = null,
    val tollDataUpdated: String = "",
) {
    val selectedRoute: RouteOption? get() = routes.getOrNull(selected)
}

class MainViewModel(private val app: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private var searchJob: Job? = null
    private var locationJob: Job? = null
    private var progress: RouteProgress? = null
    private var lastAlongM = 0.0

    init {
        viewModelScope.launch { app.settings.vehicleClass.collect { v -> _state.update { it.copy(vehicle = v) }; recalcTolls() } }
        viewModelScope.launch { prepareGraph() }
        viewModelScope.launch {
            runCatching { app.tollData.updated }.onSuccess { d -> _state.update { it.copy(tollDataUpdated = d) } }
        }
    }

    private suspend fun prepareGraph() {
        val installer = app.graphInstaller
        try {
            if (!installer.isInstalled()) {
                if (!installer.hasBundledGraph()) {
                    _state.update { it.copy(graph = GraphState.Missing) }
                    return
                }
                _state.update { it.copy(graph = GraphState.Installing(0f)) }
                installer.install { p -> _state.update { it.copy(graph = GraphState.Installing(p)) } }
            }
            app.routeEngine.load()
            _state.update { it.copy(graph = GraphState.Ready) }
        } catch (e: Throwable) {
            _state.update { it.copy(graph = GraphState.Failed(e.message ?: e.javaClass.simpleName)) }
        }
    }

    /** Called once the location permission is granted. */
    fun startLocation() {
        if (locationJob != null || !app.location.hasPermission()) return
        locationJob = viewModelScope.launch {
            app.location.updates().collect { loc ->
                _state.update { it.copy(myLocation = loc) }
                updateFollow(loc)
            }
        }
    }

    fun setVehicle(v: VehicleClass) = viewModelScope.launch { app.settings.setVehicleClass(v) }

    fun edit(field: SearchField?) {
        _state.update { it.copy(editing = field, query = "", suggestions = emptyList()) }
    }

    fun onQuery(text: String) {
        _state.update { it.copy(query = text) }
        searchJob?.cancel()
        if (text.trim().length < 3) {
            _state.update { it.copy(suggestions = emptyList(), searching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(300) // wait for the user to stop typing
            _state.update { it.copy(searching = true) }
            val result = runCatching { app.geocoder.search(text.trim(), state.value.myLocation) }
            _state.update {
                it.copy(
                    searching = false,
                    suggestions = result.getOrDefault(emptyList()),
                    message = result.exceptionOrNull()?.let { e -> "Search unavailable: ${e.message}" },
                )
            }
        }
    }

    fun pick(place: Place?) {
        val field = state.value.editing ?: SearchField.TO
        _state.update {
            if (field == SearchField.FROM) it.copy(from = place, editing = null, suggestions = emptyList())
            else it.copy(to = place, editing = null, suggestions = emptyList())
        }
        route()
    }

    /** Long-press on the map sets the destination. */
    fun setDestination(point: LatLon) {
        _state.update { it.copy(to = Place("Dropped pin", "%.5f, %.5f".format(point.lat, point.lon), point), editing = null) }
        route()
    }

    fun swap() {
        val s = state.value
        val myLoc = s.myLocation
        val newFrom = s.to
        val newTo = s.from ?: myLoc?.let { Place("My location", "", it) }
        _state.update { it.copy(from = newFrom, to = newTo) }
        route()
    }

    fun select(index: Int) = _state.update { it.copy(selected = index) }

    fun clearMessage() = _state.update { it.copy(message = null) }

    fun clearRoutes() {
        stopFollow()
        _state.update { it.copy(to = null, routes = emptyList(), selected = 0) }
    }

    private fun route() {
        val s = state.value
        val to = s.to ?: return
        val from = s.from?.location ?: s.myLocation
        if (from == null) {
            _state.update { it.copy(message = "Waiting for your location – or pick a starting point.") }
            return
        }
        if (s.graph != GraphState.Ready) {
            _state.update { it.copy(message = "The road data is still being prepared.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(routing = true, routes = emptyList()) }
            val result = runCatching { app.routeEngine.route(from, to.location) }
            val routes = result.getOrDefault(emptyList()).map { RouteOption(it, tolls(it)) }
            _state.update {
                it.copy(
                    routing = false,
                    routes = routes,
                    selected = 0,
                    message = when {
                        result.isFailure -> "Routing failed: ${result.exceptionOrNull()?.message}"
                        routes.isEmpty() -> "No route found. Both points must be on Luzon roads."
                        else -> null
                    },
                )
            }
        }
    }

    private fun tolls(raw: RawRoute): TollBreakdown =
        app.tollCalculator.calculate(raw.points, state.value.vehicle, raw.onTollRoad)

    private fun recalcTolls() {
        _state.update { s -> s.copy(routes = s.routes.map { it.copy(toll = tolls(it.raw)) }) }
    }

    fun startFollow() {
        val route = state.value.selectedRoute ?: return
        progress = RouteProgress(route.raw.points)
        lastAlongM = 0.0
        _state.update { it.copy(follow = FollowState(route.raw.distanceM, route.raw.timeMs, route.toll.plazas.firstOrNull(),
            route.toll.plazas.firstOrNull()?.alongRouteM, offRoute = false)) }
        state.value.myLocation?.let(::updateFollow)
    }

    fun stopFollow() {
        progress = null
        _state.update { it.copy(follow = null) }
    }

    private fun updateFollow(loc: LatLon) {
        val p = progress ?: return
        val route = state.value.selectedRoute ?: return
        val at = p.locate(loc, lastAlongM)
        lastAlongM = at.alongM
        val remaining = (p.lengthM - at.alongM).coerceAtLeast(0.0)
        val next = route.toll.plazas.firstOrNull { it.alongRouteM > at.alongM }
        _state.update {
            it.copy(follow = FollowState(
                remainingM = remaining,
                remainingMs = if (p.lengthM > 0) (route.raw.timeMs * remaining / p.lengthM).toLong() else 0,
                nextPlaza = next,
                nextPlazaInM = next?.let { n -> n.alongRouteM - at.alongM },
                offRoute = at.offRouteM > 80,
            ))
        }
    }

    /** The cheapest and fastest routes, for the badges on the route cards. */
    fun badges(routes: List<RouteOption>): Map<Int, List<String>> {
        if (routes.size < 2) return emptyMap()
        val out = sortedMapOf<Int, MutableList<String>>()
        // Compare whole minutes, as displayed: on a tie the cheaper route is the "fastest".
        val fastest = routes.indices.minWith(
            compareBy<Int>({ Math.round(routes[it].raw.timeMs / 60_000.0) }, { routes[it].toll.total })
        )
        val cheapest = routes.indices.minBy { routes[it].toll.total }
        out.getOrPut(fastest) { mutableListOf() } += "Fastest"
        if (routes[cheapest].toll.total < routes[fastest].toll.total) out.getOrPut(cheapest) { mutableListOf() } += "Cheapest"
        return out
    }
}
