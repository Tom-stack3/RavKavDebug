package com.ravkavdebug.parse

fun ByteArray.hex(sep: String = " "): String = joinToString(sep) { "%02X".format(it.toInt() and 0xFF) }

fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF

/** Big-endian unsigned integer from [len] bytes at [off]. */
fun ByteArray.uint(off: Int, len: Int): Long {
    var v = 0L
    for (i in off until off + len) v = (v shl 8) or (this[i].toLong() and 0xFF)
    return v
}

fun ByteArray.isAllZero(): Boolean = all { it.toInt() == 0 }

fun hexToBytes(s: String): ByteArray {
    val clean = s.filter { it.isLetterOrDigit() }
    require(clean.length % 2 == 0) { "odd hex length" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** Classic 16-bytes-per-line dump: offset, hex, ASCII. */
fun hexDump(b: ByteArray): String = buildString {
    for (off in b.indices step 16) {
        val chunk = b.copyOfRange(off, minOf(off + 16, b.size))
        append("%04X  ".format(off))
        append(chunk.hex().padEnd(16 * 3 - 1))
        append("  ")
        chunk.forEach { val c = it.toInt() and 0xFF; append(if (c in 0x20..0x7E) c.toChar() else '.') }
        if (off + 16 < b.size) append('\n')
    }
}

/** MSB-first bit reader, the order EN1545 / Calypso data is packed in. */
class Bits(private val data: ByteArray) {
    val size: Int get() = data.size * 8

    /** [len] bits (≤ 63) from bit [offset], or null if that runs past the end. */
    fun get(offset: Int, len: Int): Long? {
        if (offset < 0 || len < 0 || len > 63 || offset + len > size) return null
        var v = 0L
        for (i in 0 until len) {
            val b = offset + i
            val bit = (data[b ushr 3].toInt() shr (7 - (b and 7))) and 1
            v = (v shl 1) or bit.toLong()
        }
        return v
    }

    /** "0101 1100 …" for showing a field's raw bits. */
    fun bitString(offset: Int, len: Int): String = buildString {
        for (i in 0 until len) {
            val b = offset + i
            if (b >= size) break
            if (i > 0 && i % 4 == 0) append(' ')
            append((data[b ushr 3].toInt() shr (7 - (b and 7))) and 1)
        }
    }
}
