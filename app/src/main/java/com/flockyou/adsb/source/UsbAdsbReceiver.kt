package com.flockyou.adsb.source

import com.flockyou.adsb.live.AdsbReceiverState

/**
 * What the service does about the USB receiver on each poll, decided from plain facts so the
 * rule is unit tested without Android: no driver or no stick = "No receiver attached", a
 * stick without the app's permission = "USB permission needed", else open it.
 */
object UsbAdsbReceiver {
    sealed interface Step {
        data class Wait(val state: AdsbReceiverState) : Step
        data object Open : Step
    }

    fun step(driverAvailable: Boolean, stickAttached: Boolean, permitted: Boolean): Step = when {
        !driverAvailable || !stickAttached -> Step.Wait(AdsbReceiverState.NO_RECEIVER)
        !permitted -> Step.Wait(AdsbReceiverState.PERMISSION_NEEDED)
        else -> Step.Open
    }

    /** After the stream ended with an error: unplugged is waiting again, not a receiver error. */
    fun afterFailure(stillAttached: Boolean): AdsbReceiverState =
        if (stillAttached) AdsbReceiverState.ERROR else AdsbReceiverState.NO_RECEIVER
}
