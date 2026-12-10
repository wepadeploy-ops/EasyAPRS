package com.easyaprs.ax25

/** AX.25 frame check sequence: CRC-16/X-25 (reflected CCITT polynomial, init 0xFFFF, final XOR 0xFFFF). */
object Crc16 {
    fun fcs(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8408 else crc ushr 1
            }
        }
        return crc.inv() and 0xFFFF
    }
}
