package com.easyaprs.aprs

enum class PacketType { POSITION, MIC_E, OBJECT, ITEM, MESSAGE, STATUS, WEATHER, TELEMETRY, OTHER }

data class Position(val lat: Double, val lon: Double)

data class AprsMessage(val addressee: String, val text: String, val id: String?, val kind: Kind) {
    enum class Kind { MESSAGE, ACK, REJ, BULLETIN }
}

data class AprsPacket(
    val source: String,
    val dest: String,
    val path: List<String>,
    val info: String,
    val type: PacketType,
    val position: Position? = null,
    val symbolTable: Char = '/',
    val symbolCode: Char = ' ',
    val comment: String = "",
    val courseDeg: Int? = null,
    val speedKnots: Double? = null,
    val altitudeFt: Int? = null,
    val message: AprsMessage? = null,
    val status: String? = null,
    val objectName: String? = null,
    val objectAlive: Boolean = true,
    val micEStatus: String? = null,
) {
    /** The name shown on the map: the object/item name for objects, otherwise the sender. */
    val displayName: String get() = objectName ?: source
}
