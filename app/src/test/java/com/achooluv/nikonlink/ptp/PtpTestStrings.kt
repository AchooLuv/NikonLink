package com.achooluv.nikonlink.ptp

/** Decodes a null-terminated UTF-16LE string at [off]; returns text and bytes used. */
internal fun decodeUtf16z(buf: ByteArray, off: Int): Pair<String, Int> {
    val sb = StringBuilder()
    var i = off
    while (i + 1 < buf.size) {
        val code = Le.u16(buf, i)
        i += 2
        if (code == 0) break
        sb.append(code.toChar())
    }
    return sb.toString() to (i - off)
}

/** Encodes a PTP string (u8 count incl. terminator, UTF-16LE units). */
internal fun encodePtpString(s: String): ByteArray {
    if (s.isEmpty()) return byteArrayOf(0)
    val units = s.take(254)
    val bytes = ByteArray(1 + (units.length + 1) * 2)
    bytes[0] = (units.length + 1).toByte()
    var i = 1
    for (ch in units) {
        bytes[i++] = (ch.code and 0xFF).toByte()
        bytes[i++] = ((ch.code ushr 8) and 0xFF).toByte()
    }
    bytes[i] = 0
    bytes[i + 1] = 0
    return bytes
}
