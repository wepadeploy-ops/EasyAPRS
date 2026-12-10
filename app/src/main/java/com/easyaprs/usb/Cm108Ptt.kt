package com.easyaprs.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log

/**
 * Push-to-talk through the GPIO pins of a C-Media CM108/CM119 (or an AIOC, which emulates one).
 *
 * The chip's audio interfaces stay with Android's USB audio driver; we claim only its HID interface
 * and set GPIO pins with a HID SET_REPORT: 4 bytes [0x00, gpio data, gpio direction mask, 0x00],
 * the same layout Direwolf uses on Linux.
 */
class Cm108Ptt(private val usbManager: UsbManager) {
    private var connection: UsbDeviceConnection? = null
    private var hidInterface: UsbInterface? = null
    var device: UsbDevice? = null
        private set

    @Synchronized
    fun open(dev: UsbDevice): Boolean {
        close()
        val intf = (0 until dev.interfaceCount).map { dev.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID } ?: return false
        val conn = usbManager.openDevice(dev) ?: return false
        // force = true detaches the kernel HID driver from this interface only; audio keeps working.
        if (!conn.claimInterface(intf, true)) {
            conn.close()
            return false
        }
        connection = conn
        hidInterface = intf
        device = dev
        return true
    }

    /** Sets the PTT GPIO pin (1-4). Returns false when the USB transfer failed. */
    @Synchronized
    fun setPtt(on: Boolean, gpioPin: Int): Boolean {
        val conn = connection ?: return false
        val intf = hidInterface ?: return false
        val mask = 1 shl (gpioPin.coerceIn(1, 4) - 1)
        val report = byteArrayOf(0x00, (if (on) mask else 0).toByte(), mask.toByte(), 0x00)
        val result = conn.controlTransfer(
            REQUEST_TYPE_CLASS_INTERFACE_OUT,
            HID_SET_REPORT,
            HID_REPORT_TYPE_OUTPUT shl 8,
            intf.id,
            report,
            report.size,
            TIMEOUT_MS,
        )
        if (result < 0) Log.w(TAG, "CM108 SET_REPORT failed ($result)")
        return result >= 0
    }

    @Synchronized
    fun close() {
        val conn = connection ?: return
        hidInterface?.let {
            try {
                conn.releaseInterface(it)
            } catch (e: Exception) {
                Log.w(TAG, "releaseInterface failed", e)
            }
        }
        conn.close()
        connection = null
        hidInterface = null
        device = null
    }

    companion object {
        private const val TAG = "EasyAPRS"
        private const val REQUEST_TYPE_CLASS_INTERFACE_OUT = 0x21
        private const val HID_SET_REPORT = 0x09
        private const val HID_REPORT_TYPE_OUTPUT = 0x02
        private const val TIMEOUT_MS = 200

        const val VID_CMEDIA = 0x0D8C
        const val VID_AIOC = 0x1209
        const val PID_AIOC = 0x7388

        private fun hasHid(dev: UsbDevice) =
            (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_HID }

        private fun hasAudio(dev: UsbDevice) =
            (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }

        fun isKnown(dev: UsbDevice) =
            (dev.vendorId == VID_CMEDIA || (dev.vendorId == VID_AIOC && dev.productId == PID_AIOC)) && hasHid(dev)

        /** A known CM108/AIOC first; otherwise any USB device that has both audio and HID interfaces. */
        fun findDevice(usbManager: UsbManager): UsbDevice? {
            val devices = usbManager.deviceList.values
            return devices.firstOrNull { isKnown(it) } ?: devices.firstOrNull { hasAudio(it) && hasHid(it) }
        }

        fun describe(dev: UsbDevice): String {
            val name = dev.productName?.takeIf { it.isNotBlank() } ?: "USB device"
            return String.format("%s (%04x:%04x)", name, dev.vendorId, dev.productId)
        }
    }
}
