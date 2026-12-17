package com.flockyou.adsb.source

import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.decode.ModeSFrame
import com.flockyou.adsb.demod.SyntheticIq
import com.flockyou.adsb.live.AdsbSourceKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The USB source's sample path (reader -> demodulator -> decoder) on synthetic I/Q. */
class IqAdsbSourceTest {

    private val identification = ModeSFrame.fromHex("8D4840D6202CC371C32CE0576098")!!
    private val position = ModeSFrame.fromHex("8D40621D58C382D690C8AC2863A7")!!

    /** Hands out [data] in [chunk]-byte reads (with an empty read between), then end of stream. */
    private class RecordedReader(private val data: ByteArray, private val chunk: Int) : IqSampleReader {
        private var pos = 0
        private var emptyNext = false
        var closed = false
        override fun read(buffer: ByteArray): Int {
            if (closed || pos >= data.size) return -1
            if (emptyNext) { emptyNext = false; return 0 }
            emptyNext = true
            val n = minOf(chunk, buffer.size, data.size - pos)
            System.arraycopy(data, pos, buffer, 0, n)
            pos += n
            return n
        }
        override fun close() { closed = true }
    }

    @Test
    fun `decodes frames across reads and ends when the receiver stops`() = runBlocking {
        val iq = SyntheticIq.iq(listOf(identification, position, identification), amplitude = 90.0, noise = 4, seed = 7)
        // An odd chunk size splits frames and I/Q pairs across reads
        val reader = RecordedReader(iq, chunk = 1001)
        val source = IqAdsbSource(open = { reader }, bufferBytes = 4096)
        assertEquals(AdsbSourceKind.USB, source.kind)

        val messages = mutableListOf<AdsbMessage>()
        val failure = runCatching { source.run { m, _ -> messages += m } }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertTrue(reader.closed)
        assertEquals(3, messages.size)
        assertEquals("KLM1023", (messages[0] as AdsbMessage.Identification).callsign)
        assertEquals(0x40621D, (messages[1] as AdsbMessage.AirbornePosition).icao)
        assertEquals(3L, source.stats?.frames)
    }

    @Test
    fun `cancelling closes a reader blocked in read`() = runBlocking {
        val opened = CompletableDeferred<Unit>()
        val reader = object : IqSampleReader {
            private val lock = Object()
            @Volatile var closed = false
            override fun read(buffer: ByteArray): Int {
                opened.complete(Unit)
                synchronized(lock) { while (!closed) lock.wait() }
                return -1
            }
            override fun close() { synchronized(lock) { closed = true; lock.notifyAll() } }
        }
        val job = async { runCatching { IqAdsbSource(open = { reader }).run { _, _ -> } } }
        withTimeout(5_000) { opened.await() }
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertTrue(reader.closed)
    }
}
