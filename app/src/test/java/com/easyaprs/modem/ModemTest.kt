package com.easyaprs.modem

import com.easyaprs.ax25.Ax25Address
import com.easyaprs.ax25.Ax25Frame
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random
import kotlin.math.roundToInt

class ModemTest {
    private fun frame(text: String) = Ax25Frame(
        Ax25Address("APZEAP"),
        Ax25Address("N0CALL", 7),
        listOf(Ax25Address("WIDE1", 1), Ax25Address("WIDE2", 1)),
        text.toByteArray(),
    ).encode()

    private fun roundTrip(samples: ShortArray, sampleRate: Int): List<ByteArray> {
        val received = mutableListOf<ByteArray>()
        val demod = AfskDemodulator(sampleRate) { received.add(it) }
        // Feed in 20 ms chunks, as the audio thread does.
        val chunk = sampleRate / 50
        var i = 0
        while (i < samples.size) {
            val n = minOf(chunk, samples.size - i)
            demod.process(samples.copyOfRange(i, i + n), n)
            i += n
        }
        return received
    }

    private fun withSilence(samples: ShortArray, sampleRate: Int): ShortArray =
        ShortArray(sampleRate / 4) + samples + ShortArray(sampleRate / 4)

    @Test
    fun cleanRoundTrip48k() {
        val f = frame("=4903.50N/07201.75W>Clean 48k test packet")
        val audio = AfskModulator(48000).modulate(listOf(f), 300, 50, 0.5)
        val rx = roundTrip(withSilence(audio, 48000), 48000)
        assertEquals(1, rx.size)
        assertEquals(String(f, Charsets.ISO_8859_1), String(rx[0], Charsets.ISO_8859_1))
    }

    @Test
    fun cleanRoundTrip44k() {
        val f = frame(":N0CALL-9 :Hello at 44.1 kHz{12")
        val audio = AfskModulator(44100).modulate(listOf(f), 250, 50, 0.7)
        val rx = roundTrip(withSilence(audio, 44100), 44100)
        assertEquals(1, rx.size)
        assertEquals(String(f, Charsets.ISO_8859_1), String(rx[0], Charsets.ISO_8859_1))
    }

    @Test
    fun severalFramesInOneTransmission() {
        val frames = listOf(frame(">status one"), frame(">status two"), frame(">status three"))
        val audio = AfskModulator(48000).modulate(frames, 300, 50, 0.5)
        val rx = roundTrip(withSilence(audio, 48000), 48000)
        assertEquals(3, rx.size)
    }

    @Test
    fun decodesWithNoiseAndTwistAndLowLevel() {
        val f = frame("=4903.50N/07201.75W>Noisy, de-emphasised and quiet")
        val clean = AfskModulator(48000).modulate(listOf(f), 300, 50, 0.15)
        // Simulate radio de-emphasis (space tone weaker) with a one-pole low-pass, then add noise.
        val rnd = Random(42)
        var lp = 0.0
        val noisy = ShortArray(clean.size) { i ->
            lp += 0.35 * (clean[i] - lp)
            (lp + rnd.nextGaussian() * 1200.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val rx = roundTrip(withSilence(noisy, 48000), 48000)
        assertEquals(1, rx.size)
    }

    @Test
    fun noiseAloneProducesNoFrames() {
        val rnd = Random(7)
        val noise = ShortArray(48000 * 10) { (rnd.nextGaussian() * 3000).roundToInt().toShort() }
        assertEquals(0, roundTrip(noise, 48000).size)
    }
}
