package com.easyaprs.kiss

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

class KissTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun encodeEscapesSpecialBytes() {
        val out = Kiss.encode(bytes(0x01, 0xC0, 0x02, 0xDB, 0x03))
        assertArrayEquals(bytes(0xC0, 0x00, 0x01, 0xDB, 0xDC, 0x02, 0xDB, 0xDD, 0x03, 0xC0), out)
        assertEquals(0x20, Kiss.encode(bytes(0x55), port = 2)[1].toInt())
    }

    @Test
    fun decodeRoundTripInAnyChunking() {
        val frames = listOf(bytes(0x01, 0xC0, 0xDB, 0xFF), ByteArray(300) { it.toByte() })
        val stream = frames.map { Kiss.encode(it) }.reduce { a, b -> a + b }
        for (chunk in listOf(1, 3, 7, stream.size)) {
            val got = mutableListOf<ByteArray>()
            val dec = Kiss.Decoder { port, f -> assertEquals(0, port); got += f }
            stream.toList().chunked(chunk).forEach { dec.feed(it.toByteArray()) }
            assertEquals(2, got.size)
            frames.indices.forEach { assertArrayEquals(frames[it], got[it]) }
        }
    }

    @Test
    fun skipsNonDataCommandsAndEmptyFrames() {
        val got = mutableListOf<Pair<Int, ByteArray>>()
        val dec = Kiss.Decoder { port, f -> got += port to f }
        // Leading noise, back-to-back FENDs, a TXDELAY command (0x01), then a port-1 data frame.
        dec.feed(bytes(0x41, 0x42, 0xC0, 0xC0, 0xC0, 0x01, 0x32, 0xC0, 0xC0, 0x10, 0xAA, 0xC0))
        assertEquals(1, got.size)
        assertEquals(1, got[0].first)
        assertArrayEquals(bytes(0xAA), got[0].second)
    }

    @Test
    fun retryNowSkipsThePause() {
        val attempts = Semaphore(0)
        val tnc = KissTnc("test", { attempts.release(); throw IOException("not there") }, {}, { _, _ -> })
        tnc.start()
        try {
            assertTrue(attempts.tryAcquire(1, TimeUnit.SECONDS))
            // The first pause is 2 s: a second attempt well before that comes from retryNow().
            tnc.retryNow()
            assertTrue(attempts.tryAcquire(1, TimeUnit.SECONDS))
        } finally {
            tnc.stop()
        }
    }

    /** Bytes that make no frame still count, so a TNC that sends something unreadable can be told from a silent one. */
    @Test
    fun countsWhatTheTncSends() {
        val stream = ReceivedBytes().apply {
            add(Kiss.encode(ByteArray(20)))
            add(bytes(0x41, 0x42))
        }
        val done = Semaphore(0)
        var last = 0L to 0L
        val conn = object : KissConnection {
            override val input = stream
            override val output = java.io.ByteArrayOutputStream()
            override fun close() = stream.end()
        }
        val tnc = KissTnc("test", { conn }, {}, { _, _ -> }) { b, f ->
            last = b to f
            if (b == 25L) done.release()
        }
        tnc.start()
        try {
            assertTrue(done.tryAcquire(2, TimeUnit.SECONDS))
            assertEquals(25L to 1L, last)
        } finally {
            tnc.stop()
        }
    }
}
