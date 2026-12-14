package com.easyaprs.kiss

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BleKissTest {
    private val frame = ByteArray(200) { it.toByte() }

    /** A frame cut into small BLE units comes out whole, with the end of the stream after it. */
    @Test
    fun frameSurvivesBeingSplitIntoUnits() {
        val sent = Kiss.encode(frame) + Kiss.encode(byteArrayOf(1, 2, 3))
        for (unit in listOf(1, 20, 244, 512)) {
            val stream = ReceivedBytes()
            BleKiss.chunks(sent.size, unit).forEach { stream.add(sent.copyOfRange(it.first, it.last + 1)) }
            stream.end()
            val got = mutableListOf<ByteArray>()
            val decoder = Kiss.Decoder { _, f -> got += f }
            val buf = ByteArray(64)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                decoder.feed(buf, n)
            }
            assertEquals(2, got.size)
            assertArrayEquals(frame, got[0])
            assertEquals(-1, stream.read())
        }
    }

    @Test
    fun chunksCoverEverythingOnce() {
        assertEquals(listOf(0..19, 20..39, 40..40), BleKiss.chunks(41, 20))
        assertEquals(listOf(0..19), BleKiss.chunks(20, 20))
        assertEquals(emptyList<IntRange>(), BleKiss.chunks(0, 20))
    }
}
