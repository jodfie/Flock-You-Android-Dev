package com.flockyou.adsb.detect

import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.detect.AdsbDetectTestTracks.circle
import com.flockyou.adsb.detect.AdsbDetectTestTracks.offset
import com.flockyou.adsb.detect.AdsbDetectTestTracks.straight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AircraftOrbitAnalyzerTest {

    private val phone = GeoPoint(47.6, -122.3)
    private val limits = AircraftOrbitAnalyzer.Limits(maxCentreDistanceM = 3_000.0, minLaps = 1)

    private fun find(samples: List<AircraftOrbitAnalyzer.Sample>, l: AircraftOrbitAnalyzer.Limits = limits, at: GeoPoint? = phone) =
        at?.let { AircraftOrbitAnalyzer.findOrbit(samples, it, samples.last().atMs, l) }

    @Test
    fun `a full lap around a place next to the phone is an orbit`() {
        val centre = offset(phone, 800.0, -500.0)
        val orbit = find(circle(centre, radiusM = 1_000.0, lapS = 150.0, durationS = 170))
        assertNotNull(orbit)
        assertEquals(1, orbit!!.laps)
        assertEquals(1_000.0, orbit.radiusM, 60.0)
        assertTrue("centre ${orbit.centreDistanceM}", orbit.centreDistanceM < 1_100.0)
        assertTrue(orbit.turnDeg > 0) // clockwise
    }

    @Test
    fun `an anticlockwise orbit counts the same`() {
        val orbit = find(circle(phone, 700.0, 120.0, 140, clockwise = false))
        assertNotNull(orbit)
        assertTrue(orbit!!.turnDeg < 0)
    }

    @Test
    fun `most of a lap is not yet an orbit`() {
        assertNull(find(circle(phone, 1_000.0, 150.0, durationS = 120)))
    }

    @Test
    fun `laps setting asks for more turning`() {
        val track = circle(phone, 1_000.0, 120.0, durationS = 200) // about 1.6 laps
        assertNotNull(find(track))
        assertNull(find(track, limits.copy(minLaps = 2)))
        assertEquals(2, find(circle(phone, 1_000.0, 120.0, durationS = 250), limits.copy(minLaps = 2))?.laps)
    }

    @Test
    fun `straight flight past the phone is not an orbit`() {
        assertNull(find(straight(offset(phone, -10_000.0, 0.0), 0.0, 60.0, 600)))
    }

    @Test
    fun `back and forth survey lines do not add up to turns`() {
        // Lawn-mower pattern: alternate 90 degree turns left and right
        val out = ArrayList<AircraftOrbitAnalyzer.Sample>()
        var p = phone
        var t = 0L
        val courses = listOf(0.0, 90.0, 180.0, 90.0)
        repeat(12) { leg ->
            val course = courses[leg % courses.size]
            repeat(6) {
                p = offset(p, 300.0 * kotlin.math.cos(Math.toRadians(course)), 300.0 * kotlin.math.sin(Math.toRadians(course)))
                out.add(AircraftOrbitAnalyzer.Sample(t, p.lat, p.lon, 1_500))
                t += 5_000
            }
        }
        assertNull(find(out))
    }

    @Test
    fun `an orbit far from the phone is left out, and the distance setting decides`() {
        val track = circle(offset(phone, 6_000.0, 0.0), 1_000.0, 150.0, 170)
        assertNull(find(track))
        assertNotNull(find(track, limits.copy(maxCentreDistanceM = 8_000.0)))
    }

    @Test
    fun `no phone fix, no orbit`() {
        assertNull(find(circle(phone, 1_000.0, 150.0, 170), at = null))
        val analyzer = AircraftOrbitAnalyzer()
        circle(phone, 1_000.0, 150.0, 170).forEach { analyzer.record(1, it) }
        assertNull(analyzer.assess(1, null, 170_000L))
        assertNotNull(analyzer.assess(1, phone, 170_000L))
    }

    @Test
    fun `a high holding pattern is left out, an unknown altitude is not`() {
        assertNull(find(circle(phone, 2_000.0, 240.0, 260, altitudeFt = 18_000)))
        assertNotNull(find(circle(phone, 2_000.0, 240.0, 260, altitudeFt = null)))
    }

    @Test
    fun `hovering jitter is not turning`() {
        val rnd = Random(7)
        val samples = (0 until 120).map { i ->
            val p = offset(phone, rnd.nextDouble(-30.0, 30.0), rnd.nextDouble(-30.0, 30.0))
            AircraftOrbitAnalyzer.Sample(i * 5_000L, p.lat, p.lon, 800)
        }
        assertNull(find(samples))
    }

    @Test
    fun `a gap in reception breaks the count`() {
        val first = circle(phone, 1_000.0, 150.0, 90)
        val second = circle(phone, 1_000.0, 150.0, 90, startMs = 90_000L + 120_000L)
        assertNull(find(first + second))
    }

    @Test
    fun `stale track is not judged`() {
        val track = circle(phone, 1_000.0, 150.0, 170)
        assertNull(AircraftOrbitAnalyzer.findOrbit(track, phone, track.last().atMs + 120_000L, limits))
    }

    @Test
    fun `record keeps one sample per interval and forgets aircraft`() {
        val analyzer = AircraftOrbitAnalyzer()
        circle(phone, 1_000.0, 150.0, 170, stepMs = 500L).forEach { analyzer.record(1, it) }
        assertNotNull(analyzer.assess(1, phone, 170_000L))
        analyzer.retainOnly(setOf(2))
        assertEquals(0, analyzer.trackedCount)
    }
}
