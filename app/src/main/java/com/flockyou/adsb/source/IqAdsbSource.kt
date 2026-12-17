package com.flockyou.adsb.source

import com.flockyou.adsb.decode.AdsbDecoder
import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.demod.ModeSDemodulator
import com.flockyou.adsb.live.AdsbSourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException

/**
 * Raw samples from a receiver: 8-bit unsigned interleaved I/Q (I first) at 2.0 Msps centred on
 * 1090 MHz, what the demodulator assumes (docs/ADSB_RECEIVER.md, "Hardware notes").
 * Implemented by the RTL-SDR driver ([RtlSdrDriver]) and by tests and recordings.
 */
interface IqSampleReader : Closeable {
    /**
     * Blocks until samples arrive and copies up to [buffer].size bytes into it. Returns the
     * number of bytes, 0 when none arrived in time, or -1 when the receiver stopped (unplugged,
     * closed). [close] from another thread makes a blocked read return.
     */
    fun read(buffer: ByteArray): Int
}

/**
 * A message source over an [IqSampleReader]: samples -> [ModeSDemodulator] -> CRC check and
 * one-bit repair -> [AdsbDecoder]. Pure Kotlin apart from the reader; the same path is fed with
 * synthetic I/Q in the tests.
 *
 * @param open opens the reader; called once per [run]
 */
class IqAdsbSource(
    private val open: () -> IqSampleReader,
    override val kind: AdsbSourceKind = AdsbSourceKind.USB,
    private val bufferBytes: Int = DEFAULT_BUFFER_BYTES,
) : AdsbMessageSource {

    /** Demodulator counters of the current run, for the technical details. */
    @Volatile var stats: ModeSDemodulator.Stats? = null
        private set

    override suspend fun run(onMessage: (message: AdsbMessage, repaired: Boolean) -> Unit) = coroutineScope {
        val reader = open()
        // A blocked native read returns only once the reader is closed: close it as soon as
        // this run is cancelled, not when the read happens to return.
        val closer = launch(Dispatchers.Default) {
            try { awaitCancellation() } finally { runCatching { reader.close() } }
        }
        try {
            withContext(Dispatchers.IO) {
                val demod = ModeSDemodulator()
                stats = demod.stats
                val buffer = ByteArray(bufferBytes)
                // One spare byte in front: a read of an odd length leaves half an I/Q pair,
                // which the demodulator would drop (it takes whole samples) and so lose
                // I/Q alignment for the rest of the stream. It is carried to the next block.
                val block = ByteArray(bufferBytes + 1)
                var carried = -1
                while (true) {
                    ensureActive()
                    val n = reader.read(buffer)
                    if (n < 0) throw IOException("The receiver stopped sending samples")
                    if (n == 0) continue
                    var length = 0
                    if (carried >= 0) block[length++] = carried.toByte()
                    System.arraycopy(buffer, 0, block, length, n)
                    length += n
                    carried = if (length % 2 == 1) block[--length].toInt() and 0xFF else -1
                    if (length == 0) continue
                    demod.feed(block, length) { found ->
                        val message = AdsbDecoder.decode(found.frame) ?: return@feed
                        onMessage(message, found.repaired)
                    }
                }
            }
        } finally {
            closer.cancel()
            runCatching { reader.close() }
        }
    }

    companion object {
        /** 128 ms of samples at 2 Msps (2 bytes a sample); librtlsdr's default block is 256 KiB too. */
        const val DEFAULT_BUFFER_BYTES = 256 * 1024
    }
}
