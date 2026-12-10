package com.easyaprs.kiss

import java.io.ByteArrayOutputStream

/**
 * KISS framing (the protocol TNCs use to pass AX.25 frames to a computer):
 * FEND, a command byte (port in the high nibble, 0 = data frame), the frame with FEND/FESC escaped, FEND.
 * Frames carry no FCS: the TNC adds and checks it.
 */
object Kiss {
    const val FEND = 0xC0
    const val FESC = 0xDB
    const val TFEND = 0xDC
    const val TFESC = 0xDD
    const val CMD_DATA = 0x00

    fun encode(frame: ByteArray, port: Int = 0): ByteArray {
        val out = ByteArrayOutputStream(frame.size + 8)
        out.write(FEND)
        out.write(((port and 0x0F) shl 4) or CMD_DATA)
        for (b in frame) {
            when (val v = b.toInt() and 0xFF) {
                FEND -> { out.write(FESC); out.write(TFEND) }
                FESC -> { out.write(FESC); out.write(TFESC) }
                else -> out.write(v)
            }
        }
        out.write(FEND)
        return out.toByteArray()
    }

    /**
     * Streaming decoder: feed it bytes as they arrive (in any chunking); it calls [onFrame] with the port
     * and frame bytes of each complete data frame. Non-data commands and empty frames are skipped.
     */
    class Decoder(private val onFrame: (port: Int, frame: ByteArray) -> Unit) {
        private val buf = ByteArrayOutputStream(512)
        private var inFrame = false
        private var escaped = false

        fun feed(bytes: ByteArray, length: Int = bytes.size) {
            for (i in 0 until length) byte(bytes[i].toInt() and 0xFF)
        }

        private fun byte(v: Int) {
            if (v == FEND) {
                if (inFrame && buf.size() > 1) deliver()
                buf.reset()
                inFrame = true
                escaped = false
                return
            }
            if (!inFrame) return
            if (escaped) {
                escaped = false
                buf.write(
                    when (v) {
                        TFEND -> FEND
                        TFESC -> FESC
                        else -> v // protocol error; keep the byte as Direwolf does
                    },
                )
                return
            }
            if (v == FESC) {
                escaped = true
                return
            }
            buf.write(v)
            if (buf.size() > MAX_FRAME) { // runaway data without FEND: drop it
                buf.reset()
                inFrame = false
            }
        }

        private fun deliver() {
            val data = buf.toByteArray()
            val command = data[0].toInt() and 0xFF
            if (command and 0x0F != CMD_DATA) return
            onFrame(command ushr 4, data.copyOfRange(1, data.size))
        }

        private companion object {
            const val MAX_FRAME = 2048
        }
    }
}
