package com.ravkavdebug.parse

/**
 * A tiny EN1545 bit-layout decoder that, unlike a normal parser, keeps every field's position:
 * each decoded field knows its bit offset, length, raw bits and value, so the debug view can
 * show exactly where on the record a value came from (and what's left over).
 */
object En1545 {

    /** How a raw integer is shown. The value itself is always kept. */
    enum class Kind {
        NUMBER, HEX, FLAG,
        DATE, DATE_INVERTED, DATE_TIME, DATE_BCD, COUNTRY_BCD,
        AGOROT, DEBIT, OPERATOR, COMPANY, PROFILE, ID_NUMBER,
        EVENT_CODE, EVENT_TYPE, LINE_TYPE, TARIFF, COUNTER_USE, TICKET_TYPE, NETWORK,
        ROUTE, ROUTE_SYSTEM, LOCATION, RAIL_STATION2, INTERCHANGE_AREA,
        DURATION, VALID_MONTHS, VALIDITY_TYPE, ZONES, CONTRACT_TYPE,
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

    /** [fields] are only on the record when bit [bit] of the earlier bitmap [bitmap] is clear. */
    data class IfClear(override val name: String, val bitmap: String, val bit: Long, val fields: List<Field>) : Field

    /**
     * A list of up to [max] typed entries: a [tag] field, then the fields for that type, until the
     * tag equals [end]. An unknown type stops decoding, since its length isn't known.
     */
    data class Repeat(override val name: String, val max: Int, val tag: Num, val end: Int, val cases: Map<Int, List<Field>>) : Field

    /** A field at a fixed bit [offset], whatever came before. Doesn't move the read position. */
    data class At(override val name: String, val offset: Int, val field: Num) : Field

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
        /** Set by the layout's describe step once all values are known. */
        var text: String = "",
        val isBitmap: Boolean = false,
        val isGroup: Boolean = false,
        /** Fixed text for markers (skipped blocks, list ends) instead of a described value. */
        val fixedText: String? = null,
        /** For a field the record ends inside: how many of its bits are on the record ([value] holds them). */
        val cutBits: Int = 0,
    )

    class Result(val fields: List<Decoded>, val endBit: Int, val totalBits: Int, val truncated: Boolean, val data: ByteArray) {
        /** Values by field name (the last one wins). */
        val values: Map<String, Long> = fields.filter { it.present && it.value != null && !it.isGroup }
            .associate { it.name to it.value!! }

        operator fun get(name: String): Long? = values[name]
        val leftoverBits get() = (totalBits - endBit).coerceAtLeast(0)
    }

    fun decode(layout: List<Field>, data: ByteArray): Result {
        val bits = Bits(data)
        val out = mutableListOf<Decoded>()
        val vals = mutableMapOf<String, Long>()
        var truncated = false

        fun num(f: Num, pos: Int, path: String, depth: Int) {
            val v = bits.get(pos, f.bits)
            if (v == null) truncated = true else vals[f.name] = v
            // The record ends inside this field: keep the bits that are there, as a value of their own.
            val fit = if (v == null) (bits.size - pos).coerceIn(0, f.bits) else 0
            val partial = if (fit > 0) bits.get(pos, fit) else null
            out += Decoded(f.name, path, depth, pos, f.bits, v ?: partial, bits.bitString(pos, f.bits),
                present = v != null, kind = f.kind, sensitive = f.sensitive, cutBits = fit)
        }

        fun marker(name: String, path: String, depth: Int, text: String, offset: Int = -1) {
            out += Decoded(name, path, depth, offset, 0, null, "", present = false, kind = Kind.NUMBER,
                sensitive = false, fixedText = text)
        }

        fun group(name: String, path: String, depth: Int, start: Int, body: () -> Int): Int {
            out += Decoded(name, path, depth, start, 0, null, "", present = true, kind = Kind.NUMBER,
                sensitive = false, isGroup = true)
            val i = out.lastIndex
            val end = body()
            out[i] = out[i].copy(bits = end - start)
            return end
        }

        fun walk(fields: List<Field>, start: Int, prefix: String, depth: Int): Int {
            var pos = start
            for (f in fields) {
                val path = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
                when (f) {
                    is Num -> { num(f, pos, path, depth); pos += f.bits }
                    is At -> num(f.field, f.offset, path, depth)
                    is Group -> pos = group(f.name, path, depth, pos) { walk(f.fields, pos, path, depth + 1) }
                    is IfClear -> {
                        val mask = vals[f.bitmap]
                        if (mask != null && mask and f.bit == 0L) pos = walk(f.fields, pos, prefix, depth)
                        else marker(f.name, path, depth, "not on the record: ${f.bitmap} bit 0x%X is set".format(f.bit))
                    }
                    is Repeat -> pos = group(f.name, path, depth, pos) {
                        var p = pos
                        for (i in 1..f.max) {
                            val itemPath = "$path/$i"
                            val tag = bits.get(p, f.tag.bits)
                            if (tag == null) { truncated = true; break }
                            num(f.tag, p, "$itemPath/${f.tag.name}", depth + 1)
                            p += f.tag.bits
                            if (tag.toInt() == f.end) break
                            val case = f.cases[tag.toInt()]
                            if (case == null) {
                                marker("(stop)", "$itemPath/(stop)", depth + 1, "unknown type $tag: its length isn't known, decoding stops here")
                                break
                            }
                            p = walk(case, p, itemPath, depth + 1)
                        }
                        p
                    }
                    is Bitmap -> {
                        val n = f.fields.size
                        val mask = bits.get(pos, n)
                        if (mask == null) truncated = true else vals[f.name] = mask
                        out += Decoded(f.name, path, depth, pos, n, mask, bits.bitString(pos, n), present = mask != null,
                            kind = Kind.HEX, sensitive = false, isBitmap = true)
                        pos += n
                        if (mask == null) continue
                        f.fields.forEachIndexed { i, sub ->
                            if (mask and (1L shl i) != 0L) {
                                pos = walk(listOf(sub), pos, path, depth + 1)
                            } else {
                                out += Decoded(sub.name, "$path/${sub.name}", depth + 1, -1, 0, null, "", present = false,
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
        return Result(out, minOf(end, bits.size), bits.size, truncated, data)
    }
}
