package com.flockyou.adsb.source

import com.flockyou.adsb.live.AdsbReceiverState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAdsbReceiverTest {

    @Test
    fun `without the driver there is no receiver, whatever is plugged in`() {
        assertEquals(
            UsbAdsbReceiver.Step.Wait(AdsbReceiverState.NO_RECEIVER),
            UsbAdsbReceiver.step(driverAvailable = false, stickAttached = true, permitted = true)
        )
    }

    @Test
    fun `no stick, then a stick without permission, then open`() {
        assertEquals(
            UsbAdsbReceiver.Step.Wait(AdsbReceiverState.NO_RECEIVER),
            UsbAdsbReceiver.step(driverAvailable = true, stickAttached = false, permitted = false)
        )
        assertEquals(
            UsbAdsbReceiver.Step.Wait(AdsbReceiverState.PERMISSION_NEEDED),
            UsbAdsbReceiver.step(driverAvailable = true, stickAttached = true, permitted = false)
        )
        assertEquals(UsbAdsbReceiver.Step.Open, UsbAdsbReceiver.step(driverAvailable = true, stickAttached = true, permitted = true))
    }

    @Test
    fun `unplugging is waiting again, a failure with the stick attached is an error`() {
        assertEquals(AdsbReceiverState.NO_RECEIVER, UsbAdsbReceiver.afterFailure(stillAttached = false))
        assertEquals(AdsbReceiverState.ERROR, UsbAdsbReceiver.afterFailure(stillAttached = true))
    }

    @Test
    fun `the device table holds the common sticks and nothing else`() {
        // Generic RTL2838 (most "RTL-SDR Blog" and NooElec sticks) and RTL2832U
        assertTrue(RtlSdrDevices.isRtlSdr(0x0bda, 0x2838))
        assertTrue(RtlSdrDevices.isRtlSdr(0x0bda, 0x2832))
        // An ESP32 USB bridge (Espressif) and a Flipper Zero (STMicro) are not sticks
        assertFalse(RtlSdrDevices.isRtlSdr(0x303a, 0x1001))
        assertFalse(RtlSdrDevices.isRtlSdr(0x0483, 0x5740))
        assertEquals(42, RtlSdrDevices.known.size)
        assertEquals(RtlSdrDevices.known.size, RtlSdrDevices.known.map { it.vendorId to it.productId }.toSet().size)
    }
}
