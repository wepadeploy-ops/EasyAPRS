package com.easyaprs.aprs

import com.easyaprs.ax25.Ax25Frame
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.math.pow

/** Parses the APRS info field (APRS 1.0.1 spec plus common extensions). */
object AprsParser {
    private val courseSpeed = Regex("^(\\d{3})/(\\d{3})")
    private val altitude = Regex("/A=(-?\\d{5,6})")
    private val micEAltitude = Regex("([!-\\{]{3})\\}")
    // Braces are always escaped: Android's ICU regex engine rejects a bare '}' that desktop Java accepts.
    private val ackRej = Regex("^(ack|rej)([A-Za-z0-9]{1,5})(\\}.*)?\\s*$")

    private val micEMessages = arrayOf(
        "Emergency", "Priority", "Special", "Committed", "Returning", "In Service", "En Route", "Off Duty",
    )

    fun parse(frame: Ax25Frame): AprsPacket? {
        if (!frame.isUi || frame.pid != 0xF0) return null
        return parse(frame.source.text, frame.dest.text, frame.digis.map { it.toString() }, frame.infoString())
    }

    /** Parses a monitor-format line "SRC>DEST,PATH:info". */
    fun parseTnc2(line: String): AprsPacket? {
        val colon = line.indexOf(':')
        val gt = line.indexOf('>')
        if (gt <= 0 || colon <= gt) return null
        val source = line.substring(0, gt)
        val route = line.substring(gt + 1, colon).split(',')
        return parse(source, route.first(), route.drop(1), line.substring(colon + 1))
    }

    fun parse(source: String, dest: String, path: List<String>, info: String): AprsPacket {
        val base = AprsPacket(source, dest, path, info, PacketType.OTHER)
        if (info.isEmpty()) return base
        return when (info[0]) {
            '!', '=' -> positionPacket(base, info, 1)
            '/', '@' -> positionPacket(base, info, 8)
            ';' -> objectPacket(base, info)
            ')' -> itemPacket(base, info)
            ':' -> messagePacket(base, info)
            '>' -> base.copy(type = PacketType.STATUS, status = decodeText(info.substring(1)).trim())
            '`', '\'', '\u001c', '\u001d' -> micE(base, dest, info) ?: base
            '_' -> base.copy(type = PacketType.WEATHER, comment = info.substring(1))
            'T' -> base.copy(type = PacketType.TELEMETRY, comment = info.substring(1))
            '}' -> parseTnc2(info.substring(1)) ?: base // third-party traffic: use the inner packet
            else -> base
        }
    }

    // ---- positions -------------------------------------------------------------------------------

    private class PosData(
        val position: Position,
        val table: Char,
        val code: Char,
        val comment: String,
        val course: Int?,
        val speed: Double?,
        val altitudeFt: Int?,
    )

    private fun positionPacket(base: AprsPacket, info: String, index: Int): AprsPacket {
        val p = parsePosition(info, index) ?: return base
        return base.withPosition(PacketType.POSITION, p)
    }

    private fun AprsPacket.withPosition(type: PacketType, p: PosData) = copy(
        type = type,
        position = p.position,
        symbolTable = p.table,
        symbolCode = p.code,
        comment = decodeText(p.comment).trim(),
        courseDeg = p.course,
        speedKnots = p.speed,
        altitudeFt = p.altitudeFt,
    )

    private fun parsePosition(s: String, i: Int): PosData? {
        if (s.length <= i) return null
        val c = s[i]
        return if (c.isDigit() || c == ' ') parseUncompressed(s, i) else parseCompressed(s, i)
    }

    private fun parseUncompressed(s: String, i: Int): PosData? {
        if (s.length < i + 19) return null
        val lat = parseLat(s.substring(i, i + 8)) ?: return null
        val table = s[i + 8]
        val lon = parseLon(s.substring(i + 9, i + 18)) ?: return null
        val code = s[i + 18]
        var comment = s.substring(i + 19)
        var course: Int? = null
        var speed: Double? = null
        if (code != '_') { // for weather stations ccc/sss is wind, not motion
            courseSpeed.find(comment)?.let { m ->
                course = m.groupValues[1].toInt().takeIf { it in 1..360 }
                speed = m.groupValues[2].toDouble()
                comment = comment.substring(7)
            }
        }
        val (alt, rest) = extractAltitude(comment)
        return PosData(Position(lat, lon), table, code, rest, course, speed, alt)
    }

    private fun parseLat(t: String): Double? {
        if (t.length != 8 || t[4] != '.') return null
        val hemi = t[7].uppercaseChar()
        if (hemi != 'N' && hemi != 'S') return null
        val digits = t.substring(0, 7).replace(' ', '0') // position ambiguity
        val deg = digits.substring(0, 2).toIntOrNull() ?: return null
        val min = digits.substring(2, 7).toDoubleOrNull() ?: return null
        if (deg > 90 || min >= 60.0) return null
        val v = deg + min / 60.0
        return if (hemi == 'S') -v else v
    }

    private fun parseLon(t: String): Double? {
        if (t.length != 9 || t[5] != '.') return null
        val hemi = t[8].uppercaseChar()
        if (hemi != 'E' && hemi != 'W') return null
        val digits = t.substring(0, 8).replace(' ', '0')
        val deg = digits.substring(0, 3).toIntOrNull() ?: return null
        val min = digits.substring(3, 8).toDoubleOrNull() ?: return null
        if (deg > 180 || min >= 60.0) return null
        val v = deg + min / 60.0
        return if (hemi == 'W') -v else v
    }

    private fun parseCompressed(s: String, i: Int): PosData? {
        if (s.length < i + 13) return null
        val table = s[i]
        if (!(table == '/' || table == '\\' || table in 'A'..'Z' || table in 'a'..'j')) return null
        val latV = base91(s, i + 1, 4) ?: return null
        val lonV = base91(s, i + 5, 4) ?: return null
        val lat = 90.0 - latV / 380926.0
        val lon = -180.0 + lonV / 190463.0
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val code = s[i + 9]
        val c = s[i + 10]
        val sp = s[i + 11]
        val t = s[i + 12]
        var course: Int? = null
        var speed: Double? = null
        var alt: Int? = null
        if (c != ' ') {
            val compressionType = t.code - 33
            if ((compressionType and 0x18) == 0x10) {
                alt = 1.002.pow((c.code - 33) * 91 + (sp.code - 33)).toInt()
            } else if (c in '!'..'z') {
                course = ((c.code - 33) * 4).takeIf { it in 1..360 }
                speed = 1.08.pow(sp.code - 33) - 1
            }
        }
        val tableOut = if (table in 'a'..'j') '0' + (table - 'a') else table
        val (commentAlt, rest) = extractAltitude(s.substring(i + 13))
        return PosData(Position(lat, lon), tableOut, code, rest, course, speed, alt ?: commentAlt)
    }

    private fun base91(s: String, offset: Int, length: Int): Long? {
        var v = 0L
        for (k in 0 until length) {
            val d = s[offset + k].code - 33
            if (d !in 0..90) return null
            v = v * 91 + d
        }
        return v
    }

    private fun extractAltitude(comment: String): Pair<Int?, String> {
        val m = altitude.find(comment) ?: return null to comment
        return m.groupValues[1].toIntOrNull() to comment.removeRange(m.range)
    }

    // ---- objects and items ---------------------------------------------------------------------

    private fun objectPacket(base: AprsPacket, info: String): AprsPacket {
        if (info.length < 18) return base
        val name = info.substring(1, 10).trimEnd()
        val alive = info[10] == '*'
        val p = parsePosition(info, 18) ?: return base.copy(type = PacketType.OBJECT, objectName = name, objectAlive = alive)
        return base.withPosition(PacketType.OBJECT, p).copy(objectName = name, objectAlive = alive)
    }

    private fun itemPacket(base: AprsPacket, info: String): AprsPacket {
        val end = info.indexOfAny(charArrayOf('!', '_'), 4)
        if (end < 0 || end > 10) return base
        val name = info.substring(1, end).trimEnd()
        val alive = info[end] == '!'
        val p = parsePosition(info, end + 1) ?: return base.copy(type = PacketType.ITEM, objectName = name, objectAlive = alive)
        return base.withPosition(PacketType.ITEM, p).copy(objectName = name, objectAlive = alive)
    }

    // ---- messages ------------------------------------------------------------------------------

    private fun messagePacket(base: AprsPacket, info: String): AprsPacket {
        if (info.length < 11 || info[10] != ':') return base
        val addressee = info.substring(1, 10).trim().uppercase()
        val body = info.substring(11)
        val message = when {
            addressee.startsWith("BLN") ->
                AprsMessage(addressee, decodeText(body).trim(), addressee.substring(3), AprsMessage.Kind.BULLETIN)
            ackRej.matches(body) -> {
                val m = ackRej.find(body)!!
                val kind = if (m.groupValues[1] == "ack") AprsMessage.Kind.ACK else AprsMessage.Kind.REJ
                AprsMessage(addressee, "", m.groupValues[2], kind)
            }
            else -> {
                val brace = body.lastIndexOf('{')
                if (brace >= 0 && body.length - brace - 1 in 1..10) {
                    val id = body.substring(brace + 1).substringBefore('}').trim().takeIf { it.isNotEmpty() }
                    AprsMessage(addressee, decodeText(body.substring(0, brace)).trimEnd(), id, AprsMessage.Kind.MESSAGE)
                } else {
                    AprsMessage(addressee, decodeText(body).trimEnd(), null, AprsMessage.Kind.MESSAGE)
                }
            }
        }
        return base.copy(type = PacketType.MESSAGE, message = message)
    }

    // ---- Mic-E ---------------------------------------------------------------------------------

    private fun micE(base: AprsPacket, dest: String, info: String): AprsPacket? {
        val d = dest.substringBefore('-')
        if (d.length != 6 || info.length < 9) return null
        val digits = IntArray(6)
        for (k in 0 until 6) {
            val ch = d[k]
            digits[k] = when (ch) {
                in '0'..'9' -> ch - '0'
                in 'A'..'J' -> ch - 'A'
                in 'P'..'Y' -> ch - 'P'
                'K', 'L', 'Z' -> 0
                else -> return null
            }
        }
        fun high(ch: Char) = ch in 'P'..'Z'

        val latDeg = digits[0] * 10 + digits[1]
        val latMin = digits[2] * 10 + digits[3] + (digits[4] * 10 + digits[5]) / 100.0
        if (latDeg > 89 || latMin >= 60.0) return null
        var lat = latDeg + latMin / 60.0
        if (!high(d[3])) lat = -lat

        var lonDeg = info[1].code - 28 + if (high(d[4])) 100 else 0
        if (lonDeg in 180..189) lonDeg -= 80 else if (lonDeg in 190..199) lonDeg -= 190
        var lonMin = info[2].code - 28
        if (lonMin >= 60) lonMin -= 60
        val lonHundredths = info[3].code - 28
        if (lonDeg !in 0..179 || lonMin !in 0..59 || lonHundredths !in 0..99) return null
        var lon = lonDeg + (lonMin + lonHundredths / 100.0) / 60.0
        if (high(d[5])) lon = -lon

        val sp = info[4].code - 28
        val dc = info[5].code - 28
        val se = info[6].code - 28
        var speed = sp * 10 + dc / 10
        if (speed >= 800) speed -= 800
        var course = (dc % 10) * 100 + se
        if (course >= 400) course -= 400

        val code = info[7]
        val table = info[8]
        var comment = if (info.length > 9) info.substring(9) else ""
        var alt: Int? = null
        micEAltitude.find(comment)?.let { m ->
            if (m.range.first <= 1) {
                base91(m.groupValues[1], 0, 3)?.let { meters -> alt = ((meters - 10000) * 3.28084).toInt() }
                comment = comment.removeRange(m.range)
            }
        }
        if (comment.isNotEmpty() && comment[0] in ">]`'") comment = comment.substring(1)

        val status = if ((0..2).all { d[it] in '0'..'9' || d[it] == 'L' || high(d[it]) }) {
            val index = (0..2).fold(0) { acc, k -> (acc shl 1) or (if (high(d[k])) 1 else 0) }
            micEMessages[index]
        } else {
            "Custom"
        }

        return base.copy(
            type = PacketType.MIC_E,
            position = Position(lat, lon),
            symbolTable = table,
            symbolCode = code,
            comment = decodeText(comment).trim(),
            courseDeg = course.takeIf { it in 1..360 },
            speedKnots = speed.toDouble(),
            altitudeFt = alt,
            micEStatus = status,
        )
    }

    /** The info field is read byte-for-byte as Latin-1; free text is re-read as UTF-8 when it is valid UTF-8. */
    private fun decodeText(latin1: String): String {
        val bytes = latin1.toByteArray(Charsets.ISO_8859_1)
        if (bytes.all { it >= 0 }) return latin1
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            latin1
        }
    }
}
