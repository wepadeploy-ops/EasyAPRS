package com.easyaprs.kiss

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * KISS over Bluetooth Low Energy, as specified in
 * https://github.com/hessu/aprs-specs/blob/master/BLE-KISS-API.md: the KISS byte stream is cut into
 * transfer units that carry no meaning of their own, so a frame may span several of them.
 */
@SuppressLint("MissingPermission") // Callers check permissions; a SecurityException becomes a status message.
object BleKiss {
    val SERVICE: UUID = UUID.fromString("00000001-ba2a-46c9-ae49-01b0961f68bb")
    private val TO_TNC: UUID = UUID.fromString("00000002-ba2a-46c9-ae49-01b0961f68bb")
    private val FROM_TNC: UUID = UUID.fromString("00000003-ba2a-46c9-ae49-01b0961f68bb")

    /** Standard descriptor that turns notifications on. */
    private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val MAX_MTU = 517
    private const val DEFAULT_MTU = 23

    /** Longest value a characteristic can hold, whatever the MTU. */
    private const val MAX_VALUE = 512

    private const val CONNECT_TIMEOUT_MS = 15_000L
    private const val STEP_TIMEOUT_MS = 10_000L

    /** Turning notifications on can make Android ask the user to pair first. */
    private const val PAIRING_TIMEOUT_MS = 45_000L
    private const val FIND_TIMEOUT_MS = 8_000L

    /** A device seen while scanning; [isTnc] when it says it offers the KISS service. */
    data class Found(val address: String, val name: String?, val isTnc: Boolean, val rssi: Int)

    /** What a BLE scan needs: Nearby devices on Android 12+, location before that. */
    val scanPermission: String
        get() = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION

    fun canScan(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, scanPermission) == PackageManager.PERMISSION_GRANTED

    /** Reports devices until the returned function is called. */
    fun scan(context: Context, onFound: (Found) -> Unit, onError: (String) -> Unit): () -> Unit {
        val scanner = try {
            adapter(context).bluetoothLeScanner
        } catch (e: IOException) {
            null
        }
        if (scanner == null) {
            onError("Bluetooth is off or not available")
            return {}
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord
                val name = record?.deviceName ?: try {
                    result.device.name
                } catch (_: SecurityException) {
                    null
                }
                val isTnc = record?.serviceUuids.orEmpty().any { it.uuid == SERVICE }
                onFound(Found(result.device.address, name?.trim()?.ifEmpty { null }, isTnc, result.rssi))
            }

            override fun onScanFailed(errorCode: Int) = onError("The scan failed (error $errorCode). Wait a moment and try again.")
        }
        return try {
            scanner.startScan(null, lowLatency(), callback)
            ({ stopQuietly { scanner.stopScan(callback) } })
        } catch (e: RuntimeException) { // no permission, or Bluetooth just went off
            onError("Could not scan: ${e.message}")
            return {}
        }
    }

    fun connect(context: Context, address: String): KissConnection {
        val adapter = adapter(context)
        val known = adapter.getRemoteDevice(address)
        // Most BLE devices use a "random" address, which Android only connects to reliably after it has seen
        // the device (or paired with it), so look for it first.
        val device = if (known.bondState == BluetoothDevice.BOND_BONDED) known else find(context, adapter, address) ?: known
        val link = Link()
        val gatt = device.connectGatt(context, false, link, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("could not start a Bluetooth LE connection")
        try {
            link.setUp(gatt)
        } catch (e: Exception) {
            stopQuietly { gatt.disconnect() }
            stopQuietly { gatt.close() }
            throw e
        }
        return link
    }

    private fun adapter(context: Context): BluetoothAdapter {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("This phone has no Bluetooth")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off")
        return adapter
    }

    private fun lowLatency() = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()

    private fun find(context: Context, adapter: BluetoothAdapter, address: String): BluetoothDevice? {
        if (!canScan(context)) return null
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = ArrayBlockingQueue<BluetoothDevice>(1)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                found.offer(result.device)
            }
        }
        scanner.startScan(listOf(ScanFilter.Builder().setDeviceAddress(address).build()), lowLatency(), callback)
        return try {
            found.poll(FIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } finally {
            stopQuietly { scanner.stopScan(callback) }
        }
    }

    private inline fun stopQuietly(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) { // Bluetooth was switched off or the permission taken away
        }
    }

    /** Where each [length]-byte message is cut to fit transfer units of [unit] bytes. */
    internal fun chunks(length: Int, unit: Int): List<IntRange> =
        (0 until length step unit).map { it until minOf(it + unit, length) }

    /** The GATT session. Android allows one operation at a time, so each one waits for its callback. */
    private class Link : BluetoothGattCallback(), KissConnection {
        private enum class Step { CONNECT, MTU, SERVICES, NOTIFY, WRITE }
        private class Result(val step: Step, val status: Int)

        private val results = LinkedBlockingQueue<Result>()
        private val received = ReceivedBytes()

        @Volatile private var mtu = DEFAULT_MTU
        @Volatile private var lost = false
        private lateinit var gatt: BluetoothGatt
        private lateinit var toTnc: BluetoothGattCharacteristic
        private var writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT

        fun setUp(g: BluetoothGatt) {
            gatt = g
            check(await(Step.CONNECT, CONNECT_TIMEOUT_MS, "could not connect (is it on and in range?)"), "could not connect")
            // A larger transfer unit is faster but optional: carry on with the default if refused.
            if (g.requestMtu(MAX_MTU)) await(Step.MTU, STEP_TIMEOUT_MS, "no answer from the device")
            if (!g.discoverServices()) throw IOException("could not read the device's services")
            check(await(Step.SERVICES, STEP_TIMEOUT_MS, "no answer from the device"), "could not read the device's services")
            val service = g.getService(SERVICE)
                ?: throw IOException("this device has no Bluetooth LE KISS service (is KISS mode on?)")
            val rx = service.getCharacteristic(FROM_TNC)
            toTnc = service.getCharacteristic(TO_TNC) ?: throw IOException("the KISS service can't be written to")
            if (toTnc.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0) {
                writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            val cccd = rx?.getDescriptor(CCCD)
            if (rx == null || cccd == null || !g.setCharacteristicNotification(rx, true)) {
                throw IOException("the KISS service sends no data")
            }
            val value = if (rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            }
            if (!writeDescriptor(cccd, value)) throw IOException("could not turn on receiving")
            check(await(Step.NOTIFY, PAIRING_TIMEOUT_MS, "the device did not accept the connection"), "could not turn on receiving; try pairing it")
        }

        override val input: InputStream = received

        override val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))

            override fun write(b: ByteArray, off: Int, len: Int) {
                // 3 bytes of every unit are protocol overhead.
                for (r in chunks(len, minOf(mtu - 3, MAX_VALUE))) {
                    results.clear()
                    if (lost) throw IOException("connection lost")
                    if (!writeCharacteristic(b.copyOfRange(off + r.first, off + r.last + 1))) throw IOException("write refused")
                    check(await(Step.WRITE, STEP_TIMEOUT_MS, "the TNC did not take the data"), "write failed")
                }
            }
        }

        override fun close() {
            lost = true
            received.end()
            stopQuietly { gatt.disconnect() }
            stopQuietly { gatt.close() }
        }

        private fun await(step: Step, timeoutMs: Long, onTimeout: String): Int {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (true) {
                if (lost) throw IOException(if (step == Step.CONNECT) onTimeout else "connection lost")
                val left = deadline - System.nanoTime()
                val r = results.poll(left, TimeUnit.NANOSECONDS) ?: throw IOException(onTimeout)
                if (r.step == step && !lost) return r.status
            }
        }

        private fun check(status: Int, message: String) {
            if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("$message (status $status)")
        }

        @Suppress("DEPRECATION")
        private fun writeDescriptor(d: BluetoothGattDescriptor, value: ByteArray): Boolean =
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
            } else {
                d.value = value
                gatt.writeDescriptor(d)
            }

        @Suppress("DEPRECATION")
        private fun writeCharacteristic(value: ByteArray): Boolean =
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(toTnc, value, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                toTnc.writeType = writeType
                toTnc.value = value
                gatt.writeCharacteristic(toTnc)
            }

        // ---- callbacks, on a Bluetooth thread ------------------------------------------------------

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                results.offer(Result(Step.CONNECT, status))
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                lost = true
                received.end()
                results.offer(Result(Step.CONNECT, status)) // wakes up whoever is waiting
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            results.offer(Result(Step.MTU, status))
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            results.offer(Result(Step.SERVICES, status))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            results.offer(Result(Step.NOTIFY, status))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            results.offer(Result(Step.WRITE, status))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == FROM_TNC) received.add(value.copyOf())
        }

        @Deprecated("Called by Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && c.uuid == FROM_TNC) c.value?.let { received.add(it.copyOf()) }
        }
    }
}

/** Joins the pieces delivered by callbacks back into one blocking byte stream. */
internal class ReceivedBytes : InputStream() {
    private val queue = LinkedBlockingQueue<ByteArray>()
    private var current = ByteArray(0)
    private var pos = 0
    private var ended = false

    fun add(bytes: ByteArray) {
        if (bytes.isNotEmpty()) queue.add(bytes)
    }

    /** No more data: readers get what is left, then the end of the stream. */
    fun end() {
        queue.add(END)
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (pos == current.size) {
            if (ended) return -1
            val next = try {
                queue.take()
            } catch (e: InterruptedException) {
                throw InterruptedIOException()
            }
            if (next === END) {
                ended = true
                return -1
            }
            current = next
            pos = 0
        }
        val n = minOf(len, current.size - pos)
        current.copyInto(b, off, pos, pos + n)
        pos += n
        return n
    }

    private companion object {
        val END = ByteArray(0)
    }
}
