package com.easyaprs.data

import android.util.Log
import com.easyaprs.aprs.Position
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Stores heard stations as a JSON file. Stations change with every packet, so writes are batched:
 * the latest list is written at most once every few seconds, on a background thread.
 */
class JsonStationStorage(dir: File) : StationStorage {
    private val file = File(dir, "stations.json")
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var pending: ScheduledFuture<*>? = null

    @Volatile
    private var latest: List<Station> = emptyList()

    override fun load(): List<Station> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i -> fromJson(arr.getJSONObject(i)) }
        } catch (e: Exception) {
            Log.w("EasyAPRS", "Could not read saved stations", e)
            emptyList()
        }
    }

    override fun save(stations: List<Station>) {
        latest = stations
        synchronized(this) {
            if (pending?.isDone != false) {
                pending = scheduler.schedule({ write(latest) }, WRITE_DELAY_SEC, TimeUnit.SECONDS)
            }
        }
    }

    private fun write(stations: List<Station>) {
        try {
            val arr = JSONArray()
            stations.forEach { arr.put(toJson(it)) }
            val tmp = File(file.parentFile, "stations.json.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(file)
        } catch (e: Exception) {
            Log.w("EasyAPRS", "Could not save stations", e)
        }
    }

    private fun toJson(s: Station) = JSONObject().apply {
        put("name", s.name)
        s.position?.let {
            put("lat", it.lat)
            put("lon", it.lon)
        }
        put("table", s.symbolTable.toString())
        put("code", s.symbolCode.toString())
        put("comment", s.comment)
        s.status?.let { put("status", it) }
        put("lastHeard", s.lastHeardMs)
        put("path", JSONArray(s.path))
        s.courseDeg?.let { put("course", it) }
        s.speedKnots?.let { put("speed", it) }
        s.altitudeFt?.let { put("alt", it) }
        put("count", s.packetCount)
        put("object", s.isObject)
        s.micEStatus?.let { put("micE", it) }
    }

    private fun fromJson(o: JSONObject): Station {
        val path = o.optJSONArray("path")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        return Station(
            name = o.getString("name"),
            position = if (o.has("lat") && o.has("lon")) Position(o.getDouble("lat"), o.getDouble("lon")) else null,
            symbolTable = o.optString("table", "/").firstOrNull() ?: '/',
            symbolCode = o.optString("code", " ").firstOrNull() ?: ' ',
            comment = o.optString("comment", ""),
            status = if (o.has("status")) o.getString("status") else null,
            lastHeardMs = o.getLong("lastHeard"),
            path = path,
            courseDeg = if (o.has("course")) o.getInt("course") else null,
            speedKnots = if (o.has("speed")) o.getDouble("speed") else null,
            altitudeFt = if (o.has("alt")) o.getInt("alt") else null,
            packetCount = o.optInt("count", 1),
            isObject = o.optBoolean("object", false),
            micEStatus = if (o.has("micE")) o.getString("micE") else null,
        )
    }

    private companion object {
        const val WRITE_DELAY_SEC = 5L
    }
}
