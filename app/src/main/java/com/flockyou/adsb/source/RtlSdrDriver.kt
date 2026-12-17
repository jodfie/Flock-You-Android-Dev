package com.flockyou.adsb.source

import android.util.Log

/**
 * The native RTL-SDR driver: librtlsdr + libusb built from pinned source through the NDK
 * (docs/ADSB_RECEIVER.md, decision "Driver (option A)"), opened with the file descriptor of an
 * Android `UsbDeviceConnection` (libusb_wrap_sys_device), so no root and no device scan.
 *
 * The native library (`libflockrtlsdr.so`) is not in this build yet. Until it is, [available]
 * is false, [AdsbSources.USB_DRIVER_AVAILABLE] is false and the receiver pages are shown only
 * for demo traffic. Everything above this file (USB permission, attach / detach, the sample
 * path into the demodulator) is in place and tested without it.
 */
object RtlSdrDriver {
    private const val TAG = "RtlSdrDriver"
    const val LIBRARY = "flockrtlsdr"

    /** Centre frequency and sample rate the demodulator expects. */
    const val FREQUENCY_HZ = 1_090_000_000
    const val SAMPLE_RATE = 2_000_000

    /** True when the native library is packaged and loads. */
    val available: Boolean by lazy {
        try {
            System.loadLibrary(LIBRARY)
            true
        } catch (e: UnsatisfiedLinkError) {
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Native driver not loadable: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * Opens the stick behind [fd] (from `UsbDeviceConnection.getFileDescriptor()`; the
     * connection must stay open while the reader is used) and starts streaming.
     *
     * @param gainStep 0 = the tuner's highest gain (AGC off), up to [com.flockyou.data.AdsbSettings.GAIN_STEPS] - 1
     */
    fun open(fd: Int, gainStep: Int): IqSampleReader {
        check(available) { "The RTL-SDR driver is not in this build" }
        val handle = nativeOpen(fd, FREQUENCY_HZ, SAMPLE_RATE, gainStep)
        if (handle == 0L) throw java.io.IOException("The stick could not be opened")
        return NativeReader(handle)
    }

    private class NativeReader(private var handle: Long) : IqSampleReader {
        override fun read(buffer: ByteArray): Int {
            val h = synchronized(this) { handle }
            if (h == 0L) return -1
            return nativeRead(h, buffer, buffer.size)
        }

        override fun close() {
            val h = synchronized(this) { handle.also { handle = 0L } }
            if (h != 0L) nativeClose(h)
        }
    }

    @JvmStatic private external fun nativeOpen(fd: Int, frequencyHz: Int, sampleRate: Int, gainStep: Int): Long
    @JvmStatic private external fun nativeRead(handle: Long, buffer: ByteArray, length: Int): Int
    @JvmStatic private external fun nativeClose(handle: Long)
}
