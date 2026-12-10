package com.easyaprs.data

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Stores messages and bulletins as a JSON file in app storage. Writes happen on a background thread. */
class JsonMessageStorage(dir: File) : MessageStorage {
    private val file = File(dir, "messages.json")
    private val writer = Executors.newSingleThreadExecutor()

    override fun load(): Pair<List<ChatMessage>, List<Bulletin>> {
        if (!file.exists()) return emptyList<ChatMessage>() to emptyList()
        return try {
            val root = JSONObject(file.readText())
            val messages = root.optJSONArray("messages")?.let { arr ->
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    ChatMessage(
                        localId = o.getLong("localId"),
                        peer = o.getString("peer"),
                        outgoing = o.getBoolean("outgoing"),
                        text = o.getString("text"),
                        msgId = if (o.isNull("msgId")) null else o.getString("msgId"),
                        timeMs = o.getLong("timeMs"),
                        status = MsgStatus.valueOf(o.getString("status")),
                        attempts = o.optInt("attempts", 0),
                        read = o.optBoolean("read", true),
                    )
                }
            } ?: emptyList()
            val bulletins = root.optJSONArray("bulletins")?.let { arr ->
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    Bulletin(
                        localId = o.getLong("localId"),
                        from = o.getString("from"),
                        line = o.getString("line"),
                        text = o.getString("text"),
                        timeMs = o.getLong("timeMs"),
                        outgoing = o.getBoolean("outgoing"),
                    )
                }
            } ?: emptyList()
            messages to bulletins
        } catch (e: Exception) {
            Log.w("EasyAPRS", "Could not read saved messages", e)
            emptyList<ChatMessage>() to emptyList()
        }
    }

    override fun save(messages: List<ChatMessage>, bulletins: List<Bulletin>) {
        writer.execute {
            try {
                val root = JSONObject()
                root.put("messages", JSONArray().apply {
                    messages.forEach { m ->
                        put(JSONObject().apply {
                            put("localId", m.localId)
                            put("peer", m.peer)
                            put("outgoing", m.outgoing)
                            put("text", m.text)
                            put("msgId", m.msgId ?: JSONObject.NULL)
                            put("timeMs", m.timeMs)
                            put("status", m.status.name)
                            put("attempts", m.attempts)
                            put("read", m.read)
                        })
                    }
                })
                root.put("bulletins", JSONArray().apply {
                    bulletins.forEach { b ->
                        put(JSONObject().apply {
                            put("localId", b.localId)
                            put("from", b.from)
                            put("line", b.line)
                            put("text", b.text)
                            put("timeMs", b.timeMs)
                            put("outgoing", b.outgoing)
                        })
                    }
                })
                val tmp = File(file.parentFile, "messages.json.tmp")
                tmp.writeText(root.toString())
                tmp.renameTo(file)
            } catch (e: Exception) {
                Log.w("EasyAPRS", "Could not save messages", e)
            }
        }
    }
}
