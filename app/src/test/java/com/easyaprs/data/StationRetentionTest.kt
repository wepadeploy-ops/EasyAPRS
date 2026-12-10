package com.easyaprs.data

import com.easyaprs.aprs.AprsParser
import com.easyaprs.aprs.Position
import org.junit.Assert.assertEquals
import org.junit.Test

class StationRetentionTest {
    private class FakeStorage(initial: List<Station>) : StationStorage {
        var saved: List<Station> = initial
        override fun load() = saved
        override fun save(stations: List<Station>) {
            saved = stations
        }
    }

    private fun station(name: String, ageMs: Long) = Station(
        name = name, position = Position(18.2, -66.1), symbolTable = '/', symbolCode = '>', comment = "",
        status = null, lastHeardMs = System.currentTimeMillis() - ageMs, path = emptyList(), courseDeg = null,
        speedKnots = null, altitudeFt = null, packetCount = 1, isObject = false, micEStatus = null,
    )

    private val hour = 3600_000L

    @Test
    fun savedStationsOlderThanRetentionAreNotLoaded() {
        val storage = FakeStorage(listOf(station("FRESH", hour), station("OLD", 30 * hour)))
        val repo = AprsRepository(stationStorage = storage, stationRetentionMs = 24 * hour)
        assertEquals(setOf("FRESH"), repo.stations.value.keys)
    }

    @Test
    fun pruneDropsOldStationsAndSaves() {
        val storage = FakeStorage(listOf(station("A", 2 * hour), station("B", 10 * hour)))
        val repo = AprsRepository(stationStorage = storage, stationRetentionMs = 24 * hour)
        repo.pruneStations(6 * hour)
        assertEquals(setOf("A"), repo.stations.value.keys)
        assertEquals(listOf("A"), storage.saved.map { it.name })
    }

    @Test
    fun heardStationsAreSaved() {
        val storage = FakeStorage(emptyList())
        val repo = AprsRepository(stationStorage = storage)
        val pkt = AprsParser.parseTnc2("KP3M-11>APRS,WIDE1-1:=1812.00N/06606.00W>Mobile")
        repo.addPacket(Direction.RX, "raw", pkt, updateStation = true)
        assertEquals(listOf("KP3M-11"), storage.saved.map { it.name })
        assertEquals(18.2, storage.saved.single().position!!.lat, 1e-6)
    }
}
