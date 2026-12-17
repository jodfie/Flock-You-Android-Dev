package com.flockyou.adsb.demod

import com.flockyou.adsb.decode.ModeSFrame
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthetic 2 Msps I/Q built from published frames (J. Sun, "The 1090 Megahertz Riddle",
 * https://mode-s.org/1090mhz/): pulses of a given amplitude with a drifting carrier phase,
 * plus seeded noise. Shared by the demodulator and the USB source tests.
 */
internal object SyntheticIq {

    /** Chip pattern of one frame at 2 samples per µs: preamble then PPM bits. */
    fun chips(frame: ModeSFrame): BooleanArray {
        val preamble = booleanArrayOf(
            true, false, true, false, false, false, false, true,
            false, true, false, false, false, false, false, false,
        )
        val data = BooleanArray(2 * frame.bitLength)
        for (bit in 0 until frame.bitLength) {
            val one = frame.bits(bit, 1) == 1L
            data[2 * bit] = one
            data[2 * bit + 1] = !one
        }
        return preamble + data
    }

    /** Interleaved unsigned I/Q: [gapSamples] of noise, then each frame followed by a gap. */
    fun iq(frames: List<ModeSFrame>, amplitude: Double, noise: Int, seed: Int, gapSamples: Int = 300): ByteArray {
        val rnd = Random(seed)
        val out = ArrayList<Byte>()
        var phase = 0.0
        fun sample(on: Boolean) {
            phase += 0.37
            val a = if (on) amplitude else 0.0
            val i = 127.5 + a * cos(phase) + rnd.nextInt(-noise, noise + 1)
            val q = 127.5 + a * sin(phase) + rnd.nextInt(-noise, noise + 1)
            out.add(i.roundToInt().coerceIn(0, 255).toByte())
            out.add(q.roundToInt().coerceIn(0, 255).toByte())
        }
        repeat(gapSamples) { sample(false) }
        for (f in frames) {
            chips(f).forEach { sample(it) }
            repeat(gapSamples) { sample(false) }
        }
        return out.toByteArray()
    }
}
