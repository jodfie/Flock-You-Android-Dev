@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.aircraft

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.live.LiveAircraft
import com.flockyou.data.AdsbSettings
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.screens.AdsbAircraftDetail
import com.flockyou.ui.screens.AdsbNote
import com.flockyou.ui.screens.AdsbRow
import com.flockyou.ui.screens.AdsbUi
import com.flockyou.ui.screens.AdsbViewModel
import com.flockyou.ui.screens.adsbChipLabel
import com.flockyou.ui.screens.adsbStateHelp
import com.flockyou.ui.screens.adsbStateTone
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Aircraft (Route.Aircraft): every aircraft the ADS-B receiver hears, readable without the
 * map. Aircraft that are also detections (watch list, orbit near you) come first with their
 * level badge. A row opens the same sheet as the map. Live data only: nothing here is read
 * from the database, and the list follows the range limit of the receiver settings.
 */
@Composable
fun AircraftScreen(
    onNavigateBack: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: AdsbViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    AircraftContent(ui = ui, onNavigateBack = onNavigateBack, onOpenSettings = onOpenSettings)
}

/** Stateless body; previews call it with fake data. */
@Composable
internal fun AircraftContent(ui: AdsbUi, onNavigateBack: () -> Unit, onOpenSettings: () -> Unit) {
    var openIcao by rememberSaveable { mutableStateOf<String?>(null) }
    val spacing = FlockTheme.spacing
    val snapshot = ui.snapshot
    val flagged = ui.flaggedShown
    val others = ui.otherShown

    Scaffold(
        topBar = {
            FlockTopBar(
                title = "Aircraft",
                onBack = onNavigateBack,
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Aircraft receiver settings")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.sm)
        ) {
            item(key = "status", contentType = "status") {
                AircraftStatusCard(ui = ui, onOpenSettings = onOpenSettings)
            }
            if (flagged.isNotEmpty()) {
                item(key = "flagged_header", contentType = "header") {
                    AircraftSectionHeader("Flagged (${flagged.size})")
                }
                items(flagged, key = { "f_" + it.icaoHex }, contentType = { "aircraft" }) { a ->
                    AircraftListRow(a) { openIcao = a.icaoHex }
                }
            }
            if (others.isNotEmpty()) {
                item(key = "heard_header", contentType = "header") {
                    AircraftSectionHeader(if (flagged.isEmpty()) "Aircraft heard (${others.size})" else "Other aircraft (${others.size})")
                }
                items(others, key = { "a_" + it.icaoHex }, contentType = { "aircraft" }) { a ->
                    AircraftListRow(a) { openIcao = a.icaoHex }
                }
            }
            if (snapshot.heldBack > 0 || ui.outOfRange > 0) {
                item(key = "footer", contentType = "note") {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.xs), modifier = Modifier.padding(top = spacing.sm)) {
                        if (ui.outOfRange > 0) {
                            AdsbNote("${AdsbText.count(ui.outOfRange, "aircraft")} beyond your range limit of ${ui.settings.rangeLimitKm} km.")
                        }
                        if (snapshot.heldBack > 0) {
                            AdsbNote("${snapshot.heldBack} more heard only once or twice, not shown until heard again.")
                        }
                    }
                }
            }
            item(key = "coverage", contentType = "note") {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.xs), modifier = Modifier.padding(top = spacing.sm)) {
                    AdsbNote(AdsbText.COVERAGE)
                    AdsbNote(AdsbText.NOT_AUTHENTICATED)
                }
            }
        }
    }

    val icao = openIcao
    if (icao != null) {
        ModalBottomSheet(
            onDismissRequest = { openIcao = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            AdsbAircraftDetail(ui = ui, icaoHex = icao, onDismiss = { openIcao = null })
        }
    }
}

@Composable
private fun AircraftSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = FlockTheme.spacing.sm).semantics { heading() }
    )
}

@Composable
private fun AircraftListRow(aircraft: LiveAircraft, onClick: () -> Unit) {
    Column {
        AdsbRow(aircraft = aircraft, selected = false, onClick = onClick)
        HorizontalDivider()
    }
}

/** Receiver state, counts and the way forward when nothing is being received. */
@Composable
private fun AircraftStatusCard(ui: AdsbUi, onOpenSettings: () -> Unit) {
    val snapshot = ui.snapshot
    val spacing = FlockTheme.spacing
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            StatusChip(label = adsbChipLabel(ui), tone = adsbStateTone(snapshot.state), icon = Icons.Default.Flight)
            when {
                !ui.on -> {
                    Text("The aircraft receiver is off.", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Switch it on in the receiver settings. It listens for aircraft broadcasts with an RTL-SDR " +
                            "stick on the USB-C port while scanning is on.",
                        style = MaterialTheme.typography.bodySmall, color = muted
                    )
                    Button(onClick = onOpenSettings) { Text("Open receiver settings") }
                }
                !snapshot.receiving -> {
                    Text(adsbStateHelp(snapshot.state), style = MaterialTheme.typography.bodySmall, color = muted)
                    if (snapshot.state != AdsbReceiverState.OFF) {
                        Button(onClick = onOpenSettings) { Text("Open receiver settings") }
                    }
                }
                snapshot.heard == 0 -> {
                    Text("No aircraft heard yet.", style = MaterialTheme.typography.bodyMedium)
                    Text(AdsbText.COVERAGE_MORE, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                else -> Text(
                    "${AdsbText.count(snapshot.heard, "aircraft")} heard · ${snapshot.withPosition} with a position" +
                        if (ui.flaggedCount > 0) " · ${ui.flaggedCount} flagged" else "",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (snapshot.isDemo) AdsbNote(AdsbText.DEMO_NOTE, emphasised = true)
        }
    }
}

@Preview(name = "Aircraft list", heightDp = 900)
@Composable
private fun AircraftContentPreview() {
    val aircraft = listOf(
        LiveAircraft("000A04", callsign = "TEST789", latitude = 0.01, longitude = 0.0, positionAgeS = 1, onGround = false,
            altitudeFt = 2_400, groundSpeedKt = 95.0, flagLevel = "MEDIUM", heardAgeS = 1),
        LiveAircraft("000A01", callsign = "TEST123", latitude = 0.2, longitude = 0.1, positionAgeS = 2, onGround = false,
            altitudeFt = 34_000, groundSpeedKt = 450.0, heardAgeS = 2),
        LiveAircraft("000A06", altitudeFt = 9_000, heardAgeS = 4),
    )
    FlockYouTheme {
        AircraftContent(
            ui = AdsbUi(
                settings = AdsbSettings(enabled = true, demoTraffic = true),
                snapshot = AdsbLiveSnapshot(
                    state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.DEMO, aircraft = aircraft,
                    heard = 3, withPosition = 2, heldBack = 1, atWallMs = 1_000
                ),
                shown = aircraft,
                nowMs = 1_000,
                flaggedShown = aircraft.take(1),
                otherShown = aircraft.drop(1)
            ),
            onNavigateBack = {}, onOpenSettings = {}
        )
    }
}
