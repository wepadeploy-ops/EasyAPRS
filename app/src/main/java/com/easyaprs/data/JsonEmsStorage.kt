package com.easyaprs.data

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Stores emergency message requests as a JSON file in app storage. Writes happen on a background thread. */
class JsonEmsStorage(dir: File) : EmsStorage {
    private val file = File(dir, "ems.json")
    private val writer = Executors.newSingleThreadExecutor()

    override fun load(): List<EmsRequest> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                try {
                    EmsRequest(
                        id = o.getString("id"),
                        createdMs = o.getLong("created"),
                        name = o.getString("name"),
                        kind = EmsKind.valueOf(o.getString("kind")),
                        dest = EmsDest.valueOf(o.getString("dest")),
                        address = o.getString("address"),
                        text = o.getString("text"),
                        state = EmsState.valueOf(o.getString("state")),
                        decidedMs = o.optLong("decided", 0),
                        reason = o.optString("reason", ""),
                        messageIds = o.optJSONArray("messageIds")?.let { ids -> (0 until ids.length()).map(ids::getLong) }.orEmpty(),
                    )
                } catch (e: Exception) {
                    null
                }
            }
        } catch (e: Exception) {
            Log.w("EasyAPRS", "Could not read emergency messages", e)
            emptyList()
        }
    }

    override fun save(requests: List<EmsRequest>) {
        writer.execute {
            try {
                val arr = JSONArray()
                requests.forEach { r ->
                    arr.put(JSONObject().apply {
                        put("id", r.id)
                        put("created", r.createdMs)
                        put("name", r.name)
                        put("kind", r.kind.name)
                        put("dest", r.dest.name)
                        put("address", r.address)
                        put("text", r.text)
                        put("state", r.state.name)
                        put("decided", r.decidedMs)
                        put("reason", r.reason)
                        put("messageIds", JSONArray(r.messageIds))
                    })
                }
                val tmp = File(file.parentFile, "ems.json.tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(file)
            } catch (e: Exception) {
                Log.w("EasyAPRS", "Could not save emergency messages", e)
            }
        }
    }
}
