package com.easyaprs.modem

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Bell 202 AFSK demodulator.
 *
 * Mark and space energy come from windowed correlators one symbol long. Several "slicers" then turn
 * that into bits, each with its own clock-recovery PLL and HDLC decoder:
 *  - one compares the AGC-normalised mark and space levels,
 *  - the others compare raw levels with different space gains, which copes with radios whose
 *    de-emphasis makes one tone much louder than the other.
 * Frames decoded by more than one slicer are reported once.
 */
class AfskDemodulator(
    private val sampleRate: Int,
    private val baud: Int = 1200,
    markHz: Double = 1200.0,
    spaceHz: Double = 2200.0,
    private val onFrame: (ByteArray) -> Unit,
) {
    private val window = (sampleRate.toDouble() / baud).roundToInt()
    private val history = FloatArray(window)
    private var historyPos = 0
    private val markCos = FloatArray(window)
    private val markSin = FloatArray(window)
    private val spaceCos = FloatArray(window)
    private val spaceSin = FloatArray(window)

    private val pllStep: Int = (4294967296.0 * baud / sampleRate).toLong().toInt()

    private val agcAttack = 0.70f
    private val agcDecay = (0.00009 * 44100.0 / sampleRate).toFloat()
    private var markPeak = 0f
    private var markValley = 0f
    private var spacePeak = 0f
    private var spaceValley = 0f

    private val spaceGains = floatArrayOf(0.5f, 0.71f, 1.0f, 1.41f, 2.0f, 2.83f)
    private val slicers = Array(spaceGains.size + 1) { Slicer() }

    private var sampleCount = 0L
    private val recent = ArrayDeque<Pair<Long, ByteArray>>()

    /** True while any slicer is locked onto a signal: used as the data carrier detect for CSMA. */
    val dcd: Boolean get() = slicers.any { it.locked }

    init {
        for (k in 0 until window) {
            val w = 0.54 - 0.46 * cos(2 * PI * k / (window - 1))
            markCos[k] = (w * cos(2 * PI * markHz * k / sampleRate)).toFloat()
            markSin[k] = (w * sin(2 * PI * markHz * k / sampleRate)).toFloat()
            spaceCos[k] = (w * cos(2 * PI * spaceHz * k / sampleRate)).toFloat()
            spaceSin[k] = (w * sin(2 * PI * spaceHz * k / sampleRate)).toFloat()
        }
    }

    fun process(samples: ShortArray, count: Int = samples.size) {
        for (i in 0 until count) processSample(samples[i] / 32768f)
    }

    private fun processSample(x: Float) {
        history[historyPos] = x
        historyPos++
        if (historyPos == window) historyPos = 0

        var mi = 0f
        var mq = 0f
        var si = 0f
        var sq = 0f
        var idx = historyPos // oldest sample
        for (k in 0 until window) {
            val v = history[idx]
            mi += v * markCos[k]
            mq += v * markSin[k]
            si += v * spaceCos[k]
            sq += v * spaceSin[k]
            idx++
            if (idx == window) idx = 0
        }
        val mark = sqrt(mi * mi + mq * mq)
        val space = sqrt(si * si + sq * sq)

        val markNorm = agc(mark, true)
        val spaceNorm = agc(space, false)
        slicers[0].sample(markNorm - spaceNorm)
        for (j in spaceGains.indices) slicers[j + 1].sample(mark - space * spaceGains[j])
        sampleCount++
    }

    private fun agc(value: Float, isMark: Boolean): Float {
        var peak = if (isMark) markPeak else spacePeak
        var valley = if (isMark) markValley else spaceValley
        peak = if (value >= peak) value * agcAttack + peak * (1 - agcAttack) else value * agcDecay + peak * (1 - agcDecay)
        valley = if (value <= valley) value * agcAttack + valley * (1 - agcAttack) else value * agcDecay + valley * (1 - agcDecay)
        if (isMark) {
            markPeak = peak; markValley = valley
        } else {
            spacePeak = peak; spaceValley = valley
        }
        return if (peak > valley) (value - 0.5f * (peak + valley)) / (peak - valley) else 0f
    }

    private fun emit(frame: ByteArray) {
        while (recent.isNotEmpty() && sampleCount - recent.first().first > sampleRate) recent.removeFirst()
        if (recent.any { it.second.contentEquals(frame) }) return
        recent.addLast(sampleCount to frame)
        onFrame(frame)
    }

    private inner class Slicer {
        private var pll = 0
        private var prevLevel = false
        private var prevSampledLevel = false
        private var transitionHistory = 0 // 1 = transition near the expected place
        private val hdlc = HdlcDecoder { emit(it) }

        @Volatile
        var locked = false
            private set

        fun sample(demod: Float) {
            val level = demod > 0f
            val before = pll
            pll += pllStep // wraps around: the bit is sampled when it overflows
            if (before > 0 && pll < 0) {
                hdlc.bit(level == prevSampledLevel) // NRZI decode
                prevSampledLevel = level
            }
            if (level != prevLevel) {
                // Transitions should land near pll == 0, halfway between sample points.
                val good = abs(pll.toLong()) < (1L shl 30)
                transitionHistory = (transitionHistory shl 1) or (if (good) 1 else 0)
                val goodCount = Integer.bitCount(transitionHistory)
                locked = if (locked) goodCount > 20 else goodCount >= 28
                pll = (pll * if (locked) LOCKED_INERTIA else SEARCH_INERTIA).toInt()
            }
            prevLevel = level
        }
    }

    private companion object {
        const val LOCKED_INERTIA = 0.74
        const val SEARCH_INERTIA = 0.50
    }
}
