package com.flockyou.service

import android.os.SystemClock
import android.util.Log
import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbPipeline
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.detect.AircraftDetectionEngine
import com.flockyou.adsb.detect.AircraftDetectionFactory
import com.flockyou.data.AdsbSettings
import com.flockyou.data.RfPattern
import com.flockyou.adsb.source.AdsbMessageSource
import com.flockyou.adsb.source.AdsbSources
import com.flockyou.adsb.source.DemoAdsbSource
import com.flockyou.adsb.source.IqAdsbSource
import com.flockyou.adsb.source.RtlSdrDriver
import com.flockyou.adsb.source.RtlSdrUsb
import com.flockyou.adsb.source.UsbAdsbReceiver
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.AdsbSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The aircraft receiver in the scanning service (docs/ADSB_RECEIVER.md): follows its settings,
 * runs a message source into the tracker, and publishes a snapshot once a second
 * (ScanningServiceState.adsbLive, sent to the UI as MSG_ADSB_DATA). Aircraft are live state in
 * memory only. The few that match the surveillance-aircraft rules (watch list, orbit near the
 * phone: adsb/detect/AircraftDetectionEngine) become detection rows through handleDetection,
 * like every other sensor's findings, so notification settings, discreet alerts, lock-screen
 * redaction, ephemeral mode and the automation broadcast all apply. Demo traffic is stored as
 * test data and never alerts.
 *
 * Sources: an RTL-SDR stick on USB ([RtlSdrUsb], [IqAdsbSource] over [RtlSdrDriver]) or the
 * developer's demo traffic. The native driver is not in this build yet
 * ([AdsbSources.USB_DRIVER_AVAILABLE]); without it, or without a stick, the state is "No
 * receiver attached", and with a stick the app may not use yet "USB permission needed".
 */
private const val ADSB_TAG = "AdsbSubsystem"
private const val SNAPSHOT_INTERVAL_MS = 1_000L
/** How long the demo waits for the phone's position before it uses [DEMO_FALLBACK_CENTRE]. */
private const val DEMO_LOCATION_WAIT_MS = 10_000L
private val DEMO_FALLBACK_CENTRE = GeoPoint(0.0, 0.0)

/** The service is one per process; this keeps the receiver state out of ScanningService.kt. */
private object AdsbRuntime {
    var collectorJob: Job? = null
    var workerJob: Job? = null
    /** Latest settings, read by the running worker (thresholds change without a restart). */
    @Volatile var settings: AdsbSettings = AdsbSettings()
}

/** What the settings ask for; a change restarts the worker (a gain change reopens the stick). */
private data class AdsbWants(val demo: Boolean, val restartRequest: Int, val gainStep: Int)

/** Follow the receiver settings and the scanning state. */
internal fun ScanningService.startAdsbCollector() {
    if (!OemFeatureFlags.ADSB_ENABLED) return
    AdsbRuntime.collectorJob?.cancel()
    val repository = AdsbSettingsRepository(applicationContext)
    AdsbRuntime.collectorJob = serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val self = coroutineContext[Job]
        try {
            combine(repository.settings, ScanningServiceState.isScanning) { settings, scanning ->
                AdsbRuntime.settings = settings
                if (!settings.enabled || !scanning) null else AdsbWants(
                    demo = settings.demoTraffic,
                    restartRequest = settings.restartRequest,
                    // The demo has no tuner: a gain change must not restart its traffic
                    gainStep = if (settings.demoTraffic) 0 else settings.gainStep,
                )
            }.distinctUntilChanged().collect { applyAdsbWants(it) }
        } finally {
            // A collector that was replaced must not stop what its successor started
            synchronized(AdsbRuntime) { if (AdsbRuntime.collectorJob === self) stopAdsb() }
        }
    }.also { it.start() }
}

private fun ScanningService.applyAdsbWants(wants: AdsbWants?): Unit = synchronized(AdsbRuntime) {
    stopAdsb()
    if (wants == null) return
    AdsbRuntime.workerJob = serviceScope.launch(Dispatchers.Default) { runAdsb(wants) }
}

private fun ScanningService.stopAdsb(): Unit = synchronized(AdsbRuntime) {
    AdsbRuntime.workerJob?.cancel()
    AdsbRuntime.workerJob = null
    publishAdsb(AdsbLiveSnapshot(atWallMs = System.currentTimeMillis()))
}

private fun ScanningService.publishAdsb(snapshot: AdsbLiveSnapshot) {
    ScanningServiceState.adsbLive.value = snapshot
    broadcastAdsbData()
}

private suspend fun ScanningService.runAdsb(wants: AdsbWants) {
    if (wants.demo) {
        awaitDemoLocation()
        runAdsbSource(DemoAdsbSource(centre = { demoCentre() })) { AdsbReceiverState.ERROR }
    } else {
        runUsbReceiver()
    }
}

/**
 * The RTL-SDR stick: wait for one (polling, [RtlSdrUsb.POLL_INTERVAL_MS]) and for the app's USB
 * permission, then stream from it. Unplugged = back to waiting; any other failure = "Receiver
 * error" until the user taps Try again (a restart request) or changes the gain.
 */
private suspend fun ScanningService.runUsbReceiver() {
    val context = applicationContext
    while (true) {
        val driver = AdsbSources.USB_DRIVER_AVAILABLE
        val device = if (driver) RtlSdrUsb.find(context) else null
        val step = UsbAdsbReceiver.step(
            driverAvailable = driver,
            stickAttached = device != null,
            permitted = device != null && RtlSdrUsb.hasPermission(context, device),
        )
        if (step is UsbAdsbReceiver.Step.Wait || device == null) {
            val state = (step as? UsbAdsbReceiver.Step.Wait)?.state ?: AdsbReceiverState.NO_RECEIVER
            publishAdsb(AdsbLiveSnapshot(state = state, source = AdsbSourceKind.USB, atWallMs = System.currentTimeMillis()))
            delay(RtlSdrUsb.POLL_INTERVAL_MS)
            continue
        }
        val connection = RtlSdrUsb.open(context, device)
        if (connection == null) {
            publishAdsb(AdsbLiveSnapshot(state = AdsbReceiverState.ERROR, source = AdsbSourceKind.USB,
                errorText = "The stick could not be opened", atWallMs = System.currentTimeMillis()))
            return
        }
        val gainStep = AdsbRuntime.settings.gainStep
        val ended = try {
            runAdsbSource(IqAdsbSource(open = { RtlSdrDriver.open(connection.fileDescriptor, gainStep) })) {
                UsbAdsbReceiver.afterFailure(stillAttached = RtlSdrUsb.isAttached(context, device))
            }
        } finally {
            connection.close()
        }
        if (ended == AdsbReceiverState.ERROR) return
        Log.w(ADSB_TAG, "Aircraft receiver unplugged; waiting for a stick")
    }
}

/**
 * Runs [source] into a tracker and the detection rules, publishing a snapshot once a second.
 * Returns when the source fails, with the state [onFailure] gives (already published).
 */
private suspend fun ScanningService.runAdsbSource(
    source: AdsbMessageSource,
    onFailure: () -> AdsbReceiverState,
): AdsbReceiverState {
    val pipeline = AdsbPipeline()
    val engine = AircraftDetectionEngine()
    val since = System.currentTimeMillis()
    fun snapshot(state: AdsbReceiverState, error: String? = null) = pipeline.snapshot(
        state = state, source = source.kind, steadyMs = SystemClock.elapsedRealtime(),
        wallMs = System.currentTimeMillis(), receivingSinceWallMs = since.takeIf { state == AdsbReceiverState.RECEIVING },
        errorText = error, flags = synchronized(pipeline) { engine.flagged() }
    )
    try {
        coroutineScope {
            val publisher = launch {
                while (isActive) {
                    val phone = currentLocation?.let { GeoPoint(it.latitude, it.longitude) }
                    pipeline.setReceiverPosition(phone)
                    raiseAircraftDetections(pipeline, engine, phone, demo = source.kind == AdsbSourceKind.DEMO)
                    publishAdsb(snapshot(AdsbReceiverState.RECEIVING))
                    delay(SNAPSHOT_INTERVAL_MS)
                }
            }
            try {
                source.run { message, repaired -> pipeline.onMessage(message, repaired, SystemClock.elapsedRealtime()) }
            } finally {
                publisher.cancel()
            }
        }
        // A source that returns without failing has nothing more to send
        publishAdsb(snapshot(AdsbReceiverState.NO_RECEIVER))
        return AdsbReceiverState.NO_RECEIVER
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(ADSB_TAG, "Aircraft receiver stopped: ${e.javaClass.simpleName}")
        val state = onFailure()
        if (state == AdsbReceiverState.ERROR) {
            publishAdsb(snapshot(AdsbReceiverState.ERROR, e.message ?: e.javaClass.simpleName))
        } else {
            publishAdsb(AdsbLiveSnapshot(state = state, source = source.kind, atWallMs = System.currentTimeMillis()))
        }
        return state
    }
}

private suspend fun ScanningService.awaitDemoLocation() {
    val deadline = SystemClock.elapsedRealtime() + DEMO_LOCATION_WAIT_MS
    while (currentLocation == null && SystemClock.elapsedRealtime() < deadline) delay(500)
}

/** Demo traffic is drawn around the phone so it is on screen; the position is not kept. */
private fun ScanningService.demoCentre(): GeoPoint =
    currentLocation?.let { GeoPoint(it.latitude, it.longitude) } ?: DEMO_FALLBACK_CENTRE

/**
 * Surveillance-aircraft rules, once a second: each finding goes to handleDetection, which
 * stores it (one row per aircraft) and alerts on a new or escalated row only. The pattern
 * toggles (RfPattern.AIRCRAFT_ORBIT / AIRCRAFT_WATCHLIST) are read here so switched-off rules
 * cost nothing; handleDetection checks them again.
 */
private fun ScanningService.raiseAircraftDetections(
    pipeline: AdsbPipeline,
    engine: AircraftDetectionEngine,
    phone: GeoPoint?,
    demo: Boolean,
) {
    val settings = AdsbRuntime.settings
    val patterns = currentDetectionSettings.enabledRfPatterns
    val thresholds = AircraftDetectionEngine.Thresholds(
        orbitDistanceKm = settings.orbitDistanceKm,
        orbitMinLaps = settings.orbitMinLaps,
        orbitEnabled = RfPattern.AIRCRAFT_ORBIT in patterns,
        watchListEnabled = RfPattern.AIRCRAFT_WATCHLIST in patterns,
    )
    if (!thresholds.orbitEnabled && !thresholds.watchListEnabled) return
    val packs = UserRuleState.packMatcher
    val findings = try {
        pipeline.evaluate(engine, phone, SystemClock.elapsedRealtime(), thresholds) { icao -> packs.matchIcao(icao) }
    } catch (e: Exception) {
        // A rule must never take the receiver down
        Log.w(ADSB_TAG, "Aircraft rules failed: ${e.javaClass.simpleName}")
        return
    }
    if (findings.isEmpty()) return
    val storeDistances = currentPrivacySettings.storeLocationWithDetections
    val now = System.currentTimeMillis()
    for (finding in findings) {
        val detection = AircraftDetectionFactory.toDetection(
            finding, phone?.lat, phone?.lon, demo = demo, storeDistances = storeDistances, nowWallMs = now
        )
        // No address, callsign or position in the log (log rule)
        Log.w(ADSB_TAG, "Aircraft finding: ${detection.detectionMethod} ${detection.threatLevel}" +
            (if (finding.raised) " (new or raised)" else " (refresh)") + (if (demo) " [demo]" else ""))
        serviceScope.launch { handleDetection(detection) }
    }
}
