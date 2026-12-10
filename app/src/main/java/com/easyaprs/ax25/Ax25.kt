package com.easyaprs.ax25

import java.io.ByteArrayOutputStream

/** An AX.25 station address such as "N0CALL-9". [repeated] is the H bit of a digipeater entry. */
data class Ax25Address(val call: String, val ssid: Int = 0, val repeated: Boolean = false) {
    val text: String get() = if (ssid == 0) call else "$call-$ssid"

    override fun toString(): String = if (repeated) "$text*" else text

    companion object {
        /** Parses "CALL", "CALL-7" or "WIDE2-1*". Returns null when the text is not a valid AX.25 address. */
        fun parse(input: String): Ax25Address? {
            var s = input.trim().uppercase()
            var repeated = false
            if (s.endsWith("*")) {
                repeated = true
                s = s.dropLast(1)
            }
            val dash = s.indexOf('-')
            val call = if (dash >= 0) s.substring(0, dash) else s
            val ssid = if (dash >= 0) (s.substring(dash + 1).toIntOrNull() ?: return null) else 0
            if (call.isEmpty() || call.length > 6 || ssid !in 0..15) return null
            if (!call.all { it in 'A'..'Z' || it in '0'..'9' }) return null
            return Ax25Address(call, ssid, repeated)
        }
    }
}

/** An AX.25 frame without its FCS. APRS uses UI frames (control 0x03, PID 0xF0). */
class Ax25Frame(
    val dest: Ax25Address,
    val source: Ax25Address,
    val digis: List<Ax25Address>,
    val info: ByteArray,
    val control: Int = 0x03,
    val pid: Int = 0xF0,
) {
    val isUi: Boolean get() = (control and 0xEF) == 0x03

    fun infoString(): String = String(info, Charsets.ISO_8859_1)

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream(16 + digis.size * 7 + info.size)
        // AX.25 v2 command frame: C bit set in destination, clear in source.
        writeAddress(out, dest, highBit = true, last = false)
        writeAddress(out, source, highBit = false, last = digis.isEmpty())
        digis.forEachIndexed { i, d -> writeAddress(out, d, highBit = d.repeated, last = i == digis.lastIndex) }
        out.write(control)
        out.write(pid)
        out.write(info)
        return out.toByteArray()
    }

    /** Monitor format: SRC>DEST,DIGI1,DIGI2*:info (the asterisk marks the last digipeater that repeated it). */
    fun toTnc2(): String {
        val sb = StringBuilder()
        sb.append(source.text).append('>').append(dest.text)
        val lastRepeated = digis.indexOfLast { it.repeated }
        digis.forEachIndexed { i, d ->
            sb.append(',').append(d.text)
            if (i == lastRepeated) sb.append('*')
        }
        sb.append(':').append(infoString())
        return sb.toString()
    }

    companion object {
        private fun writeAddress(out: ByteArrayOutputStream, a: Ax25Address, highBit: Boolean, last: Boolean) {
            val padded = a.call.uppercase().padEnd(6, ' ').take(6)
            for (c in padded) out.write((c.code shl 1) and 0xFE)
            var ssidByte = 0x60 or ((a.ssid and 0x0F) shl 1)
            if (highBit) ssidByte = ssidByte or 0x80
            if (last) ssidByte = ssidByte or 0x01
            out.write(ssidByte)
        }

        private fun readAddress(b: ByteArray, pos: Int): Ax25Address? {
            val sb = StringBuilder(6)
            for (i in 0 until 6) sb.append(((b[pos + i].toInt() and 0xFF) ushr 1).toChar())
            val call = sb.toString().trimEnd()
            if (call.isEmpty()) return null
            val ssidByte = b[pos + 6].toInt() and 0xFF
            return Ax25Address(call, (ssidByte ushr 1) and 0x0F, (ssidByte and 0x80) != 0)
        }

        /** Decodes frame bytes (FCS already removed). Returns null for malformed frames. */
        fun decode(b: ByteArray): Ax25Frame? {
            if (b.size < 15) return null
            val addresses = ArrayList<Ax25Address>(4)
            var pos = 0
            while (true) {
                if (pos + 7 > b.size) return null
                val a = readAddress(b, pos) ?: return null
                val last = (b[pos + 6].toInt() and 0x01) != 0
                addresses.add(a)
                pos += 7
                if (last) break
                if (addresses.size >= 10) return null
            }
            if (addresses.size < 2 || pos >= b.size) return null
            val control = b[pos].toInt() and 0xFF
            pos++
            var pid = 0
            val isInfoOrUi = (control and 0x01) == 0 || (control and 0xEF) == 0x03
            if (isInfoOrUi) {
                if (pos >= b.size) return null
                pid = b[pos].toInt() and 0xFF
                pos++
            }
            return Ax25Frame(
                dest = addresses[0].copy(repeated = false),
                source = addresses[1].copy(repeated = false),
                digis = addresses.drop(2),
                info = b.copyOfRange(pos, b.size),
                control = control,
                pid = pid,
            )
        }
    }
}
