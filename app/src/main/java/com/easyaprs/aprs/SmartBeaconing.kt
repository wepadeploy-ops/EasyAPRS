package com.easyaprs.aprs

import kotlin.math.abs

data class SmartBeaconParams(
    val fastSpeedKmh: Double = 90.0,
    val fastRateSec: Int = 180,
    val slowSpeedKmh: Double = 5.0,
    val slowRateSec: Int = 1800,
    val minTurnAngleDeg: Double = 28.0,
    /** Degrees x mph, as in the original HamHUD algorithm. */
    val turnSlope: Double = 255.0,
    val minTurnTimeSec: Int = 30,
)

/** SmartBeaconing: beacon more often at speed and after turning a corner. */
object SmartBeaconing {
    fun intervalSec(p: SmartBeaconParams, speedKmh: Double): Int = when {
        speedKmh < p.slowSpeedKmh -> p.slowRateSec
        speedKmh >= p.fastSpeedKmh -> p.fastRateSec
        else -> (p.fastRateSec * p.fastSpeedKmh / speedKmh).toInt().coerceAtMost(p.slowRateSec)
    }

    fun shouldBeacon(
        p: SmartBeaconParams,
        nowMs: Long,
        lastBeaconMs: Long,
        speedKmh: Double,
        headingDeg: Double?,
        lastHeadingDeg: Double?,
    ): Boolean {
        val elapsedSec = (nowMs - lastBeaconMs) / 1000.0
        if (elapsedSec >= intervalSec(p, speedKmh)) return true
        if (speedKmh >= p.slowSpeedKmh && headingDeg != null && lastHeadingDeg != null && elapsedSec >= p.minTurnTimeSec) {
            val mph = speedKmh / 1.609344
            val threshold = p.minTurnAngleDeg + p.turnSlope / mph
            var diff = abs(headingDeg - lastHeadingDeg) % 360.0
            if (diff > 180.0) diff = 360.0 - diff
            if (diff > threshold) return true
        }
        return false
    }
}
