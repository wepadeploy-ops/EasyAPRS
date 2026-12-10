package com.easyaprs.modem

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Bell 202 AFSK (1200 baud, mark 1200 Hz, space 2200 Hz) with continuous phase and NRZI. */
class AfskModulator(
    private val sampleRate: Int,
    private val baud: Int = 1200,
    private val markHz: Double = 1200.0,
    private val spaceHz: Double = 2200.0,
) {
    /** Audio for one transmission: TXDELAY flags, the frames, then TXTAIL flags. */
    fun modulate(frames: List<ByteArray>, txDelayMs: Int, txTailMs: Int, amplitude: Double): ShortArray {
        val preamble = max(2, flagsForMs(txDelayMs))
        val tail = max(2, flagsForMs(txTailMs))
        return modulateBits(HdlcEncoder.encode(frames, preamble, tail), amplitude)
    }

    /** HDLC flags only: a valid idle signal that is handy for setting the TX level. */
    fun idleSignal(ms: Int, amplitude: Double): ShortArray =
        modulateBits(HdlcEncoder.flags(max(1, flagsForMs(ms))), amplitude)

    fun modulateBits(bits: BooleanArray, amplitude: Double): ShortArray {
        val total = (bits.size.toLong() * sampleRate / baud).toInt()
        val out = ShortArray(total)
        val amp = amplitude.coerceIn(0.0, 1.0) * 32000.0
        val markInc = 2 * PI * markHz / sampleRate
        val spaceInc = 2 * PI * spaceHz / sampleRate
        var phase = 0.0
        var mark = true
        var n = 0
        for (i in bits.indices) {
            if (!bits[i]) mark = !mark // NRZI: a zero toggles the tone
            val end = ((i + 1).toLong() * sampleRate / baud).toInt()
            val inc = if (mark) markInc else spaceInc
            while (n < end) {
                out[n++] = (sin(phase) * amp).roundToInt().toShort()
                phase += inc
                if (phase >= 2 * PI) phase -= 2 * PI
            }
        }
        return out
    }

    private fun flagsForMs(ms: Int): Int = (ms * baud / 8000.0).roundToInt()
}
