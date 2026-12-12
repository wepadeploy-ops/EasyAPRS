package com.easyaprs.web

import com.easyaprs.AppGraph
import com.easyaprs.aprs.Geo
import com.easyaprs.aprs.Position
import com.easyaprs.data.AprsGroup
import com.easyaprs.data.Bulletin
import com.easyaprs.data.ChatMessage
import com.easyaprs.data.Contact
import com.easyaprs.data.ContactStore
import com.easyaprs.data.EmsFormat
import com.easyaprs.data.EmsRequest
import com.easyaprs.data.EmsText
import com.easyaprs.data.PacketEntry
import com.easyaprs.data.Station
import com.easyaprs.radio.RadioState
import com.easyaprs.ui.Symbols
import com.easyaprs.ui.effectivePosition
import org.json.JSONArray
import org.json.JSONObject

/** The JSON the web page polls: everything it shows, in one snapshot. */
object WebJson {
    const val MAX_PACKETS = 150

    fun state(): JSONObject {
        val settings = AppGraph.settings.settings.value
        val radio = AppGraph.radio.state.value
        return build(
            myCall = settings.myCall,
            canTransmit = settings.canTransmit,
            myPosition = effectivePosition(settings, radio),
            radio = radio,
            stations = AppGraph.repository.stations.value.values,
            packets = AppGraph.repository.packets.value,
            messages = AppGraph.repository.messages.value,
            bulletins = AppGraph.repository.bulletins.value,
            contacts = AppGraph.contacts.contacts.value,
            groups = AppGraph.groups.groups.value,
            nowMs = System.currentTimeMillis(),
            ems = AppGraph.ems.requests.value,
            emsEnabled = settings.emsActive,
        )
    }

    fun build(
        myCall: String,
        canTransmit: Boolean,
        myPosition: Position?,
        radio: RadioState,
        stations: Collection<Station>,
        packets: List<PacketEntry>,
        messages: List<ChatMessage>,
        bulletins: List<Bulletin>,
        contacts: List<Contact>,
        groups: List<AprsGroup>,
        nowMs: Long,
        ems: List<EmsRequest> = emptyList(),
        emsEnabled: Boolean = false,
    ): JSONObject = JSONObject().apply {
        put("now", nowMs)
        put("me", JSONObject().apply {
            put("call", myCall)
            put("canTransmit", canTransmit)
            put("position", myPosition?.let(::pos) ?: JSONObject.NULL)
        })
        put("radio", JSONObject().apply {
            put("running", radio.running)
            put("transmitting", radio.transmitting)
            put("receiving", radio.dcd)
            put("level", radio.rxLevel.toDouble())
            put("device", radio.kissStatus ?: radio.usbDevice ?: JSONObject.NULL)
            put("message", radio.message ?: JSONObject.NULL)
            put("lastBeacon", radio.lastBeaconMs)
        })
        put("stations", JSONArray().apply {
            stations.sortedByDescending { it.lastHeardMs }.forEach { s ->
                val contact = ContactStore.find(contacts, s.name)
                put(JSONObject().apply {
                    put("name", s.name)
                    put("label", contact?.name?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                    put("contact", contact != null)
                    put("symbol", if (s.position == null) "📍" else Symbols.glyph(s.symbolTable, s.symbolCode))
                    put("position", s.position?.let(::pos) ?: JSONObject.NULL)
                    put("distanceKm", if (myPosition != null && s.position != null) Geo.distanceKm(myPosition, s.position) else JSONObject.NULL)
                    put("comment", s.comment)
                    put("status", s.status ?: JSONObject.NULL)
                    put("lastHeard", s.lastHeardMs)
                    put("packets", s.packetCount)
                })
            }
        })
        put("packets", JSONArray().apply {
            packets.take(MAX_PACKETS).forEach { p ->
                put(JSONObject().put("time", p.timeMs).put("dir", p.direction.name).put("text", p.tnc2))
            }
        })
        put("messages", JSONArray().apply {
            messages.sortedBy { it.timeMs }.forEach { m ->
                put(JSONObject().apply {
                    put("id", m.localId)
                    put("peer", m.peer)
                    put("out", m.outgoing)
                    put("text", m.text)
                    put("time", m.timeMs)
                    put("status", m.status.name)
                    put("attempts", m.attempts)
                    put("read", m.read)
                })
            }
        })
        put("bulletins", JSONArray().apply {
            bulletins.sortedByDescending { it.timeMs }.forEach { b ->
                put(JSONObject().apply {
                    put("id", b.localId)
                    put("from", b.from)
                    put("line", b.line)
                    put("text", b.text)
                    put("time", b.timeMs)
                    put("out", b.outgoing)
                })
            }
        })
        put("contacts", JSONArray().apply {
            contacts.forEach { c ->
                put(JSONObject().put("call", c.callsign).put("name", c.name).put("note", c.note).put("service", c.isService))
            }
        })
        put("groups", JSONArray().apply {
            groups.forEach { g -> put(JSONObject().put("name", g.name).put("description", g.description).put("joined", g.joined)) }
        })
        put("emsFeature", com.easyaprs.Features.EMERGENCY_MESSAGES)
        put("emsEnabled", emsEnabled)
        put("ems", JSONArray().apply {
            ems.sortedByDescending { it.createdMs }.forEach { r ->
                val progress = EmsFormat.progress(r, messages)
                put(JSONObject().apply {
                    put("id", r.id)
                    put("created", r.createdMs)
                    put("name", r.name)
                    put("kind", r.kind.name)
                    put("dest", EmsText.destination(r.dest, r.address))
                    put("text", r.text)
                    put("state", r.state.name)
                    put("progress", progress.name)
                    put("progressLabel", EmsText.progress(progress, r.dest))
                    put("reason", r.reason)
                    put("parts", JSONArray().apply { EmsFormat.compose(r)?.forEach { p -> put("${p.peer}: ${p.text}") } })
                })
            }
        })
    }

    private fun pos(p: Position) = JSONObject().put("lat", p.lat).put("lon", p.lon)
}
