package com.flockyou.adsb.source

/**
 * USB IDs of RTL2832U sticks the aircraft receiver opens, and only these (docs/ADSB_RECEIVER.md,
 * "Hardware notes"). Copied from the `known_devices` table of librtlsdr
 * (osmocom/rtl-sdr, tag v2.0.2, src/librtlsdr.c), the driver the receiver uses. Not written from
 * memory: re-copy it when the driver is updated. (A manifest device filter that offers to open
 * the app when a stick is plugged in would carry the same list; it is added together with the
 * native driver, so nobody is offered an app that cannot use the stick yet.) Generic IDs such as
 * 0BDA:2838 are shared by many brands of stick.
 *
 * The ESP32 sniffer transport never probes these (EspUsbTransport.mayProbe takes Espressif IDs
 * or user-picked boards only), and this list never matches an ESP32 board.
 */
object RtlSdrDevices {
    data class Known(val vendorId: Int, val productId: Int, val name: String)

    val known: List<Known> = listOf(
        Known(0x0bda, 0x2832, "Generic RTL2832U"),
        Known(0x0bda, 0x2838, "Generic RTL2832U OEM"),
        Known(0x0413, 0x6680, "DigitalNow Quad DVB-T PCI-E card"),
        Known(0x0413, 0x6f0f, "Leadtek WinFast DTV Dongle mini D"),
        Known(0x0458, 0x707f, "Genius TVGo DVB-T03 USB dongle (Ver. B)"),
        Known(0x0ccd, 0x00a9, "Terratec Cinergy T Stick Black (rev 1)"),
        Known(0x0ccd, 0x00b3, "Terratec NOXON DAB/DAB+ USB dongle (rev 1)"),
        Known(0x0ccd, 0x00b4, "Terratec Deutschlandradio DAB Stick"),
        Known(0x0ccd, 0x00b5, "Terratec NOXON DAB Stick - Radio Energy"),
        Known(0x0ccd, 0x00b7, "Terratec Media Broadcast DAB Stick"),
        Known(0x0ccd, 0x00b8, "Terratec BR DAB Stick"),
        Known(0x0ccd, 0x00b9, "Terratec WDR DAB Stick"),
        Known(0x0ccd, 0x00c0, "Terratec MuellerVerlag DAB Stick"),
        Known(0x0ccd, 0x00c6, "Terratec Fraunhofer DAB Stick"),
        Known(0x0ccd, 0x00d3, "Terratec Cinergy T Stick RC (Rev.3)"),
        Known(0x0ccd, 0x00d7, "Terratec T Stick PLUS"),
        Known(0x0ccd, 0x00e0, "Terratec NOXON DAB/DAB+ USB dongle (rev 2)"),
        Known(0x1554, 0x5020, "PixelView PV-DT235U(RN)"),
        Known(0x15f4, 0x0131, "Astrometa DVB-T/DVB-T2"),
        Known(0x15f4, 0x0133, "HanfTek DAB+FM+DVB-T"),
        Known(0x185b, 0x0620, "Compro Videomate U620F"),
        Known(0x185b, 0x0650, "Compro Videomate U650F"),
        Known(0x185b, 0x0680, "Compro Videomate U680F"),
        Known(0x1b80, 0xd393, "GIGABYTE GT-U7300"),
        Known(0x1b80, 0xd394, "DIKOM USB-DVBT HD"),
        Known(0x1b80, 0xd395, "Peak 102569AGPK"),
        Known(0x1b80, 0xd397, "KWorld KW-UB450-T USB DVB-T Pico TV"),
        Known(0x1b80, 0xd398, "Zaapa ZT-MINDVBZP"),
        Known(0x1b80, 0xd39d, "SVEON STV20 DVB-T USB & FM"),
        Known(0x1b80, 0xd3a4, "Twintech UT-40"),
        Known(0x1b80, 0xd3a8, "ASUS U3100MINI_PLUS_V2"),
        Known(0x1b80, 0xd3af, "SVEON STV27 DVB-T USB & FM"),
        Known(0x1b80, 0xd3b0, "SVEON STV21 DVB-T USB & FM"),
        Known(0x1d19, 0x1101, "Dexatek DK DVB-T Dongle (Logilink VG0002A)"),
        Known(0x1d19, 0x1102, "Dexatek DK DVB-T Dongle (MSI DigiVox mini II V3.0)"),
        Known(0x1d19, 0x1103, "Dexatek Technology Ltd. DK 5217 DVB-T Dongle"),
        Known(0x1d19, 0x1104, "MSI DigiVox Micro HD"),
        Known(0x1f4d, 0xa803, "Sweex DVB-T USB"),
        Known(0x1f4d, 0xb803, "GTek T803"),
        Known(0x1f4d, 0xc803, "Lifeview LV5TDeluxe"),
        Known(0x1f4d, 0xd286, "MyGica TD312"),
        Known(0x1f4d, 0xd803, "PROlectrix DV107669"),
    )

    private val ids: Set<Long> = known.mapTo(HashSet()) { key(it.vendorId, it.productId) }

    private fun key(vendorId: Int, productId: Int): Long = (vendorId.toLong() shl 16) or productId.toLong()

    /** True when a USB device with these IDs is a stick the receiver may open. */
    fun isRtlSdr(vendorId: Int, productId: Int): Boolean = key(vendorId and 0xFFFF, productId and 0xFFFF) in ids

    fun nameOf(vendorId: Int, productId: Int): String? =
        known.firstOrNull { it.vendorId == (vendorId and 0xFFFF) && it.productId == (productId and 0xFFFF) }?.name
}
