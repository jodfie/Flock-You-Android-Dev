package com.flockyou.adsb.detect

import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.track.AircraftState
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.detection.config.DetectionConstants.AdsbAircraft

/**
 * Decides which aircraft become detections (docs/ADSB_RECEIVER.md, phase 4) and when they are
 * handed to the detection pipeline. Pure Kotlin: the service calls [evaluate] once a second
 * with the tracker's aircraft and turns each [Finding] into a detection
 * ([AircraftDetectionFactory]) for handleDetection, which stores it and alerts through the
 * app's usual paths.
 *
 * Signals:
 *  - watch list: the ICAO address is in an active signature pack (`icao_address` entry). Level
 *    from the entry (the pack decides; unverified packs are capped below CRITICAL)
 *  - orbit: circling around a place within the user's distance of the phone
 *    ([AircraftOrbitAnalyzer]); MEDIUM on its own
 *  - both: at least HIGH
 *
 * Once an aircraft is flagged it stays flagged at its highest level while the tracker holds
 * it. A finding is emitted when the aircraft is first flagged, when its level rises, and then
 * at most every [AdsbAircraft.REFRESH_INTERVAL_MS] while it is heard (the re-sighting refreshes
 * last seen on the row; only a new or escalated row alerts).
 *
 * Not thread safe: the caller serialises access.
 */
class AircraftDetectionEngine(
    private val orbits: AircraftOrbitAnalyzer = AircraftOrbitAnalyzer(),
) {
    /** A watch-list entry that matched an aircraft's address. */
    data class WatchHit(
        /** Entry name as the pack gives it. */
        val name: String,
        /** matchedPatterns line naming the pack (SignaturePackMatcher.cite). */
        val citation: String,
        /** Score after the pack policy (unverified capped). */
        val score: Int,
        val deviceType: DeviceType,
    )

    data class Thresholds(
        val orbitDistanceKm: Int = AdsbAircraft.ORBIT_DEFAULT_DISTANCE_KM,
        val orbitMinLaps: Int = AdsbAircraft.ORBIT_DEFAULT_LAPS,
        val orbitEnabled: Boolean = true,
        val watchListEnabled: Boolean = true,
    )

    data class Finding(
        val aircraft: AircraftState,
        val orbit: AircraftOrbitAnalyzer.Orbit?,
        val watch: WatchHit?,
        val score: Int,
        val level: ThreatLevel,
        /** First finding for this aircraft, or its level went up. */
        val raised: Boolean,
    )

    private class Flag(var level: ThreatLevel, var lastEmitMs: Long, var orbitSeen: Boolean)

    private val flags = HashMap<Int, Flag>()

    /** ICAO hex -> level of every aircraft flagged now; shown on the live list and map. */
    fun flagged(): Map<String, ThreatLevel> =
        flags.mapKeys { String.format(java.util.Locale.ROOT, "%06X", it.key) }.mapValues { it.value.level }

    fun clear() {
        flags.clear()
        orbits.clear()
    }

    /**
     * @param aircraft confirmed aircraft from the tracker (all of them, not a capped snapshot)
     * @param phone the phone's position; without it no orbit is judged
     * @param nowMs the tracker's clock
     * @param watch looks an ICAO address (six upper-case hex digits) up in the active watch lists
     */
    fun evaluate(
        aircraft: List<AircraftState>,
        phone: GeoPoint?,
        nowMs: Long,
        thresholds: Thresholds,
        watch: (String) -> WatchHit?,
    ): List<Finding> {
        val present = HashSet<Int>(aircraft.size * 2)
        val out = ArrayList<Finding>()
        val limits = AircraftOrbitAnalyzer.Limits(
            maxCentreDistanceM = thresholds.orbitDistanceKm
                .coerceIn(AdsbAircraft.ORBIT_MIN_DISTANCE_KM, AdsbAircraft.ORBIT_MAX_DISTANCE_KM) * 1000.0,
            minLaps = thresholds.orbitMinLaps,
        )
        for (a in aircraft) {
            if (!a.confirmed) continue
            present.add(a.icao)
            val position = a.position
            val positionAt = a.positionAtMs
            val fresh = position != null && positionAt != null && nowMs - positionAt <= AdsbAircraft.POSITION_FRESH_MS
            if (fresh && !a.onGround) {
                orbits.record(a.icao, AircraftOrbitAnalyzer.Sample(positionAt!!, position!!.lat, position.lon, a.altitudeFt))
            }
            val orbit = if (thresholds.orbitEnabled && fresh && !a.onGround) orbits.assess(a.icao, phone, nowMs, limits) else null
            val hit = if (thresholds.watchListEnabled) watch(a.icaoHex) else null
            val flag = flags[a.icao]
            val orbitNowOrBefore = orbit != null || flag?.orbitSeen == true
            if (hit == null && !orbitNowOrBefore) continue

            val score = scoreOf(orbitNowOrBefore, hit)
            val level = ThreatScoring.scoreToSeverity(score)
            val raised = flag == null || level.severity > flag.level.severity
            if (orbit != null) flag?.orbitSeen = true
            val due = flag == null || raised || nowMs - flag.lastEmitMs >= AdsbAircraft.REFRESH_INTERVAL_MS
            // Sent only while the aircraft is being heard; the flag changes only when sent, so
            // a raise that could not be sent yet is sent with the next message heard
            if (!due || nowMs - a.lastSeenMs > AdsbAircraft.POSITION_FRESH_MS) continue
            if (flag == null) {
                flags[a.icao] = Flag(level, nowMs, orbit != null)
            } else {
                if (raised) flag.level = level
                flag.lastEmitMs = nowMs
            }
            out.add(Finding(a, orbit, hit, score, level, raised))
        }
        flags.keys.retainAll(present)
        orbits.retainOnly(present)
        return out
    }

    companion object {
        /** Score of a flagged aircraft (level via ThreatScoring.scoreToSeverity). */
        fun scoreOf(orbit: Boolean, watch: WatchHit?): Int = when {
            orbit && watch != null -> maxOf(watch.score, AdsbAircraft.SCORE_ORBIT_AND_WATCHED)
            watch != null -> watch.score
            else -> AdsbAircraft.SCORE_ORBIT
        }
    }
}
