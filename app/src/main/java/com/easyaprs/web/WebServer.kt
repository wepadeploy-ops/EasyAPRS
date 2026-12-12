package com.easyaprs.web

import android.content.Context
import com.easyaprs.AppGraph
import com.easyaprs.Features
import com.easyaprs.CrashReporter
import com.easyaprs.ax25.Ax25Address
import com.easyaprs.data.Ansrvr
import com.easyaprs.data.EmsDest
import com.easyaprs.data.EmsFormat
import com.easyaprs.data.EmsKind
import com.easyaprs.data.EmsStore
import com.easyaprs.data.EmsText
import org.json.JSONArray
import com.easyaprs.service.RadioService
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface

/** What the Settings screen shows about the web page. */
data class WebStatus(val running: Boolean = false, val urls: List<String> = emptyList(), val error: String? = null)

/**
 * Starts and stops the web page server and keeps its access code. The code is stored so a browser
 * that signed in stays signed in across app restarts until the code is changed.
 */
class WebManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("web", Context.MODE_PRIVATE)
    val auth = WebAuth(prefs.getString(KEY_CODE, null) ?: WebAuth.newCode().also { prefs.edit().putString(KEY_CODE, it).apply() })
    private var server: EasyAprsHttpServer? = null
    private val _status = MutableStateFlow(WebStatus())
    val status: StateFlow<WebStatus> = _status.asStateFlow()

    @Synchronized
    fun apply(enabled: Boolean, port: Int) {
        server?.stop()
        server = null
        if (!enabled) {
            _status.value = WebStatus()
            return
        }
        try {
            val s = EasyAprsHttpServer(context, port, auth)
            s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            server = s
            _status.value = WebStatus(running = true, urls = localAddresses().map { "http://$it:$port" })
        } catch (e: IOException) {
            _status.value = WebStatus(error = "Could not open port $port: ${e.message}")
        }
    }

    /** Addresses change when Wi-Fi changes; the Settings screen calls this when shown. */
    fun refreshUrls(port: Int) {
        if (_status.value.running) _status.value = _status.value.copy(urls = localAddresses().map { "http://$it:$port" })
    }

    fun newCode() {
        val code = WebAuth.newCode()
        prefs.edit().putString(KEY_CODE, code).apply()
        auth.changeCode(code)
    }

    private fun localAddresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .map { it.hostAddress!! }
            .distinct()
    } catch (_: Exception) {
        emptyList()
    }

    private companion object {
        const val KEY_CODE = "code"
    }
}

/** HTTP routes for the page. Every /api call except login needs a valid session cookie. */
private class EasyAprsHttpServer(
    private val context: Context,
    port: Int,
    private val auth: WebAuth,
) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response = try {
        route(session)
    } catch (e: IOException) {
        // Unreadable or oversized request: answer and drop the connection.
        text(Response.Status.BAD_REQUEST, "Bad request").also { it.closeConnection(true) }
    } catch (e: Exception) {
        CrashReporter.recordNonFatal("Web page request ${session.uri}", e)
        json(Response.Status.INTERNAL_ERROR, JSONObject().put("error", "Internal error"))
    }

    private fun route(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method
        // Always read the body first: if a rejected request left it unread on a kept-alive
        // connection, the next request would be parsed from the middle of it.
        val body = if (method == Method.POST) body(session) else JSONObject()
        val settings = AppGraph.settings.settings.value
        // A custom header can only be sent by our own pages (other sites would need CORS, which we never allow).
        if (method == Method.POST && session.headers["x-easyaprs"] != "1") {
            return text(Response.Status.FORBIDDEN, "Forbidden")
        }

        // Public emergency message page: no sign-in, but every request waits for the operator.
        if (uri == "/ems" || uri == "/ems/") {
            return if (settings.emsActive && method == Method.GET) emsPage() else text(Response.Status.NOT_FOUND, "Not found")
        }
        if (uri.startsWith("/ems/api/")) return emsApi(session, uri, method, body)

        if (method == Method.GET && (uri == "/" || uri == "/index.html")) {
            return when {
                settings.webEnabled -> page()
                settings.emsActive -> redirect("/ems")
                else -> text(Response.Status.NOT_FOUND, "Not found")
            }
        }
        // The operator page and its API exist only while it is switched on.
        if (!uri.startsWith("/api/") || !settings.webEnabled) return text(Response.Status.NOT_FOUND, "Not found")
        val token = cookie(session, COOKIE)
        if (uri == "/api/login" && method == Method.POST) return login(body)
        if (!auth.isValid(token)) return json(Response.Status.UNAUTHORIZED, JSONObject().put("error", "Sign in first"))

        return when {
            method == Method.GET && uri == "/api/state" -> json(Response.Status.OK, WebJson.state())
            method != Method.POST -> text(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed")
            uri == "/api/logout" -> {
                auth.logout(token)
                json(Response.Status.OK, JSONObject().put("ok", true)).also {
                    it.addHeader("Set-Cookie", "$COOKIE=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict")
                }
            }
            else -> action(uri, body)
        }
    }

    private fun action(uri: String, body: JSONObject): Response {
        val settings = AppGraph.settings.settings.value
        fun ok() = json(Response.Status.OK, JSONObject().put("ok", true))
        fun bad(msg: String) = json(Response.Status.BAD_REQUEST, JSONObject().put("error", msg))
        return when (uri) {
            "/api/send" -> {
                if (!settings.canTransmit) return bad("Set your callsign in the app first")
                val to = Ax25Address.parse(body.optString("to").trim().uppercase())?.text ?: return bad("Invalid callsign")
                val text = body.optString("text").trim()
                if (text.isEmpty()) return bad("Empty message")
                AppGraph.radio.sendMessage(to, text)
                ok()
            }
            "/api/resend" -> {
                AppGraph.radio.resendMessage(body.optLong("id"))
                ok()
            }
            "/api/read" -> {
                val peer = body.optString("peer")
                AppGraph.repository.markRead(peer)
                AppGraph.notifier.cancelMessages(peer)
                ok()
            }
            "/api/beacon" -> {
                if (!AppGraph.radio.state.value.running) return bad("The radio is off")
                AppGraph.radio.beaconNow()
                ok()
            }
            "/api/bulletin" -> {
                if (!settings.canTransmit) return bad("Set your callsign in the app first")
                if (!AppGraph.radio.state.value.running) return bad("Start the radio to send bulletins")
                val line = body.optString("line")
                if (line.length != 1 || line[0] !in '0'..'9') return bad("Bulletin line must be 0-9")
                val text = body.optString("text").trim()
                if (text.isEmpty()) return bad("Empty bulletin")
                if (!AppGraph.radio.sendBulletin(line, text)) return bad("Could not send the bulletin")
                ok()
            }
            "/api/stop" -> {
                RadioService.stop(context)
                ok()
            }
            "/api/group" -> {
                if (!settings.canTransmit) return bad("Set your callsign in the app first")
                val group = body.optString("group")
                if (!Ansrvr.isValidName(group)) return bad("Invalid group")
                val now = System.currentTimeMillis()
                when (body.optString("action")) {
                    "join" -> {
                        AppGraph.radio.sendMessage(Ansrvr.SERVER, Ansrvr.join(group))
                        AppGraph.groups.markJoined(group, now)
                    }
                    "leave" -> {
                        AppGraph.radio.sendMessage(Ansrvr.SERVER, Ansrvr.leave(group))
                        AppGraph.groups.markLeft(group, now)
                    }
                    "post" -> {
                        val text = body.optString("text").trim()
                        if (text.isEmpty()) return bad("Empty message")
                        AppGraph.radio.sendMessage(Ansrvr.SERVER, Ansrvr.post(group, text.take(Ansrvr.maxPostLength(group))))
                    }
                    else -> return bad("Unknown action")
                }
                ok()
            }
            "/api/ems" -> {
                if (!Features.EMERGENCY_MESSAGES) return text(Response.Status.NOT_FOUND, "Not found")
                val id = body.optString("id")
                when (body.optString("action")) {
                    "approve" -> {
                        if (!settings.canTransmit) return bad("Set your callsign in the app first")
                        AppGraph.approveEms(id) ?: return bad("This request is no longer waiting")
                    }
                    "decline" -> AppGraph.ems.decline(id, body.optString("reason")) ?: return bad("This request is no longer waiting")
                    "delete" -> AppGraph.ems.delete(id)
                    else -> return bad("Unknown action")
                }
                ok()
            }
            else -> text(Response.Status.NOT_FOUND, "Not found")
        }
    }

    // ---- public emergency message page ----------------------------------------------------------

    private fun emsApi(session: IHTTPSession, uri: String, method: Method, body: JSONObject): Response {
        val settings = AppGraph.settings.settings.value
        if (!settings.emsActive) return json(Response.Status.NOT_FOUND, JSONObject().put("error", "disabled"))
        return when {
            uri == "/ems/api/info" && method == Method.GET -> json(
                Response.Status.OK,
                JSONObject()
                    .put("operator", settings.myCall)
                    .put("ready", settings.canTransmit)
                    .put("maxName", EmsFormat.MAX_NAME)
                    .put("maxText", EmsFormat.MAX_TEXT),
            )
            uri == "/ems/api/submit" && method == Method.POST -> emsSubmit(session, body)
            uri == "/ems/api/status" && method == Method.POST -> {
                val ids = body.optJSONArray("ids") ?: JSONArray()
                val messages = AppGraph.repository.messages.value
                val out = JSONArray()
                for (i in 0 until minOf(ids.length(), 20)) {
                    val r = AppGraph.ems.get(ids.optString(i)) ?: continue
                    out.put(
                        JSONObject()
                            .put("id", r.id)
                            .put("progress", EmsFormat.progress(r, messages).name)
                            .put("dest", r.dest.name)
                            .put("created", r.createdMs)
                            .put("decided", r.decidedMs)
                            .put("reason", r.reason),
                    )
                }
                json(Response.Status.OK, JSONObject().put("requests", out).put("now", System.currentTimeMillis()))
            }
            else -> text(Response.Status.NOT_FOUND, "Not found")
        }
    }

    private fun emsSubmit(session: IHTTPSession, body: JSONObject): Response {
        if (!AppGraph.settings.settings.value.canTransmit) {
            return json(Response.Status.SERVICE_UNAVAILABLE, JSONObject().put("error", "unavailable"))
        }
        val kind = EmsKind.entries.firstOrNull { it.name == body.optString("kind") } ?: EmsKind.WELFARE
        val dest = EmsDest.entries.firstOrNull { it.name == body.optString("dest") }
            ?: return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "address"))
        val client = session.remoteIpAddress ?: "unknown"
        return when (val r = AppGraph.ems.submit(client, body.optString("name"), kind, dest, body.optString("address"), body.optString("text"))) {
            is EmsStore.SubmitResult.Ok -> {
                val q = r.request
                AppGraph.notifier.emsRequest(
                    emergency = q.kind == EmsKind.EMERGENCY,
                    title = "Message request from ${q.name}",
                    text = "To ${EmsText.destination(q.dest, q.address)}: ${q.text}",
                    pending = AppGraph.ems.pendingCount,
                )
                json(Response.Status.OK, JSONObject().put("ok", true).put("id", q.id))
            }
            is EmsStore.SubmitResult.Error -> json(
                if (r.code == "rate" || r.code == "full") Response.Status.TOO_MANY_REQUESTS else Response.Status.BAD_REQUEST,
                JSONObject().put("error", r.code),
            )
        }
    }

    private fun emsPage(): Response {
        val html = context.assets.open("web/ems.html").use { it.readBytes().toString(Charsets.UTF_8) }
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).also {
            secure(it)
            it.addHeader(
                "Content-Security-Policy",
                "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; " +
                    "connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'",
            )
        }
    }

    private fun redirect(to: String): Response =
        // 303, not 301: browsers must not remember it, the operator page may be turned on later.
        newFixedLengthResponse(Response.Status.REDIRECT_SEE_OTHER, "text/plain; charset=utf-8", "").also {
            secure(it)
            it.addHeader("Location", to)
        }

    private fun login(body: JSONObject): Response = when (val r = auth.login(body.optString("code"))) {
        is WebAuth.LoginResult.Ok -> json(Response.Status.OK, JSONObject().put("ok", true)).also {
            it.addHeader("Set-Cookie", "$COOKIE=${r.token}; Path=/; Max-Age=${WebAuth.SESSION_IDLE_MS / 1000}; HttpOnly; SameSite=Strict")
        }
        WebAuth.LoginResult.WrongCode -> json(Response.Status.UNAUTHORIZED, JSONObject().put("error", "Wrong access code"))
        is WebAuth.LoginResult.Locked -> json(
            Response.Status.TOO_MANY_REQUESTS,
            JSONObject().put("error", "Too many wrong codes. Try again in ${r.retryInSec} s."),
        )
    }

    private fun page(): Response {
        val html = context.assets.open("web/index.html").use { it.readBytes().toString(Charsets.UTF_8) }
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).also {
            secure(it)
            it.addHeader(
                "Content-Security-Policy",
                "default-src 'self'; script-src 'self' 'unsafe-inline' https://unpkg.com; " +
                    "style-src 'self' 'unsafe-inline' https://unpkg.com; img-src 'self' data: https://tile.openstreetmap.org https://unpkg.com; " +
                    "connect-src 'self'; frame-ancestors 'none'",
            )
        }
    }

    /** Reads a small JSON request body; anything over [MAX_BODY] bytes or malformed counts as empty. */
    private fun body(session: IHTTPSession): JSONObject {
        val length = session.headers["content-length"]?.toIntOrNull() ?: return JSONObject()
        if (length <= 0) return JSONObject()
        if (length > MAX_BODY) {
            // Discard it so the connection stays in step; anything huge just ends the connection.
            if (length > MAX_DISCARD) throw IOException("Request body too large")
            var left = length.toLong()
            while (left > 0) {
                val n = session.inputStream.skip(left)
                if (n <= 0) break
                left -= n
            }
            return JSONObject()
        }
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = session.inputStream.read(bytes, read, length - read)
            if (n < 0) break
            read += n
        }
        return try {
            JSONObject(String(bytes, 0, read, Charsets.UTF_8))
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun cookie(session: IHTTPSession, name: String): String? =
        session.headers["cookie"]?.split(';')?.map { it.trim() }
            ?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    private fun json(status: Response.Status, body: JSONObject): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString()).also(::secure)

    private fun text(status: Response.Status, body: String): Response =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", body).also(::secure)

    private fun secure(r: Response) {
        r.addHeader("Cache-Control", "no-store")
        r.addHeader("X-Content-Type-Options", "nosniff")
        r.addHeader("X-Frame-Options", "DENY")
    }

    private companion object {
        const val COOKIE = "easyaprs_session"
        const val MAX_BODY = 4096
        const val MAX_DISCARD = 1 shl 20
    }
}
