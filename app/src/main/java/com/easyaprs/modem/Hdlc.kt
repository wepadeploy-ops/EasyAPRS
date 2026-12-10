package com.easyaprs.modem

import com.easyaprs.ax25.Crc16

/** Builds the HDLC bit stream (before NRZI): flags, FCS, bit stuffing. Bits go out least significant first. */
object HdlcEncoder {
    private const val FLAG = 0x7E

    fun encode(frames: List<ByteArray>, preambleFlags: Int, tailFlags: Int): BooleanArray {
        val bits = ArrayList<Boolean>((preambleFlags + tailFlags) * 8 + frames.sumOf { it.size + 4 } * 10)
        fun flag() {
            for (i in 0 until 8) bits.add(((FLAG shr i) and 1) == 1)
        }
        repeat(preambleFlags) { flag() }
        frames.forEachIndexed { index, frame ->
            if (index > 0) flag()
            val fcs = Crc16.fcs(frame)
            val withFcs = frame + byteArrayOf((fcs and 0xFF).toByte(), (fcs ushr 8).toByte())
            var ones = 0
            for (byte in withFcs) {
                val v = byte.toInt()
                for (i in 0 until 8) {
                    val bit = ((v shr i) and 1) == 1
                    bits.add(bit)
                    if (bit) {
                        ones++
                        if (ones == 5) {
                            bits.add(false) // stuffed zero
                            ones = 0
                        }
                    } else {
                        ones = 0
                    }
                }
            }
        }
        repeat(tailFlags) { flag() }
        return bits.toBooleanArray()
    }

    fun flags(count: Int): BooleanArray = encode(emptyList(), count, 0)
}

/**
 * Receives decoded (NRZI-removed) bits and emits frames whose FCS is valid.
 * Frames are passed to [onFrame] without the two FCS bytes.
 */
class HdlcDecoder(private val onFrame: (ByteArray) -> Unit) {
    private val buffer = ByteArray(MAX_FRAME)
    private var length = 0
    private var stream = 0
    private var bitBuffer = 0x80
    var inFrame = false
        private set

    fun bit(b: Boolean) {
        stream = (stream shl 1) or (if (b) 1 else 0)
        if ((stream and 0xFF) == 0x7E) {
            if (inFrame && length >= MIN_FRAME) checkAndEmit()
            inFrame = true
            length = 0
            bitBuffer = 0x80
            return
        }
        if ((stream and 0x7F) == 0x7F) { // seven ones: abort / idle
            inFrame = false
            return
        }
        if (!inFrame) return
        if ((stream and 0x3F) == 0x3E) return // zero after five ones: stuffed bit
        if (b) bitBuffer = bitBuffer or 0x100
        if ((bitBuffer and 1) != 0) {
            if (length >= MAX_FRAME) {
                inFrame = false
                return
            }
            buffer[length++] = (bitBuffer ushr 1).toByte()
            bitBuffer = 0x80
            return
        }
        bitBuffer = bitBuffer ushr 1
    }

    private fun checkAndEmit() {
        val computed = Crc16.fcs(buffer, 0, length - 2)
        val received = (buffer[length - 2].toInt() and 0xFF) or ((buffer[length - 1].toInt() and 0xFF) shl 8)
        if (computed == received) onFrame(buffer.copyOf(length - 2))
    }

    companion object {
        /** Two addresses + control + PID + FCS. */
        const val MIN_FRAME = 18
        const val MAX_FRAME = 340
    }
}
