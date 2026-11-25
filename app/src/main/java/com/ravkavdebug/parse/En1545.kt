package com.ravkavdebug.parse

/**
 * A tiny EN1545 bit-layout decoder that, unlike a normal parser, keeps every field's position:
 * each decoded field knows its bit offset, length, raw bits and value, so the debug view can
 * show exactly where on the record a value came from (and what's left over).
 */
object En1545 {

    /** How a raw integer is shown. The value itself is always kept. */
    enum class Kind {
        NUMBER, HEX, DATE, DATE_TIME, DATE_BCD, AGOROT, OPERATOR, EVENT_CODE, TARIFF, NETWORK,
        ROUTE, ID_NUMBER, FLAG,
    }

    sealed interface Field { val name: String }

    data class Num(
        override val name: String,
        val bits: Int,
        val kind: Kind = Kind.NUMBER,
        /** Personal data (ID number, birth date): masked when asked to. */
        val sensitive: Boolean = false,
    ) : Field

    /** EN1545 bitmap: [fields].size presence bits (field i present when bit i, from the LSB, is set). */
    data class Bitmap(override val name: String, val fields: List<Field>) : Field

    data class Group(override val name: String, val fields: List<Field>) : Field

    data class Decoded(
        val name: String,
        /** "Bitmap1/Group/Field" for nested fields. */
        val path: String,
        val depth: Int,
        val offset: Int,
        val bits: Int,
        val value: Long?,
        val rawBits: String,
        val present: Boolean,
        val kind: Kind,
        val sensitive: Boolean,
        /** Set by [describe] once all values are known. */
        var text: String = "",
        val isBitmap: Boolean = false,
        val isGroup: Boolean = false,
    )

    class Result(val fields: List<Decoded>, val endBit: Int, val totalBits: Int, val truncated: Boolean) {
        /** Values by field name (the last one wins; names are unique within each layout). */
        val values: Map<String, Long> = fields.filter { it.present && it.value != null && !it.isGroup }
            .associate { it.name to it.value!! }

        operator fun get(name: String): Long? = values[name]
        val leftoverBits get() = (totalBits - endBit).coerceAtLeast(0)
    }

    fun decode(layout: List<Field>, data: ByteArray): Result {
        val bits = Bits(data)
        val out = mutableListOf<Decoded>()
        var truncated = false

        fun walk(fields: List<Field>, start: Int, prefix: String, depth: Int): Int {
            var pos = start
            for (f in fields) {
                val path = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
                when (f) {
                    is Num -> {
                        val v = bits.get(pos, f.bits)
                        if (v == null) truncated = true
                        out += Decoded(f.name, path, depth, pos, f.bits, v, bits.bitString(pos, f.bits),
                            present = v != null, kind = f.kind, sensitive = f.sensitive)
                        pos += f.bits
                    }
                    is Group -> {
                        out += Decoded(f.name, path, depth, pos, 0, null, "", present = true, kind = Kind.NUMBER,
                            sensitive = false, isGroup = true)
                        val end = walk(f.fields, pos, path, depth + 1)
                        val i = out.indexOfLast { it.path == path && it.isGroup }
                        out[i] = out[i].copy(bits = end - pos)
                        pos = end
                    }
                    is Bitmap -> {
                        val n = f.fields.size
                        val mask = bits.get(pos, n)
                        if (mask == null) truncated = true
                        out += Decoded(f.name, path, depth, pos, n, mask, bits.bitString(pos, n), present = mask != null,
                            kind = Kind.HEX, sensitive = false, isBitmap = true)
                        pos += n
                        if (mask == null) continue
                        f.fields.forEachIndexed { i, sub ->
                            val subPath = "$path/${sub.name}"
                            if (mask and (1L shl i) != 0L) {
                                pos = walk(listOf(sub), pos, path, depth + 1)
                            } else {
                                out += Decoded(sub.name, subPath, depth + 1, -1, 0, null, "", present = false,
                                    kind = (sub as? Num)?.kind ?: Kind.NUMBER, sensitive = false,
                                    isGroup = sub is Group, isBitmap = sub is Bitmap)
                            }
                        }
                    }
                }
            }
            return pos
        }

        val end = walk(layout, 0, "", 0)
        return Result(out, minOf(end, bits.size), bits.size, truncated)
    }
}
