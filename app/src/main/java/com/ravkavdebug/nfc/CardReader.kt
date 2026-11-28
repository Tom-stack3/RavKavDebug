package com.ravkavdebug.nfc

import com.ravkavdebug.parse.Calypso
import com.ravkavdebug.parse.Calypso.FileSpec
import com.ravkavdebug.parse.hex
import com.ravkavdebug.parse.isAllZero

/** Sends one APDU, returns the response including SW1 SW2. Throws on I/O errors (card lost). */
fun interface Transport {
    fun transceive(command: ByteArray): ByteArray
}

class Exchange(
    val step: String,
    val command: ByteArray,
    val response: ByteArray?,
    val error: String?,
    val millis: Long,
    /** The response holds personal data (environment / ID file). */
    val sensitive: Boolean = false,
) {
    val sw: Int? get() = response?.takeIf { it.size >= 2 }?.let {
        ((it[it.size - 2].toInt() and 0xFF) shl 8) or (it[it.size - 1].toInt() and 0xFF)
    }
    val data: ByteArray get() = response?.let { if (it.size >= 2) it.copyOf(it.size - 2) else ByteArray(0) } ?: ByteArray(0)
    val ok get() = sw == 0x9000
    val statusText get() = error ?: sw?.let { "%04X %s".format(it, Calypso.swText(it)) } ?: "no response"
}

class Record(val number: Int, val data: ByteArray)

class FileRead(
    val spec: FileSpec,
    val records: List<Record>,
    /** Why reading stopped: "end of file", "file not found", a status word… */
    val stopReason: String,
    /** How the records were addressed: by SFI or after selecting the file by path. */
    val method: String,
    /** Response to SELECT FILE by path, if done. */
    val select: Exchange? = null,
) {
    val nonEmpty get() = records.filterNot { it.data.isAllZero() }
}

class TagInfo(
    val uid: ByteArray,
    val techs: List<String>,
    val historicalBytes: ByteArray?,
    val hiLayerResponse: ByteArray?,
    val nfcA: String?,
    val nfcB: String?,
    val maxTransceive: Int?,
    val extendedLength: Boolean?,
)

class CardDump(
    val tag: TagInfo,
    val time: java.time.Instant,
    val fci: ByteArray?,
    val cla: Int,
    val files: List<FileRead>,
    val sweep: List<FileRead>,
    val challenge: ByteArray?,
    val rt2Fci: ByteArray?,
    val log: List<Exchange>,
    /** Set when the read ended early (card moved away, not a Calypso card…). */
    val error: String?,
    /** What was asked for; a saved read replays with the same options. */
    val options: CardReader.Options = CardReader.Options(),
    /** Reads answered from the previous, interrupted tap instead of the card. */
    val reused: Int = 0,
    /** Probe: SELECT-by-occurrence responses walking the file directory (may be empty/rejected). */
    val enumeration: List<Exchange> = emptyList(),
    /** Probe: VERIFY-with-no-PIN response, reporting PIN tries left without using one. */
    val pinStatus: Exchange? = null,
) {
    fun file(content: Calypso.Content): List<FileRead> = files.filter { it.spec.content == content }
}

/**
 * Reads everything a Rav-Kav lets anyone read, without keys. Strictly read-only: SELECT,
 * READ RECORD and GET CHALLENGE only. It never opens a secure session (which would use up
 * one of the card's transaction counter steps) and never writes.
 */
class CardReader(
    private val t: Transport,
    private val options: Options = Options(),
    /** Called after every command with the number sent so far. */
    private val onProgress: (Int) -> Unit = {},
) {

    data class Options(
        /** Also try every other SFI (1–31) to find files not on the map. */
        val sweepSfis: Boolean = true,
        /** SELECT each known file by path to get its header (record size/count, access conditions). */
        val readHeaders: Boolean = true,
        /** GET CHALLENGE, whose first 3 bytes are the card's transaction counter. */
        val challenge: Boolean = true,
        /** Try to select the second Calypso application (RT2). */
        val rt2: Boolean = true,
        /** Extra read-only probes: file-directory enumeration and the PIN retry counter. */
        val probes: Boolean = true,
    )

    private val log = mutableListOf<Exchange>()
    private var cla = 0x00

    private fun send(step: String, cmd: ByteArray, sensitive: Boolean = false): Exchange {
        val start = System.nanoTime()
        val ex = try {
            Exchange(step, cmd, t.transceive(cmd), null, (System.nanoTime() - start) / 1_000_000, sensitive)
        } catch (e: Exception) {
            Exchange(step, cmd, null, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""),
                (System.nanoTime() - start) / 1_000_000, sensitive)
        }
        log += ex
        onProgress(log.size)
        if (ex.error != null) throw CardLost(ex.error)
        return ex
    }

    private class CardLost(msg: String) : Exception(msg)

    /** The file being read when the card went away, so its records so far still show. */
    private var partial: FileRead? = null

    fun read(tag: TagInfo, time: java.time.Instant = java.time.Instant.now()): CardDump {
        var fci: ByteArray? = null
        val files = mutableListOf<FileRead>()
        val sweep = mutableListOf<FileRead>()
        var challenge: ByteArray? = null
        var rt2: ByteArray? = null
        var enumeration: List<Exchange> = emptyList()
        var pinStatus: Exchange? = null
        var error: String? = null
        try {
            val sel = send("SELECT application 1TIC.ICA", Calypso.selectAid(Calypso.AID_TICKETING))
            if (!sel.ok) {
                error = "Not a Rav-Kav: selecting 1TIC.ICA gave ${sel.statusText}"
            } else {
                fci = sel.data
                detectCla()
                for (spec in Calypso.FILES) files += readFile(spec)
                // Reading MF-level files by path may have left the MF selected.
                send("SELECT application 1TIC.ICA again", Calypso.selectAid(Calypso.AID_TICKETING))
                if (options.sweepSfis) {
                    for (sfi in 1..31) if (sfi !in Calypso.KNOWN_SFIS) {
                        val spec = FileSpec("SFI %02X".format(sfi), sfi, emptyList(), 16, Calypso.Content.UNKNOWN,
                            "Not on the known file map.")
                        val r = readBySfi(spec, le = 0x00)
                        if (r.records.isNotEmpty() || !r.stopReason.startsWith("6A82")) sweep += r
                    }
                }
                if (options.challenge) {
                    val c = send("GET CHALLENGE (transaction counter)", Calypso.getChallenge(cla))
                    if (c.ok) challenge = c.data
                }
                if (options.readHeaders) {
                    for (i in files.indices) files[i] = files[i].withHeader(selectHeader(files[i].spec))
                }
                if (options.rt2) {
                    val r = send("SELECT application 2TIC.ICA (RT2)", Calypso.selectAid(Calypso.AID_RT2))
                    if (r.ok) rt2 = r.data
                }
                if (options.probes) {
                    // Re-select the application (header reads left another EF current) so the walk
                    // and the PIN query run against the ticketing DF.
                    send("SELECT application 1TIC.ICA (before probes)", Calypso.selectAid(Calypso.AID_TICKETING))
                    enumeration = enumerateFiles()
                    pinStatus = send("VERIFY PIN, empty data (query tries left, uses none)", Calypso.verifyPinQuery(cla))
                }
            }
        } catch (e: CardLost) {
            partial?.let { p -> if (files.none { it.spec == p.spec }) files += p }
            error = "Lost the card mid-read (${e.message}). Showing what was read. Tap again: what's already read is kept and the rest is read."
        }
        return CardDump(tag, time, fci, cla, files, sweep, challenge, rt2, log.toList(), error, options,
            (t as? ResumingTransport)?.reused ?: 0, enumeration, pinStatus)
    }

    /**
     * Walks every EF the card is willing to list without a key (SELECT first, then next). Stops
     * at the first non-OK (no more files, or the command isn't supported), and also stops the
     * moment the card returns an EF it already returned — some cards accept the command but keep
     * handing back the same file instead of advancing, which would otherwise loop. The terminating
     * rejection is kept only when nothing was listed, so the report can say why the walk failed.
     */
    private fun enumerateFiles(): List<Exchange> {
        val out = mutableListOf<Exchange>()
        var ex = send("Enumerate files: SELECT first EF (P1=02)", Calypso.selectFirstEf(cla))
        var guard = 0
        while (ex.ok && guard++ < 32) {
            val repeat = out.any { it.data.contentEquals(ex.data) }
            out += ex
            if (repeat) break
            ex = send("Enumerate files: SELECT next EF (P1=02)", Calypso.selectNextEf(cla))
        }
        if (out.isEmpty()) out += ex
        return out
    }

    /** Calypso rev 1/2 cards want CLA 94; rev 3 accepts 00. Try 00 first, as Metrodroid does. */
    private fun detectCla() {
        val probe = send("Probe CLA 00 (READ RECORD env #1)", Calypso.readRecord(0x00, 1, 0x07, 0x1D), sensitive = true)
        if (probe.sw == 0x6E00 || probe.sw == 0x6D00) {
            send("Probe CLA 94 (READ RECORD env #1)", Calypso.readRecord(0x94, 1, 0x07, 0x1D), sensitive = true)
            cla = 0x94
        }
    }

    private fun readFile(spec: FileSpec): FileRead {
        val r = readBySfi(spec, le = 0x1D)
        // MF-level files may not be reachable by SFI from inside the application: select by path.
        if (r.records.isEmpty() && r.stopReason.startsWith("6A82") && spec.path.isNotEmpty()) {
            val sel = selectPath(spec)
            if (sel.ok) {
                val byPath = readCurrent(spec)
                return FileRead(spec, byPath.first, byPath.second, "SELECT by path, then READ RECORD (P2=04)", sel)
            }
        }
        return r
    }

    private fun readBySfi(spec: FileSpec, le: Int): FileRead {
        val records = mutableListOf<Record>()
        var stop = "read ${spec.maxRecords} records (the expected maximum)"
        for (n in 1..spec.maxRecords) {
            partial = FileRead(spec, records.toList(), "card lost while reading record $n",
                "READ RECORD by SFI (P2=%02X)".format((spec.sfi shl 3) or 4))
            var ex = send("READ RECORD ${spec.name} #$n (SFI %02X)".format(spec.sfi),
                Calypso.readRecord(cla, n, spec.sfi, le), spec.sensitive)
            val sw = ex.sw ?: 0
            if (sw shr 8 == 0x6C) {
                ex = send("READ RECORD ${spec.name} #$n, Le=%02X".format(sw and 0xFF),
                    Calypso.readRecord(cla, n, spec.sfi, sw and 0xFF), spec.sensitive)
            } else if (sw == 0x6700 && le != 0) {
                ex = send("READ RECORD ${spec.name} #$n, Le=00", Calypso.readRecord(cla, n, spec.sfi, 0), spec.sensitive)
            } else if (ex.ok && ex.data.isEmpty() && le == 0) {
                // Some cards answer Le=00 with 9000 and no data: ask for a full 29-byte record.
                ex = send("READ RECORD ${spec.name} #$n, Le=1D", Calypso.readRecord(cla, n, spec.sfi, 0x1D), spec.sensitive)
            }
            if (ex.ok) {
                records += Record(n, ex.data)
            } else {
                stop = if (ex.sw == 0x6A83) "end of file after ${n - 1} records" else ex.statusText
                break
            }
        }
        partial = null
        return FileRead(spec, records, stop, "READ RECORD by SFI (P2=%02X)".format((spec.sfi shl 3) or 4))
    }

    private fun readCurrent(spec: FileSpec): Pair<List<Record>, String> {
        val records = mutableListOf<Record>()
        for (n in 1..spec.maxRecords) {
            val ex = send("READ RECORD ${spec.name} #$n (current EF)", Calypso.readRecordCurrent(cla, n, 0x00), spec.sensitive)
            if (ex.ok) records += Record(n, ex.data)
            else return records to (if (ex.sw == 0x6A83) "end of file after ${n - 1} records" else ex.statusText)
        }
        return records to "read ${spec.maxRecords} records (the expected maximum)"
    }

    /** SELECT by path from the MF; falls back to walking MF → DF → EF by file id. */
    private fun selectPath(spec: FileSpec): Exchange {
        val direct = send("SELECT ${spec.name} by path ${spec.pathText}", Calypso.selectPath(cla, spec.path))
        if (direct.ok) return direct
        var last = send("SELECT MF 3F00", Calypso.selectFid(cla, 0x3F00))
        if (!last.ok) return direct
        for (fid in spec.path) {
            last = send("SELECT %04X (${spec.name})".format(fid), Calypso.selectFid(cla, fid))
            if (!last.ok) return last
        }
        return last
    }

    private fun selectHeader(spec: FileSpec): Exchange? =
        if (spec.path.isEmpty()) null else selectPath(spec)

    private fun FileRead.withHeader(sel: Exchange?) = FileRead(spec, records, stopReason, method, sel ?: select)
}

/** For logs: "00 A4 04 00 08 …". */
fun Exchange.commandHex() = command.hex()

/**
 * Resumes an interrupted read: READ RECORD by SFI commands that the previous tap already got an
 * answer to are answered from it, and everything else goes to the card. SELECTs always go to the
 * card, so the card's current file stays right. If the card's FCI differs from the previous
 * tap's (another card), nothing is reused.
 */
class ResumingTransport(private val card: Transport, previous: CardDump) : Transport {
    private val prevFci = previous.fci
    private val answers: Map<String, ByteArray> = previous.log
        .filter { it.response != null && it.ok && isSfiRead(it.command) }
        .associate { it.command.hex("") to it.response!! }
    private var sameCard: Boolean? = null
    var reused = 0
        private set

    override fun transceive(command: ByteArray): ByteArray {
        if (sameCard == true) answers[command.hex("")]?.let { reused++; return it }
        val r = card.transceive(command)
        if (sameCard == null && command.size > 1 && command[1] == 0xA4.toByte() && command[2] == 0x04.toByte()) {
            sameCard = prevFci != null && r.size >= 2 && r.copyOf(r.size - 2).contentEquals(prevFci)
        }
        return r
    }

    private fun isSfiRead(c: ByteArray) = c.size >= 4 && c[1] == 0xB2.toByte() &&
        (c[3].toInt() and 0x07) == 0x04 && (c[3].toInt() and 0xFF) shr 3 != 0
}
