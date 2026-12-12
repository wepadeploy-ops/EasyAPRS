package com.easyaprs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactsTest {
    private val dave = Contact("KB1ABC-9", name = "Dave", allSsids = true)
    private val exactOnly = Contact("W1XYZ-7", name = "Sam", allSsids = false)
    private val list = listOf(dave, exactOnly)

    @Test
    fun oldSmsGatewayContactIsReplaced() {
        val oldSms = Contact("SMSGTE", name = "SMS gateway", note = "old", allSsids = false, notifyWhenHeard = false, isService = true)
        val store = ContactStore(object : ContactStorage {
            override fun load() = listOf(dave, oldSms, exactOnly)
            override fun save(contacts: List<Contact>) {}
        })
        store.migrateSmsGateway()
        assertEquals(listOf("KB1ABC-9", "SMS", "W1XYZ-7"), store.contacts.value.map { it.callsign })
        assertEquals(true, store.contacts.value[1].isService)
        // Running it again changes nothing.
        store.migrateSmsGateway()
        assertEquals(3, store.contacts.value.size)
    }

    @Test
    fun matchesExactCallsign() {
        assertEquals(dave, ContactStore.find(list, "kb1abc-9"))
        assertEquals(exactOnly, ContactStore.find(list, "W1XYZ-7"))
    }

    @Test
    fun matchesOtherSsidsOnlyWhenAllowed() {
        assertEquals(dave, ContactStore.find(list, "KB1ABC-7"))
        assertEquals(dave, ContactStore.find(list, "KB1ABC"))
        assertNull(ContactStore.find(list, "W1XYZ-9"))
        assertNull(ContactStore.find(list, "KB1ABD-9"))
    }

    @Test
    fun labels() {
        assertEquals("Dave (KB1ABC-7)", ContactStore.label(list, "KB1ABC-7"))
        assertEquals("N0CALL", ContactStore.label(list, "N0CALL"))
        assertEquals("Dave", ContactStore.shortLabel(list, "KB1ABC-9"))
        assertEquals("KB1ABC-9", ContactStore.label(listOf(Contact("KB1ABC-9")), "KB1ABC-9"))
    }

    @Test
    fun serviceContactsAreAddedOnceAndRestorable() {
        val store = ContactStore()
        store.upsert(Contact("KB1ABC-9", name = "Dave"))
        store.addMissingServices()
        val services = store.contacts.value.filter { it.isService }
        assertEquals(ServiceContacts.defaults.size, services.size)
        // Exact match only: WHO-IS must not swallow other SSIDs, and bots never notify.
        assertNull(store.find("WHO-IS-1"))
        assert(services.none { it.notifyWhenHeard })

        store.delete("WHO-IS")
        assertEquals(listOf("WHO-IS"), store.missingServices().map { it.callsign })
        store.addMissingServices()
        assertEquals(0, store.missingServices().size)
        assertEquals("Dave", store.find("KB1ABC-9")!!.name) // personal contacts untouched
    }

    @Test
    fun editingCallsignReplacesOldEntry() {
        val store = ContactStore()
        store.upsert(Contact("kb1abc-9", name = " Dave "))
        assertEquals("KB1ABC-9", store.contacts.value.single().callsign)
        assertEquals("Dave", store.contacts.value.single().name)
        store.upsert(Contact("KB1ABC-7", name = "Dave"), previousCallsign = "KB1ABC-9")
        assertEquals(listOf("KB1ABC-7"), store.contacts.value.map { it.callsign })
        store.delete("kb1abc-7")
        assertEquals(0, store.contacts.value.size)
    }
}
