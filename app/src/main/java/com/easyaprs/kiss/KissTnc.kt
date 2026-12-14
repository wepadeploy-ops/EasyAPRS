package com.easyaprs.kiss

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** An open byte stream to a KISS TNC. */
interface KissConnection : Closeable {
    val input: InputStream
    val output: OutputStream
}

object KissConnections {
    /** Serial Port Profile: what Bluetooth TNCs and radios with a built-in TNC offer for KISS. */
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    fun tcp(host: String, port: Int): KissConnection {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), 8000)
            socket.tcpNoDelay = true
            socket.keepAlive = true
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return object : KissConnection {
            override val input: InputStream = socket.getInputStream()
            override val output: OutputStream = socket.getOutputStream()
            override fun close() = socket.close()
        }
    }

    /** Callers check the Bluetooth permission first; a SecurityException is reported as a connection error. */
    @SuppressLint("MissingPermission")
    fun bluetooth(context: Context, address: String): KissConnection {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("This phone has no Bluetooth")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off")
        val device = adapter.getRemoteDevice(address)
        // Some TNCs only accept the insecure (no extra authentication) channel: try both.
        var socket: BluetoothSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            socket.connect()
        } catch (e: IOException) {
            socket.close()
            socket = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            try {
                socket.connect()
            } catch (e2: IOException) {
                socket.close()
                throw IOException("could not connect (is it on, paired and in range?)", e2)
            }
        }
        val s = socket
        return object : KissConnection {
            override val input: InputStream = s.inputStream
            override val output: OutputStream = s.outputStream
            override fun close() = s.close()
        }
    }
}

/**
 * Keeps a KISS TNC connected while started: connects, reads frames, reconnects with a growing pause
 * (2 s up to 30 s) when the link drops. [onFrame] gets AX.25 frames without FCS, on the reader thread.
 */
class KissTnc(
    private val name: String,
    private val connector: () -> KissConnection,
    private val onFrame: (ByteArray) -> Unit,
    private val onStatus: (connected: Boolean, text: String) -> Unit,
    /** Totals since the link was connected: bytes from the TNC, and the data frames found in them. */
    private val onReceived: (bytes: Long, frames: Long) -> Unit = { _, _ -> },
) {
    @Volatile private var running = false
    @Volatile private var connection: KissConnection? = null
    private var thread: Thread? = null
    private val writeLock = Any()
    private val retry = Semaphore(0)

    val connected: Boolean get() = connection != null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "kiss-tnc").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            connection?.close()
        } catch (_: IOException) {
        }
        thread?.interrupt()
        thread?.join(2000)
        thread = null
        onStatus(false, name)
    }

    /** Ends the pause before the next attempt, e.g. when the device was just plugged in. */
    fun retryNow() = retry.release()

    /** Sends one AX.25 frame (no FCS). False when not connected or the write fails. */
    fun send(frame: ByteArray): Boolean {
        val c = connection ?: return false
        return try {
            synchronized(writeLock) {
                c.output.write(Kiss.encode(frame))
                c.output.flush()
            }
            true
        } catch (e: IOException) {
            // The reader notices the broken link and reconnects.
            try {
                c.close()
            } catch (_: IOException) {
            }
            false
        }
    }

    private fun loop() {
        var pauseMs = 2000L
        while (running) {
            retry.drainPermits()
            onStatus(false, "$name · connecting…")
            try {
                val c = connector()
                connection = c
                onStatus(true, "$name · connected")
                pauseMs = 2000L
                var bytes = 0L
                var frames = 0L
                onReceived(bytes, frames)
                val decoder = Kiss.Decoder { _, frame ->
                    frames++
                    onFrame(frame)
                }
                val buf = ByteArray(1024)
                while (running) {
                    val n = c.input.read(buf)
                    if (n < 0) break
                    Log.d("EasyAPRS", "KISS in: " + buf.take(n).joinToString(" ") { "%02x".format(it) })
                    bytes += n
                    decoder.feed(buf, n)
                    onReceived(bytes, frames)
                }
                if (running) onStatus(false, "$name · connection closed, reconnecting")
            } catch (e: Exception) {
                if (running) onStatus(false, "$name · ${e.message ?: e.javaClass.simpleName}; retrying in ${pauseMs / 1000} s")
            } finally {
                try {
                    connection?.close()
                } catch (_: IOException) {
                }
                connection = null
            }
            if (!running) break
            val retryRequested = try {
                retry.tryAcquire(pauseMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            }
            pauseMs = if (retryRequested) 2000L else (pauseMs * 2).coerceAtMost(30_000L)
        }
    }
}
