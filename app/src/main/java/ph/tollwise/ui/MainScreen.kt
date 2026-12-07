package ph.tollwise.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ph.tollwise.core.nav.Maneuver
import ph.tollwise.core.toll.StopRole
import ph.tollwise.core.toll.TollBreakdown
import ph.tollwise.core.toll.TollStop
import ph.tollwise.core.toll.VehicleClass
import java.text.DateFormat
import java.util.Date
import kotlin.math.cos
import kotlin.math.sin

private val Amber = Color(0xFFFFC629)
private val Ink = Color(0xFF1F2937)
private val NavBlue = Color(0xFF0B5FFF)
private val Danger = Color(0xFFE5484D)
private val Good = Color(0xFF16A34A)

/** Share of the screen height the routes panel may take, and the camera keeps the route above. */
private const val PANEL_SHARE = 0.45f

@Composable
fun MainScreen(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = remember { (context.applicationContext as ph.tollwise.TollWiseApp).container }
    var locationGranted by remember { mutableStateOf(app.location.hasPermission()) }
    var cameraRequest by remember { mutableIntStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        locationGranted = result.values.any { it }
        if (locationGranted) vm.startLocation()
    }
    // Toll plaza alerts need the notification permission on Android 13+. Ask when navigation starts; the trip
    // starts either way.
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.startFollow() }
    val start: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 && !app.tollAlerts.canPost()) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else vm.startFollow()
    }
    LaunchedEffect(Unit) {
        if (locationGranted) vm.startLocation()
        else permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    // Centre on the user the first time we know where they are.
    var centred by remember { mutableStateOf(false) }
    LaunchedEffect(state.myLocation != null) {
        if (state.myLocation != null && !centred) { centred = true; cameraRequest++ }
    }

    val following = state.follow != null
    // Guidance only runs while the app is on screen, so keep the screen on during a trip.
    val view = LocalView.current
    DisposableEffect(following) {
        view.keepScreenOn = following
        onDispose { view.keepScreenOn = false }
    }
    val showRoutes = !following && state.editing == null && state.to != null &&
        (state.routes.isNotEmpty() || state.avoid.isNotEmpty())
    val stops = state.selectedRoute?.toll?.stops.orEmpty()

    Box(Modifier.fillMaxSize()) {
        MapLibreView(
            modifier = Modifier.fillMaxSize(),
            state = state,
            locationEnabled = locationGranted,
            cameraRequest = cameraRequest,
            bottomCover = if (showRoutes) PANEL_SHARE else 0.3f,
            onLongPress = vm::setDestination,
            onStopClick = { vm.openStop(it) },
        )

        StatusBarScrim()

        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp)) {
            if (following) NavBanner(state.follow!!)
            else SearchCard(state, vm)
            // What the yellow dots are, whenever they are on the map.
            if (!following && state.editing == null && stops.isNotEmpty()) {
                Spacer(Modifier.size(8.dp))
                PlazaLegend()
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.End) {
                SmallFloatingActionButton(
                    onClick = { cameraRequest++ },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                ) { LocateIcon(MaterialTheme.colorScheme.primary) }
            }
            val open = state.openStop?.let { stops.getOrNull(it) }
            when {
                state.arrivedAt != null -> ArrivedCard(state.arrivedAt!!, vm::dismissArrival)
                open != null && !following -> StopCard(open, onClose = { vm.openStop(null) })
                !state.plazaTipSeen && !following && stops.isNotEmpty() && state.editing == null -> PlazaTip(vm::dismissPlazaTip)
            }
            when {
                following -> FollowPanel(state, vm)
                showRoutes -> RoutesPanel(state, vm, start)
                state.routing -> Card(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Finding routes…")
                    }
                }
            }
        }

        GraphOverlay(state.graph)

        state.message?.let { msg ->
            LaunchedEffect(msg) { delay(4000); vm.clearMessage() }
            Snackbar(
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 140.dp, start = 12.dp, end = 12.dp),
                action = { TextButton(onClick = vm::clearMessage) { Text("OK") } },
            ) { Text(msg) }
        }
    }
}

/** Darkens the top of the map so the clock and status icons stay readable on light map colours. */
@Composable
private fun StatusBarScrim() {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(
        Modifier.fillMaxWidth().height(top + 16.dp)
            .background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent)))
    )
}

@Composable
private fun SearchCard(state: UiState, vm: MainViewModel) {
    Card(
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        if (state.editing != null) {
            SearchEditor(state, vm)
        } else {
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    PlaceRow(dot = MaterialTheme.colorScheme.primary, text = state.from?.name ?: "My location") { vm.edit(SearchField.FROM) }
                    HorizontalDivider(Modifier.padding(start = 24.dp))
                    PlaceRow(dot = Danger, text = state.to?.name ?: "Where to?", hint = state.to == null) { vm.edit(SearchField.TO) }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    VehicleChip(state.vehicle, state.plateDigit, vm::setVehicle, vm::setPlateDigit)
                    Row {
                        TextButton(onClick = vm::swap) { Text("⇅", fontSize = 18.sp) }
                        if (state.to != null) TextButton(onClick = vm::clearRoutes) { Text("✕", fontSize = 16.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceRow(dot: Color, text: String, hint: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(dot, CircleShape))
        Spacer(Modifier.width(14.dp))
        Text(
            text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (hint) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            fontSize = 16.sp,
        )
    }
}

@Composable
private fun VehicleChip(current: VehicleClass, plate: Int?, onPick: (VehicleClass) -> Unit, onPlate: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var plateDialog by remember { mutableStateOf(false) }
    if (plateDialog) PlateDialog(plate, onPick = { onPlate(it); plateDialog = false }, onDismiss = { plateDialog = false })
    Box {
        Text(
            "Class ${current.index + 1} ▾",
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                .clickable { open = true }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            fontSize = 13.sp,
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            VehicleClass.entries.forEach { v ->
                DropdownMenuItem(text = { Text(v.label) }, onClick = { onPick(v); open = false })
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(if (plate == null) "Number coding: set plate…" else "Number coding: plate ending $plate") },
                onClick = { open = false; plateDialog = true },
            )
        }
    }
}

/** Picks the plate's last digit, which decides the number coding day on EDSA. */
@Composable
private fun PlateDialog(current: Int?, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Last digit of your plate") },
        text = {
            Column {
                Text(
                    "Routes then avoid EDSA when it is your coding day and time (weekdays 7–10 AM and 5–8 PM). " +
                        "Holidays and exemptions are not included, and other Metro Manila roads have coding too.",
                    fontSize = 13.sp,
                )
                Spacer(Modifier.size(12.dp))
                for (row in listOf(listOf(1, 2, 3, 4, 5), listOf(6, 7, 8, 9, 0))) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { d ->
                            FilterChip(selected = d == current, onClick = { onPick(d) }, label = { Text("$d") })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { if (current != null) TextButton(onClick = { onPick(null) }) { Text("Clear") } },
    )
}

@Composable
private fun SearchEditor(state: UiState, vm: MainViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(state.editing) { focus.requestFocus() }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = state.query,
                onValueChange = vm::onQuery,
                modifier = Modifier.weight(1f).focusRequester(focus),
                placeholder = { Text(if (state.editing == SearchField.FROM) "Starting point" else "Search destination") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                ),
            )
            if (state.searching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            TextButton(onClick = { vm.edit(null) }) { Text("Cancel") }
        }
        // The list sizes to its content, up to the space left above the keyboard. (Padding the list by the keyboard
        // height instead squeezed the results into one clipped row above an empty block.)
        val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        val room = (LocalConfiguration.current.screenHeightDp.dp - keyboard - 170.dp).coerceIn(120.dp, 360.dp)
        LazyColumn(Modifier.heightIn(max = room)) {
            if (state.editing == SearchField.FROM) {
                item { SuggestionRow("My location", "Use GPS") { vm.pick(null) } }
            }
            items(state.suggestions) { place -> SuggestionRow(place.name, place.detail) { vm.pick(place) } }
            if (state.query.length >= 3 && !state.searching && state.suggestions.isEmpty()) {
                item { Text("No places found", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (state.query.isEmpty() && state.editing == SearchField.TO) {
                item {
                    Text("Tip: long-press the map to drop a destination pin.", Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(title: String, detail: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail.isNotBlank()) Text(detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---- Toll plaza explanations ----

@Composable
private fun PlazaLegend() {
    Row(
        Modifier
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).background(Amber, CircleShape).border(2.dp, Ink, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text("Toll plaza on your route · tap for the fee", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun PlazaTip(onDismiss: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 6.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF4CC)),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(18.dp).background(Amber, CircleShape).border(2.dp, Ink, CircleShape))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("What are the yellow dots?", fontWeight = FontWeight.SemiBold, color = Ink)
                Text(
                    "Toll plazas where you pay on this route. Tap one for its fee and RFID. " +
                        "While navigating, you get an alert before each one.",
                    fontSize = 13.sp, color = Ink,
                )
            }
            TextButton(onClick = onDismiss) { Text("Got it", color = NavBlue) }
        }
    }
}

@Composable
private fun StopCard(stop: TollStop, onClose: () -> Unit) {
    val s = stop.hit.system
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 6.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(6.dp),
    ) {
        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp).background(Amber, CircleShape).border(2.dp, Ink, CircleShape))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${s.expressway} · ${stop.hit.plaza.name}", fontWeight = FontWeight.SemiBold)
                val fee = stop.charge.fee?.let { (if (stop.charge.estimated) "≈" else "") + formatPeso(it) } ?: "fee unknown"
                Text(
                    when (stop.role) {
                        StopRole.BARRIER -> "Pay $fee here · ${s.rfid}"
                        StopRole.ENTRY -> "Entry: no payment here. $fee for ${stop.charge.description}, charged at the exit · ${s.rfid}"
                        StopRole.EXIT -> "Exit: pay $fee for ${stop.charge.description} · ${s.rfid}"
                    },
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onClose) { Text("✕") }
        }
    }
}

// ---- Routes ----

@Composable
private fun RoutesPanel(state: UiState, vm: MainViewModel, onStart: () -> Unit) {
    val badges = remember(state.routes) { vm.badges(state.routes) }
    val maxHeight: Dp = (LocalConfiguration.current.screenHeightDp * PANEL_SHARE).dp
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(8.dp),
    ) {
        Column(Modifier.heightIn(max = maxHeight)) {
            if (state.routing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.canAvoid && state.expresswayChoices.isNotEmpty()) AvoidChips(state, vm)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                if (state.routes.isEmpty() && !state.routing) {
                    Text("No route with these expressways switched off. Switch one back on.",
                        Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                state.routes.forEachIndexed { i, route ->
                    if (i == state.selected) SelectedRoute(route, badges[i].orEmpty(), onStart)
                    else CompactRoute(route, badges[i].orEmpty()) { vm.select(i) }
                }
                if (state.findingMore) {
                    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Looking for routes through other expressways…", fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "Toll rates as of ${state.tollDataUpdated}. ${state.vehicle.label}. Fees are a guide – always check the operator's posted rates.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/** One chip per expressway: on = the routes may use it, off = every option avoids it. */
@Composable
private fun AvoidChips(state: UiState, vm: MainViewModel) {
    Column(Modifier.padding(top = 10.dp, start = 12.dp, end = 12.dp)) {
        Text("Roads to use", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            state.expresswayChoices.forEach { e ->
                val on = e !in state.avoid
                FilterChip(
                    selected = on,
                    onClick = { vm.toggleAvoid(e) },
                    enabled = !state.routing,
                    label = {
                        Text(e.label, textDecoration = if (on) null else TextDecoration.LineThrough)
                    },
                    leadingIcon = { Text(if (on) "✓" else "✕", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                    ),
                )
            }
        }
    }
}

@Composable
private fun SelectedRoute(route: RouteOption, badges: List<String>, onStart: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(route.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            badges.forEach { Badge(it) }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(formatDuration(route.raw.timeMs), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Text(formatDistance(route.raw.distanceM), color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 3.dp))
            Spacer(Modifier.weight(1f))
            Text(tollLabel(route), fontSize = 20.sp, fontWeight = FontWeight.Bold,
                color = if (route.toll.charges.isEmpty() && !route.feeUnknown) Good else MaterialTheme.colorScheme.onSurface)
        }
        if (route.raw.via.isNotEmpty() && route.raw.prefer.isEmpty()) {
            Text("Via ${route.raw.via}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        route.codingNote?.let { CodingWarning(it) }
        TollDetails(route)
        Spacer(Modifier.size(8.dp))
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("Start") }
    }
}

/** A route that isn't selected: one line, tap to select. */
@Composable
private fun CompactRoute(route: RouteOption, badges: List<String>, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(route.label, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                badges.forEach { Badge(it) }
            }
            Text("${formatDuration(route.raw.timeMs)} · ${formatDistance(route.raw.distanceM)}" +
                (if (route.raw.prefer.isEmpty() && route.raw.via.isNotEmpty()) " · ${route.raw.via}" else ""),
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (route.codingNote != null) Text("⚠ ${route.codingNote}", fontSize = 12.sp, color = Danger)
        }
        Text(tollLabel(route), fontWeight = FontWeight.Bold,
            color = if (route.toll.charges.isEmpty() && !route.feeUnknown) Good else MaterialTheme.colorScheme.onSurface)
    }
}

private fun tollLabel(route: RouteOption): String {
    val t = route.toll
    return when {
        t.charges.isEmpty() && !route.feeUnknown -> "No tolls"
        route.feeUnknown && t.total == 0.0 -> "Toll ₱?"
        route.feeUnknown -> formatPeso(t.total) + "+"
        t.hasEstimates -> "≈" + formatPeso(t.total)
        else -> formatPeso(t.total)
    }
}

@Composable
private fun CodingWarning(text: String) {
    Text(
        "⚠ $text",
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = Danger,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun TollDetails(route: RouteOption) {
    val t = route.toll
    if (t.charges.isEmpty() && route.missingFees.isEmpty()) return
    Column(Modifier.padding(top = 8.dp)) {
        // Expressways on the route whose plazas the toll data can't place yet: their fee is not in the total.
        route.missingFees.forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("${e.label}  ", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                Text("fee not in the toll data yet", fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("unknown", fontSize = 13.sp)
            }
        }
        t.charges.forEach { c ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("${c.expressway}  ", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                Text(c.description, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(c.fee?.let { (if (c.estimated) "≈" else "") + formatPeso(it) } ?: "unknown", fontSize = 13.sp)
            }
        }
        // Per-RFID totals help check Easytrip and Autosweep balances; with one RFID it would repeat the total.
        if (t.totalByRfid.size > 1) {
            Text(
                t.totalByRfid.entries.joinToString("   ") { (rfid, sum) -> "$rfid ${formatPeso(sum)}" },
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun Badge(text: String) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = Ink,
        modifier = Modifier.padding(start = 4.dp).background(Amber, RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

// ---- Navigation ----

/** The next maneuver, big, at the top of the screen. */
@Composable
private fun NavBanner(f: FollowState) {
    Card(
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.cardElevation(8.dp),
        colors = CardDefaults.cardColors(containerColor = NavBlue, contentColor = Color.White),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            val next = f.next
            when {
                f.rerouting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 3.dp)
                    Spacer(Modifier.width(14.dp))
                    Text("Rerouting…", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                next == null -> Text("Follow the route", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    ManeuverIcon(next.maneuver, Color.White, Modifier.size(56.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(formatDistance(f.nextInM), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        Text(
                            next.street.ifBlank { next.text },
                            fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val then = f.then
            if (then != null && !f.rerouting) {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Then", fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f))
                    Spacer(Modifier.width(8.dp))
                    ManeuverIcon(then.maneuver, Color.White, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(then.street.ifBlank { then.text }, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun FollowPanel(state: UiState, vm: MainViewModel) {
    val f = state.follow ?: return
    val route = state.selectedRoute
    Card(
        Modifier.fillMaxWidth().padding(8.dp),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            if (f.offRoute && !f.rerouting) {
                Text("You're off the route", color = Danger, fontWeight = FontWeight.SemiBold)
            }
            val stop = f.nextStop
            if (stop != null && f.nextStopInM != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(Amber, CircleShape).border(2.dp, Ink, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    val what = when (stop.role) { StopRole.ENTRY -> "Toll entry"; StopRole.EXIT -> "Toll exit"; StopRole.BARRIER -> "Toll plaza" }
                    Text("$what in ${formatDistance(f.nextStopInM.coerceAtLeast(0.0))}", fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("${stop.hit.system.expressway} ${stop.hit.plaza.name} · ${stop.hit.system.rfid}" +
                    (stop.charge.fee?.takeIf { stop.role != StopRole.ENTRY }?.let { " · ≈${formatPeso(it)}" } ?: ""),
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            } else {
                val anyStops = route?.toll?.stops?.isNotEmpty() == true
                Text(if (anyStops) "No more toll plazas" else "No toll plazas on this route", fontSize = 15.sp,
                    fontWeight = FontWeight.Medium)
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(formatDuration(f.remainingMs), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    val eta = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + f.remainingMs))
                    Text("${formatDistance(f.remainingM)} · arrive $eta", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                route?.let { Text(tollLabel(it), fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = { vm.setVoiceMuted(!state.voiceMuted) }) {
                    Text(if (state.voiceMuted) "🔇" else "🔊", fontSize = 18.sp)
                }
                OutlinedButton(onClick = vm::stopFollow) { Text("End") }
            }
        }
    }
}

@Composable
private fun ArrivedCard(name: String, onDismiss: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 6.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Good, contentColor = Color.White),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🏁", fontSize = 24.sp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("You have arrived", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onDismiss) { Text("OK", color = Color.White) }
        }
    }
}

/** Turn arrow drawn with lines, so no icon library is needed. 0° is straight ahead. */
@Composable
private fun ManeuverIcon(m: Maneuver, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun head(tip: Offset, angleDeg: Float) {
            val a = Math.toRadians(angleDeg.toDouble())
            val len = w * 0.22f
            for (side in listOf(-1, 1)) {
                val b = a + side * Math.toRadians(150.0)
                drawLine(color, tip, Offset(tip.x + (len * sin(b)).toFloat(), tip.y - (len * cos(b)).toFloat()),
                    strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
        }
        when (m) {
            Maneuver.ARRIVE -> {
                drawCircle(color, radius = w * 0.28f, style = stroke)
                drawCircle(color, radius = w * 0.1f)
            }
            Maneuver.U_TURN -> {
                val p = Path().apply {
                    moveTo(w * 0.65f, h * 0.9f)
                    lineTo(w * 0.65f, h * 0.4f)
                    cubicTo(w * 0.65f, h * 0.1f, w * 0.3f, h * 0.1f, w * 0.3f, h * 0.4f)
                    lineTo(w * 0.3f, h * 0.65f)
                }
                drawPath(p, color, style = stroke)
                head(Offset(w * 0.3f, h * 0.68f), 180f)
            }
            Maneuver.ROUNDABOUT -> {
                drawCircle(color, radius = w * 0.2f, center = Offset(w * 0.5f, h * 0.42f), style = stroke)
                drawLine(color, Offset(w * 0.5f, h * 0.92f), Offset(w * 0.5f, h * 0.62f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                head(Offset(w * 0.7f, h * 0.42f), 0f)
            }
            else -> {
                val angle = when (m) {
                    Maneuver.SLIGHT_LEFT -> -45f
                    Maneuver.LEFT -> -90f
                    Maneuver.SHARP_LEFT -> -135f
                    Maneuver.SLIGHT_RIGHT -> 45f
                    Maneuver.RIGHT -> 90f
                    Maneuver.SHARP_RIGHT -> 135f
                    Maneuver.KEEP_LEFT -> -30f
                    Maneuver.KEEP_RIGHT -> 30f
                    else -> 0f
                }
                val joint = Offset(w * 0.5f, h * 0.5f)
                drawLine(color, Offset(w * 0.5f, h * 0.92f), joint, strokeWidth = stroke.width, cap = StrokeCap.Round)
                val a = Math.toRadians(angle.toDouble())
                val len = h * 0.4f
                val tip = Offset(joint.x + (len * sin(a)).toFloat(), joint.y - (len * cos(a)).toFloat())
                drawLine(color, joint, tip, strokeWidth = stroke.width, cap = StrokeCap.Round)
                head(tip, angle)
            }
        }
    }
}

/** "My location" crosshair for the recenter button. */
@Composable
private fun LocateIcon(color: Color) {
    Canvas(Modifier.size(22.dp)) {
        val r = size.minDimension / 2
        drawCircle(color, radius = r * 0.55f, style = Stroke(width = r * 0.16f))
        drawCircle(color, radius = r * 0.22f)
        val c = center
        for ((dx, dy) in listOf(0f to -1f, 0f to 1f, -1f to 0f, 1f to 0f)) {
            drawLine(color, Offset(c.x + dx * r * 0.62f, c.y + dy * r * 0.62f), Offset(c.x + dx * r, c.y + dy * r),
                strokeWidth = r * 0.16f, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun GraphOverlay(graph: GraphState) {
    if (graph == GraphState.Ready) return
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Card(Modifier.padding(32.dp)) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                when (graph) {
                    GraphState.Checking -> { CircularProgressIndicator(); Spacer(Modifier.size(12.dp)); Text("Loading road data…") }
                    is GraphState.Installing -> {
                        Text("Preparing Luzon road data", fontWeight = FontWeight.SemiBold)
                        Text("One-time setup, works offline after this.", fontSize = 13.sp)
                        Spacer(Modifier.size(12.dp))
                        LinearProgressIndicator(progress = { graph.progress }, modifier = Modifier.fillMaxWidth())
                        Text("${(graph.progress * 100).toInt()}%", fontSize = 13.sp)
                    }
                    GraphState.Missing -> Text("This build has no road data. Rebuild the app after running the graph builder.")
                    is GraphState.Failed -> Text("Couldn't load road data: ${graph.message}")
                    GraphState.Ready -> Unit
                }
            }
        }
    }
}
