package com.easyaprs.ui

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** APRS symbols drawn as emoji, so no symbol sprite sheet is needed. */
object Symbols {
    private val primary = mapOf(
        '!' to "🚓", '#' to "📶", '$' to "☎️", '&' to "🌐", '\'' to "🛩️", '+' to "➕", '-' to "🏠",
        ';' to "⛺", '<' to "🏍️", '=' to "🚆", '>' to "🚗", 'C' to "🛶", 'F' to "🚜", 'O' to "🎈",
        'P' to "🚓", 'R' to "🚐", 'S' to "🚀", 'U' to "🚌", 'X' to "🚁", 'Y' to "⛵", '[' to "🚶",
        '^' to "✈️", '_' to "🌦️", 'a' to "🚑", 'b' to "🚲", 'e' to "🐎", 'f' to "🚒", 'g' to "🪂",
        'h' to "🏥", 'j' to "🚙", 'k' to "🛻", 'p' to "🐕", 'r' to "📡", 's' to "🚤", 'u' to "🚚",
        'v' to "🚐", 'y' to "📡",
    )
    private val alternate = mapOf(
        '#' to "📶", '&' to "🌐", '-' to "🏠", '>' to "🚗", '_' to "🌦️", 'a' to "🚨", 'k' to "🛻",
        'u' to "🚚", 'v' to "🚐", 'j' to "🚙", 'Y' to "⛵", 'n' to "🔺", '[' to "🧍",
    )

    data class Choice(val table: Char, val code: Char, val label: String)

    /** Symbols offered in Settings. */
    val choices = listOf(
        Choice('/', '>', "Car"), Choice('/', '[', "Person"), Choice('/', '-', "House"),
        Choice('/', 'b', "Bicycle"), Choice('/', '<', "Motorcycle"), Choice('/', 'k', "Pickup"),
        Choice('/', 'u', "Truck"), Choice('/', 'v', "Van"), Choice('/', 'j', "Jeep"),
        Choice('/', 'R', "RV"), Choice('/', 's', "Boat"), Choice('/', 'Y', "Yacht"),
        Choice('/', '\'', "Plane"), Choice('/', 'y', "Yagi"), Choice('/', 'a', "Ambulance"),
        Choice('/', 'f', "Fire truck"), Choice('/', 'e', "Horse"), Choice('/', ';', "Camp"),
    )

    /**
     * Emoji for an APRS symbol. Stations heard without a position (so no symbol yet) get a question mark,
     * meaning "location unknown"; symbols missing from the tables above get a generic pin rather than a
     * bare character.
     */
    fun glyph(table: Char, code: Char): String {
        if (code == ' ' || code < '!' || code > '~') return NO_SYMBOL
        return (if (table == '/') primary[code] else alternate[code] ?: primary[code]) ?: UNKNOWN_SYMBOL
    }

    private const val NO_SYMBOL = "❔"
    private const val UNKNOWN_SYMBOL = "📍"

    private val cache = HashMap<String, Bitmap>()

    /** Map marker: a coloured disc with the symbol and the station name underneath. */
    fun markerBitmap(res: Resources, table: Char, code: Char, label: String, isMe: Boolean): Bitmap {
        val key = "$table$code|$label|$isMe"
        cache[key]?.let { return it }
        val d = res.displayMetrics.density
        val radius = 13f * d
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * d
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val width = max(2 * radius + 4 * d, labelPaint.measureText(label) + 8 * d).toInt()
        val height = (2 * radius + 4 * d + 15 * d).toInt()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = width / 2f
        val cy = radius + 2 * d
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isMe -> 0xFF2E7D32.toInt()
                table == '/' -> 0xFF1565C0.toInt()
                else -> 0xFF6A1B9A.toInt()
            }
        }
        c.drawCircle(cx, cy, radius, fill)
        c.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * d
            color = 0xFFFFFFFF.toInt()
        })
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 15f * d
            textAlign = Paint.Align.CENTER
            color = 0xFFFFFFFF.toInt()
            typeface = Typeface.DEFAULT_BOLD
        }
        c.drawText(glyph(table, code), cx, cy - (glyphPaint.ascent() + glyphPaint.descent()) / 2, glyphPaint)
        val labelY = 2 * radius + 4 * d + 11 * d
        labelPaint.style = Paint.Style.STROKE
        labelPaint.strokeWidth = 3f * d
        labelPaint.color = 0xFFFFFFFF.toInt()
        c.drawText(label, cx, labelY, labelPaint)
        labelPaint.style = Paint.Style.FILL
        labelPaint.color = 0xFF202020.toInt()
        c.drawText(label, cx, labelY, labelPaint)
        if (cache.size > 500) cache.clear()
        cache[key] = bmp
        return bmp
    }

    /** Vertical anchor of the disc centre within [markerBitmap]. */
    fun markerAnchorY(res: Resources, bitmapHeight: Int): Float {
        val d = res.displayMetrics.density
        return (13f * d + 2 * d) / bitmapHeight
    }
}

object Format {
    private val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val dateTime = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())

    fun time(ms: Long): String = time.format(Date(ms))

    fun dateTime(ms: Long): String = dateTime.format(Date(ms))

    fun ago(ms: Long, now: Long = System.currentTimeMillis()): String {
        // Screens refresh "now" only every few seconds, so a new packet can be slightly ahead of it.
        val s = ((now - ms) / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> "${s}s ago"
            s < 3600 -> "${s / 60}m ago"
            s < 86400 -> "${s / 3600}h ago"
            else -> "${s / 86400}d ago"
        }
    }

    fun distance(km: Double): String = if (km < 10) String.format(Locale.US, "%.1f km", km) else "${km.toInt()} km"
}
