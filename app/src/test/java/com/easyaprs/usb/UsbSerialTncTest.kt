package com.easyaprs.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class UsbSerialTncTest {
    private fun choose(ports: List<String>, wanted: String) = UsbSerialTnc.choose(ports, wanted) { it }

    @Test
    fun portIdsAreStable() {
        assertEquals("0403:6001/0", UsbSerialTnc.portId(0x0403, 0x6001, 0))
        assertEquals("10c4:ea70/1", UsbSerialTnc.portId(0x10C4, 0xEA70, 1))
    }

    @Test
    fun automaticUsesTheOnlyPort() {
        assertEquals("a", choose(listOf("a"), ""))
        assertThrows(IOException::class.java) { choose(emptyList(), "") }
        assertThrows(IOException::class.java) { choose(listOf("a", "b"), "") }
    }

    @Test
    fun aChosenPortIsNeverReplacedByAnother() {
        assertEquals("b", choose(listOf("a", "b"), "b"))
        assertThrows(IOException::class.java) { choose(listOf("a"), "b") }
    }
}
