package com.easyaprs.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import com.easyaprs.kiss.KissConnection
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * KISS TNCs on a USB serial port: TNCs and radios with their own USB port (CDC-ACM), and serial TNCs
 * behind an FTDI, CP210x, CH34x or Prolific adapter.
 */
object UsbSerialTnc {
    val BAUD_RATES = listOf(1200, 4800, 9600, 19200, 38400, 57600, 115200)

    /** Long enough for a full frame at 1200 baud. */
    private const val WRITE_TIMEOUT_MS = 5000

    /** [id] stays the same when the device is unplugged and plugged in again. */
    class Port(val id: String, val name: String, val serial: UsbSerialPort)

    /**
     * The id has no serial number (Android only shows it after USB permission), so two identical
     * adapters have the same id.
     */
    fun portId(vendorId: Int, productId: Int, port: Int): String =
        String.format(Locale.ROOT, "%04x:%04x/%d", vendorId, productId, port)

    /** Whether this is a serial device. The AIOC has a serial port too, but it is a sound card, not a TNC. */
    fun isSerial(dev: UsbDevice): Boolean =
        !Cm108Ptt.isKnown(dev) && UsbSerialProber.getDefaultProber().probeDevice(dev) != null

    fun ports(usbManager: UsbManager): List<Port> =
        UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
            .filterNot { Cm108Ptt.isKnown(it.device) }
            .flatMap { driver ->
                driver.ports.mapIndexed { i, p ->
                    val dev = driver.device
                    val suffix = if (driver.ports.size > 1) " port ${i + 1}" else ""
                    Port(portId(dev.vendorId, dev.productId, i), Cm108Ptt.describe(dev) + suffix, p)
                }
            }
            .sortedBy { it.id }

    /** The port to use: the chosen one, or with no choice ("") the only one there is. */
    fun <T> choose(ports: List<T>, wantedId: String, id: (T) -> String): T = when {
        ports.isEmpty() -> throw IOException("no USB serial device plugged in")
        wantedId.isNotEmpty() -> ports.firstOrNull { id(it) == wantedId }
            ?: throw IOException("the chosen USB device is not plugged in")
        ports.size > 1 -> throw IOException("several USB serial ports found, choose one in Settings")
        else -> ports.first()
    }

    /**
     * Opens the port at [baud], 8N1. Without USB permission, calls [onPermissionNeeded] and fails; the
     * caller tries again once the user has answered. [onOpened] gets the device that is in use.
     */
    fun connect(
        usbManager: UsbManager,
        wantedId: String,
        baud: Int,
        onPermissionNeeded: (UsbDevice) -> Unit,
        onOpened: (UsbDevice) -> Unit,
    ): KissConnection {
        val port = choose(ports(usbManager), wantedId) { it.id }.serial
        val dev = port.device
        if (!usbManager.hasPermission(dev)) {
            onPermissionNeeded(dev)
            throw IOException("waiting for USB permission")
        }
        val conn = usbManager.openDevice(dev) ?: throw IOException("could not open the USB device")
        try {
            port.open(conn)
            port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            // Both lines on, as a computer does when it opens a port: many TNCs send nothing otherwise.
            // Some devices don't support them and refuse; data still works there.
            try {
                port.rts = true
                port.dtr = true
            } catch (e: Exception) {
                Log.w("EasyAPRS", "Could not set RTS/DTR on the USB serial port", e)
            }
        } catch (e: Exception) {
            try {
                port.close()
            } catch (_: IOException) {
                conn.close()
            }
            throw IOException("could not set up the USB serial port (${e.message})", e)
        }
        onOpened(dev)
        return SerialConnection(port)
    }

    private class SerialConnection(private val port: UsbSerialPort) : KissConnection {
        override val input = object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
            }

            /** Blocks until there is data. The driver returns 0 for an empty transfer: keep waiting. */
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                // FTDI adds status bytes to each packet, so always read in whole packets.
                while (pendingPos == pendingLen) {
                    pendingPos = 0
                    pendingLen = 0
                    pendingLen = serialIo { port.read(buffer, 0) }
                }
                val n = minOf(len, pendingLen - pendingPos)
                buffer.copyInto(b, off, pendingPos, pendingPos + n)
                pendingPos += n
                return n
            }

            private val buffer = ByteArray(4096)
            private var pendingPos = 0
            private var pendingLen = 0
        }

        override val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))
            override fun write(b: ByteArray, off: Int, len: Int) =
                serialIo { port.write(b.copyOfRange(off, off + len), WRITE_TIMEOUT_MS) }
        }

        override fun close() = serialIo { if (port.isOpen) port.close() }

        /** Closing or unplugging during a transfer can surface as a RuntimeException inside the driver. */
        private inline fun <T> serialIo(block: () -> T): T = try {
            block()
        } catch (e: RuntimeException) {
            throw IOException("USB serial port closed", e)
        }
    }
}
