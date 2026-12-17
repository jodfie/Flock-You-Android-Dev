package com.flockyou.adsb.detect

import com.flockyou.adsb.decode.GeoPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Synthetic tracks for the aircraft detection tests (no real aircraft data). */
internal object AdsbDetectTestTracks {
    const val M_PER_DEG_LAT = 111_195.0

    /** A point [northM] / [eastM] metres from [origin]. */
    fun offset(origin: GeoPoint, northM: Double, eastM: Double): GeoPoint = GeoPoint(
        origin.lat + northM / M_PER_DEG_LAT,
        origin.lon + eastM / (M_PER_DEG_LAT * cos(origin.lat * PI / 180.0))
    )

    /**
     * Positions every [stepMs] of an aircraft circling [centre] at [radiusM], [lapS] seconds a
     * lap, for [durationS] seconds, clockwise when [clockwise].
     */
    fun circle(
        centre: GeoPoint,
        radiusM: Double,
        lapS: Double,
        durationS: Int,
        stepMs: Long = 5_000L,
        startMs: Long = 0L,
        altitudeFt: Int? = 2_000,
        clockwise: Boolean = true,
    ): List<AircraftOrbitAnalyzer.Sample> {
        val out = ArrayList<AircraftOrbitAnalyzer.Sample>()
        var t = 0L
        while (t <= durationS * 1000L) {
            val angle = (if (clockwise) 1 else -1) * 2 * PI * (t / 1000.0) / lapS
            // Clockwise from above: north = cos, east = sin of the angle from north
            val p = offset(centre, radiusM * cos(angle), radiusM * sin(angle))
            out.add(AircraftOrbitAnalyzer.Sample(startMs + t, p.lat, p.lon, altitudeFt))
            t += stepMs
        }
        return out
    }

    /** Straight flight on [courseDeg] at [speedMs] metres a second. */
    fun straight(start: GeoPoint, courseDeg: Double, speedMs: Double, durationS: Int, stepMs: Long = 5_000L, startMs: Long = 0L): List<AircraftOrbitAnalyzer.Sample> {
        val out = ArrayList<AircraftOrbitAnalyzer.Sample>()
        var t = 0L
        while (t <= durationS * 1000L) {
            val d = speedMs * t / 1000.0
            val p = offset(start, d * cos(courseDeg * PI / 180.0), d * sin(courseDeg * PI / 180.0))
            out.add(AircraftOrbitAnalyzer.Sample(startMs + t, p.lat, p.lon, 3_000))
            t += stepMs
        }
        return out
    }
}
