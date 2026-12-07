package ph.tollwise.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ph.tollwise.core.toll.TollBreakdown
import ph.tollwise.core.toll.VehicleClass
import java.text.DateFormat
import java.util.Date

private val Amber = Color(0xFFFFC629)
private val Ink = Color(0xFF1F2937)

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
    LaunchedEffect(Unit) {
        if (locationGranted) vm.startLocation()
        else permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    // Centre on the user the first time we know where they are.
    var centred by remember { mutableStateOf(false) }
    LaunchedEffect(state.myLocation != null) {
        if (state.myLocation != null && !centred) { centred = true; cameraRequest++ }
    }

    Box(Modifier.fillMaxSize()) {
        MapLibreView(
            modifier = Modifier.fillMaxSize(),
            state = state,
            locationEnabled = locationGranted,
            cameraRequest = cameraRequest,
            onLongPress = vm::setDestination,
        )

        if (state.follow == null) {
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp)) {
                SearchCard(state, vm)
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.End) {
                SmallFloatingActionButton(onClick = { cameraRequest++ }) { Text("◎", fontSize = 20.sp) }
            }
            when {
                state.follow != null -> FollowPanel(state, vm)
                state.routes.isNotEmpty() && state.editing == null -> RoutesPanel(state, vm)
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
                    PlaceRow(dot = Color(0xFFE5484D), text = state.to?.name ?: "Where to?", hint = state.to == null) { vm.edit(SearchField.TO) }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    VehicleChip(state.vehicle, vm::setVehicle)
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
private fun VehicleChip(current: VehicleClass, onPick: (VehicleClass) -> Unit) {
    var open by remember { mutableStateOf(false) }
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
        }
    }
}

@Composable
private fun SearchEditor(state: UiState, vm: MainViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(state.editing) { focus.requestFocus() }
    Column(Modifier.imePadding()) {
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
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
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

@Composable
private fun RoutesPanel(state: UiState, vm: MainViewModel) {
    val badges = remember(state.routes) { vm.badges(state.routes) }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(8.dp),
    ) {
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(12.dp)) {
            state.routes.forEachIndexed { i, route ->
                val selected = i == state.selected
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .border(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            RoundedCornerShape(14.dp),
                        )
                        .clickable { vm.select(i) }
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(route.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        badges[i].orEmpty().forEach { Badge(it) }
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(formatDuration(route.raw.timeMs), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        Text(formatDistance(route.raw.distanceM), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 3.dp))
                        Spacer(Modifier.weight(1f))
                        Text(tollLabel(route.toll), fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            color = if (route.toll.charges.isEmpty()) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurface)
                    }
                    if (route.toll.expressways.isNotEmpty()) {
                        Text(route.toll.expressways.joinToString(" → "), fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (selected) {
                        TollDetails(route.toll)
                        Spacer(Modifier.size(8.dp))
                        Button(onClick = vm::startFollow, modifier = Modifier.fillMaxWidth()) { Text("Start") }
                    }
                }
            }
            Text(
                "Toll rates as of ${state.tollDataUpdated}. ${state.vehicle.label}. Fees are a guide – always check the operator's posted rates.",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

private fun tollLabel(t: TollBreakdown): String = when {
    t.charges.isEmpty() -> "No tolls"
    t.hasUnknownFees && t.total == 0.0 -> "Toll ₱?"
    t.hasUnknownFees -> formatPeso(t.total) + "+"
    t.hasEstimates -> "≈" + formatPeso(t.total)
    else -> formatPeso(t.total)
}

@Composable
private fun TollDetails(t: TollBreakdown) {
    if (t.charges.isEmpty()) return
    Column(Modifier.padding(top = 8.dp)) {
        t.charges.forEach { c ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("${c.expressway}  ", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                Text(c.description, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(c.fee?.let { (if (c.estimated) "≈" else "") + formatPeso(it) } ?: "unknown", fontSize = 13.sp)
            }
        }
        if (t.totalByRfid.size > 1 || t.totalByRfid.isNotEmpty()) {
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
            if (f.offRoute) {
                Text("You're off the route", color = Color(0xFFE5484D), fontWeight = FontWeight.SemiBold)
            }
            val next = f.nextPlaza
            if (next != null && f.nextPlazaInM != null) {
                Text("Next toll plaza", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${next.system.expressway} ${next.plaza.name}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("in ${formatDistance(f.nextPlazaInM)} · ${next.system.rfid}", fontSize = 15.sp)
            } else {
                Text("No more toll plazas", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(formatDuration(f.remainingMs), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    val eta = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + f.remainingMs))
                    Text("${formatDistance(f.remainingM)} · arrive $eta", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                route?.let { Text(tollLabel(it.toll), fontSize = 18.sp, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = vm::stopFollow) { Text("End") }
            }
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
