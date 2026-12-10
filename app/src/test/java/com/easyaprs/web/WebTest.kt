package com.easyaprs.web

import com.easyaprs.aprs.Position
import com.easyaprs.data.AprsGroup
import com.easyaprs.data.Bulletin
import com.easyaprs.data.ChatMessage
import com.easyaprs.data.Contact
import com.easyaprs.data.Direction
import com.easyaprs.data.MsgStatus
import com.easyaprs.data.PacketEntry
import com.easyaprs.data.Station
import com.easyaprs.radio.RadioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebTest {
    private var now = 1_000_000L
    private val auth = WebAuth("12345678") { now }

    @Test
    fun signInWithTheRightCodeOnly() {
        assertEquals(WebAuth.LoginResult.WrongCode, auth.login("00000000"))
        val ok = auth.login(" 12345678 ") as WebAuth.LoginResult.Ok
        assertTrue(auth.isValid(ok.token))
        assertFalse(auth.isValid("forged"))
        assertFalse(auth.isValid(null))
        auth.logout(ok.token)
        assertFalse(auth.isValid(ok.token))
    }

    @Test
    fun wrongCodesLockSignInForAWhile() {
        repeat(WebAuth.MAX_FAILURES - 1) { assertEquals(WebAuth.LoginResult.WrongCode, auth.login("1")) }
        assertTrue(auth.login("1") is WebAuth.LoginResult.Locked)
        // Even the right code is refused while locked.
        assertTrue(auth.login("12345678") is WebAuth.LoginResult.Locked)
        now += WebAuth.LOCKOUT_MS
        assertTrue(auth.login("12345678") is WebAuth.LoginResult.Ok)
    }

    @Test
    fun newCodeSignsEveryoneOutAndIdleSessionsExpire() {
        val a = (auth.login("12345678") as WebAuth.LoginResult.Ok).token
        auth.changeCode("87654321")
        assertFalse(auth.isValid(a))
        assertEquals(WebAuth.LoginResult.WrongCode, auth.login("12345678"))
        val b = (auth.login("87654321") as WebAuth.LoginResult.Ok).token
        now += WebAuth.SESSION_IDLE_MS + 1
        assertFalse(auth.isValid(b))
    }

    @Test
    fun generatedCodesAreEightDigits() {
        repeat(20) {
            val c = WebAuth.newCode()
            assertEquals(WebAuth.CODE_LENGTH, c.length)
            assertTrue(c.all(Char::isDigit))
        }
    }

    @Test
    fun stateSnapshotHasWhatThePageShows() {
        val station = Station(
            "KP4CGX-11", Position(18.2, -66.0), '/', '-', "Club", null, 5_000, emptyList(),
            null, null, null, 3, false, null,
        )
        val json = WebJson.build(
            myCall = "N0CALL-9",
            canTransmit = true,
            myPosition = Position(18.0, -66.0),
            radio = RadioState(running = true, transmitting = false),
            stations = listOf(station),
            packets = listOf(PacketEntry(1, 6_000, Direction.RX, "KP4CGX-11>APRS:>hi", null)),
            messages = listOf(ChatMessage(7, "KP4CGX-11", false, "<b>hello</b>", "1", 4_000, MsgStatus.RECEIVED, read = false)),
            bulletins = listOf(
                Bulletin(1, "KP4CGX-11", "0", "Net tonight", 2_000, false),
                Bulletin(2, "N0CALL-9", "1", "Newer", 3_000, true),
            ),
            contacts = listOf(Contact("KP4CGX-11", "Caguax Club")),
            groups = listOf(AprsGroup("HOTG", "APRS Thursday", joinedAtMs = 1)),
            nowMs = 10_000,
        )
        assertEquals("N0CALL-9", json.getJSONObject("me").getString("call"))
        assertTrue(json.getJSONObject("radio").getBoolean("running"))
        val s = json.getJSONArray("stations").getJSONObject(0)
        assertEquals("Caguax Club", s.getString("label"))
        assertTrue(s.getBoolean("contact"))
        assertEquals(22.2, s.getDouble("distanceKm"), 0.5)
        // Message text is passed as data; the page inserts it as text, never as HTML.
        assertEquals("<b>hello</b>", json.getJSONArray("messages").getJSONObject(0).getString("text"))
        assertFalse(json.getJSONArray("messages").getJSONObject(0).getBoolean("read"))
        assertTrue(json.getJSONArray("groups").getJSONObject(0).getBoolean("joined"))
        assertEquals("RX", json.getJSONArray("packets").getJSONObject(0).getString("dir"))
        // Newest bulletin first.
        val bln = json.getJSONArray("bulletins")
        assertEquals(2, bln.length())
        assertEquals("Newer", bln.getJSONObject(0).getString("text"))
        assertEquals("0", bln.getJSONObject(1).getString("line"))
    }
}
