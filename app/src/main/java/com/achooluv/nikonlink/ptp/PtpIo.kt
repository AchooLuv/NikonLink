package com.achooluv.nikonlink.ptp

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** Little-endian helpers shared by the PTP/IP framing code. */
internal object Le {
    fun putU16(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    fun putU32(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    fun putU64(buf: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) {
            buf[off + i] = ((v ushr (8 * i)) and 0xFF).toByte()
        }
    }

    fun u16(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    fun u16(buf: ByteArray, off: Int, little: Boolean): Int =
        if (little) u16(buf, off)
        else ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

    fun u32(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)

    fun u32(buf: ByteArray, off: Int, little: Boolean): Int =
        if (little) u32(buf, off)
        else ((buf[off].toInt() and 0xFF) shl 24) or
            ((buf[off + 1].toInt() and 0xFF) shl 16) or
            ((buf[off + 2].toInt() and 0xFF) shl 8) or
            (buf[off + 3].toInt() and 0xFF)

    fun u64(buf: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) {
            v = (v shl 8) or (buf[off + i].toLong() and 0xFF)
        }
        return v
    }
}

/** Buffered little-endian reader over a PTP/IP socket stream. */
class LeInput(private val input: InputStream) {
    private val scratch = ByteArray(8)

    fun readFully(buf: ByteArray, off: Int, len: Int) {
        var read = 0
        while (read < len) {
            val n = input.read(buf, off + read, len - read)
            if (n < 0) throw EOFException("PTP/IP stream closed (wanted $len bytes, got $read)")
            read += n
        }
    }

    fun skip(len: Long) {
        var left = len
        while (left > 0) {
            val n = input.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
            if (n < 0) throw EOFException("PTP/IP stream closed while skipping")
            left -= n
        }
    }

    /**
     * Streams exactly [length] bytes into [out] through a fixed buffer, reporting
     * cumulative progress. Heap usage stays at one buffer regardless of file size.
     * Callers transferring many chunks can pass a reusable [buffer] to avoid
     * allocating 256 KiB per chunk.
     */
    fun copyTo(
        out: java.io.OutputStream,
        length: Int,
        buffer: ByteArray = ByteArray(256 * 1024),
    ): Long {
        var left = length
        var total = 0L
        while (left > 0) {
            val n = minOf(left, buffer.size)
            readFully(buffer, 0, n)
            out.write(buffer, 0, n)
            left -= n
            total += n
        }
        return total
    }

    fun u32(): Int {
        readFully(scratch, 0, 4)
        return Le.u32(scratch, 0)
    }


}

/** Reads/writes the 8-byte length+type prefix shared by every PTP/IP packet. */
internal object Frame {

    fun writePacket(out: OutputStream, type: Int, payload: ByteArray) {
        val header = ByteArray(Ptp.HEADER_SIZE)
        Le.putU32(header, 0, Ptp.HEADER_SIZE + payload.size)
        Le.putU32(header, 4, type)
        // Write header + payload in one stream write so TCP_NODELAY doesn't split
        // the PTP/IP header onto a separate segment (some EXPEED 6 stacks dislike this).
        val packet = ByteArray(header.size + payload.size)
        System.arraycopy(header, 0, packet, 0, header.size)
        if (payload.isNotEmpty()) System.arraycopy(payload, 0, packet, header.size, payload.size)
        out.write(packet)
        out.flush()
    }

    fun readHeader(input: LeInput): Pair<Int, Int> {
        val length = input.u32()
        val type = input.u32()
        if (length < Ptp.HEADER_SIZE) throw PtpLinkException("Invalid PTP/IP packet length $length")
        return type to (length - Ptp.HEADER_SIZE)
    }
}

/** Encodes a PTP/IP initiator name as UTF-16LE with a null terminator. */
internal fun encodeUtf16z(s: String): ByteArray {
    val bytes = ByteArray(s.length * 2 + 2)
    var i = 0
    for (ch in s) {
        bytes[i++] = (ch.code and 0xFF).toByte()
        bytes[i++] = ((ch.code ushr 8) and 0xFF).toByte()
    }
    bytes[i] = 0
    bytes[i + 1] = 0
    return bytes
}
