package com.easyaprs.ax25

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class Ax25Test {
    @Test
    fun crcMatchesX25CheckValue() {
        assertEquals(0x906E, Crc16.fcs("123456789".toByteArray()))
    }

    @Test
    fun parsesAddresses() {
        assertEquals(Ax25Address("N0CALL", 9), Ax25Address.parse("n0call-9"))
        assertEquals(Ax25Address("WIDE2", 1, repeated = true), Ax25Address.parse("WIDE2-1*"))
        assertNull(Ax25Address.parse("TOOLONGCALL"))
        assertNull(Ax25Address.parse("N0CALL-16"))
        assertNull(Ax25Address.parse(""))
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val frame = Ax25Frame(
            dest = Ax25Address("APZEAP"),
            source = Ax25Address("N0CALL", 9),
            digis = listOf(Ax25Address("WIDE1", 1, repeated = true), Ax25Address("WIDE2", 1)),
            info = "=4903.50N/07201.75W>Test".toByteArray(),
        )
        val decoded = Ax25Frame.decode(frame.encode())
        assertNotNull(decoded)
        decoded!!
        assertEquals("N0CALL-9>APZEAP,WIDE1-1*,WIDE2-1:=4903.50N/07201.75W>Test", decoded.toTnc2())
        assertArrayEquals(frame.info, decoded.info)
        assertEquals(0x03, decoded.control)
        assertEquals(0xF0, decoded.pid)
    }
}
