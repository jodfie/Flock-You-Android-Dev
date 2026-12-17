package com.flockyou.adsb.source

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build

/**
 * Finding and opening an RTL-SDR stick on the phone's USB port. Only devices whose vendor and
 * product id are in librtlsdr's own table ([RtlSdrDevices]) are looked at; no other USB device
 * is opened or probed.
 *
 * USB permission belongs to the app (its uid), so a grant from the settings page in the UI
 * process also lets the scanning service open the stick. The service only polls
 * [find] / [hasPermission]; the dialog is shown only from [requestPermission], called by the
 * "Allow USB access" button, never by the service.
 */
object RtlSdrUsb {
    /** The service looks for a stick this often while none is usable. */
    const val POLL_INTERVAL_MS = 2_000L

    private const val ACTION_USB_PERMISSION = "com.flockyou.adsb.USB_PERMISSION"

    private fun manager(context: Context): UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    /** The first attached RTL-SDR stick, or null. */
    fun find(context: Context): UsbDevice? =
        manager(context)?.deviceList?.values
            ?.filter { RtlSdrDevices.isRtlSdr(it.vendorId, it.productId) }
            ?.minByOrNull { it.deviceName }

    fun hasPermission(context: Context, device: UsbDevice): Boolean =
        manager(context)?.hasPermission(device) == true

    /** Still plugged in (same device node)? */
    fun isAttached(context: Context, device: UsbDevice): Boolean =
        manager(context)?.deviceList?.containsKey(device.deviceName) == true

    /** Opens the stick; the connection must stay open while the driver reads from it. */
    fun open(context: Context, device: UsbDevice): UsbDeviceConnection? =
        manager(context)?.openDevice(device)

    /**
     * Shows Android's USB permission dialog for the attached stick. Returns false when no stick
     * is attached. The answer needs no receiver: the service sees the grant on its next poll.
     */
    fun requestPermission(context: Context): Boolean {
        val manager = manager(context) ?: return false
        val device = find(context) ?: return false
        if (manager.hasPermission(device)) return true
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        // Mutable: the system adds the device and the user's answer to the intent
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent, flags))
        return true
    }
}
