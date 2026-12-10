package com.easyaprs.data

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Stores contacts as a JSON file in app storage. Writes happen on a background thread. */
class JsonContactStorage(dir: File) : ContactStorage {
    private val file = File(dir, "contacts.json")
    private val writer = Executors.newSingleThreadExecutor()

    override fun load(): List<Contact> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Contact(
                    callsign = o.getString("callsign"),
                    name = o.optString("name", ""),
                    note = o.optString("note", ""),
                    allSsids = o.optBoolean("allSsids", true),
                    notifyWhenHeard = o.optBoolean("notifyWhenHeard", true),
                    isService = o.optBoolean("isService", false),
                )
            }
        } catch (e: Exception) {
            Log.w("EasyAPRS", "Could not read contacts", e)
            emptyList()
        }
    }

    override fun save(contacts: List<Contact>) {
        writer.execute {
            try {
                val arr = JSONArray()
                contacts.forEach { c ->
                    arr.put(JSONObject().apply {
                        put("callsign", c.callsign)
                        put("name", c.name)
                        put("note", c.note)
                        put("allSsids", c.allSsids)
                        put("notifyWhenHeard", c.notifyWhenHeard)
                        put("isService", c.isService)
                    })
                }
                val tmp = File(file.parentFile, "contacts.json.tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(file)
            } catch (e: Exception) {
                Log.w("EasyAPRS", "Could not save contacts", e)
            }
        }
    }
}
