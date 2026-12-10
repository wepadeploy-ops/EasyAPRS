package com.easyaprs.aprs

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Builds APRS info fields for transmission. */
object AprsEncoder {
    const val MAX_MESSAGE_LENGTH = 67

    fun formatLat(lat: Double): String {
        val hemi = if (lat < 0) 'S' else 'N'
        val hundredths = (abs(lat) * 6000.0).roundToLong() // hundredths of a minute
        val deg = hundredths / 6000
        val rem = hundredths % 6000
        return String.format(Locale.US, "%02d%02d.%02d%c", deg, rem / 100, rem % 100, hemi)
    }

    fun formatLon(lon: Double): String {
        val hemi = if (lon < 0) 'W' else 'E'
        val hundredths = (abs(lon) * 6000.0).roundToLong()
        val deg = hundredths / 6000
        val rem = hundredths % 6000
        return String.format(Locale.US, "%03d%02d.%02d%c", deg, rem / 100, rem % 100, hemi)
    }

    /** Uncompressed position report; '=' marks the station as able to receive messages. */
    fun position(
        lat: Double,
        lon: Double,
        symbolTable: Char,
        symbolCode: Char,
        comment: String,
        courseDeg: Int? = null,
        speedKnots: Double? = null,
        altitudeFt: Int? = null,
        messaging: Boolean = true,
    ): String {
        val sb = StringBuilder()
        sb.append(if (messaging) '=' else '!')
        sb.append(formatLat(lat)).append(symbolTable).append(formatLon(lon)).append(symbolCode)
        if (courseDeg != null && speedKnots != null) {
            val course = ((courseDeg % 360) + 360) % 360
            sb.append(String.format(Locale.US, "%03d/%03d", if (course == 0) 360 else course, speedKnots.roundToInt().coerceIn(0, 999)))
        }
        if (altitudeFt != null) sb.append(String.format(Locale.US, "/A=%06d", altitudeFt.coerceIn(-99999, 999999)))
        sb.append(sanitize(comment).take(43))
        return sb.toString()
    }

    fun message(addressee: String, text: String, id: String?): String {
        val sb = StringBuilder(":").append(addressee.uppercase().padEnd(9).take(9)).append(':')
        sb.append(sanitizeMessage(text))
        if (id != null) sb.append('{').append(id)
        return sb.toString()
    }

    fun ack(addressee: String, id: String): String = ":" + addressee.uppercase().padEnd(9).take(9) + ":ack" + id

    fun rej(addressee: String, id: String): String = ":" + addressee.uppercase().padEnd(9).take(9) + ":rej" + id

    /** [line] is the bulletin identifier, e.g. "0".."9" (sent as BLN0..BLN9) or "A".."Z" for announcements. */
    fun bulletin(line: String, text: String): String = message("BLN$line", text, null)

    fun status(text: String): String = ">" + sanitize(text)

    /** Message text may not contain |, ~ or { and is limited to 67 characters. */
    fun sanitizeMessage(text: String): String =
        text.filter { it != '|' && it != '~' && it != '{' && it >= ' ' }.take(MAX_MESSAGE_LENGTH)

    private fun sanitize(text: String): String = text.filter { it != '|' && it != '~' && it >= ' ' }
}
