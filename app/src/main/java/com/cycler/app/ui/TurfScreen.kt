package com.cycler.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.SportsScore
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.automirrored.outlined.DirectionsBike
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cycler.app.MainVm
import com.cycler.app.data.Geo
import com.cycler.app.data.Pt
import com.cycler.app.data.RouteType
import com.cycler.app.data.TerritoryEngine
import com.cycler.app.data.TurfActivity
import com.cycler.app.data.TurfDemo
import com.cycler.app.data.TurfEvent
import com.cycler.app.data.TurfPlayer
import com.cycler.app.data.TurfStatus
import com.cycler.app.data.TurfStore
import com.cycler.app.track.TrackStatus
import com.cycler.app.track.TrackingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

// Keep the Turf chrome in the same restrained monochrome palette as the rest
// of the app. Player and contested colors stay vivid on the map itself.
private val TurfNight = Color(0xFF101010)
private val TurfPanel = Color(0xF21A1A1A)
private val TurfAccent = Color(0xFFE8E8E8)
private val TurfMuted = Color(0xFFA0A0A0)
private val TurfBorder = Color(0xFF383838)

private fun territoryCenter(rings: List<List<Pt>>): Pt? {
    val ring = rings.firstOrNull()?.takeIf { it.size >= 4 } ?: return null
    val refLat = ring.map { it.lat }.average()
    val refLon = ring.map { it.lon }.average()
    val cosLat = kotlin.math.cos(refLat * Math.PI / 180.0)
    val xy = ring.map { p ->
        ((p.lon - refLon) * 111_320.0 * cosLat) to ((p.lat - refLat) * 110_574.0)
    }
    var twiceArea = 0.0
    var xSum = 0.0
    var ySum = 0.0
    for (i in 0 until xy.lastIndex) {
        val (x1, y1) = xy[i]
        val (x2, y2) = xy[i + 1]
        val cross = x1 * y2 - x2 * y1
        twiceArea += cross
        xSum += (x1 + x2) * cross
        ySum += (y1 + y2) * cross
    }
    if (kotlin.math.abs(twiceArea) < 1.0) return Pt(refLat, refLon)
    val x = xSum / (3.0 * twiceArea)
    val y = ySum / (3.0 * twiceArea)
    return Pt(refLat + y / 110_574.0, refLon + x / (111_320.0 * cosLat))
}

@Composable
fun TurfScreen(vm: MainVm, myLoc: Pt?, granted: Boolean, requestPermission: () -> Unit) {
    val snapshot by vm.turf.snapshot.collectAsState()
    val syncAccount by vm.turfSync.account.collectAsState()
    val account = syncAccount
    val metas by vm.store.metas.collectAsState()
    val track by TrackingService.state.collectAsState()
    val scope = rememberCoroutineScope()
    var routeInMotion by remember { mutableStateOf<List<Pt>>(emptyList()) }
    var motionOwner by remember { mutableStateOf(TurfDemo.YOU) }
    var simulating by remember { mutableStateOf(false) }
    var demoStatus by remember { mutableStateOf<String?>(null) }
    var camera by remember { mutableStateOf<CameraCmd?>(null) }
    var showAccount by remember { mutableStateOf(false) }
    var showLeaderboard by remember { mutableStateOf(false) }
    var signUpMode by remember { mutableStateOf(false) }
    var busyAccount by remember { mutableStateOf(false) }
    var accountNotice by remember { mutableStateOf<String?>(null) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var team by remember { mutableStateOf("") }
    val localId = account?.playerId ?: TurfDemo.YOU

    val playerById = remember(snapshot.players) { snapshot.players.associateBy { it.id } }
    val ownedArea = snapshot.players.associate { player ->
        player.id to snapshot.territories.filter { it.ownerId == player.id }.sumOf { it.areaM2 }
    }
    val activityIds = remember(snapshot.activities) { snapshot.activities.map { it.id }.toSet() }
    val localSavedMeters = remember(metas, activityIds) {
        metas.filter { it.type == RouteType.RECORDED && it.id !in activityIds }.sumOf { it.distanceM }
    }
    val distances = snapshot.players.associate { p ->
        val distance = if (snapshot.demoMode) snapshot.activities.filter { it.playerId == p.id }.sumOf { it.distanceM } else p.distanceM
        p.id to (distance + if (p.id == localId) localSavedMeters else 0.0)
    }
    fun capturedCount(playerId: String): Int = if (snapshot.demoMode) {
        snapshot.activities.count { it.playerId == playerId && it.capturedM2 > 1.0 } +
            snapshot.territories.filter { it.ownerId == playerId && it.activityId.startsWith("seed-") }.map { it.activityId }.distinct().size
    } else snapshot.players.firstOrNull { it.id == playerId }?.territoriesCaptured ?: 0
    fun stolenCount(playerId: String): Int = if (snapshot.demoMode) {
        snapshot.activities.count { it.playerId == playerId && it.stolenM2 > 1.0 }
    } else snapshot.players.firstOrNull { it.id == playerId }?.territoriesStolen ?: 0
    val myTerritories = capturedCount(localId)
    val myStolen = stolenCount(localId)
    val contestedArea = remember(snapshot.territories) {
        snapshot.territories.filter { it.status == TurfStatus.CONTESTED }.sumOf { it.areaM2 }
    }

    val polygons = remember(snapshot.territories, playerById) {
        snapshot.territories.mapNotNull { turf ->
            val playerColor = playerById[turf.ownerId]?.color
                ?: if (turf.ownerId == localId) TurfDemo.YOU_COLOR else "#A6A6A6"
            val hot = turf.status == TurfStatus.CONTESTED && System.currentTimeMillis() - turf.capturedAt < 30 * 60_000
            MapPolygon(
                turf.rings, if (hot) TurfDemo.CONTESTED_COLOR else playerColor,
                opacity = if (hot) 0.68f else 0.56f,
                outline = if (hot) TurfDemo.CONTESTED_COLOR else playerColor,
            )
        }
    }
    val territoryLabels = remember(snapshot.territories, playerById) {
        snapshot.territories.mapNotNull { territory ->
            val center = territoryCenter(territory.rings) ?: return@mapNotNull null
            val player = playerById[territory.ownerId]
            val color = player?.color ?: if (territory.ownerId == localId) TurfDemo.YOU_COLOR else "#A6A6A6"
            val name = player?.name?.trim().orEmpty().ifBlank {
                if (territory.ownerId == localId) account?.handle ?: "Anirudh" else "Player"
            }
            MapLabel(center, color, name.first().uppercase(), "${name.uppercase()}'S TERRITORY")
        }
    }
    val rankedPlayers = snapshot.players.sortedByDescending { ownedArea[it.id] ?: 0.0 }
    val rankedTeams = snapshot.players.groupBy { it.team }.map { (name, members) ->
        name to members.sumOf { ownedArea[it.id] ?: 0.0 }
    }.sortedByDescending { it.second }
    val lines = remember(snapshot.activities, routeInMotion, track.points, playerById) {
        buildList {
            if (routeInMotion.size >= 2) {
                val color = playerById[motionOwner]?.color ?: TurfAccent.toHex()
                add(MapLine(routeInMotion, color, 5.3f, 1f))
            } else {
                snapshot.activities.take(3).forEach { activity ->
                    val color = playerById[activity.playerId]?.color ?: TurfMuted.toHex()
                    if (activity.route.size >= 2) add(MapLine(activity.route, color, 3.3f, 0.58f))
                }
            }
            if (track.status != TrackStatus.IDLE && track.points.size >= 2) {
                add(MapLine(track.points, "#FF805B", 5f, 1f))
            }
        }
    }
    val dots = remember(myLoc) { myLoc?.let { listOf(MapDot(it, TurfAccent.toHex(), 7f)) } ?: emptyList() }

    LaunchedEffect(myLoc) {
        if (myLoc != null && camera == null) camera = CameraCmd(listOf(myLoc), 15.0)
    }
    LaunchedEffect(account?.playerId, snapshot.demoMode) {
        if (account != null) {
            val owned = snapshot.territories.filter { it.ownerId == localId }.flatMap { it.rings.flatten() }
            if (owned.isNotEmpty()) camera = CameraCmd(owned)
        }
    }
    LaunchedEffect(account?.playerId) {
        if (account != null) {
            while (true) {
                delay(30_000)
                withContext(Dispatchers.IO) { runCatching { vm.turfSync.refresh() } }
            }
        }
    }

    fun record(sport: String) {
        vm.activitySport = sport
        vm.tab = com.cycler.app.Tab.RIDE
    }

    fun playDemo() {
        if (simulating) return
        simulating = true
        demoStatus = "A new loop is moving into the grid"
        routeInMotion = emptyList()
        scope.launch {
            withContext(Dispatchers.IO) { vm.turf.resetDemo() }
            suspend fun animate(ownerId: String, route: List<Pt>) {
                motionOwner = ownerId
                val expanded = expandRoute(route, 10)
                for (i in 2..expanded.size) {
                    routeInMotion = expanded.take(i)
                    delay(42)
                }
            }

            val youRoute = TurfDemo.captureRoute()
            animate(TurfDemo.YOU, youRoute)
            val youId = "demo-you-${UUID.randomUUID()}"
            val first = withContext(Dispatchers.Default) {
                TerritoryEngine.capture(vm.turf.snapshot.value, TurfDemo.YOU, youRoute, youId)
            }
            if (first.accepted) {
                val activity = TurfActivity(youId, TurfDemo.YOU, "run", Geo.length(youRoute), first.capturedM2, first.stolenM2, System.currentTimeMillis(), youRoute)
                withContext(Dispatchers.IO) { vm.turf.commitSimulation(first, activity) }
                demoStatus = "YOU captured ${TerritoryEngine.fmtArea(first.capturedM2 / 1_000_000)}"
                delay(900)
            } else {
                demoStatus = first.reason ?: "Capture failed"
            }

            val novaRoute = TurfDemo.stealRoute()
            demoStatus = "Nova is cutting through your new boundary"
            animate(TurfDemo.NOVA, novaRoute)
            val novaId = "demo-nova-${UUID.randomUUID()}"
            val second = withContext(Dispatchers.Default) {
                TerritoryEngine.capture(vm.turf.snapshot.value, TurfDemo.NOVA, novaRoute, novaId)
            }
            if (second.accepted) {
                val activity = TurfActivity(novaId, TurfDemo.NOVA, "ride", Geo.length(novaRoute), second.capturedM2, second.stolenM2, System.currentTimeMillis(), novaRoute)
                withContext(Dispatchers.IO) { vm.turf.commitSimulation(second, activity) }
                demoStatus = "NOVA stole ${TerritoryEngine.fmtArea(second.stolenM2 / 1_000_000)} back"
            } else demoStatus = second.reason ?: "No overlap to contest"
            delay(2_100)
            routeInMotion = emptyList()
            simulating = false
        }
    }

    Box(Modifier.fillMaxSize().background(TurfNight)) {
        CyclerMap(
            modifier = Modifier.fillMaxSize(),
            styleKey = "dark",
            lines = lines,
            dots = dots,
            camera = camera,
            initial = myLoc ?: TurfDemo.CENTER,
            initialZoom = if (myLoc == null) 14.8 else 14.5,
            attributionTopEnd = true,
            polygons = polygons,
            labels = territoryLabels,
        )
        if (showLeaderboard) {
            LeaderboardPage(
                players = rankedPlayers,
                teams = rankedTeams,
                ownedArea = ownedArea,
                distances = distances,
                localId = localId,
                demoMode = snapshot.demoMode,
                onBack = { showLeaderboard = false },
                onAccount = { accountNotice = null; showAccount = true },
            )
        } else Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TurfWordmark(Modifier.size(width = 112.dp, height = 32.dp))
                        Spacer(Modifier.width(9.dp))
                        Surface(color = TurfAccent.copy(alpha = 0.12f), shape = CircleShape) {
                            Text("SEASON 0", Modifier.padding(horizontal = 9.dp, vertical = 4.dp), color = TurfAccent, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Text("RUN IT. OWN IT. DEFEND IT.", color = Color.White.copy(alpha = 0.82f), style = MaterialTheme.typography.labelSmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        Modifier.clip(CircleShape).clickable { showLeaderboard = true },
                        color = TurfPanel,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, TurfBorder),
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.EmojiEvents, null, tint = TurfAccent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("LEADERBOARD", color = Color.White, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold))
                        }
                    }
                    Surface(
                        Modifier.size(38.dp).clip(CircleShape).clickable { accountNotice = null; showAccount = true },
                        color = account?.let { signedIn ->
                            Color(android.graphics.Color.parseColor(snapshot.players.firstOrNull { player -> player.id == signedIn.playerId }?.color ?: TurfDemo.YOU_COLOR))
                        } ?: Color(android.graphics.Color.parseColor(TurfDemo.YOU_COLOR)),
                        shape = CircleShape,
                        border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.8f)),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(account?.handle?.firstOrNull()?.uppercase() ?: "A", color = TurfNight, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Black))
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 10.dp),
                color = TurfPanel,
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, TurfBorder),
                shadowElevation = 12.dp,
            ) {
                Column(Modifier.padding(horizontal = 17.dp, vertical = 15.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("YOUR TERRITORY", color = TurfMuted, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp))
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(areaNumber(ownedArea[localId] ?: 0.0), color = Color.White, style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold))
                                Text(" km²", Modifier.padding(start = 4.dp, bottom = 6.dp), color = TurfMuted, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        if (contestedArea > 0) {
                            Surface(color = Color(0xFFFFC857).copy(alpha = 0.14f), shape = CircleShape) {
                                Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Outlined.Bolt, null, tint = Color(0xFFFFC857), modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("CONTESTED", color = Color(0xFFFFC857), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        } else {
                            Surface(color = TurfAccent.copy(alpha = 0.10f), shape = CircleShape) {
                                Text("${myTerritories.coerceAtLeast(1)} BLOCKS", Modifier.padding(horizontal = 10.dp, vertical = 7.dp), color = TurfAccent, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                        StatCell("CLAIMS", "$myTerritories", Modifier.weight(1f))
                        StatCell("STOLEN", "$myStolen", Modifier.weight(1f))
                        StatCell("DISTANCE", "${String.format(java.util.Locale.US, "%.1f", (distances[localId] ?: 0.0) / 1000)} km", Modifier.weight(1f))
                    }
                    val latestEvent = demoStatus ?: snapshot.events.firstOrNull()?.text
                    if (!latestEvent.isNullOrBlank()) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.045f)).padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Bolt, null, tint = if (demoStatus?.contains("stole", true) == true) Color(0xFFFFC857) else TurfAccent, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(latestEvent, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = ::playDemo,
                            modifier = Modifier.weight(1.25f).height(48.dp),
                            enabled = !simulating && account == null,
                            shape = RoundedCornerShape(15.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TurfAccent, contentColor = TurfNight, disabledContainerColor = TurfAccent.copy(alpha = 0.45f)),
                        ) {
                            Icon(Icons.Outlined.SportsScore, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (simulating) "TAKEOVER IN PLAY" else if (account == null) "PLAY TAKEOVER" else "LIVE TURF", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                        }
                        SportButton("RUN", Icons.AutoMirrored.Outlined.DirectionsRun) { record("run") }
                        SportButton("RIDE", Icons.AutoMirrored.Outlined.DirectionsBike) { record("ride") }
                    }
                    if (!granted && account == null) {
                        Text("Demo works offline · allow location when you’re ready to record", Modifier.padding(top = 7.dp), color = TurfMuted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }

    if (showAccount) {
        AlertDialog(
            onDismissRequest = { if (!busyAccount) showAccount = false },
            title = { Text(if (account == null) "Connect to TURF" else "Online crew") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (account != null) {
                        Text("${account.handle} · ${account.team}", style = MaterialTheme.typography.bodyMedium)
                        Text("Territory claims and the leaderboard sync to your Supabase project.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        accountNotice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    } else {
                        Text("Demo stays on this device. Connect an account to share claims with other players.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (signUpMode) {
                            OutlinedTextField(handle, { handle = it }, label = { Text("Player name") }, singleLine = true)
                            OutlinedTextField(team, { team = it }, label = { Text("Team") }, singleLine = true)
                        }
                        OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true)
                        OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                        if (!vm.turfSync.configured) Text("Add supabaseUrl and supabaseAnonKey to local.properties to enable multiplayer.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        accountNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        TextButton(onClick = { signUpMode = !signUpMode; accountNotice = null }) {
                            Text(if (signUpMode) "I already have an account · sign in" else "Create a player profile")
                        }
                    }
                }
            },
            confirmButton = {
                if (account == null) TextButton(
                    enabled = !busyAccount && vm.turfSync.configured,
                    onClick = {
                        busyAccount = true
                        scope.launch {
                            accountNotice = runCatching {
                                if (signUpMode) vm.turfSync.signUp(email, password, handle, team)
                                else vm.turfSync.signIn(email, password)
                            }.getOrElse { it.message ?: "Could not connect" }
                            busyAccount = false
                            if (vm.turfSync.account.value != null) showAccount = false
                        }
                    },
                ) { Text(if (busyAccount) "Connecting…" else if (signUpMode) "Create account" else "Sign in") }
                else TextButton(onClick = {
                    busyAccount = true
                    scope.launch { vm.turfSync.signOut(); busyAccount = false; showAccount = false }
                }) { Text(if (busyAccount) "Signing out…" else "Sign out") }
            },
            dismissButton = {
                if (account != null) TextButton(onClick = {
                    busyAccount = true
                    scope.launch {
                        accountNotice = runCatching { vm.turfSync.refresh() }.getOrElse { it.message ?: "Sync failed" }
                        busyAccount = false
                    }
                }) { Text("Sync now") }
                else TextButton(onClick = { showAccount = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun LeaderboardPage(
    players: List<TurfPlayer>,
    teams: List<Pair<String, Double>>,
    ownedArea: Map<String, Double>,
    distances: Map<String, Double>,
    localId: String,
    demoMode: Boolean,
    onBack: () -> Unit,
    onAccount: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = TurfNight) {
        Column(
            Modifier.fillMaxSize().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, null, tint = TurfMuted)
                    Spacer(Modifier.width(5.dp))
                    Text("BACK TO MAP", color = TurfMuted, style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onAccount) {
                    Icon(Icons.Outlined.AccountCircle, "Player account", tint = TurfAccent)
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("CITY LEADERBOARD", color = Color.White, style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp))
            Text(
                if (demoMode) "SEASON 0 · LOCAL DEMO · ${players.size} PLAYERS" else "LIVE CREW · ${players.size} PLAYERS",
                Modifier.padding(top = 5.dp), color = TurfAccent, style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.height(20.dp))
            Surface(color = TurfPanel, shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, TurfBorder)) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text("PLAYERS", color = TurfMuted, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp))
                    Spacer(Modifier.height(7.dp))
                    players.forEachIndexed { index, player ->
                        PlayerRow(
                            rank = index + 1,
                            player = player,
                            area = ownedArea[player.id] ?: 0.0,
                            distance = distances[player.id] ?: 0.0,
                            selected = player.id == localId,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Surface(color = TurfPanel, shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, TurfBorder)) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text("TEAMS", color = TurfMuted, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp))
                    Spacer(Modifier.height(7.dp))
                    teams.forEachIndexed { index, (team, area) ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("%02d".format(index + 1), Modifier.width(32.dp), color = TurfMuted, style = MaterialTheme.typography.labelMedium)
                            Text(team.uppercase(), Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(String.format(java.util.Locale.US, "%.2f km²", area / 1_000_000), color = TurfAccent, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onBack,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(containerColor = TurfAccent, contentColor = TurfNight),
            ) { Text("BACK TO TURF", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, color = TurfMuted, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.5.sp))
        Text(value, color = Color.White, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun PlayerRow(rank: Int, player: com.cycler.app.data.TurfPlayer, area: Double, distance: Double, selected: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(11.dp))
            .background(if (selected) Color.White.copy(alpha = 0.045f) else Color.Transparent)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("%02d".format(rank), Modifier.width(25.dp), color = TurfMuted, style = MaterialTheme.typography.labelMedium)
        Box(Modifier.size(8.dp).clip(CircleShape).background(Color(android.graphics.Color.parseColor(player.color))))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(if (player.isLocal) "${player.name.uppercase()} · YOU" else player.name.uppercase(), color = Color.White, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
            Text(player.team.uppercase(), color = TurfMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
        Text(String.format(java.util.Locale.US, "%.2f", area / 1_000_000) + " km²", color = Color.White, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.width(10.dp))
        Text(String.format(java.util.Locale.US, "%.1f", distance / 1000) + " km", color = TurfMuted, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun SportButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Surface(
        Modifier.size(width = 72.dp, height = 48.dp).clip(RoundedCornerShape(15.dp)).clickable(onClick = onClick),
        color = Color(0xFF242424), shape = RoundedCornerShape(15.dp), border = BorderStroke(1.dp, TurfBorder),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(17.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun areaNumber(areaM2: Double) = String.format(java.util.Locale.US, "%.2f", areaM2 / 1_000_000)

private fun Color.toHex(): String = "#%02X%02X%02X".format(
    java.lang.Math.round(red * 255), java.lang.Math.round(green * 255), java.lang.Math.round(blue * 255),
)

private fun expandRoute(route: List<Pt>, pointsPerLeg: Int): List<Pt> = buildList {
    route.zipWithNext().forEach { (a, b) ->
        for (i in 0 until pointsPerLeg) {
            val t = i.toDouble() / pointsPerLeg
            add(Pt(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t))
        }
    }
    route.lastOrNull()?.let(::add)
}
