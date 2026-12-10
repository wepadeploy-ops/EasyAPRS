package com.easyaprs.data

import com.easyaprs.aprs.AprsEncoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * An ANSRVR announcement group (e.g. HOTG for APRS Thursday). Membership lives on the ANSRVR server;
 * [joinedAtMs] / [leftAtMs] only record what this phone last sent, since the server does not confirm.
 */
data class AprsGroup(
    val name: String,
    val description: String = "",
    val joinedAtMs: Long? = null,
    val leftAtMs: Long? = null,
) {
    /** True when the last membership command sent from here was a join. */
    val joined: Boolean get() = joinedAtMs != null && (leftAtMs == null || joinedAtMs > leftAtMs)
}

/** Builds the text of ANSRVR commands. Every command is a normal APRS message to [SERVER]. */
object Ansrvr {
    const val SERVER = "ANSRVR"
    const val MAX_GROUP_LENGTH = 9

    fun join(group: String) = "J ${normalize(group)}"
    fun leave(group: String) = "U ${normalize(group)}"
    fun post(group: String, text: String) = "CQ ${normalize(group)} ${text.trim()}"

    /** Room left for the text of a CQ post, after "CQ GROUP ". */
    fun maxPostLength(group: String) = AprsEncoder.MAX_MESSAGE_LENGTH - "CQ ${normalize(group)} ".length

    fun normalize(group: String) = group.trim().uppercase()

    fun isValidName(group: String): Boolean {
        val g = normalize(group)
        return g.length in 1..MAX_GROUP_LENGTH && g.all { it in 'A'..'Z' || it in '0'..'9' }
    }

    /** The group a message sent to ANSRVR refers to ("CQ HOTG hi", "J HOTG"), or null. */
    fun groupIn(text: String): String? {
        val parts = text.trim().split(Regex("\\s+"))
        if (parts.size < 2) return null
        val cmd = parts[0].uppercase()
        if (cmd !in setOf("CQ", "J", "U", "JOIN", "UNJOIN")) return null
        return parts[1].takeIf { isValidName(it) }?.let { normalize(it) }
    }
}

interface GroupStorage {
    fun load(): List<AprsGroup>
    fun save(groups: List<AprsGroup>)
}

class GroupStore(private val storage: GroupStorage?) {
    // distinctBy: names are unique keys (the UI list relies on it), even if saved data has repeats.
    private val _groups = MutableStateFlow(storage?.load().orEmpty().distinctBy { it.name })
    val groups: StateFlow<List<AprsGroup>> = _groups.asStateFlow()

    fun find(name: String) = _groups.value.firstOrNull { it.name == Ansrvr.normalize(name) }

    /** Adds the group, or updates its description if it exists. Returns false for an invalid name. */
    fun upsert(name: String, description: String = ""): Boolean {
        if (!Ansrvr.isValidName(name)) return false
        val n = Ansrvr.normalize(name)
        update { list ->
            val existing = list.firstOrNull { it.name == n }
            if (existing == null) list + AprsGroup(n, description.trim())
            else list.map { if (it.name == n) it.copy(description = description.trim()) else it }
        }
        return true
    }

    /** Adds groups that are not there yet, leaving existing ones untouched. */
    fun addIfMissing(groups: List<AprsGroup>) = update { list ->
        list + groups.filter { g -> list.none { it.name == g.name } }
    }

    fun delete(name: String) = update { list -> list.filterNot { it.name == Ansrvr.normalize(name) } }

    fun markJoined(name: String, nowMs: Long) = mark(name) { it.copy(joinedAtMs = nowMs) }
    fun markLeft(name: String, nowMs: Long) = mark(name) { it.copy(leftAtMs = nowMs) }

    private fun mark(name: String, change: (AprsGroup) -> AprsGroup) {
        val n = Ansrvr.normalize(name)
        if (find(n) == null) upsert(n)
        update { list -> list.map { if (it.name == n) change(it) else it } }
    }

    private fun update(change: (List<AprsGroup>) -> List<AprsGroup>) {
        val next = change(_groups.value).distinctBy { it.name }.sortedBy { it.name }
        _groups.value = next
        storage?.save(next)
    }

    companion object {
        /** Groups the app starts with. HOTG is the group used by the weekly APRS Thursday event. */
        val defaults = listOf(AprsGroup("HOTG", "APRS Thursday"))

        /** Groups the user already used in messages to ANSRVR, so they show up without retyping. */
        fun usedIn(messages: List<ChatMessage>): List<AprsGroup> = messages
            .filter { it.outgoing && it.peer == Ansrvr.SERVER }
            .mapNotNull { Ansrvr.groupIn(it.text) }
            .distinct()
            .map { AprsGroup(it) }
    }
}

class JsonGroupStorage(private val prefs: android.content.SharedPreferences) : GroupStorage {
    override fun load(): List<AprsGroup> = try {
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            AprsGroup(
                name = o.getString("name"),
                description = o.optString("description"),
                joinedAtMs = if (o.has("joined")) o.getLong("joined") else null,
                leftAtMs = if (o.has("left")) o.getLong("left") else null,
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    override fun save(groups: List<AprsGroup>) {
        val arr = JSONArray()
        groups.forEach { g ->
            arr.put(
                JSONObject().apply {
                    put("name", g.name)
                    put("description", g.description)
                    g.joinedAtMs?.let { put("joined", it) }
                    g.leftAtMs?.let { put("left", it) }
                },
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "groups"
    }
}
