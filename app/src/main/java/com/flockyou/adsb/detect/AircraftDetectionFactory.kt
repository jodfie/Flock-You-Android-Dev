package com.flockyou.adsb.detect

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.repository.DetectionUpsertPolicy
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Turns an [AircraftDetectionEngine.Finding] into a [Detection] for handleDetection.
 *
 * Row identity: `macAddress` holds [DetectionAddress.ADSB_ROW_PREFIX] + the ICAO address (a
 * synthetic key, never shown or exported as a MAC), so the upsert keeps one row per aircraft.
 * `ssid` and `serviceUuids` stay null. Latitude / longitude are the phone's, like every other
 * detection (handleDetection removes them when the user does not store positions).
 *
 * The aircraft's own position is not written into the row: no coordinate goes into a text field
 * (ExportRedaction scrubs only the position columns). The orbit is described by its size and
 * by its distance from the phone; the distance is left out when positions are not stored.
 *
 * There is no signal strength (the demodulator does not report one per aircraft): `rssi` 0 with
 * [SignalStrength.UNKNOWN], which the app reads as "not measured".
 */
object AircraftDetectionFactory {

    const val PATTERN_PREFIX = "ADS-B (1090 MHz)"

    fun rowKey(icaoHex: String): String = DetectionAddress.ADSB_ROW_PREFIX + icaoHex.uppercase(Locale.ROOT)

    /** "Aircraft N123AB" with a callsign, else "Aircraft A1B2C3". */
    fun deviceName(icaoHex: String, callsign: String?): String =
        "Aircraft " + (callsign?.trim()?.takeIf { it.isNotEmpty() } ?: icaoHex.uppercase(Locale.ROOT))

    /**
     * @param demo the finding comes from the developer's demo traffic: stored as test data
     *   (DetectionUpsertPolicy.TEST_MODE_MARKER first), which never alerts
     * @param storeDistances the user stores positions with detections; else the orbit's
     *   distance from the phone is not written
     */
    fun toDetection(
        finding: AircraftDetectionEngine.Finding,
        phoneLatitude: Double?,
        phoneLongitude: Double?,
        demo: Boolean,
        storeDistances: Boolean,
        nowWallMs: Long,
    ): Detection {
        val a = finding.aircraft
        val orbit = finding.orbit
        val watch = finding.watch
        val method = if (orbit != null) DetectionMethod.AIRCRAFT_ORBIT else DetectionMethod.AIRCRAFT_WATCHLIST
        val patterns = buildList {
            if (demo) add("${DetectionUpsertPolicy.TEST_MODE_MARKER}] Aircraft demo traffic")
            add("$PATTERN_PREFIX: ICAO ${a.icaoHex}")
            watch?.let { add(it.citation) }
            orbit?.let { add(orbitLine(it, storeDistances)) }
        }
        return Detection(
            timestamp = nowWallMs,
            protocol = DetectionProtocol.RF,
            detectionMethod = method,
            deviceType = watch?.deviceType?.takeIf { it != DeviceType.UNKNOWN_SURVEILLANCE } ?: DeviceType.SURVEILLANCE_AIRCRAFT,
            deviceName = deviceName(a.icaoHex, a.callsign),
            macAddress = rowKey(a.icaoHex),
            ssid = null,
            rssi = 0,
            signalStrength = SignalStrength.UNKNOWN,
            latitude = phoneLatitude,
            longitude = phoneLongitude,
            threatLevel = finding.level,
            threatScore = finding.score,
            matchedPatterns = MatchedPatterns.toJson(patterns),
            rawData = rawData(finding, storeDistances),
            detectionSource = DetectionSource.ADSB_RECEIVER,
            lastSeenTimestamp = nowWallMs,
        )
    }

    fun orbitLine(orbit: AircraftOrbitAnalyzer.Orbit, storeDistances: Boolean): String {
        val laps = if (orbit.laps == 1) "1 lap" else "${orbit.laps} laps"
        val where = if (storeDistances) ", centre ${km(orbit.centreDistanceM)} from you" else ", centre near you"
        return "Aircraft orbit: $laps, radius about ${km(orbit.radiusM)}$where"
    }

    /** "Key: value" lines, read by the detail screen's evidence (rawDataKeyValues). */
    fun rawData(finding: AircraftDetectionEngine.Finding, storeDistances: Boolean): String {
        val a = finding.aircraft
        val lines = LinkedHashMap<String, String>()
        lines["ICAO address"] = a.icaoHex
        a.callsign?.trim()?.takeIf { it.isNotEmpty() }?.let { lines["Callsign"] = it }
        a.category?.let { lines["Category"] = it }
        a.altitudeFt?.let { lines["Altitude"] = "$it ft" }
        a.groundSpeedKt?.let { lines["Ground speed"] = "${it.roundToInt()} kt" }
        a.squawk?.let { lines["Squawk"] = it }
        finding.watch?.let { lines["Watch list entry"] = it.name }
        finding.orbit?.let { o ->
            lines["Orbit laps"] = o.laps.toString()
            lines["Orbit radius"] = km(o.radiusM)
            lines["Orbit duration"] = "${(o.durationMs / 60_000L).coerceAtLeast(1)} min"
            o.altitudeFt?.let { lines["Orbit altitude"] = "$it ft" }
            if (storeDistances) lines["Orbit centre to you"] = km(o.centreDistanceM)
        }
        lines["Heard on"] = "1090 MHz ADS-B (receive only)"
        return lines.entries.joinToString("\n") { "${it.key}: ${it.value}" }
    }

    private fun km(m: Double): String =
        if (m < 1000.0) "${(m / 10.0).roundToInt() * 10} m" else String.format(Locale.ROOT, "%.1f km", m / 1000.0)
}
