package com.ravkavdebug.parse

/** Calypso / ISO 7816-4 knowledge: status words, FCI, file headers, the card's file map. */
object Calypso {

    /** "1TIC.ICA": the Ticketing application ("RT") that Rav-Kav uses. */
    val AID_TICKETING = "1TIC.ICA".toByteArray(Charsets.US_ASCII)
    /** Second Calypso application (RT2), unused by Rav-Kav. Its exact AID is a guess. */
    val AID_RT2 = "2TIC.ICA".toByteArray(Charsets.US_ASCII)

    fun swText(sw: Int): String = when {
        sw == 0x9000 -> "OK"
        sw shr 8 == 0x61 -> "OK, ${sw and 0xFF} more bytes available"
        sw shr 8 == 0x6C -> "wrong Le: card has ${sw and 0xFF} bytes"
        sw shr 4 == 0x63C -> "PIN check: ${sw and 0xF} tries left" + if (sw and 0xF == 0) " (blocked)" else ""
        else -> when (sw) {
            0x6200 -> "warning: no information"
            0x6281 -> "warning: data may be corrupted"
            0x6282 -> "warning: end of file/record reached before Le bytes"
            0x6283 -> "warning: selected file invalidated"
            0x6400 -> "too many modifications in session"
            0x6581 -> "memory failure"
            0x6700 -> "wrong length"
            0x6981 -> "command incompatible with file structure"
            0x6982 -> "security status not satisfied (needs a secure session / key)"
            0x6983 -> "authentication method blocked"
            0x6985 -> "conditions of use not satisfied"
            0x6986 -> "command not allowed (no current EF)"
            0x6A81 -> "function not supported"
            0x6A82 -> "file not found"
            0x6A83 -> "record not found (past the last record)"
            0x6A86 -> "incorrect P1/P2"
            0x6A87 -> "Lc inconsistent with P1/P2"
            0x6B00 -> "wrong P1/P2"
            0x6D00 -> "instruction not supported"
            0x6E00 -> "class (CLA) not supported"
            0x6F00 -> "no precise diagnosis"
            else -> "unknown status"
        }
    }

    // ---- Commands (read-only: nothing here writes, opens a session or changes the card) ----

    fun selectAid(aid: ByteArray) = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) + aid + 0x00
    fun readRecord(cla: Int, record: Int, sfi: Int, le: Int) =
        byteArrayOf(cla.toByte(), 0xB2.toByte(), record.toByte(), ((sfi shl 3) or 0x04).toByte(), le.toByte())
    /** READ RECORD on the currently selected EF (P2 = 04). */
    fun readRecordCurrent(cla: Int, record: Int, le: Int) =
        byteArrayOf(cla.toByte(), 0xB2.toByte(), record.toByte(), 0x04, le.toByte())
    fun selectPath(cla: Int, path: List<Int>): ByteArray {
        val body = path.flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray()
        return byteArrayOf(cla.toByte(), 0xA4.toByte(), 0x08, 0x00, body.size.toByte()) + body + 0x00
    }
    fun selectFid(cla: Int, fid: Int) =
        byteArrayOf(cla.toByte(), 0xA4.toByte(), 0x00, 0x00, 0x02, (fid shr 8).toByte(), fid.toByte(), 0x00)
    /** GET CHALLENGE: 8 bytes, the first 3 being the card's transaction counter (article). */
    fun getChallenge(cla: Int) = byteArrayOf(cla.toByte(), 0x84.toByte(), 0x00, 0x00, 0x08)
    /**
     * SELECT an EF by occurrence under the current DF (ISO 7816-4): P1=02, P2 asks for the FCP
     * template of the first (04) or next (06) file. A read-only directory walk, to list files —
     * with their access conditions — that no SFI on the known map points at. Many Calypso rev 2
     * cards don't implement it and reject the first call; that rejection is itself informative.
     */
    fun selectFirstEf(cla: Int) = byteArrayOf(cla.toByte(), 0xA4.toByte(), 0x02, 0x04, 0x00)
    fun selectNextEf(cla: Int) = byteArrayOf(cla.toByte(), 0xA4.toByte(), 0x02, 0x06, 0x00)
    /**
     * VERIFY with an absent data field (ISO 7816-4 case 1, CLA INS P1 P2 only): asks the card how
     * many PIN tries remain (SW 63Cx) without sending a PIN or using up a try. P2=00 is the global
     * PIN. Rav-Kav's ID file (SFI 03) is PIN-to-read, so this reports the counter's state.
     */
    fun verifyPinQuery(cla: Int) = byteArrayOf(cla.toByte(), 0x20, 0x00, 0x00)

    // ---- Card file map -----------------------------------------------------------------------

    enum class Content { ENVIRONMENT, CONTRACTS, EVENTS, SPECIAL_EVENTS, CONTRACT_LIST, COUNTERS, SIM_COUNTER, ICC, ID, AID, FREE, UNKNOWN }

    data class FileSpec(
        val name: String,
        val sfi: Int,
        /** File ids from the MF, e.g. [0x2000, 0x2020]. */
        val path: List<Int>,
        val maxRecords: Int,
        val content: Content,
        val about: String,
        /** Access rights per the article's table for File Structure #1. Keys: 1 issuer, 2 load, 3 debit. The card's own header is shown next to it. */
        val rights: String? = null,
        val sensitive: Boolean = false,
    ) {
        val pathText get() = "/" + path.joinToString("/") { "%04X".format(it) }
    }

    val FILES: List<FileSpec> = listOf(
        FileSpec("Environment", 0x07, listOf(0x2000, 0x2001), 2, Content.ENVIRONMENT,
            "Card and holder: network, issue & expiry dates, pay method, birth date, ID number, profiles.",
            "read always · update: session, key ≤ 1 (issuer) · write: never", sensitive = true),
        FileSpec("Contracts", 0x09, listOf(0x2000, 0x2020), 8, Content.CONTRACTS,
            "One contract per record (stored value, passes, trip bundles).",
            "read always · update: session, key ≤ 2 (load) · write: session, key ≤ 3 (debit)"),
        FileSpec("Contracts 2", 0x06, listOf(0x2000, 0x2030), 4, Content.CONTRACTS,
            "Second contracts file (Metrodroid reads it; may not exist on Rav-Kav)."),
        FileSpec("Event log", 0x08, listOf(0x2000, 0x2010), 6, Content.EVENTS,
            "Last trips and loads, newest first; cyclic, oldest dropped.",
            "read always · update, write, append: session, key ≤ 3 (debit)"),
        FileSpec("Special events", 0x1D, listOf(0x2000, 0x2040), 4, Content.SPECIAL_EVENTS,
            "Unusual events, e.g. errors during a charge.",
            "read always · update: session, key ≤ 3 · write: never"),
        FileSpec("Contract list", 0x1E, listOf(0x2000, 0x2050), 1, Content.CONTRACT_LIST,
            "Which contracts are active, with priorities.",
            "read always · update: session, key ≤ 3 · write: never"),
        FileSpec("Counters", 0x19, listOf(0x2000, 0x2069), 1, Content.COUNTERS,
            "The one real counters file: 3 bytes per contract (trips left or agorot).",
            "read always · update: session, key ≤ 2 · decrease: session, key ≤ 3 (debit) · increase: session, key ≤ 2 (load)"),
        FileSpec("Counter 1 (simulated)", 0x0A, listOf(0x2000, 0x202A), 1, Content.SIM_COUNTER,
            "Calypso 1 compatibility view of counter 1."),
        FileSpec("Counter 2 (simulated)", 0x0B, listOf(0x2000, 0x202B), 1, Content.SIM_COUNTER,
            "Calypso 1 compatibility view of counter 2."),
        FileSpec("Counter 3 (simulated)", 0x0C, listOf(0x2000, 0x202C), 1, Content.SIM_COUNTER,
            "Calypso 1 compatibility view of counter 3."),
        FileSpec("Counter 4 (simulated)", 0x0D, listOf(0x2000, 0x202D), 1, Content.SIM_COUNTER,
            "Calypso 1 compatibility view of counter 4."),
        FileSpec("AID", 0x04, listOf(0x2000, 0x2004), 1, Content.AID,
            "The application's identifier, \"1TIC.ICA\"."),
        FileSpec("ICC", 0x02, listOf(0x0002), 1, Content.ICC,
            "Manufacturing data: serial number, manufacturer, country (format depends on the card model).",
            "read always"),
        FileSpec("ID", 0x03, listOf(0x0003), 1, Content.ID,
            "Personal data, PIN-protected; Rav-Kav seems not to use it.",
            "read: PIN", sensitive = true),
        FileSpec("Free", 0x05, listOf(0x2F10), 1, Content.FREE,
            "Free file. The article says anyone can write it; a real card's header says update and write need the debit key. Its header gives SFI 05.",
            "read always · update always · write always"),
        FileSpec("Unknown SFI 10", 0x10, emptyList(), 1, Content.UNKNOWN,
            "Not in the article or cardpeek. Found by the SFI sweep: one 29-byte record, all zero on the first card read. Answers Le=00 with no data."),
    )

    val KNOWN_SFIS: Set<Int> = FILES.map { it.sfi }.toSet()

    // ---- FCI of the application ----------------------------------------------------------

    data class AppInfo(
        val dfName: ByteArray?,
        val serial: ByteArray?,
        val startup: ByteArray?,
        val tlv: List<Tlv>,
    ) {
        /** The printed card number: the low 4 bytes of the 8-byte serial, as decimal (Metrodroid). */
        val cardNumber: Long? get() = serial?.takeIf { it.size >= 8 }?.uint(4, 4)
    }

    fun parseFci(data: ByteArray): AppInfo {
        val tlv = Tlv.parse(data)
        return AppInfo(
            dfName = Tlv.findIn(tlv, 0x84)?.value,
            serial = Tlv.findIn(tlv, 0xC7)?.value,
            startup = Tlv.findIn(tlv, 0x53)?.value,
            tlv = tlv,
        )
    }

    val TLV_NAMES = mapOf(
        0x6F to "FCI template",
        0x84 to "DF name (AID)",
        0xA5 to "FCI proprietary template",
        0xBF0C to "FCI issuer discretionary data",
        0xC7 to "Application serial number",
        0x53 to "Calypso startup information",
        0x85 to "Proprietary file information",
        0x62 to "FCP template",
    )

    /** The 7 startup bytes in the FCI (layout as in Calypso's Keyple). */
    fun startupFields(s: ByteArray): List<Pair<String, String>> {
        val names = listOf(
            "Session modifications buffer size indicator",
            "Platform (chip)",
            "Application type",
            "Application subtype",
            "Software issuer",
            "Software version",
            "Software revision",
        )
        val out = s.take(7).mapIndexed { i, b -> names[i] to "0x%02X".format(b.toInt() and 0xFF) }.toMutableList()
        if (s.size >= 3) {
            val t = s.u8(2)
            val features = buildList {
                if (t and 0x01 != 0) add("PIN")
                if (t and 0x02 != 0) add("stored value")
                if (t and 0x04 != 0) add("ratification on deselect")
                if (t and 0x08 != 0) add("Calypso rev 3 extended mode")
            }
            out[2] = out[2].first to out[2].second + " · features: " + (features.joinToString().ifEmpty { "none flagged" }) +
                " · " + when (t) {
                    in 0x00..0x1F -> "Calypso rev 2.x"
                    in 0x20..0x89 -> "Calypso rev 3.x"
                    else -> "revision unknown"
                }
        }
        if (s.size >= 5 && s.u8(4) == 0x07) out[4] = out[4].first to out[4].second + " · Calypso Networks Association"
        return out
    }

    // ---- SELECT FILE response (file header) ----------------------------------------------

    data class FileHeader(val fields: List<Pair<String, String>>, val records: Int?, val recordSize: Int?)

    /**
     * Proprietary file information (tag 85, or 62/85), Calypso rev 2 style: SFI, file type,
     * EF type, record size, record count, then access conditions and key indexes.
     * The bytes after offset 13 are shown raw.
     */
    fun parseFileHeader(resp: ByteArray): FileHeader? {
        val tlv = Tlv.parse(resp)
        val p = Tlv.findIn(tlv, 0x85)?.value ?: return null
        if (p.size < 5) return FileHeader(listOf("Proprietary info" to p.hex()), null, null)
        val type = when (p.u8(1)) { 0x01 -> "MF"; 0x02 -> "DF"; 0x04 -> "EF"; else -> "0x%02X".format(p.u8(1)) }
        val efType = when (p.u8(2)) {
            0x01 -> "binary"; 0x02 -> "linear records"; 0x04 -> "cyclic records"
            0x08 -> "simulated counters"; 0x09 -> "counters"; else -> "0x%02X".format(p.u8(2))
        }
        val f = mutableListOf(
            "SFI" to "0x%02X".format(p.u8(0)),
            "File type" to type,
            "EF type" to efType,
            "Record size" to "${p.u8(3)} bytes",
            "Records" to "${p.u8(4)}",
        )
        if (p.size >= 9) f += "Access conditions" to p.copyOfRange(5, 9).hex()
        if (p.size >= 13) f += "Key indexes" to p.copyOfRange(9, 13).hex()
        if (p.size >= 13) accessRights(p.u8(2), p.copyOfRange(5, 9), p.copyOfRange(9, 13)).forEach { f += it }
        if (p.size >= 14) f += "DF status" to "0x%02X".format(p.u8(13))
        if (p.size > 14) f += "Remaining bytes" to p.copyOfRange(14, p.size).hex()
        return FileHeader(f, p.u8(4), p.u8(3))
    }

    /** Key index → the key's role, as in the article: 1 issuer, 2 load, 3 debit. */
    private val KEY_ROLES = mapOf(1 to "issuer", 2 to "load", 3 to "debit")

    /**
     * The card's own access rights, one line per access group. Group names follow the Calypso
     * convention for the EF type (counters: read, update, decrease, increase). Values decoded:
     * 1F always, 00 never, 01 PIN, 12 secure session with that group's key. These four are the
     * ones Rav-Kav uses; each matched the article's table on a real card. Others show raw.
     */
    fun accessRights(efType: Int, ac: ByteArray, keys: ByteArray): List<Pair<String, String>> {
        val groups = if (efType == 0x08 || efType == 0x09) listOf("read", "update", "decrease", "increase")
            else listOf("read", "update / append", "write", "group 3")
        return groups.mapIndexed { i, g ->
            val key = keys.u8(i)
            val who = when (ac.u8(i)) {
                0x1F -> "always"
                0x00 -> "never"
                0x01 -> "PIN"
                0x12 -> "secure session, key $key" + (KEY_ROLES[key]?.let { " ($it)" } ?: "")
                else -> "AC 0x%02X, key %d (meaning not known)".format(ac.u8(i), key)
            }
            "  $g" to who
        }
    }

    // ---- Historical bytes ----------------------------------------------------------------

    /**
     * Calypso historical bytes, e.g. "80 5A 0A 07 06 20 04 2C 02 73 BF DA 82 90 00":
     * category 80, compact-TLV 5A with 10 bytes: chip, application type, file structure,
     * software issuer, ROM version, EEPROM version, low 4 bytes of the serial; then 82 90 00.
     * Byte meanings per the Digital Whisper article.
     */
    fun parseHistorical(h: ByteArray): List<Pair<String, String>> {
        if (h.isEmpty()) return emptyList()
        val i = (0 until h.size - 1).firstOrNull { h.u8(it) == 0x5A || (h.u8(it) shr 4 == 5 && h.u8(it) and 0xF >= 10) }
            ?: return listOf("Raw" to h.hex())
        val len = h.u8(i) and 0x0F
        if (i + 1 + len > h.size || len < 10) return listOf("Raw" to h.hex())
        val d = h.copyOfRange(i + 1, i + 1 + len)
        val chip = when (d.u8(0)) { 0x0A -> "ST16RF52 (as reported)"; else -> "?" }
        return listOf(
            "Chip type" to "0x%02X · %s".format(d.u8(0), chip),
            "Application type" to "0x%02X".format(d.u8(1)),
            "File structure" to "0x%02X".format(d.u8(2)),
            "Software issuer" to "0x%02X".format(d.u8(3)),
            "ROM version" to "0x%02X".format(d.u8(4)),
            "EEPROM version" to "0x%02X".format(d.u8(5)),
            "Serial (low 4 bytes)" to "${d.copyOfRange(6, 10).hex()} = ${d.uint(6, 4)}",
        )
    }
}
