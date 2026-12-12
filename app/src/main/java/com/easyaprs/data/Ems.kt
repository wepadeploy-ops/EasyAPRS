package com.easyaprs.data

import com.easyaprs.aprs.AprsEncoder
import com.easyaprs.ax25.Ax25Address
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.SecureRandom
import java.text.Normalizer

/*
 * Emergency Messaging Service: people without a licence submit emergency or welfare messages on a
 * public web page served by the phone. Each request waits in a queue until the operator approves it;
 * approved requests are sent as ordinary APRS messages (third-party traffic under the operator's callsign).
 */

enum class EmsKind { WELFARE, EMERGENCY }

/** How the message reaches the recipient. */
enum class EmsDest { EMAIL, SMS, CALLSIGN }

enum class EmsState { PENDING, APPROVED, DECLINED }

/** What the person who submitted a request sees about it. */
enum class EmsProgress { PENDING, DECLINED, SENDING, DELIVERED, FAILED }

data class EmsRequest(
    /** Tracking code shown to the person who submitted it. */
    val id: String,
    val createdMs: Long,
    val name: String,
    val kind: EmsKind,
    val dest: EmsDest,
    /** Normalised: an email address, 10 phone digits, or a callsign. */
    val address: String,
    val text: String,
    val state: EmsState = EmsState.PENDING,
    val decidedMs: Long = 0,
    val reason: String = "",
    /** Local ids of the APRS messages it was sent as, once approved. */
    val messageIds: List<Long> = emptyList(),
)

/** One APRS message to send: [peer] is the addressee, [text] at most 67 characters. */
data class EmsPart(val peer: String, val text: String)

object EmsFormat {
    const val MAX_NAME = 30
    const val MAX_TEXT = 200
    const val MAX_PARTS = 3
    const val MAX_EMAIL = 50
    const val EMAIL_GATEWAY = "EMAIL-2"
    const val SMS_GATEWAY = ServiceContacts.SMS_GATEWAY

    private val emailRegex = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}$")

    /**
     * APRS messages are plain ASCII. Accents are dropped (á → a, ñ → n) so Spanish text stays readable;
     * characters APRS reserves (| ~ {) and anything else outside printable ASCII are removed.
     */
    fun ascii(text: String): String {
        val replaced = text
            .replace('‘', '\'').replace('’', '\'').replace('“', '"').replace('”', '"')
            .replace('–', '-').replace('—', '-').replace('…', '.')
            .replace("\r\n", " ").replace('\n', ' ').replace('\t', ' ')
        val stripped = Normalizer.normalize(replaced, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return stripped.filter { it in ' '..'~' && it != '|' && it != '~' && it != '{' }
            .replace(Regex(" {2,}"), " ")
            .trim()
    }

    /** The address in the form it is sent, or null when it isn't valid for [dest]. */
    fun normalizeAddress(dest: EmsDest, raw: String): String? {
        val s = raw.trim()
        return when (dest) {
            EmsDest.EMAIL -> s.takeIf { it.length <= MAX_EMAIL && emailRegex.matches(it) }
            EmsDest.SMS -> {
                val digits = s.filter(Char::isDigit)
                val national = if (digits.length == 11 && digits.startsWith("1")) digits.drop(1) else digits
                national.takeIf { it.length == 10 && it[0] in '2'..'9' }
            }
            EmsDest.CALLSIGN -> Ax25Address.parse(s.uppercase())?.text
                ?.takeIf { call -> call.any(Char::isDigit) && call.substringBefore('-').any(Char::isLetter) }
        }
    }

    /** Addressee and the text that goes before the message in each part. */
    private fun route(dest: EmsDest, address: String): Pair<String, String> = when (dest) {
        EmsDest.EMAIL -> EMAIL_GATEWAY to "$address "
        EmsDest.SMS -> SMS_GATEWAY to "@$address "
        EmsDest.CALLSIGN -> address to ""
    }

    fun body(kind: EmsKind, name: String, text: String): String =
        (if (kind == EmsKind.EMERGENCY) "EMERGENCY from " else "From ") + "$name: $text"

    /**
     * The APRS messages for a request, or null when it doesn't fit in [MAX_PARTS] messages.
     * Long messages are split at spaces and numbered "(1/2)".
     */
    fun compose(dest: EmsDest, address: String, kind: EmsKind, name: String, text: String): List<EmsPart>? {
        val (peer, prefix) = route(dest, address)
        val body = body(kind, name, text)
        val room = AprsEncoder.MAX_MESSAGE_LENGTH - prefix.length
        if (body.length <= room) return listOf(EmsPart(peer, prefix + body))
        val chunk = room - " (1/$MAX_PARTS)".length
        if (chunk < 10) return null
        val pieces = wrap(body, chunk)
        if (pieces.size > MAX_PARTS) return null
        return pieces.mapIndexed { i, p -> EmsPart(peer, "$prefix$p (${i + 1}/${pieces.size})") }
    }

    fun compose(r: EmsRequest): List<EmsPart>? = compose(r.dest, r.address, r.kind, r.name, r.text)

    /** Splits [text] into pieces of at most [width] characters, breaking at spaces where possible. */
    fun wrap(text: String, width: Int): List<String> {
        val out = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > width) {
            val cut = rest.lastIndexOf(' ', width).takeIf { it >= width / 2 } ?: width
            out += rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    fun progress(r: EmsRequest, messages: List<ChatMessage>): EmsProgress = when (r.state) {
        EmsState.PENDING -> EmsProgress.PENDING
        EmsState.DECLINED -> EmsProgress.DECLINED
        EmsState.APPROVED -> {
            val sent = messages.filter { it.localId in r.messageIds }
            when {
                sent.isEmpty() -> EmsProgress.FAILED
                sent.any { it.status == MsgStatus.FAILED || it.status == MsgStatus.REJECTED } -> EmsProgress.FAILED
                sent.size == r.messageIds.size && sent.all { it.status == MsgStatus.ACKED } -> EmsProgress.DELIVERED
                else -> EmsProgress.SENDING
            }
        }
    }
}

/** English labels for the operator (app, notification, operator web page). */
object EmsText {
    fun destination(dest: EmsDest, address: String): String = when (dest) {
        EmsDest.EMAIL -> "email $address"
        EmsDest.SMS -> "text message " + if (address.length == 10) "(${address.take(3)}) ${address.substring(3, 6)}-${address.drop(6)}" else address
        EmsDest.CALLSIGN -> "station $address"
    }

    fun progress(p: EmsProgress, dest: EmsDest): String = when (p) {
        EmsProgress.PENDING -> "Waiting for approval"
        EmsProgress.DECLINED -> "Declined"
        EmsProgress.SENDING -> "Approved · sending"
        EmsProgress.DELIVERED -> if (dest == EmsDest.CALLSIGN) "Delivered" else "Delivered to the ${if (dest == EmsDest.EMAIL) "email" else "SMS"} gateway"
        EmsProgress.FAILED -> "Not delivered"
    }
}

interface EmsStorage {
    fun load(): List<EmsRequest>
    fun save(requests: List<EmsRequest>)
}

/** The queue of requests. Thread-safe; pure Kotlin so it can be unit-tested. */
class EmsStore(
    private val storage: EmsStorage? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed interface SubmitResult {
        data class Ok(val request: EmsRequest) : SubmitResult

        /** [code] is a stable key the web page translates: name, address, text, too_long, rate, full. */
        data class Error(val code: String) : SubmitResult
    }

    private val _requests = MutableStateFlow<List<EmsRequest>>(emptyList())
    val requests: StateFlow<List<EmsRequest>> = _requests.asStateFlow()

    private val random = SecureRandom()
    private val recentByClient = mutableMapOf<String, MutableList<Long>>()

    init {
        val cutoff = clock() - RETENTION_MS
        _requests.value = storage?.load().orEmpty().filter { it.state == EmsState.PENDING || it.createdMs >= cutoff }
    }

    val pendingCount: Int get() = _requests.value.count { it.state == EmsState.PENDING }

    fun get(id: String): EmsRequest? = _requests.value.firstOrNull { it.id == id.uppercase() }

    @Synchronized
    fun submit(clientKey: String, rawName: String, kind: EmsKind, dest: EmsDest, rawAddress: String, rawText: String): SubmitResult {
        val name = EmsFormat.ascii(rawName).take(EmsFormat.MAX_NAME).trim()
        val text = EmsFormat.ascii(rawText)
        val address = EmsFormat.normalizeAddress(dest, rawAddress)
        when {
            name.isEmpty() -> return SubmitResult.Error("name")
            address == null -> return SubmitResult.Error("address")
            text.isEmpty() -> return SubmitResult.Error("text")
            text.length > EmsFormat.MAX_TEXT || EmsFormat.compose(dest, address, kind, name, text) == null ->
                return SubmitResult.Error("too_long")
        }
        val now = clock()
        val recent = recentByClient.getOrPut(clientKey) { mutableListOf() }
        recent.removeAll { now - it > RATE_WINDOW_MS }
        if (recent.size >= RATE_MAX) return SubmitResult.Error("rate")
        if (pendingCount >= MAX_PENDING) return SubmitResult.Error("full")
        recent += now
        val request = EmsRequest(newId(), now, name, kind, dest, address!!, text)
        prune(now)
        _requests.update { it + request }
        persist()
        return SubmitResult.Ok(request)
    }

    /**
     * Approves a pending request and sends it: [send] queues one APRS message and returns its local id.
     * Returns the updated request, or null when it isn't pending or doesn't fit any more.
     */
    @Synchronized
    fun approve(id: String, send: (EmsPart) -> Long?): EmsRequest? {
        val r = get(id)?.takeIf { it.state == EmsState.PENDING } ?: return null
        val parts = EmsFormat.compose(r) ?: return null
        val ids = parts.mapNotNull(send)
        val updated = r.copy(state = EmsState.APPROVED, decidedMs = clock(), messageIds = ids)
        replace(updated)
        return updated
    }

    @Synchronized
    fun decline(id: String, reason: String): EmsRequest? {
        val r = get(id)?.takeIf { it.state == EmsState.PENDING } ?: return null
        val updated = r.copy(state = EmsState.DECLINED, decidedMs = clock(), reason = EmsFormat.ascii(reason).take(120))
        replace(updated)
        return updated
    }

    @Synchronized
    fun delete(id: String) {
        _requests.update { list -> list.filter { it.id != id.uppercase() } }
        persist()
    }

    private fun replace(r: EmsRequest) {
        _requests.update { list -> list.map { if (it.id == r.id) r else it } }
        persist()
    }

    /** Decided requests are kept for [RETENTION_MS], so people can still look up what happened. */
    private fun prune(now: Long) {
        _requests.update { list -> list.filter { it.state == EmsState.PENDING || now - it.createdMs < RETENTION_MS } }
    }

    private fun newId(): String {
        while (true) {
            val id = String(CharArray(ID_LENGTH) { ID_ALPHABET[random.nextInt(ID_ALPHABET.length)] })
            if (_requests.value.none { it.id == id }) return id
        }
    }

    private fun persist() {
        storage?.save(_requests.value)
    }

    companion object {
        const val RETENTION_MS = 7 * 24 * 3600_000L
        const val RATE_WINDOW_MS = 10 * 60_000L
        const val RATE_MAX = 3
        const val MAX_PENDING = 50
        const val ID_LENGTH = 6

        /** No 0/O, 1/I/L: easy to read out loud or copy from a screen. */
        private const val ID_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    }
}
