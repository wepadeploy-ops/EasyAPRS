package com.easyaprs.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class Contact(
    /** Full callsign as saved, e.g. "KB1ABC-9". */
    val callsign: String,
    val name: String = "",
    val note: String = "",
    /** Also match the same callsign with any other SSID (KB1ABC-7 on a handheld, -9 in the car...). */
    val allSsids: Boolean = true,
    /** Post a notification when this contact is heard on the air (at most every 30 minutes). */
    val notifyWhenHeard: Boolean = true,
    /** An automated APRS service (WHO-IS, EMAIL-2...) rather than a person; [note] says how to use it. */
    val isService: Boolean = false,
)

interface ContactStorage {
    fun load(): List<Contact>
    fun save(contacts: List<Contact>)
}

/** Saved contacts. Kept on the phone only; nothing here is transmitted. */
class ContactStore(private val storage: ContactStorage? = null) {
    private val _contacts = MutableStateFlow(storage?.load().orEmpty())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    /** Adds or replaces a contact. [previousCallsign] is the callsign it had before an edit. */
    fun upsert(contact: Contact, previousCallsign: String? = null) {
        val c = contact.copy(callsign = contact.callsign.uppercase(), name = contact.name.trim(), note = contact.note.trim())
        _contacts.update { list ->
            list.filter { it.callsign != c.callsign && it.callsign != previousCallsign?.uppercase() } + c
        }
        storage?.save(_contacts.value)
    }

    fun delete(callsign: String) {
        _contacts.update { list -> list.filter { it.callsign != callsign.uppercase() } }
        storage?.save(_contacts.value)
    }

    fun find(call: String): Contact? = find(_contacts.value, call)

    /** Service contacts from [ServiceContacts] that are not in the list (e.g. after the user deleted them). */
    fun missingServices(): List<Contact> =
        ServiceContacts.defaults.filter { d -> _contacts.value.none { it.callsign == d.callsign } }

    /** Adds the default service contacts that are missing, without touching existing entries. */
    fun addMissingServices() {
        val missing = missingServices()
        if (missing.isEmpty()) return
        _contacts.update { it + missing }
        storage?.save(_contacts.value)
    }

    /**
     * The SMS gateway moved from SMSGTE to SMS: replace the old service contact (if the user still has it)
     * with the new one, keeping the old one's position in the list.
     */
    fun migrateSmsGateway() {
        val old = _contacts.value.firstOrNull { it.callsign == "SMSGTE" && it.isService } ?: return
        val new = ServiceContacts.defaults.first { it.callsign == ServiceContacts.SMS_GATEWAY }
        _contacts.update { list ->
            val withoutNew = list.filter { it.callsign != new.callsign }
            withoutNew.map { if (it === old) new else it }
        }
        storage?.save(_contacts.value)
    }

    companion object {
        /** Exact callsign-SSID match first, then a contact with the same base callsign that matches all SSIDs. */
        fun find(contacts: List<Contact>, call: String): Contact? {
            val up = call.uppercase()
            contacts.firstOrNull { it.callsign == up }?.let { return it }
            val base = up.substringBefore('-')
            return contacts.firstOrNull { it.allSsids && it.callsign.substringBefore('-') == base }
        }

        /** "Dave (KB1ABC-9)" for contacts with a name, otherwise just the callsign. */
        fun label(contacts: List<Contact>, call: String): String {
            val name = find(contacts, call)?.name?.takeIf { it.isNotBlank() } ?: return call
            return "$name ($call)"
        }

        /** Short label for map markers: the name if there is one, otherwise the callsign. */
        fun shortLabel(contacts: List<Contact>, call: String): String =
            find(contacts, call)?.name?.takeIf { it.isNotBlank() } ?: call
    }
}
