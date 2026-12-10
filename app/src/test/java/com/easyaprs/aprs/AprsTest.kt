package com.easyaprs.aprs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AprsTest {
    private fun parse(line: String) = AprsParser.parseTnc2(line)!!

    @Test
    fun uncompressedPositionWithCourseSpeedAltitude() {
        val p = parse("N0CALL-9>APRS,WIDE1-1:=4903.50N/07201.75W>088/036/A=001234Mobile")
        assertEquals(PacketType.POSITION, p.type)
        assertEquals(49.058333, p.position!!.lat, 1e-5)
        assertEquals(-72.029166, p.position!!.lon, 1e-5)
        assertEquals('/', p.symbolTable)
        assertEquals('>', p.symbolCode)
        assertEquals(88, p.courseDeg)
        assertEquals(36.0, p.speedKnots!!, 1e-9)
        assertEquals(1234, p.altitudeFt)
        assertEquals("Mobile", p.comment)
    }

    @Test
    fun timestampedPosition() {
        val p = parse("N0CALL>APRS:@092345z4903.50N/07201.75W-Home")
        assertEquals(49.058333, p.position!!.lat, 1e-5)
        assertEquals('-', p.symbolCode)
        assertEquals("Home", p.comment)
    }

    @Test
    fun compressedPosition() {
        val p = parse("N0CALL>APRS:!/5L!!<*e7>7P[")
        assertEquals(49.5, p.position!!.lat, 1e-3)
        assertEquals(-72.75, p.position!!.lon, 1e-3)
        assertEquals('>', p.symbolCode)
        assertEquals(88, p.courseDeg)
        assertEquals(36.2, p.speedKnots!!, 0.1)
    }

    @Test
    fun micE() {
        val p = parse("N0CALL>S32U6T:`(_fn\"Oj/")
        assertEquals(PacketType.MIC_E, p.type)
        assertEquals(33.4273, p.position!!.lat, 1e-3)
        assertEquals(-12.129, p.position!!.lon, 1e-3)
        assertEquals(20.0, p.speedKnots!!, 1e-9)
        assertEquals(251, p.courseDeg)
        assertEquals('j', p.symbolCode)
        assertEquals('/', p.symbolTable)
    }

    @Test
    fun messagesAcksAndBulletins() {
        val m = parse("N0CALL>APRS::KB1ABC-7 :Hello there{42").message!!
        assertEquals("KB1ABC-7", m.addressee)
        assertEquals("Hello there", m.text)
        assertEquals("42", m.id)
        assertEquals(AprsMessage.Kind.MESSAGE, m.kind)

        val replyAck = parse("N0CALL>APRS::KB1ABC-7 :Hi{AB}CD").message!!
        assertEquals("AB", replyAck.id)

        val ack = parse("KB1ABC-7>APRS::N0CALL   :ack42").message!!
        assertEquals(AprsMessage.Kind.ACK, ack.kind)
        assertEquals("42", ack.id)
        assertEquals("N0CALL", ack.addressee)

        val bln = parse("N0CALL>APRS::BLN3     :Net tonight 20:00").message!!
        assertEquals(AprsMessage.Kind.BULLETIN, bln.kind)
        assertEquals("3", bln.id)
        assertEquals("Net tonight 20:00", bln.text)

        val noId = parse("N0CALL>APRS::KB1ABC   :no id here").message!!
        assertNull(noId.id)
        assertEquals("no id here", noId.text)
    }

    @Test
    fun objectsStatusAndThirdParty() {
        val o = parse("N0CALL>APRS:;LEADER   *092345z4903.50N/07201.75W>Object")
        assertEquals(PacketType.OBJECT, o.type)
        assertEquals("LEADER", o.objectName)
        assertTrue(o.objectAlive)
        assertEquals("LEADER", o.displayName)

        val killed = parse("N0CALL>APRS:;LEADER   _092345z4903.50N/07201.75W>Object")
        assertFalse(killed.objectAlive)

        val s = parse("N0CALL>APRS:>On the air")
        assertEquals("On the air", s.status)

        val tp = parse("IGATE>APRS:}KB1ABC>APRS,TCPIP,IGATE*::N0CALL   :via internet{7")
        assertEquals("KB1ABC", tp.source)
        assertEquals("via internet", tp.message!!.text)
    }

    @Test
    fun encoderRoundTrips() {
        assertEquals("4903.50N", AprsEncoder.formatLat(49.058333))
        assertEquals("07201.75W", AprsEncoder.formatLon(-72.029166))
        assertEquals("0100.00S", AprsEncoder.formatLat(-0.99999999)) // rounds up cleanly, never "0060.00"

        val info = AprsEncoder.position(49.058333, -72.029166, '/', '>', "Hi", 90, 36.0, 1234)
        assertEquals("=4903.50N/07201.75W>090/036/A=001234Hi", info)
        val back = AprsParser.parse("N0CALL", "APZEAP", emptyList(), info)
        assertNotNull(back.position)
        assertEquals(90, back.courseDeg)
        assertEquals(1234, back.altitudeFt)

        assertEquals(":KB1ABC-7 :Hello{5", AprsEncoder.message("kb1abc-7", "Hello", "5"))
        assertEquals(":KB1ABC-7 :ack5", AprsEncoder.ack("KB1ABC-7", "5"))
        assertEquals(":BLN1     :Net", AprsEncoder.bulletin("1", "Net"))
        assertEquals("ab", AprsEncoder.sanitizeMessage("a{|~b"))
    }

    @Test
    fun smartBeaconing() {
        val p = SmartBeaconParams()
        assertEquals(1800, SmartBeaconing.intervalSec(p, 0.0))
        assertEquals(180, SmartBeaconing.intervalSec(p, 120.0))
        assertEquals(360, SmartBeaconing.intervalSec(p, 45.0))
        // A 90 degree turn at 50 km/h after 40 s triggers a beacon; a 10 degree drift does not.
        assertTrue(SmartBeaconing.shouldBeacon(p, 40_000, 0, 50.0, 90.0, 0.0))
        assertFalse(SmartBeaconing.shouldBeacon(p, 40_000, 0, 50.0, 10.0, 0.0))
    }
}
