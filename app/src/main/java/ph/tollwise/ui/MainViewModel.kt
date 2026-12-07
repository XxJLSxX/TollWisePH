package ph.tollwise.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ph.tollwise.AppContainer
import ph.tollwise.core.coding.NumberCoding
import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon
import ph.tollwise.core.geo.RouteProgress
import ph.tollwise.core.nav.NavGuide
import ph.tollwise.core.nav.NavStep
import ph.tollwise.core.routing.Expressway
import ph.tollwise.core.toll.StopRole
import ph.tollwise.core.toll.TollBreakdown
import ph.tollwise.core.toll.TollStop
import ph.tollwise.core.toll.VehicleClass
import ph.tollwise.data.Place
import ph.tollwise.location.Fix
import ph.tollwise.routing.RawRoute
import java.time.LocalDateTime

sealed interface GraphState {
    data object Checking : GraphState
    data class Installing(val progress: Float) : GraphState
    data object Ready : GraphState
    data object Missing : GraphState
    data class Failed(val message: String) : GraphState
}

/**
 * A route option with its tolls. After a reroute, [drivenPoints] is the part of the trip already driven, with one
 * toll-road flag per point ([drivenFlags]): tolls are computed over driven + new route, so a closed-system entry
 * passed before the reroute still counts. [tollOffsetM] converts toll "along route" distances to this route's.
 */
data class RouteOption(
    val raw: RawRoute,
    val toll: TollBreakdown,
    val drivenPoints: List<LatLon> = emptyList(),
    val drivenFlags: BooleanArray = BooleanArray(0),
    val tollOffsetM: Double = 0.0,
    /** Set when the route is on EDSA during number coding for the user's plate: "Coding on EDSA, 7–10 AM". */
    val codingNote: String? = null,
) {
    val label: String
        get() = if (raw.prefer.isNotEmpty()) "Via ${raw.via}" else raw.profiles.joinToString(" · ") { it.label }

    /** Tolled expressways on the route whose fee the toll data can't work out (no plaza location yet). */
    val missingFees: List<Expressway>
        get() = Expressway.missingFees(raw.expresswayMetres, toll.plazas.map { it.system.id }.toSet())

    /** Some fee on this route is unknown: the total leaves it out. */
    val feeUnknown: Boolean get() = toll.hasUnknownFees || missingFees.isNotEmpty()
}

/** Live trip state while following a route. */
data class FollowState(
    val remainingM: Double,
    val remainingMs: Long,
    /** The maneuver being approached, and how far away it is. */
    val next: NavStep?,
    val nextInM: Double,
    val then: NavStep?,
    val nextStop: TollStop?,
    val nextStopInM: Double?,
    val offRoute: Boolean,
    val rerouting: Boolean = false,
    /** Map rotation, degrees clockwise from north. */
    val bearing: Double = 0.0,
    /** How far along the current route the car is, in metres: the map hides the part already driven. */
    val alongM: Double = 0.0,
)

/** Which search box is being edited. */
enum class SearchField { FROM, TO }

data class UiState(
    val graph: GraphState = GraphState.Checking,
    val vehicle: VehicleClass = VehicleClass.CLASS_1,
    val myLocation: LatLon? = null,
    /** Direction of travel from GPS, degrees clockwise from north, for the location arrow. Null until moving. */
    val myBearing: Float? = null,
    /** Null means "my location". */
    val from: Place? = null,
    val to: Place? = null,
    val editing: SearchField? = null,
    val query: String = "",
    val suggestions: List<Place> = emptyList(),
    val searching: Boolean = false,
    val routing: Boolean = false,
    val routes: List<RouteOption> = emptyList(),
    /** True while more options (other expressways) are being looked for, after the first ones are shown. */
    val findingMore: Boolean = false,
    val selected: Int = 0,
    /** Expressways the user switched off. Every route option avoids them. */
    val avoid: Set<Expressway> = emptySet(),
    /** False if the installed graph has no expressway ids (an old build): then the chips are hidden. */
    val canAvoid: Boolean = false,
    val follow: FollowState? = null,
    /** Set when a trip ends at the destination, for the "You have arrived" card. */
    val arrivedAt: String? = null,
    /** Index into the selected route's toll stops: the plaza whose details card is open. */
    val openStop: Int? = null,
    val plazaTipSeen: Boolean = true,
    val voiceMuted: Boolean = false,
    /** Last digit of the user's plate, for number coding on EDSA. Null if not set. */
    val plateDigit: Int? = null,
    val message: String? = null,
    val tollDataUpdated: String = "",
) {
    val selectedRoute: RouteOption? get() = routes.getOrNull(selected)

    /** Expressways to offer as chips: everything any option uses, plus what is switched off. */
    val expresswayChoices: List<Expressway>
        get() = (routes.flatMap { it.raw.expressways } + avoid).distinct().sortedBy { it.ordinal }
}

class MainViewModel(private val app: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private var searchJob: Job? = null
    private var routeJob: Job? = null
    private var locationJob: Job? = null

    // Follow mode. Kept out of UiState: they change every fix and the UI doesn't draw them directly.
    private var progress: RouteProgress? = null
    private var guide: NavGuide? = null
    private var lastAlongM = 0.0
    private var offRouteFixes = 0
    private var lastRerouteMs = 0L
    private var lastFix: Fix? = null
    /** Plazas already announced, by system and plaza id, so a reroute doesn't repeat an alert. */
    private val alertedStops = HashSet<String>()
    /** The user switched EDSA on or off themselves: then number coding doesn't switch it off again. */
    private var edsaChosen = false

    init {
        viewModelScope.launch { app.settings.vehicleClass.collect { v -> _state.update { it.copy(vehicle = v) }; recalcTolls() } }
        viewModelScope.launch { app.settings.plazaTipSeen.collect { seen -> _state.update { it.copy(plazaTipSeen = seen) } } }
        viewModelScope.launch {
            app.settings.plateDigit.collect { d ->
                _state.update { s -> s.copy(plateDigit = d, routes = s.routes.map { it.copy(codingNote = codingNote(it.raw, d)) }) }
            }
        }
        viewModelScope.launch {
            app.settings.voiceMuted.collect { muted ->
                app.voice.muted = muted
                _state.update { it.copy(voiceMuted = muted) }
            }
        }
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
            _state.update { it.copy(graph = GraphState.Ready, canAvoid = app.routeEngine.canAvoid) }
        } catch (e: Throwable) {
            _state.update { it.copy(graph = GraphState.Failed(e.message ?: e.javaClass.simpleName)) }
        }
    }

    /** Called once the location permission is granted. */
    fun startLocation() {
        if (locationJob != null || !app.location.hasPermission()) return
        locationJob = viewModelScope.launch {
            app.location.updates().collect { fix ->
                lastFix = fix
                // GPS bearing is noise when standing still: keep the last one from when the car moved.
                val heading = fix.bearing?.takeIf { (fix.speedMps ?: 0f) > 1.5f }
                _state.update { it.copy(myLocation = fix.position, myBearing = heading ?: it.myBearing) }
                updateFollow(fix)
            }
        }
    }

    fun setVehicle(v: VehicleClass) = viewModelScope.launch { app.settings.setVehicleClass(v) }

    fun setPlateDigit(d: Int?) = viewModelScope.launch { app.settings.setPlateDigit(d) }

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
            // attempt, not runCatching: when the user types on, this search is cancelled, and that is not an error.
            // (runCatching caught the cancellation and showed "Search unavailable: <coroutine> was cancelled".)
            val result = attempt { app.geocoder.search(text.trim(), state.value.myLocation) }
            _state.update {
                it.copy(
                    searching = false,
                    suggestions = result.getOrDefault(emptyList()),
                    message = result.exceptionOrNull()?.let { e -> searchError(e) },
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

    /** Long-press on the map sets the destination. Ignored while navigating, so a stray press can't end the trip. */
    fun setDestination(point: LatLon) {
        if (state.value.follow != null) return
        _state.update { it.copy(to = Place("Dropped pin", "%.5f, %.5f".format(point.lat, point.lon), point), editing = null) }
        route()
    }

    fun swap() {
        val s = state.value
        val myLoc = s.myLocation
        if (s.from == null && myLoc == null) {
            _state.update { it.copy(message = "Waiting for your location – or pick a starting point first.") }
            return
        }
        val newFrom = s.to
        val newTo = s.from ?: myLoc?.let { Place("My location", "", it) }
        _state.update { it.copy(from = newFrom, to = newTo) }
        route()
    }

    fun select(index: Int) = _state.update { it.copy(selected = index, openStop = null) }

    fun openStop(index: Int?) = _state.update { it.copy(openStop = index) }

    fun dismissPlazaTip() = viewModelScope.launch { app.settings.setPlazaTipSeen() }

    fun setVoiceMuted(muted: Boolean) = viewModelScope.launch {
        if (muted) app.voice.stop()
        app.settings.setVoiceMuted(muted)
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    fun dismissArrival() = _state.update { it.copy(arrivedAt = null) }

    fun clearRoutes() {
        stopFollow()
        routeJob?.cancel()
        edsaChosen = false
        _state.update {
            it.copy(to = null, routes = emptyList(), selected = 0, avoid = emptySet(), openStop = null, routing = false,
                findingMore = false)
        }
    }

    /** Switches an expressway on or off for every route option, and reroutes. */
    fun toggleAvoid(e: Expressway) {
        if (e == Expressway.EDSA) edsaChosen = true
        _state.update { it.copy(avoid = if (e in it.avoid) it.avoid - e else it.avoid + e) }
        route(keepRoutes = true)
    }

    /** @param keepRoutes keep showing the current options while routing (same trip, different expressways). */
    private fun route(keepRoutes: Boolean = false) {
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
        var avoid = s.avoid
        routeJob?.cancel()
        routeJob = viewModelScope.launch {
            _state.update {
                it.copy(routing = true, findingMore = false, routes = if (keepRoutes) it.routes else emptyList(), openStop = null)
            }
            var result = attempt { app.routeEngine.route(from, to.location, avoid) }
            var codingMessage: String? = null
            // Number coding: if the best route runs on EDSA while the user's plate is coded, look for one without
            // EDSA, unless the user chose EDSA themselves. Keep the EDSA routes when there is no other way.
            val digit = state.value.plateDigit
            val best = result.getOrNull()?.firstOrNull()
            if (digit != null && !edsaChosen && Expressway.EDSA !in avoid && best != null && codingNote(best, digit) != null) {
                val without = attempt { app.routeEngine.route(from, to.location, avoid + Expressway.EDSA) }
                if (without.getOrNull().orEmpty().isNotEmpty()) {
                    result = without
                    avoid = avoid + Expressway.EDSA
                    codingMessage = "EDSA avoided: number coding for your plate (ending in $digit). Tap EDSA to use it anyway."
                }
            }
            val raws = result.getOrDefault(emptyList())
            val routes = raws.map(::option)
            _state.update {
                it.copy(
                    routing = false,
                    routes = routes,
                    avoid = avoid,
                    selected = 0,
                    message = when {
                        result.isFailure -> "Routing failed: ${result.exceptionOrNull()?.message}"
                        routes.isEmpty() && avoid.isNotEmpty() ->
                            "No route without ${avoid.joinToString(" and ") { e -> e.label }}. Switch one back on."
                        routes.isEmpty() -> "No route found. Both points must be on Luzon roads."
                        else -> codingMessage
                    },
                )
            }
            // Then the options through other expressways, which take a few seconds more.
            if (raws.isEmpty() || !state.value.canAvoid) return@launch
            _state.update { it.copy(findingMore = true) }
            val extra = attempt { app.routeEngine.alternatives(from, to.location, avoid, raws) }.getOrDefault(emptyList())
            _state.update { it.copy(findingMore = false, routes = it.routes + extra.map(::option)) }
        }
    }

    private fun option(raw: RawRoute) =
        RouteOption(raw, tolls(raw), codingNote = codingNote(raw, state.value.plateDigit))

    /** "Coding on EDSA, 7–10 AM" if leaving now puts the car on EDSA during a coding window for its plate. */
    private fun codingNote(raw: RawRoute, digit: Int?): String? {
        val edsa = raw.edsaAlongM ?: return null
        if (digit == null || raw.distanceM <= 0) return null
        val now = LocalDateTime.now()
        // Assume an even pace along the route: good enough to tell whether EDSA comes before or after 7 AM.
        fun at(alongM: Double) = now.plusSeconds((raw.timeMs / 1000.0 * alongM / raw.distanceM).toLong())
        val window = NumberCoding.conflict(digit, at(edsa.start), at(edsa.endInclusive)) ?: return null
        return "Number coding on EDSA, ${NumberCoding.windowLabel(window)}"
    }

    private fun searchError(e: Throwable): String = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException ->
            "Search needs an internet connection. You can also long-press the map to drop a pin."
        else -> "Search unavailable: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun tolls(raw: RawRoute, drivenPoints: List<LatLon> = emptyList(), drivenFlags: BooleanArray = BooleanArray(0)): TollBreakdown =
        app.tollCalculator.calculate(drivenPoints + raw.points, state.value.vehicle, drivenFlags + raw.onTollRoad)

    private fun recalcTolls() {
        _state.update { s -> s.copy(routes = s.routes.map { it.copy(toll = tolls(it.raw, it.drivenPoints, it.drivenFlags)) }) }
    }

    // ---- Navigation ----

    fun startFollow() {
        // The permission dialog can deliver its result twice; don't restart (and re-announce) a running trip.
        if (state.value.follow != null) return
        val route = state.value.selectedRoute ?: return
        beginGuidance(route)
        alertedStops.clear()
        offRouteFixes = 0
        _state.update { it.copy(follow = initialFollow(route), openStop = null, arrivedAt = null) }
        app.voice.speak(route.raw.steps.firstOrNull()?.text ?: "Starting route", interrupt = true)
        lastFix?.let(::updateFollow)
    }

    fun stopFollow() {
        progress = null
        guide = null
        app.voice.stop()
        app.tollAlerts.clear()
        _state.update { it.copy(follow = null) }
    }

    private fun beginGuidance(route: RouteOption) {
        progress = RouteProgress(route.raw.points)
        guide = NavGuide(route.raw.points, route.raw.steps)
        lastAlongM = 0.0
    }

    private fun initialFollow(route: RouteOption): FollowState {
        val firstStop = route.toll.stops.firstOrNull { it.hit.alongRouteM >= route.tollOffsetM }
        return FollowState(
            remainingM = route.raw.distanceM,
            remainingMs = route.raw.timeMs,
            next = route.raw.steps.getOrNull(1),
            nextInM = route.raw.steps.firstOrNull()?.distanceM ?: 0.0,
            then = null,
            nextStop = firstStop,
            nextStopInM = firstStop?.let { it.hit.alongRouteM - route.tollOffsetM },
            offRoute = false,
            alongM = 0.0,
        )
    }

    private fun updateFollow(fix: Fix) {
        val p = progress ?: return
        val g = guide ?: return
        val route = state.value.selectedRoute ?: return
        val at = p.locate(fix.position, lastAlongM)
        // GPS in a city can be 20–30 m off: only call it off-route past the reported accuracy too.
        val offRoute = at.offRouteM > maxOf(OFF_ROUTE_M, (fix.accuracyM ?: 0f) * 1.5)
        if (offRoute) offRouteFixes++ else { offRouteFixes = 0; lastAlongM = at.alongM }
        val along = if (offRoute) lastAlongM else at.alongM

        val nav = g.status(along)
        if (!offRoute) g.announcement(nav)?.let { app.voice.speak(it) }

        // Toll plazas ahead, for the panel, a voice prompt and a notification.
        val stops = route.toll.stops
        val nextStop = stops.firstOrNull { it.hit.alongRouteM - route.tollOffsetM > along - 20 }
        val nextStopIn = nextStop?.let { it.hit.alongRouteM - route.tollOffsetM - along }
        if (nextStop != null && nextStopIn != null && !offRoute) alertStop(nextStop, nextStopIn)

        val moving = (fix.speedMps ?: 0f) > 2f && fix.bearing != null
        val current = state.value.follow
        _state.update {
            it.copy(follow = FollowState(
                remainingM = nav.remainingM,
                remainingMs = nav.remainingMs,
                next = nav.next,
                nextInM = nav.nextInM,
                then = nav.then,
                nextStop = nextStop,
                nextStopInM = nextStopIn,
                offRoute = offRoute,
                rerouting = current?.rerouting == true,
                bearing = if (moving) fix.bearing!!.toDouble() else nav.routeBearing,
                alongM = along,
            ))
        }

        if (!offRoute && nav.remainingM < ARRIVED_M) {
            arrive()
            return
        }
        val now = System.currentTimeMillis()
        if (offRouteFixes >= OFF_ROUTE_FIXES && now - lastRerouteMs > REROUTE_INTERVAL_MS && current?.rerouting != true) {
            reroute(fix, route, along)
        }
    }

    private fun alertStop(stop: TollStop, inM: Double) {
        val key = "${stop.hit.system.id}/${stop.hit.plaza.id}/${stop.role}"
        if (key in alertedStops) return
        // An entry is approached on a surface road; exits and barriers on the expressway, where you are faster and
        // need time to pick the right lane.
        val warnAt = if (stop.role == StopRole.ENTRY) 500.0 else 1000.0
        if (inM > warnAt) return
        alertedStops += key
        val s = stop.hit.system
        val name = "${s.expressway} ${stop.hit.plaza.name}"
        val fee = stop.charge.fee?.let { formatPeso(it) }
        val (title, body, spoken) = when (stop.role) {
            StopRole.ENTRY -> Triple(
                "Toll entry in ${formatDistance(inM)}: $name",
                "Use ${s.rfid}. " + (fee?.let { "The fare (≈$it, ${stop.charge.description}) is charged at the exit." }
                    ?: "Fare charged at the exit."),
                "Toll entry ahead, ${stop.hit.plaza.name}. Use ${s.rfid}.",
            )
            else -> Triple(
                "Toll plaza in ${formatDistance(inM)}: $name",
                (fee?.let { "≈$it" } ?: "Fee unknown") + " · ${s.rfid}" +
                    if (stop.role == StopRole.EXIT) " · ${stop.charge.description}" else "",
                "Toll plaza ahead, ${stop.hit.plaza.name}. " +
                    (stop.charge.fee?.let { "About ${it.toInt()} pesos, ${s.rfid}." } ?: "Use ${s.rfid}."),
            )
        }
        app.tollAlerts.show(title, body)
        app.voice.speak(spoken)
    }

    /** End of the trip. The routes stay on screen, so the toll summary can still be read. */
    private fun arrive() {
        val name = state.value.to?.name ?: "your destination"
        stopFollow()
        app.voice.speak("You have arrived at $name.", interrupt = true)
        _state.update { it.copy(arrivedAt = name) }
    }

    /** Off the route for a while: route again from here with the same profile and avoid list. */
    private fun reroute(fix: Fix, old: RouteOption, drivenAlongM: Double) {
        val to = state.value.to ?: return
        val profile = old.raw.profiles.first()
        lastRerouteMs = System.currentTimeMillis()
        _state.update { it.copy(follow = it.follow?.copy(rerouting = true)) }
        app.voice.speak("Rerouting", interrupt = true)
        viewModelScope.launch {
            val result = attempt {
                app.routeEngine.route(fix.position, to.location, state.value.avoid, only = profile, prefer = old.raw.prefer)
            }
            val raw = result.getOrNull()?.firstOrNull()
            if (raw == null || state.value.follow == null) {
                _state.update { it.copy(follow = it.follow?.copy(rerouting = false)) }
                return@launch
            }
            // Keep what was driven so far for the toll calculation (a closed-system entry, for example).
            val driven = RouteProgress(old.raw.points).driven(drivenAlongM)
            val drivenFlags = BooleanArray(driven.points.size) { k ->
                old.raw.onTollRoad.getOrElse(minOf(k, driven.segments - 1).coerceAtLeast(0)) { false }
            }
            val points = old.drivenPoints + driven.points
            val flags = old.drivenFlags + drivenFlags
            var offset = 0.0
            val all = points + raw.points.first()
            for (i in 1 until all.size) offset += Geo.distanceM(all[i - 1], all[i])
            val option = RouteOption(raw, tolls(raw, points, flags), points, flags, offset, codingNote(raw, state.value.plateDigit))
            beginGuidance(option)
            offRouteFixes = 0
            _state.update { s ->
                val routes = s.routes.toMutableList().also { list -> if (s.selected in list.indices) list[s.selected] = option }
                s.copy(routes = routes, follow = initialFollow(option))
            }
            lastFix?.let(::updateFollow)
        }
    }

    override fun onCleared() {
        app.voice.shutdown()
    }

    /** The cheapest and fastest routes, for the badges on the route cards. */
    fun badges(routes: List<RouteOption>): Map<Int, List<String>> {
        if (routes.size < 2) return emptyMap()
        val out = sortedMapOf<Int, MutableList<String>>()
        // Compare whole minutes, as displayed: on a tie the cheaper route is the "fastest".
        val fastest = routes.indices.minWith(
            compareBy<Int>({ Math.round(routes[it].raw.timeMs / 60_000.0) }, { routes[it].toll.total })
        )
        out.getOrPut(fastest) { mutableListOf() } += "Fastest"
        // A route with an unknown fee can't be called the cheapest: its total leaves that fee out.
        val known = routes.indices.filter { !routes[it].feeUnknown }
        val cheapest = known.minByOrNull { routes[it].toll.total }
        if (cheapest != null && routes[cheapest].toll.total < routes[fastest].toll.total) {
            out.getOrPut(cheapest) { mutableListOf() } += "Cheapest"
        }
        return out
    }

    /** Like runCatching, but lets cancellation through: a cancelled job must stop, not report an error. */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }

    private companion object {
        const val OFF_ROUTE_M = 50.0
        const val OFF_ROUTE_FIXES = 3
        const val REROUTE_INTERVAL_MS = 15_000L
        const val ARRIVED_M = 30.0
    }
}
