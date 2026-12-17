package com.flockyou.adsb.detect

import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.detection.config.DetectionConstants.AdsbAircraft
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Finds aircraft flying circles around a place near the phone (docs/ADSB_RECEIVER.md,
 * "Surveillance aircraft"). Judged only on the aircraft's own broadcast positions, and only
 * with a phone fix: without one nothing is reported.
 *
 * Method: the positions of each aircraft are kept every [AdsbAircraft.ORBIT_SAMPLE_INTERVAL_MS]
 * for [AdsbAircraft.ORBIT_WINDOW_MS]. Walking back from the newest, the signed change of
 * course between successive segments is added up. Going round adds up to 360° a lap; flying
 * straight, zig-zagging or turning back and forth cancels out. The stretch with the most net
 * turning is the candidate orbit; its centre is the mean of its positions and its radius the
 * median distance from that centre.
 *
 * A racetrack holding pattern also turns 360° a lap; the altitude limit leaves out the high
 * holds of airliners, and an orbit alone is only MEDIUM (one weak indicator is not a high score).
 *
 * Pure Kotlin, memory only, times passed in (a clock that does not jump). Not thread safe:
 * the caller serialises access.
 */
class AircraftOrbitAnalyzer {

    data class Sample(val atMs: Long, val lat: Double, val lon: Double, val altitudeFt: Int?)

    data class Orbit(
        /** Whole laps flown (at least 1). */
        val laps: Int,
        /** Net turn in degrees, signed: positive is clockwise seen from above. */
        val turnDeg: Double,
        val radiusM: Double,
        val centre: GeoPoint,
        /** Distance from the orbit's centre to the phone. */
        val centreDistanceM: Double,
        val durationMs: Long,
        /** Median altitude over the orbit, when the aircraft sent one. */
        val altitudeFt: Int?,
    )

    /** What the user's settings ask of an orbit. */
    data class Limits(
        val maxCentreDistanceM: Double = AdsbAircraft.ORBIT_DEFAULT_DISTANCE_KM * 1000.0,
        val minLaps: Int = AdsbAircraft.ORBIT_DEFAULT_LAPS,
    )

    private val tracks = LinkedHashMap<Int, ArrayDeque<Sample>>(16, 0.75f, true)

    val trackedCount: Int get() = tracks.size

    /** Adds a position of aircraft [icao]; kept only when [AdsbAircraft.ORBIT_SAMPLE_INTERVAL_MS] after the last one. */
    fun record(icao: Int, sample: Sample) {
        val track = tracks.getOrPut(icao) { ArrayDeque() }
        val last = track.lastOrNull()
        if (last != null) {
            if (sample.atMs < last.atMs) track.clear() // the clock stepped back: start again
            else if (sample.atMs - last.atMs < AdsbAircraft.ORBIT_SAMPLE_INTERVAL_MS) return
        }
        track.addLast(sample)
        while (track.size > AdsbAircraft.ORBIT_MAX_SAMPLES) track.removeFirst()
        while (track.isNotEmpty() && sample.atMs - track.first().atMs > AdsbAircraft.ORBIT_WINDOW_MS) track.removeFirst()
        while (tracks.size > AdsbAircraft.ORBIT_MAX_AIRCRAFT) {
            tracks.remove(tracks.keys.first())
        }
    }

    /** Drops every aircraft not in [icaos] (those the tracker no longer holds). */
    fun retainOnly(icaos: Set<Int>) {
        tracks.keys.retainAll(icaos)
    }

    fun clear() = tracks.clear()

    /** The orbit aircraft [icao] is flying now, or null. Null without a phone fix. */
    fun assess(icao: Int, phone: GeoPoint?, nowMs: Long, limits: Limits = Limits()): Orbit? {
        if (phone == null) return null
        val track = tracks[icao] ?: return null
        return findOrbit(track.toList(), phone, nowMs, limits)
    }

    companion object {
        private const val EARTH_RADIUS_M = 6_371_000.0

        /** Testable core: [samples] oldest first. */
        fun findOrbit(samples: List<Sample>, phone: GeoPoint, nowMs: Long, limits: Limits): Orbit? {
            if (samples.size < 4) return null
            val newest = samples.last()
            if (nowMs - newest.atMs > AdsbAircraft.ORBIT_MAX_GAP_MS) return null
            val minLaps = limits.minLaps.coerceIn(1, AdsbAircraft.ORBIT_MAX_LAPS)

            // Segments of at least ORBIT_MIN_SEGMENT_M, newest first: (bearing, index of the older end)
            val bearings = ArrayList<Pair<Double, Int>>()
            var end = samples.size - 1
            var i = end - 1
            while (i >= 0) {
                val a = samples[i]
                val b = samples[end]
                if (samples[i + 1].atMs - a.atMs > AdsbAircraft.ORBIT_MAX_GAP_MS) break
                if (newest.atMs - a.atMs > AdsbAircraft.ORBIT_WINDOW_MS) break
                if (distanceM(a.lat, a.lon, b.lat, b.lon) >= AdsbAircraft.ORBIT_MIN_SEGMENT_M) {
                    bearings.add(bearingDeg(a.lat, a.lon, b.lat, b.lon) to i)
                    end = i
                }
                i--
            }
            if (bearings.size < 3) return null

            // Bearings are newest first; a turn is the course change from the older segment to the newer
            var sweep = 0.0
            var bestSweep = 0.0
            var bestStart = -1
            for (k in 0 until bearings.size - 1) {
                val step = normalize(bearings[k].first - bearings[k + 1].first)
                if (abs(step) > AdsbAircraft.ORBIT_MAX_COURSE_STEP_DEG) break
                sweep += step
                if (abs(sweep) > abs(bestSweep)) {
                    bestSweep = sweep
                    bestStart = bearings[k + 1].second
                }
            }
            if (bestStart < 0 || abs(bestSweep) < minLaps * 360.0) return null

            val orbit = samples.subList(bestStart, samples.size)
            val centreLat = orbit.sumOf { it.lat } / orbit.size
            // Mean of longitudes is safe here: an orbit spans a few km, far from the antimeridian
            // unless it straddles it, which the radius check below then rejects
            val centreLon = orbit.sumOf { it.lon } / orbit.size
            val radius = orbit.map { distanceM(centreLat, centreLon, it.lat, it.lon) }.sorted()[orbit.size / 2]
            if (radius < AdsbAircraft.ORBIT_MIN_RADIUS_M || radius > AdsbAircraft.ORBIT_MAX_RADIUS_M) return null

            val altitudes = orbit.mapNotNull { it.altitudeFt }.sorted()
            val altitude = altitudes.getOrNull(altitudes.size / 2)
            if (altitude != null && altitude > AdsbAircraft.ORBIT_MAX_ALTITUDE_FT) return null

            val centreDistance = distanceM(centreLat, centreLon, phone.lat, phone.lon)
            if (centreDistance > limits.maxCentreDistanceM) return null

            return Orbit(
                laps = maxOf(1, (abs(bestSweep) / 360.0).toInt()),
                turnDeg = (bestSweep * 10).roundToInt() / 10.0,
                radiusM = radius,
                centre = GeoPoint(centreLat, centreLon),
                centreDistanceM = centreDistance,
                durationMs = newest.atMs - orbit.first().atMs,
                altitudeFt = altitude,
            )
        }

        /** -180..180 */
        private fun normalize(deg: Double): Double {
            var d = deg % 360.0
            if (d > 180.0) d -= 360.0
            if (d < -180.0) d += 360.0
            return d
        }

        /** Course from a to b in degrees, 0 = north, clockwise (local flat projection; fine over a few km). */
        fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dNorth = (lat2 - lat1) * PI / 180.0
            val dEast = (lon2 - lon1) * PI / 180.0 * cos((lat1 + lat2) / 2.0 * PI / 180.0)
            return (atan2(dEast, dNorth) * 180.0 / PI + 360.0) % 360.0
        }

        /** Distance in metres (local flat projection; error well under 1% below 50 km). */
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dNorth = (lat2 - lat1) * PI / 180.0
            val dEast = (lon2 - lon1) * PI / 180.0 * cos((lat1 + lat2) / 2.0 * PI / 180.0)
            return hypot(dNorth, dEast) * EARTH_RADIUS_M
        }
    }
}
