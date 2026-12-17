package com.flockyou.adsb.detect

import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.detect.AdsbDetectTestTracks.circle
import com.flockyou.adsb.detect.AdsbDetectTestTracks.offset
import com.flockyou.adsb.detect.AdsbDetectTestTracks.straight
import com.flockyou.adsb.track.AircraftState
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftDetectionEngineTest {

    private val phone = GeoPoint(51.5, -0.1)
    private val thresholds = AircraftDetectionEngine.Thresholds()

    private fun state(icao: Int, s: AircraftOrbitAnalyzer.Sample, confirmed: Boolean = true, onGround: Boolean = false) = AircraftState(
        icao = icao, callsign = "TEST1", position = GeoPoint(s.lat, s.lon), positionAtMs = s.atMs,
        altitudeFt = s.altitudeFt, firstSeenMs = 0L, lastSeenMs = s.atMs, messageCount = 10,
        confirmed = confirmed, onGround = onGround,
    )

    private fun hit(score: Int) = AircraftDetectionEngine.WatchHit("Test entry", "[SIGNATURE_PACK] Test v1 (verified): Test entry: ABC123", score, DeviceType.SURVEILLANCE_AIRCRAFT)

    /** Feeds [track] one sample a second (as the service does) and returns every finding. */
    private fun run(
        engine: AircraftDetectionEngine,
        icao: Int,
        track: List<AircraftOrbitAnalyzer.Sample>,
        watch: (String) -> AircraftDetectionEngine.WatchHit? = { null },
        t: AircraftDetectionEngine.Thresholds = thresholds,
        at: GeoPoint? = phone,
    ): List<AircraftDetectionEngine.Finding> =
        track.flatMap { s -> engine.evaluate(listOf(state(icao, s)), at, s.atMs, t, watch) }

    @Test
    fun `an orbit near the phone is a MEDIUM detection, emitted once then paced`() {
        val engine = AircraftDetectionEngine()
        val findings = run(engine, 0xABC123, circle(phone, 1_000.0, 150.0, 400, stepMs = 1_000L))
        assertTrue(findings.isNotEmpty())
        val first = findings.first()
        assertEquals(ThreatLevel.MEDIUM, first.level)
        assertTrue(first.raised)
        assertTrue(first.orbit != null)
        // Later findings are refreshes, a minute apart at least
        findings.zipWithNext().forEach { (a, b) ->
            assertTrue(b.aircraft.lastSeenMs - a.aircraft.lastSeenMs >= 60_000L)
            assertFalse(b.raised)
        }
        assertEquals(ThreatLevel.MEDIUM, engine.flagged()["ABC123"])
    }

    @Test
    fun `straight flight past the phone is not flagged`() {
        val engine = AircraftDetectionEngine()
        assertTrue(run(engine, 1, straight(offset(phone, -8_000.0, 0.0), 0.0, 70.0, 300, stepMs = 1_000L)).isEmpty())
        assertTrue(engine.flagged().isEmpty())
    }

    @Test
    fun `watch list match alone takes the pack's score`() {
        val engine = AircraftDetectionEngine()
        val findings = run(engine, 0xABC123, straight(phone, 90.0, 60.0, 10, stepMs = 1_000L), watch = { if (it == "ABC123") hit(75) else null })
        assertEquals(1, findings.size)
        assertEquals(ThreatLevel.HIGH, findings.single().level)
        assertEquals(null, findings.single().orbit)
    }

    @Test
    fun `watch list plus orbit is at least HIGH and raises a MEDIUM watch hit`() {
        val engine = AircraftDetectionEngine()
        val findings = run(engine, 0xABC123, circle(phone, 1_000.0, 150.0, 200, stepMs = 1_000L), watch = { hit(55) })
        assertEquals(ThreatLevel.MEDIUM, findings.first().level)
        val raised = findings.first { it.orbit != null }
        assertTrue(raised.raised)
        assertEquals(ThreatLevel.HIGH, raised.level)
        assertEquals(80, raised.score)
    }

    @Test
    fun `switches and thresholds are honoured`() {
        val track = circle(phone, 1_000.0, 150.0, 200, stepMs = 1_000L)
        assertTrue(run(AircraftDetectionEngine(), 1, track, t = thresholds.copy(orbitEnabled = false)).isEmpty())
        assertTrue(run(AircraftDetectionEngine(), 1, track.take(5), watch = { hit(80) }, t = thresholds.copy(watchListEnabled = false)).isEmpty())
        assertTrue(run(AircraftDetectionEngine(), 1, track, t = thresholds.copy(orbitMinLaps = 2)).isEmpty())
        // Orbit 5 km out: only with the distance raised
        val far = circle(offset(phone, 5_000.0, 0.0), 1_000.0, 150.0, 200, stepMs = 1_000L)
        assertTrue(run(AircraftDetectionEngine(), 1, far).isEmpty())
        assertTrue(run(AircraftDetectionEngine(), 1, far, t = thresholds.copy(orbitDistanceKm = 7)).isNotEmpty())
    }

    @Test
    fun `no phone fix, no orbit finding`() {
        assertTrue(run(AircraftDetectionEngine(), 1, circle(phone, 1_000.0, 150.0, 200, stepMs = 1_000L), at = null).isEmpty())
    }

    @Test
    fun `unconfirmed and ground aircraft are not judged`() {
        val engine = AircraftDetectionEngine()
        circle(phone, 1_000.0, 150.0, 200, stepMs = 1_000L).forEach { s ->
            assertTrue(engine.evaluate(listOf(state(1, s, confirmed = false)), phone, s.atMs, thresholds) { hit(80) }.isEmpty())
            assertTrue(engine.evaluate(listOf(state(2, s, onGround = true)), phone, s.atMs, thresholds) { null }.isEmpty())
        }
    }

    @Test
    fun `an aircraft the tracker dropped is forgotten`() {
        val engine = AircraftDetectionEngine()
        run(engine, 7, circle(phone, 1_000.0, 150.0, 200, stepMs = 1_000L))
        assertTrue(engine.flagged().isNotEmpty())
        engine.evaluate(emptyList(), phone, 300_000L, thresholds) { null }
        assertTrue(engine.flagged().isEmpty())
    }

    @Test
    fun `factory builds one row per aircraft with a synthetic key and no aircraft position`() {
        val engine = AircraftDetectionEngine()
        val finding = run(engine, 0xABC123, circle(phone, 1_000.0, 150.0, 200, stepMs = 1_000L), watch = { hit(55) })
            .first { it.orbit != null }
        val d = AircraftDetectionFactory.toDetection(finding, phone.lat, phone.lon, demo = false, storeDistances = true, nowWallMs = 1L)
        assertEquals("adsb:ABC123", d.macAddress)
        assertTrue(com.flockyou.data.model.DetectionAddress.isSyntheticKey(d.macAddress))
        assertEquals(com.flockyou.data.model.DetectionMethod.AIRCRAFT_ORBIT, d.detectionMethod)
        assertEquals(DeviceType.SURVEILLANCE_AIRCRAFT, d.deviceType)
        assertEquals(com.flockyou.data.model.DetectionProtocol.RF, d.protocol)
        assertEquals(0, d.rssi)
        assertEquals("Aircraft TEST1", d.deviceName)
        assertFalse(com.flockyou.data.repository.DetectionUpsertPolicy.isTestMode(d))
        val raw = d.rawData!!
        assertTrue(raw.contains("Orbit centre to you"))
        // No coordinate of the aircraft in a text field
        val latText = String.format(java.util.Locale.ROOT, "%.3f", finding.aircraft.position!!.lat)
        assertFalse(raw.contains(latText))
        assertFalse(d.matchedPatterns!!.contains(latText))

        val private = AircraftDetectionFactory.toDetection(finding, null, null, demo = true, storeDistances = false, nowWallMs = 1L)
        assertTrue(com.flockyou.data.repository.DetectionUpsertPolicy.isTestMode(private))
        assertFalse(private.rawData!!.contains("Orbit centre to you"))
        assertFalse(private.matchedPatterns!!.contains(" from you"))
    }

    @Test
    fun `flagged aircraft are listed first, most serious first`() {
        val list = com.flockyou.adsb.live.AdsbLiveList.ordered(listOf(
            com.flockyou.adsb.live.LiveAircraft("000001", callsign = "AAA", latitude = 1.0, longitude = 1.0),
            com.flockyou.adsb.live.LiveAircraft("000002", callsign = "BBB", flagLevel = "MEDIUM"),
            com.flockyou.adsb.live.LiveAircraft("000003", callsign = "CCC", latitude = 1.0, longitude = 1.0, flagLevel = "HIGH"),
            com.flockyou.adsb.live.LiveAircraft("000004", callsign = "DDD", flagLevel = "NOT_A_LEVEL"),
        ))
        assertEquals(listOf("000003", "000002", "000001", "000004"), list.map { it.icaoHex })
        assertEquals(ThreatLevel.HIGH, list.first().flag)
        assertEquals(null, list.last().flag)
    }
}
