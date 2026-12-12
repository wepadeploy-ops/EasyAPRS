package com.easyaprs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmsTest {
    @Test
    fun asciiDropsAccentsAndReservedCharacters() {
        assertEquals("Estoy bien, manana voy a casa. Nino", EmsFormat.ascii("Estoy bien, mañana voy a casa. Niño"))
        assertEquals("Que paso? Todo bien!", EmsFormat.ascii("¿Qué pasó? ¡Todo bien!"))
        assertEquals("a b c", EmsFormat.ascii("a|~{ b\n\nc"))
        assertEquals("It's \"ok\" - yes", EmsFormat.ascii("It’s “ok” – yes"))
    }

    @Test
    fun validatesAddresses() {
        assertEquals("7875551234", EmsFormat.normalizeAddress(EmsDest.SMS, "(787) 555-1234"))
        assertEquals("7875551234", EmsFormat.normalizeAddress(EmsDest.SMS, "+1 787 555 1234"))
        assertNull(EmsFormat.normalizeAddress(EmsDest.SMS, "555-1234"))
        assertEquals("ana@example.com", EmsFormat.normalizeAddress(EmsDest.EMAIL, " ana@example.com "))
        assertNull(EmsFormat.normalizeAddress(EmsDest.EMAIL, "ana@example"))
        assertNull(EmsFormat.normalizeAddress(EmsDest.EMAIL, "not an email"))
        assertEquals("KP4ABC-7", EmsFormat.normalizeAddress(EmsDest.CALLSIGN, "kp4abc-7"))
        assertNull(EmsFormat.normalizeAddress(EmsDest.CALLSIGN, "EMAIL"))
    }

    @Test
    fun shortMessageIsOnePacket() {
        val parts = EmsFormat.compose(EmsDest.SMS, "7875551234", EmsKind.WELFARE, "Ana", "I'm safe at the shelter.")!!
        assertEquals(listOf(EmsPart("SMS", "@7875551234 From Ana: I'm safe at the shelter.")), parts)
        val email = EmsFormat.compose(EmsDest.EMAIL, "a@b.co", EmsKind.EMERGENCY, "Ana", "Need water")!!
        assertEquals(EmsPart("EMAIL-2", "a@b.co EMERGENCY from Ana: Need water"), email.single())
    }

    @Test
    fun longMessageIsSplitAndNumbered() {
        val text = "We are all safe at the shelter in the school. The house has damage but everyone is fine. Call later."
        val parts = EmsFormat.compose(EmsDest.SMS, "7875551234", EmsKind.WELFARE, "Ana Rivera", text)!!
        assertTrue(parts.size in 2..3)
        parts.forEachIndexed { i, p ->
            assertEquals("SMS", p.peer)
            assertTrue(p.text.startsWith("@7875551234 "))
            assertTrue(p.text.endsWith("(${i + 1}/${parts.size})"))
            assertTrue("part ${i + 1} is ${p.text.length} chars", p.text.length <= 67)
        }
        // Nothing is lost: the pieces put back together give the whole body.
        val rejoined = parts.joinToString(" ") { it.text.removePrefix("@7875551234 ").substringBeforeLast(" (") }
        assertEquals(EmsFormat.body(EmsKind.WELFARE, "Ana Rivera", text), rejoined)
    }

    @Test
    fun tooLongIsRefused() {
        assertNull(EmsFormat.compose(EmsDest.SMS, "7875551234", EmsKind.WELFARE, "Ana", "word ".repeat(60).trim()))
    }

    @Test
    fun submitValidatesAndRateLimits() {
        var now = 1_000_000L
        val store = EmsStore(clock = { now })
        assertEquals(EmsStore.SubmitResult.Error("name"), store.submit("ip", " ", EmsKind.WELFARE, EmsDest.SMS, "7875551234", "hi"))
        assertEquals(EmsStore.SubmitResult.Error("address"), store.submit("ip", "Ana", EmsKind.WELFARE, EmsDest.SMS, "123", "hi"))
        assertEquals(EmsStore.SubmitResult.Error("text"), store.submit("ip", "Ana", EmsKind.WELFARE, EmsDest.SMS, "7875551234", "  "))
        repeat(EmsStore.RATE_MAX) {
            assertTrue(store.submit("ip", "Ana", EmsKind.WELFARE, EmsDest.SMS, "7875551234", "ok $it") is EmsStore.SubmitResult.Ok)
        }
        assertEquals(EmsStore.SubmitResult.Error("rate"), store.submit("ip", "Ana", EmsKind.WELFARE, EmsDest.SMS, "7875551234", "again"))
        // Another device isn't affected, and the limit resets after the window.
        assertTrue(store.submit("ip2", "Bo", EmsKind.WELFARE, EmsDest.SMS, "7875551234", "hi") is EmsStore.SubmitResult.Ok)
        now += EmsStore.RATE_WINDOW_MS + 1
        assertTrue(store.submit("ip", "Ana", EmsKind.WELFARE, EmsDest.SMS, "7875551234", "later") is EmsStore.SubmitResult.Ok)
        assertEquals(5, store.pendingCount)
    }

    @Test
    fun approveSendsPartsAndTracksDelivery() {
        val store = EmsStore(clock = { 5_000L })
        val r = (store.submit("ip", "Ana", EmsKind.EMERGENCY, EmsDest.CALLSIGN, "kp4abc", "Need insulin at the shelter") as EmsStore.SubmitResult.Ok).request
        assertEquals(6, r.id.length)
        assertEquals(EmsProgress.PENDING, EmsFormat.progress(r, emptyList()))

        val sent = mutableListOf<EmsPart>()
        val approved = store.approve(r.id.lowercase()) { sent += it; 42L }
        assertNotNull(approved)
        assertEquals(listOf(EmsPart("KP4ABC", "EMERGENCY from Ana: Need insulin at the shelter")), sent)
        assertEquals(listOf(42L), approved!!.messageIds)
        assertNull("can't approve twice", store.approve(r.id) { 1L })
        assertNull("can't decline once approved", store.decline(r.id, "x"))

        fun msg(status: MsgStatus) = ChatMessage(42L, "KP4ABC", true, "x", "1", 0, status)
        assertEquals(EmsProgress.SENDING, EmsFormat.progress(approved, listOf(msg(MsgStatus.SENT))))
        assertEquals(EmsProgress.DELIVERED, EmsFormat.progress(approved, listOf(msg(MsgStatus.ACKED))))
        assertEquals(EmsProgress.FAILED, EmsFormat.progress(approved, listOf(msg(MsgStatus.FAILED))))
    }

    @Test
    fun declineKeepsReasonAndOldRequestsAreDropped() {
        var now = 0L
        val storage = object : EmsStorage {
            var saved: List<EmsRequest> = emptyList()
            override fun load() = saved
            override fun save(requests: List<EmsRequest>) { saved = requests }
        }
        val store = EmsStore(storage, clock = { now })
        val r = (store.submit("ip", "Ana", EmsKind.WELFARE, EmsDest.EMAIL, "a@b.co", "hello") as EmsStore.SubmitResult.Ok).request
        val declined = store.decline(r.id, "Business message")!!
        assertEquals(EmsState.DECLINED, declined.state)
        assertEquals("Business message", declined.reason)
        assertEquals(EmsProgress.DECLINED, EmsFormat.progress(declined, emptyList()))

        now = EmsStore.RETENTION_MS + 1
        assertEquals(emptyList<EmsRequest>(), EmsStore(storage, clock = { now }).requests.value)
    }
}
