package com.easyaprs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupsTest {
    private class MemoryStorage : GroupStorage {
        var saved: List<AprsGroup> = emptyList()
        override fun load() = saved
        override fun save(groups: List<AprsGroup>) { saved = groups }
    }

    @Test
    fun buildsAnsrvrCommands() {
        assertEquals("J HOTG", Ansrvr.join("hotg"))
        assertEquals("U HOTG", Ansrvr.leave(" HOTG "))
        assertEquals("CQ HOTG Checking in", Ansrvr.post("hotg", " Checking in "))
        assertEquals(67 - "CQ HOTG ".length, Ansrvr.maxPostLength("HOTG"))
    }

    @Test
    fun findsGroupInMessageText() {
        assertEquals("HOTG", Ansrvr.groupIn("CQ HOTG Testing my radio"))
        assertEquals("HOTG", Ansrvr.groupIn("j hotg"))
        assertNull(Ansrvr.groupIn("HELP"))
        assertNull(Ansrvr.groupIn("CQ"))
        assertNull(Ansrvr.groupIn("CQ TOO-LONG-NAME hi"))
    }

    @Test
    fun joinLeaveStateAndPersistence() {
        val storage = MemoryStorage()
        val store = GroupStore(storage)
        assertTrue(store.upsert("hotg", "APRS Thursday"))
        assertFalse(store.upsert("bad name"))
        assertFalse(store.find("HOTG")!!.joined)

        store.markJoined("HOTG", 1000)
        assertTrue(store.find("HOTG")!!.joined)
        store.markLeft("HOTG", 2000)
        assertFalse(store.find("HOTG")!!.joined)

        // Joining a group that is not saved yet adds it.
        store.markJoined("NET", 3000)
        assertTrue(GroupStore(storage).find("NET")!!.joined)
        assertEquals("APRS Thursday", GroupStore(storage).find("HOTG")!!.description)
    }

    @Test
    fun seedsFromPastAnsrvrMessages() {
        val msgs = listOf(
            ChatMessage(1, "ANSRVR", true, "CQ HOTG Testing", "1", 0, MsgStatus.ACKED),
            ChatMessage(2, "ANSRVR", true, "CQ HOTG again", "2", 0, MsgStatus.ACKED),
            ChatMessage(3, "ANSRVR", false, "CQ OTHER from someone", null, 0, MsgStatus.RECEIVED),
            ChatMessage(4, "N0CALL", true, "CQ NOPE hi", "3", 0, MsgStatus.ACKED),
        )
        assertEquals(listOf("HOTG"), GroupStore.usedIn(msgs).map { it.name })

        // The default and the used group are both HOTG: only one may be kept.
        val fresh = GroupStore(MemoryStorage())
        fresh.addIfMissing(GroupStore.defaults + GroupStore.usedIn(msgs))
        assertEquals(listOf("HOTG"), fresh.groups.value.map { it.name })
        assertEquals("APRS Thursday", fresh.groups.value.single().description)

        // Repeats already saved by an older build are dropped on load.
        val dup = MemoryStorage().apply { saved = listOf(AprsGroup("HOTG"), AprsGroup("HOTG")) }
        assertEquals(1, GroupStore(dup).groups.value.size)

        val store = GroupStore(MemoryStorage())
        store.upsert("HOTG", "mine")
        store.addIfMissing(GroupStore.defaults + GroupStore.usedIn(msgs))
        assertEquals("mine", store.find("HOTG")!!.description)
    }
}
