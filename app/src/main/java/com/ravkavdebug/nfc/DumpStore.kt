package com.ravkavdebug.nfc

import com.ravkavdebug.parse.hex
import com.ravkavdebug.parse.hexToBytes
import java.io.File
import java.time.Instant

/**
 * Saves a read as its raw exchange log (".rkd" text), and rebuilds the full [CardDump] by
 * replaying that log through [CardReader]: the same code that read the card decides what each
 * answer means, so a saved read looks exactly like a live one, under any later app version.
 *
 * Format, one item per line, tab-separated:
 *   RAVKAV-DUMP 1
 *   time      <ISO instant>
 *   options   sweep headers challenge rt2 (1/0 each)
 *   tag.*     uid, techs, hist, hilayer, nfca, nfcb, max, ext   ("-" for none)
 *   x         step  command-hex  response-hex | !error  millis  sensitive(1/0)
 */
object DumpStore {
    private const val MAGIC = "RAVKAV-DUMP 1"

    fun write(d: CardDump): String = buildString {
        fun line(vararg parts: Any?) = appendLine(parts.joinToString("\t") { clean(it?.toString() ?: "-") })
        appendLine(MAGIC)
        line("time", d.time)
        val o = d.options
        line("options", listOf(o.sweepSfis, o.readHeaders, o.challenge, o.rt2).joinToString(" ") { if (it) "1" else "0" })
        val t = d.tag
        line("tag.uid", t.uid.hex(""))
        line("tag.techs", t.techs.joinToString(","))
        line("tag.hist", t.historicalBytes?.hex(""))
        line("tag.hilayer", t.hiLayerResponse?.hex(""))
        line("tag.nfca", t.nfcA)
        line("tag.nfcb", t.nfcB)
        line("tag.max", t.maxTransceive)
        line("tag.ext", t.extendedLength)
        for (e in d.log) line("x", e.step, e.command.hex(""), e.response?.hex("") ?: "!${e.error}", e.millis, if (e.sensitive) 1 else 0)
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').ifEmpty { "-" }

    fun read(text: String): CardDump {
        val lines = text.lines().filter { it.isNotBlank() }
        require(lines.firstOrNull() == MAGIC) { "Not a Rav-Kav dump" }
        val kv = mutableMapOf<String, String>()
        val log = mutableListOf<Exchange>()
        for (l in lines.drop(1)) {
            val p = l.split('\t')
            if (p[0] == "x" && p.size >= 6) {
                val resp = p[3]
                log += Exchange(p[1], hexToBytes(p[2]), if (resp.startsWith("!")) null else hexToBytes(resp),
                    if (resp.startsWith("!")) resp.drop(1) else null, p[4].toLongOrNull() ?: 0, p[5] == "1")
            } else if (p.size >= 2) kv[p[0]] = p[1]
        }
        fun v(k: String) = kv[k]?.takeUnless { it == "-" }
        val opt = (v("options") ?: "1 1 1 1").split(' ').map { it == "1" }
        val options = CardReader.Options(opt[0], opt[1], opt[2], opt.getOrElse(3) { true })
        val tag = TagInfo(
            uid = v("tag.uid")?.let(::hexToBytes) ?: ByteArray(0),
            techs = v("tag.techs")?.split(',') ?: emptyList(),
            historicalBytes = v("tag.hist")?.let(::hexToBytes),
            hiLayerResponse = v("tag.hilayer")?.let(::hexToBytes),
            nfcA = v("tag.nfca"), nfcB = v("tag.nfcb"),
            maxTransceive = v("tag.max")?.toIntOrNull(),
            extendedLength = v("tag.ext")?.toBooleanStrictOrNull(),
        )
        val time = v("time")?.let(Instant::parse) ?: Instant.EPOCH
        val replay = Replay(log)
        val replayed = CardReader(replay, options).read(tag, time)
        val missing = replay.missing.takeIf { it > 0 }?.let {
            "Saved by an older version of the app: $it command(s) this version sends weren't in the saved log, " +
                "so those answers show as 6F00."
        }
        // Keep the original log: real timings, and the error text of a lost card.
        return CardDump(tag, time, replayed.fci, replayed.cla, replayed.files, replayed.sweep, replayed.challenge,
            replayed.rt2Fci, log, listOfNotNull(replayed.error, missing).joinToString(" ").ifEmpty { null }, options,
            enumeration = replayed.enumeration, pinStatus = replayed.pinStatus)
    }

    /**
     * Answers each command with the logged response to the same command, in order, so a log
     * from an older app version (which read files in another order) still replays. A logged
     * error (card lost) is thrown again; a command that was never sent answers 6F00.
     */
    private class Replay(log: List<Exchange>) : Transport {
        private val queue = log.groupBy { it.command.hex("") }.mapValues { ArrayDeque(it.value) }
        var missing = 0
            private set

        override fun transceive(command: ByteArray): ByteArray {
            val e = queue[command.hex("")]?.removeFirstOrNull() ?: run { missing++; return byteArrayOf(0x6F, 0x00) }
            return e.response ?: throw java.io.IOException(e.error ?: "error")
        }
    }

    // ---- Files on the phone ----------------------------------------------------------------

    class Saved(val file: File, val time: Instant)

    fun save(dir: File, d: CardDump): File {
        dir.mkdirs()
        val f = File(dir, "${stamp(d.time)}.rkd")
        f.writeText(write(d))
        return f
    }

    fun list(dir: File): List<Saved> = (dir.listFiles { f -> f.name.endsWith(".rkd") } ?: emptyArray())
        .mapNotNull { f -> runCatching { Saved(f, f.useLines { ls -> ls.drop(1).first() }.split('\t')[1].let(Instant::parse)) }.getOrNull() }
        .sortedByDescending { it.time }

    fun load(f: File): CardDump = read(f.readText())

    fun stamp(t: Instant): String = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        .withZone(java.time.ZoneId.of("Asia/Jerusalem")).format(t)
}
