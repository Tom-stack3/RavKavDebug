package com.ravkavdebug.parse

/** One BER-TLV node. [children] is filled for constructed tags. */
class Tlv(val tag: Int, val tagHex: String, val value: ByteArray, val children: List<Tlv>) {
    val constructed get() = children.isNotEmpty()

    fun find(tag: Int): Tlv? {
        if (this.tag == tag) return this
        for (c in children) c.find(tag)?.let { return it }
        return null
    }

    companion object {
        /** Parses a BER-TLV sequence; stops quietly at the first malformed node. */
        fun parse(b: ByteArray, from: Int = 0, to: Int = b.size): List<Tlv> {
            val out = mutableListOf<Tlv>()
            var i = from
            while (i < to) {
                // 00 / FF padding between nodes
                if (b.u8(i) == 0x00 || b.u8(i) == 0xFF) { i++; continue }
                val tagStart = i
                val first = b.u8(i++)
                var tag = first
                if (first and 0x1F == 0x1F) {
                    do {
                        if (i >= to) return out
                        val n = b.u8(i++)
                        tag = (tag shl 8) or n
                    } while (n and 0x80 != 0)
                }
                val tagEnd = i
                if (i >= to) return out
                var len = b.u8(i++)
                if (len == 0x80) return out
                if (len > 0x80) {
                    val n = len and 0x7F
                    if (n > 3 || i + n > to) return out
                    len = 0
                    repeat(n) { len = (len shl 8) or b.u8(i++) }
                }
                if (i + len > to) return out
                val value = b.copyOfRange(i, i + len)
                val constructed = first and 0x20 != 0
                val kids = if (constructed) parse(value) else emptyList()
                out += Tlv(tag, b.copyOfRange(tagStart, tagEnd).hex(""), value, kids)
                i += len
            }
            return out
        }

        fun findIn(nodes: List<Tlv>, tag: Int): Tlv? {
            for (n in nodes) n.find(tag)?.let { return it }
            return null
        }
    }
}
