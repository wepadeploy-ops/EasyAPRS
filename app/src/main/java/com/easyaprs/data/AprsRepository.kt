package com.easyaprs.data

import com.easyaprs.aprs.AprsPacket
import com.easyaprs.aprs.PacketType
import com.easyaprs.aprs.Position
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

enum class Direction { RX, TX }

data class PacketEntry(
    val id: Long,
    val timeMs: Long,
    val direction: Direction,
    val tnc2: String,
    val packet: AprsPacket?,
)

data class Station(
    val name: String,
    val position: Position?,
    val symbolTable: Char,
    val symbolCode: Char,
    val comment: String,
    val status: String?,
    val lastHeardMs: Long,
    val path: List<String>,
    val courseDeg: Int?,
    val speedKnots: Double?,
    val altitudeFt: Int?,
    val packetCount: Int,
    val isObject: Boolean,
    val micEStatus: String?,
)

enum class MsgStatus { QUEUED, SENT, ACKED, REJECTED, FAILED, RECEIVED }

data class ChatMessage(
    val localId: Long,
    val peer: String,
    val outgoing: Boolean,
    val text: String,
    val msgId: String?,
    val timeMs: Long,
    val status: MsgStatus,
    val attempts: Int = 0,
    val read: Boolean = true,
)

data class Bulletin(
    val localId: Long,
    val from: String,
    /** Bulletin identifier after "BLN": "0".."9" for bulletins, letters for announcements. */
    val line: String,
    val text: String,
    val timeMs: Long,
    val outgoing: Boolean,
)

/** Interface for persisting messages and bulletins, so the repository stays testable without Android. */
interface MessageStorage {
    fun load(): Pair<List<ChatMessage>, List<Bulletin>>
    fun save(messages: List<ChatMessage>, bulletins: List<Bulletin>)
}

interface StationStorage {
    fun load(): List<Station>
    fun save(stations: List<Station>)
}

/**
 * State of everything heard and sent. Thread-safe: updated from the radio threads, read by the UI.
 * Messages, bulletins and heard stations are saved; stations older than the retention period are dropped.
 */
class AprsRepository(
    private val storage: MessageStorage? = null,
    private val stationStorage: StationStorage? = null,
    stationRetentionMs: Long = DEFAULT_STATION_RETENTION_MS,
) {
    private val ids = AtomicLong(System.currentTimeMillis())

    private val _packets = MutableStateFlow<List<PacketEntry>>(emptyList())
    val packets: StateFlow<List<PacketEntry>> = _packets.asStateFlow()

    private val _stations = MutableStateFlow<Map<String, Station>>(emptyMap())
    val stations: StateFlow<Map<String, Station>> = _stations.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _bulletins = MutableStateFlow<List<Bulletin>>(emptyList())
    val bulletins: StateFlow<List<Bulletin>> = _bulletins.asStateFlow()

    init {
        storage?.load()?.let { (messages, bulletins) ->
            val staleBefore = System.currentTimeMillis() - 30 * 60_000L
            // Outgoing messages left unacknowledged from an earlier session are not retried after 30 minutes.
            _messages.value = messages.map {
                if (it.outgoing && (it.status == MsgStatus.SENT || it.status == MsgStatus.QUEUED) && it.timeMs < staleBefore) {
                    it.copy(status = MsgStatus.FAILED)
                } else {
                    it
                }
            }
            _bulletins.value = bulletins
        }
        stationStorage?.load()?.let { saved ->
            val cutoff = System.currentTimeMillis() - stationRetentionMs
            _stations.value = saved.filter { it.lastHeardMs >= cutoff }.associateBy { it.name }
        }
    }

    fun newId(): Long = ids.incrementAndGet()

    // ---- packets and stations ---------------------------------------------------------------

    fun addPacket(direction: Direction, tnc2: String, packet: AprsPacket?, updateStation: Boolean) {
        val entry = PacketEntry(newId(), System.currentTimeMillis(), direction, tnc2, packet)
        _packets.update { (listOf(entry) + it).take(MAX_PACKETS) }
        if (packet != null && updateStation) updateStation(packet)
    }

    private fun updateStation(p: AprsPacket) {
        val name = p.displayName
        if (p.objectName != null && !p.objectAlive) {
            _stations.update { it - name }
            saveStations()
            return
        }
        val now = System.currentTimeMillis()
        _stations.update { map ->
            val old = map[name]
            val hasPos = p.position != null
            val station = Station(
                name = name,
                position = p.position ?: old?.position,
                symbolTable = if (hasPos) p.symbolTable else old?.symbolTable ?: '/',
                symbolCode = if (hasPos) p.symbolCode else old?.symbolCode ?: ' ',
                comment = if (hasPos || p.type == PacketType.OBJECT) p.comment else old?.comment ?: "",
                status = p.status ?: old?.status,
                lastHeardMs = now,
                path = p.path,
                courseDeg = if (hasPos) p.courseDeg else old?.courseDeg,
                speedKnots = if (hasPos) p.speedKnots else old?.speedKnots,
                altitudeFt = if (hasPos) p.altitudeFt else old?.altitudeFt,
                packetCount = (old?.packetCount ?: 0) + 1,
                isObject = p.objectName != null,
                micEStatus = p.micEStatus ?: old?.micEStatus,
            )
            val updated = map + (name to station)
            if (updated.size > MAX_STATIONS) {
                updated.values.sortedByDescending { it.lastHeardMs }.take(MAX_STATIONS).associateBy { it.name }
            } else {
                updated
            }
        }
        saveStations()
    }

    /** Drops stations not heard for longer than [maxAgeMs]. */
    fun pruneStations(maxAgeMs: Long) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        if (_stations.value.values.none { it.lastHeardMs < cutoff }) return
        _stations.update { map -> map.filterValues { it.lastHeardMs >= cutoff } }
        saveStations()
    }

    fun clearPackets() {
        _packets.value = emptyList()
    }

    fun clearStations() {
        _stations.value = emptyMap()
        saveStations()
    }

    private fun saveStations() {
        stationStorage?.save(_stations.value.values.toList())
    }

    // ---- messages ---------------------------------------------------------------------------

    fun addMessage(m: ChatMessage) {
        _messages.update { it + m }
        persist()
    }

    fun updateMessage(localId: Long, transform: (ChatMessage) -> ChatMessage) {
        _messages.update { list -> list.map { if (it.localId == localId) transform(it) else it } }
        persist()
    }

    /** True when the same incoming message (same sender and id, or same text without id) arrived recently. */
    fun isDuplicateIncoming(peer: String, msgId: String?, text: String, windowMs: Long): Boolean {
        val since = System.currentTimeMillis() - windowMs
        return _messages.value.any {
            !it.outgoing && it.peer == peer && it.timeMs >= since &&
                (if (msgId != null) it.msgId == msgId else it.text == text)
        }
    }

    /** Marks our outgoing message to [peer] with [msgId] as acknowledged or rejected. */
    fun markReply(peer: String, msgId: String, status: MsgStatus): Boolean {
        var changed = false
        _messages.update { list ->
            list.map {
                if (it.outgoing && it.peer == peer && it.msgId == msgId && it.status != status) {
                    changed = true
                    it.copy(status = status)
                } else {
                    it
                }
            }
        }
        if (changed) persist()
        return changed
    }

    fun markRead(peer: String) {
        if (_messages.value.none { it.peer == peer && !it.read }) return
        _messages.update { list -> list.map { if (it.peer == peer && !it.read) it.copy(read = true) else it } }
        persist()
    }

    fun deleteConversation(peer: String) {
        _messages.update { list -> list.filter { it.peer != peer } }
        persist()
    }

    // ---- bulletins --------------------------------------------------------------------------

    fun addBulletin(b: Bulletin) {
        _bulletins.update { list ->
            val existing = list.indexOfFirst { it.from == b.from && it.line == b.line }
            if (existing >= 0) {
                // A newer copy of the same bulletin line replaces the old text.
                list.toMutableList().also { it[existing] = b.copy(localId = list[existing].localId) }
            } else {
                (list + b).takeLast(MAX_BULLETINS)
            }
        }
        persist()
    }

    fun deleteBulletin(localId: Long) {
        _bulletins.update { list -> list.filter { it.localId != localId } }
        persist()
    }

    private fun persist() {
        storage?.save(_messages.value, _bulletins.value)
    }

    companion object {
        const val MAX_PACKETS = 500
        const val MAX_STATIONS = 1000
        const val MAX_BULLETINS = 200
        const val DEFAULT_STATION_RETENTION_MS = 24 * 3600_000L
    }
}
