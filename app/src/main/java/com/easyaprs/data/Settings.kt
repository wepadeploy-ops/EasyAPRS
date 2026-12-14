package com.easyaprs.data

import android.content.Context
import com.easyaprs.Features
import com.easyaprs.aprs.SmartBeaconParams
import com.easyaprs.ax25.Ax25Address
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class PttMode { CM108_GPIO, VOX }

enum class BeaconMode { SMART, FIXED }

/** How the app reaches the radio: its own modem through a sound card, or an external KISS TNC. */
enum class RadioLink { SOUND_CARD, KISS_BLUETOOTH, KISS_TCP, KISS_USB }

data class AppSettings(
    // Station
    val callsign: String = "",
    val ssid: Int = 9,
    val symbolTable: Char = '/',
    val symbolCode: Char = '>',
    val comment: String = "EasyAPRS",
    val path: String = "WIDE1-1,WIDE2-1",
    // Beacon
    val beaconEnabled: Boolean = false,
    val beaconMode: BeaconMode = BeaconMode.SMART,
    val fixedIntervalMin: Int = 10,
    val smartFastSpeedKmh: Int = 90,
    val smartFastRateSec: Int = 180,
    val smartSlowSpeedKmh: Int = 5,
    val smartSlowRateMin: Int = 30,
    val smartMinTurnAngle: Int = 28,
    val smartTurnSlope: Int = 255,
    val smartMinTurnTimeSec: Int = 30,
    val useFixedPosition: Boolean = false,
    val fixedLat: Double = 0.0,
    val fixedLon: Double = 0.0,
    val includeAltitude: Boolean = true,
    // Radio interface
    val radioLink: RadioLink = RadioLink.SOUND_CARD,
    val kissBtAddress: String = "",
    val kissBtName: String = "",
    /** The chosen device is a Bluetooth LE TNC, not a classic (serial port) one. */
    val kissBtLe: Boolean = false,
    val kissHost: String = "",
    val kissPort: Int = 8001,
    /** The USB serial port to use; empty means the only one plugged in. */
    val kissUsbId: String = "",
    val kissUsbName: String = "",
    val kissUsbBaud: Int = 9600,
    val pttMode: PttMode = PttMode.CM108_GPIO,
    val gpioPin: Int = 3,
    val txDelayMs: Int = 300,
    val txTailMs: Int = 50,
    val txLevel: Float = 0.5f,
    // Messaging
    val msgRetries: Int = 5,
    val msgRetryIntervalSec: Int = 30,
    // Stations
    val stationRetentionHours: Int = 24,
    // Automatic start and stop
    val autoStartOnOpen: Boolean = false,
    val autoStartOnUsb: Boolean = false,
    val autoStopOnUnplug: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    // Web page served from the phone (off by default: it can transmit)
    val webEnabled: Boolean = false,
    val webPort: Int = 8080,
    // Public emergency/welfare message page (no access code; every request needs the operator's approval)
    val emsEnabled: Boolean = false,
) {
    /** The emergency page is on: switched on in Settings, and the feature isn't hidden. */
    val emsActive: Boolean get() = Features.EMERGENCY_MESSAGES && emsEnabled

    /** The phone's web server runs for the operator page, the emergency page, or both. */
    val webServerNeeded: Boolean get() = webEnabled || emsActive

    val stationRetentionMs: Long get() = stationRetentionHours * 3600_000L

    val myCall: String get() = if (ssid == 0) callsign.uppercase() else "${callsign.uppercase()}-$ssid"

    /** Transmitting needs a real callsign. */
    val canTransmit: Boolean
        get() = Ax25Address.parse(callsign) != null &&
            callsign.uppercase() !in setOf("N0CALL", "NOCALL") &&
            callsign.any { it.isDigit() }

    val smartParams: SmartBeaconParams
        get() = SmartBeaconParams(
            fastSpeedKmh = smartFastSpeedKmh.toDouble(),
            fastRateSec = smartFastRateSec,
            slowSpeedKmh = smartSlowSpeedKmh.toDouble(),
            slowRateSec = smartSlowRateMin * 60,
            minTurnAngleDeg = smartMinTurnAngle.toDouble(),
            turnSlope = smartTurnSlope.toDouble(),
            minTurnTimeSec = smartMinTurnTimeSec,
        )

    fun digipeaterPath(): List<Ax25Address> =
        path.split(',').mapNotNull { Ax25Address.parse(it) }.map { it.copy(repeated = false) }.take(8)
}

/** Settings kept in SharedPreferences and exposed as a StateFlow. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) {
        _settings.update(transform)
        save(_settings.value)
    }

    /** Message ids 1..99999, kept across restarts. */
    @Synchronized
    fun nextMessageId(): String {
        val next = prefs.getInt("next_msg_id", 1)
        prefs.edit().putInt("next_msg_id", if (next >= 99999) 1 else next + 1).apply()
        return next.toString()
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            callsign = prefs.getString("callsign", d.callsign)!!,
            ssid = prefs.getInt("ssid", d.ssid),
            symbolTable = prefs.getString("symbol_table", null)?.firstOrNull() ?: d.symbolTable,
            symbolCode = prefs.getString("symbol_code", null)?.firstOrNull() ?: d.symbolCode,
            comment = prefs.getString("comment", d.comment)!!,
            path = prefs.getString("path", d.path)!!,
            beaconEnabled = prefs.getBoolean("beacon_enabled", d.beaconEnabled),
            beaconMode = enumOr(prefs.getString("beacon_mode", null), d.beaconMode),
            fixedIntervalMin = prefs.getInt("fixed_interval_min", d.fixedIntervalMin),
            smartFastSpeedKmh = prefs.getInt("sb_fast_speed", d.smartFastSpeedKmh),
            smartFastRateSec = prefs.getInt("sb_fast_rate", d.smartFastRateSec),
            smartSlowSpeedKmh = prefs.getInt("sb_slow_speed", d.smartSlowSpeedKmh),
            smartSlowRateMin = prefs.getInt("sb_slow_rate", d.smartSlowRateMin),
            smartMinTurnAngle = prefs.getInt("sb_turn_angle", d.smartMinTurnAngle),
            smartTurnSlope = prefs.getInt("sb_turn_slope", d.smartTurnSlope),
            smartMinTurnTimeSec = prefs.getInt("sb_turn_time", d.smartMinTurnTimeSec),
            useFixedPosition = prefs.getBoolean("use_fixed_pos", d.useFixedPosition),
            fixedLat = prefs.getFloat("fixed_lat", d.fixedLat.toFloat()).toDouble(),
            fixedLon = prefs.getFloat("fixed_lon", d.fixedLon.toFloat()).toDouble(),
            includeAltitude = prefs.getBoolean("include_altitude", d.includeAltitude),
            radioLink = enumOr(prefs.getString("radio_link", null), d.radioLink),
            kissBtAddress = prefs.getString("kiss_bt_address", d.kissBtAddress)!!,
            kissBtName = prefs.getString("kiss_bt_name", d.kissBtName)!!,
            kissBtLe = prefs.getBoolean("kiss_bt_le", d.kissBtLe),
            kissHost = prefs.getString("kiss_host", d.kissHost)!!,
            kissPort = prefs.getInt("kiss_port", d.kissPort),
            kissUsbId = prefs.getString("kiss_usb_id", d.kissUsbId)!!,
            kissUsbName = prefs.getString("kiss_usb_name", d.kissUsbName)!!,
            kissUsbBaud = prefs.getInt("kiss_usb_baud", d.kissUsbBaud),
            pttMode = enumOr(prefs.getString("ptt_mode", null), d.pttMode),
            gpioPin = prefs.getInt("gpio_pin", d.gpioPin),
            txDelayMs = prefs.getInt("tx_delay", d.txDelayMs),
            txTailMs = prefs.getInt("tx_tail", d.txTailMs),
            txLevel = prefs.getFloat("tx_level", d.txLevel),
            msgRetries = prefs.getInt("msg_retries", d.msgRetries),
            msgRetryIntervalSec = prefs.getInt("msg_retry_interval", d.msgRetryIntervalSec),
            stationRetentionHours = prefs.getInt("station_retention_h", d.stationRetentionHours),
            autoStartOnOpen = prefs.getBoolean("auto_start_open", d.autoStartOnOpen),
            autoStartOnUsb = prefs.getBoolean("auto_start_usb", d.autoStartOnUsb),
            autoStopOnUnplug = prefs.getBoolean("auto_stop_unplug", d.autoStopOnUnplug),
            autoStartOnBoot = prefs.getBoolean("auto_start_boot", d.autoStartOnBoot),
            webEnabled = prefs.getBoolean("web_enabled", d.webEnabled),
            webPort = prefs.getInt("web_port", d.webPort),
            emsEnabled = prefs.getBoolean("ems_enabled", d.emsEnabled),
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putString("callsign", s.callsign)
            .putInt("ssid", s.ssid)
            .putString("symbol_table", s.symbolTable.toString())
            .putString("symbol_code", s.symbolCode.toString())
            .putString("comment", s.comment)
            .putString("path", s.path)
            .putBoolean("beacon_enabled", s.beaconEnabled)
            .putString("beacon_mode", s.beaconMode.name)
            .putInt("fixed_interval_min", s.fixedIntervalMin)
            .putInt("sb_fast_speed", s.smartFastSpeedKmh)
            .putInt("sb_fast_rate", s.smartFastRateSec)
            .putInt("sb_slow_speed", s.smartSlowSpeedKmh)
            .putInt("sb_slow_rate", s.smartSlowRateMin)
            .putInt("sb_turn_angle", s.smartMinTurnAngle)
            .putInt("sb_turn_slope", s.smartTurnSlope)
            .putInt("sb_turn_time", s.smartMinTurnTimeSec)
            .putBoolean("use_fixed_pos", s.useFixedPosition)
            .putFloat("fixed_lat", s.fixedLat.toFloat())
            .putFloat("fixed_lon", s.fixedLon.toFloat())
            .putBoolean("include_altitude", s.includeAltitude)
            .putString("radio_link", s.radioLink.name)
            .putString("kiss_bt_address", s.kissBtAddress)
            .putString("kiss_bt_name", s.kissBtName)
            .putBoolean("kiss_bt_le", s.kissBtLe)
            .putString("kiss_host", s.kissHost)
            .putInt("kiss_port", s.kissPort)
            .putString("kiss_usb_id", s.kissUsbId)
            .putString("kiss_usb_name", s.kissUsbName)
            .putInt("kiss_usb_baud", s.kissUsbBaud)
            .putString("ptt_mode", s.pttMode.name)
            .putInt("gpio_pin", s.gpioPin)
            .putInt("tx_delay", s.txDelayMs)
            .putInt("tx_tail", s.txTailMs)
            .putFloat("tx_level", s.txLevel)
            .putInt("msg_retries", s.msgRetries)
            .putInt("msg_retry_interval", s.msgRetryIntervalSec)
            .putInt("station_retention_h", s.stationRetentionHours)
            .putBoolean("auto_start_open", s.autoStartOnOpen)
            .putBoolean("auto_start_usb", s.autoStartOnUsb)
            .putBoolean("auto_stop_unplug", s.autoStopOnUnplug)
            .putBoolean("auto_start_boot", s.autoStartOnBoot)
            .putBoolean("web_enabled", s.webEnabled)
            .putInt("web_port", s.webPort)
            .putBoolean("ems_enabled", s.emsEnabled)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: default
}
