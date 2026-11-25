package com.ravkavdebug.parse

import com.ravkavdebug.nfc.CardDump
import com.ravkavdebug.nfc.FileRead
import com.ravkavdebug.parse.Calypso.Content
import java.time.format.DateTimeFormatter

class Row(
    val label: String,
    val value: String,
    val sensitive: Boolean = false,
    val mono: Boolean = false,
    /** A secondary line, e.g. raw bits. */
    val detail: String? = null,
    val dim: Boolean = false,
)

class Block(
    val title: String,
    val subtitle: String? = null,
    val rows: List<Row> = emptyList(),
    val hex: String? = null,
    val hexSensitive: Boolean = false,
    val note: String? = null,
)

class Page(val title: String, val blocks: List<Block>)

/** Everything the app shows, built from one [CardDump]. The UI and the text export both use it. */
object Report {
    const val MASK = "•••• hidden"

    // ---- Decoding the dump -------------------------------------------------------------------

    class Contract(val index: Int, val record: Int, val file: String, val decoded: En1545.Result, val counter: Long?)
    class Event(val record: Int, val file: String, val decoded: En1545.Result)

    class Decoded(
        val app: Calypso.AppInfo?,
        val environment: List<Pair<Int, En1545.Result>>,
        val contracts: List<Contract>,
        val events: List<Event>,
        val specialEvents: List<Event>,
        val counters: List<Long>,
        val counterSource: String?,
    ) {
        val env get() = environment.firstOrNull()?.second
    }

    fun decode(d: CardDump): Decoded {
        val env = d.file(Content.ENVIRONMENT).flatMap { f -> f.records.map { it.number to RavKav.describe(En1545.decode(RavKav.ENVIRONMENT, it.data)) } }

        val counterFile = d.file(Content.COUNTERS).firstOrNull()?.records?.firstOrNull()?.data
        val counters: List<Long>
        val counterSource: String?
        if (counterFile != null) {
            counters = (0 until counterFile.size / 3).map { counterFile.uint(it * 3, 3) }
            counterSource = "Counters file (SFI 19), 3 bytes each"
        } else {
            val sims = d.file(Content.SIM_COUNTER).map { f -> f.records.firstOrNull()?.data?.takeIf { it.size >= 3 }?.uint(0, 3) }
            counters = sims.map { it ?: 0L }
            counterSource = if (sims.any { it != null }) "Simulated counter files (SFI 0A–0D)" else null
        }

        var index = 0
        val contracts = d.file(Content.CONTRACTS).flatMap { f ->
            f.records.map { r ->
                index++
                Contract(index, r.number, f.spec.name, RavKav.describe(En1545.decode(RavKav.CONTRACT, r.data)),
                    counters.getOrNull(index - 1))
            }
        }
        fun events(c: Content) = d.file(c).flatMap { f ->
            f.records.filterNot { it.data.isAllZero() }.map { Event(it.number, f.spec.name, RavKav.describe(En1545.decode(RavKav.EVENT, it.data))) }
        }
        return Decoded(d.fci?.let(Calypso::parseFci), env, contracts, events(Content.EVENTS), events(Content.SPECIAL_EVENTS),
            counters, counterSource)
    }

    // ---- Pages --------------------------------------------------------------------------------

    fun pages(d: CardDump): List<Page> {
        val x = decode(d)
        return listOf(summary(d, x), decodedPage(x), filesPage(d, x))
    }

    private val timeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    private fun summary(d: CardDump, x: Decoded): Page {
        val blocks = mutableListOf<Block>()
        d.error?.let { blocks += Block("Read problem", note = it) }

        val env = x.env
        val card = mutableListOf<Row>()
        x.app?.cardNumber?.let { card += Row("Card number", it.toString(), mono = true) }
        x.app?.serial?.let { card += Row("Application serial", it.hex(), mono = true) }
        if (env != null) {
            env["EnvNetworkId"]?.let { card += Row("Network", RavKav.network(it)) }
            env["EnvApplicationIssueDate"]?.let { card += Row("Issued", RavKav.date(it) ?: "—") }
            env["EnvApplicationValidityEndDate"]?.let { card += Row("Valid until", RavKav.date(it) ?: "—") }
            val id = env["HolderIdNumber"]
            card += Row("Card type", if (id == null || id == 0L) "Anonymous" else "Personal")
            if (id != null && id != 0L) card += Row("Holder ID number", id.toString(), sensitive = true, mono = true)
            env["HolderBirthDate"]?.let { b -> RavKav.bcdDate(b)?.let { card += Row("Holder birth date", it, sensitive = true) } }
            env["PayMethod"]?.let { card += Row("Pay method code", it.toString()) }
        }
        d.challenge?.takeIf { it.size >= 3 }?.let {
            card += Row("Transaction counter", "${it.uint(0, 3)}", detail = "Secure sessions left before the card locks; drops by 1 on every Open Secure Session (first 3 bytes of GET CHALLENGE).")
        }
        card += Row("Read at", d.time.atZone(RavKav.Zone).format(timeFmt))
        blocks += Block("Card", rows = card)

        // Balance and contracts
        val contractRows = x.contracts.filterNot { it.decoded.fields.all { f -> f.value == 0L || f.value == null } }.map { c ->
            val r = c.decoded
            val tariff = r["ContractTariff"] ?: 0
            val use = RavKav.tariffUse(tariff)
            val counter = c.counter
            val what = when {
                counter == null -> "no counter"
                use == 3 -> "balance ${RavKav.agorot(counter)}"
                use == 2 -> "$counter trips left"
                else -> "counter $counter"
            }
            val from = r["ContractStartDate"]?.let(RavKav::date)
            val to = r["ContractEndDate"]?.let(RavKav::date)
            Row("Contract ${c.index}  (${c.file} #${c.record})",
                "$what · ${RavKav.TARIFF_USE[use]?.substringBefore(" (") ?: "tariff $tariff"}",
                detail = listOfNotNull(
                    r["ContractProvider"]?.let { "operator $it · ${RavKav.operator(it)}" },
                    "tariff $tariff",
                    from?.let { "from $it" }, to?.let { "until $it" },
                    r["ContractSaleDate"]?.let(RavKav::date)?.let { "sold $it" },
                    r["ContractSaleDevice"]?.takeIf { it != 0L }?.let { "device $it" },
                ).joinToString(" · "))
        }
        val balance = x.contracts.filter { RavKav.tariffUse(it.decoded["ContractTariff"] ?: 0) == 3 }.mapNotNull { it.counter }.sum()
        blocks += Block("Contracts", subtitle = if (balance > 0) "Stored value: ${RavKav.agorot(balance)}" else null,
            rows = contractRows.ifEmpty { listOf(Row("—", "No contracts on the card", dim = true)) })

        // Trips
        blocks += Block("Trips and loads", subtitle = "Newest first, as stored",
            rows = x.events.sortedByDescending { it.decoded["EventDateTime"] ?: 0 }.map { eventRow(it) }
                .ifEmpty { listOf(Row("—", "No events", dim = true)) })
        if (x.specialEvents.isNotEmpty()) blocks += Block("Special events", rows = x.specialEvents.map { eventRow(it) },
            note = "Decoded with the event layout; the special-events layout may differ.")
        return Page("Summary", blocks)
    }

    private fun eventRow(e: Event): Row {
        val r = e.decoded
        val code = r["EventCode"] ?: 0
        val type = (code and 0xF).toInt()
        val transport = (code shr 4).toInt()
        val op = r["EventServiceProvider"]
        val opName = if (type == 13 && op?.toInt() == RavKav.TOPUP_APP_PROVIDER) "Rav-Kav top-up app" else op?.let(RavKav::operator)
        val route = r["EventRouteNumber"]?.takeIf { it != 0L }?.let { if (op?.toInt() == RavKav.EGGED) it % 1000 else it }
        val title = listOfNotNull(
            RavKav.TRANSPORT[transport] ?: "transport $transport",
            route?.let { "line $it" },
        ).joinToString(" ")
        return Row(
            r["EventDateTime"]?.let(RavKav::dateTime) ?: "no time",
            "$title · ${RavKav.EVENT_TYPES[type] ?: "type $type"}",
            detail = listOfNotNull(
                opName?.let { "operator $op · $it" },
                r["EventPriceAmount"]?.let { "price ${RavKav.agorot(it)}" },
                r["EventLocationId"]?.takeIf { it != 0L }?.let { "location $it (likely the GTFS stop code)" },
                r["EventVehicleId"]?.takeIf { it != 0L }?.let { "vehicle $it" },
                r["EventContractPointer"]?.let { "contract $it" },
                r["EventTransferFlag"]?.takeIf { it != 0L }?.let { "transfer" },
                r["EventFirstStampDateTime"]?.let(RavKav::dateTime)?.let { "first stamp $it" },
                "${e.file} #${e.record}",
            ).joinToString(" · "),
        )
    }

    private fun fieldRows(r: En1545.Result): List<Row> = r.fields.map { f ->
        val pos = if (f.offset >= 0) "@%3d +%-2d ".format(f.offset, f.bits) else "         "
        Row(
            "$pos${"  ".repeat(f.depth)}${f.name}",
            f.text,
            sensitive = f.sensitive,
            mono = true,
            detail = f.rawBits.takeIf { it.isNotEmpty() && !f.isGroup }?.let { "bits $it" },
            dim = !f.present,
        )
    } + leftover(r)

    private fun leftover(r: En1545.Result): List<Row> {
        val rows = mutableListOf<Row>()
        if (r.truncated) rows += Row("note", "Layout runs past the record: some fields cut off", dim = true)
        if (r.leftoverBits > 0) rows += Row("@%3d +%-2d leftover".format(r.endBit, r.leftoverBits),
            "${r.leftoverBits} bits after the last field", mono = true, dim = true)
        return rows
    }

    private fun decodedPage(x: Decoded): Page {
        val blocks = mutableListOf<Block>()
        x.environment.forEach { (n, r) ->
            blocks += Block("Environment #$n", subtitle = if (n == 1) "Ticketing environment and holder (layout: Metrodroid)"
                else "Second environment record, decoded with the same layout (it may not match)", rows = fieldRows(r))
        }
        x.contracts.forEach { c ->
            blocks += Block("Contract ${c.index} · ${c.file} #${c.record}",
                subtitle = c.counter?.let { "Counter ${c.index}: $it (0x%06X)".format(it) },
                rows = fieldRows(c.decoded))
        }
        if (x.counters.isNotEmpty()) blocks += Block("Counters", subtitle = x.counterSource,
            rows = x.counters.mapIndexed { i, v ->
                val c = x.contracts.firstOrNull { it.index == i + 1 }
                val use = c?.decoded?.get("ContractTariff")?.let(RavKav::tariffUse)
                Row("Counter ${i + 1}", "$v (0x%06X)".format(v) + when (use) {
                    3 -> " · ${RavKav.agorot(v)}"; 2 -> " · $v trips"; else -> ""
                }, mono = true, detail = c?.let { "contract ${it.index}" } ?: "no contract at this index")
            })
        x.events.forEach { e -> blocks += Block("Event · ${e.file} #${e.record}", rows = fieldRows(e.decoded)) }
        x.specialEvents.forEach { e -> blocks += Block("Special event #${e.record}",
            subtitle = "Decoded with the event layout (may not match)", rows = fieldRows(e.decoded)) }
        return Page("Decoded", blocks)
    }

    private fun filesPage(d: CardDump, x: Decoded): Page {
        val blocks = mutableListOf<Block>()

        // NFC tag
        val t = d.tag
        blocks += Block("NFC tag", rows = listOfNotNull(
            Row("UID", t.uid.hex().ifEmpty { "—" }, mono = true, detail = "Often random per tap on ISO 14443-B cards"),
            Row("Technologies", t.techs.joinToString { it.substringAfterLast('.') }),
            t.nfcA?.let { Row("NFC-A", it, mono = true) },
            t.nfcB?.let { Row("NFC-B", it, mono = true) },
            t.historicalBytes?.let { Row("Historical bytes (ATS)", it.hex(), mono = true) },
            t.hiLayerResponse?.let { Row("Higher-layer response (ATTRIB)", it.hex(), mono = true) },
            t.maxTransceive?.let { Row("Max transceive", "$it bytes") },
            t.extendedLength?.let { Row("Extended length APDUs", if (it) "yes" else "no") },
            Row("CLA used", "0x%02X".format(d.cla) + if (d.cla == 0x94) " (Calypso rev 1/2)" else " (ISO)"),
        ))
        (t.historicalBytes ?: t.hiLayerResponse)?.let { h ->
            val parsed = Calypso.parseHistorical(h)
            if (parsed.isNotEmpty()) blocks += Block("Calypso startup bytes (ATR)", rows = parsed.map { Row(it.first, it.second, mono = true) },
                note = "Meanings per the Digital Whisper article; CD21 cards in CD97 compatibility mode report CD97 values.")
        }

        // Application FCI
        d.fci?.let { fci ->
            val app = x.app
            blocks += Block("Application 1TIC.ICA · FCI", rows = tlvRows(app?.tlv ?: emptyList(), 0), hex = hexDump(fci))
            app?.startup?.let { s ->
                blocks += Block("Startup information (tag 53)", rows = Calypso.startupFields(s).map { Row(it.first, it.second, mono = true) },
                    note = "Byte names follow Calypso's Keyple library.")
            }
        }
        d.challenge?.let { c ->
            blocks += Block("GET CHALLENGE", rows = listOf(
                Row("Response", c.hex(), mono = true),
                Row("Transaction counter", if (c.size >= 3) "${c.uint(0, 3)} (0x${c.copyOfRange(0, 3).hex("")})" else "—", mono = true),
                Row("Random part", if (c.size > 3) c.copyOfRange(3, c.size).hex() else "—", mono = true),
            ))
        }

        // Files
        for (f in d.files) blocks += fileBlock(f)
        if (d.sweep.isNotEmpty()) for (f in d.sweep) blocks += fileBlock(f)
        else blocks += Block("SFI sweep", note = "No other SFI (1–31) answered.")

        d.rt2Fci?.let { blocks += Block("Application 2TIC.ICA (RT2) · FCI", rows = tlvRows(Tlv.parse(it), 0), hex = hexDump(it)) }
        return Page("Files", blocks)
    }

    private fun fileBlock(f: FileRead): Block {
        val s = f.spec
        val rows = mutableListOf<Row>()
        if (s.path.isNotEmpty()) rows += Row("Path", s.pathText, mono = true)
        rows += Row("SFI", "0x%02X".format(s.sfi), mono = true)
        rows += Row("About", s.about)
        s.rights?.let { rows += Row("Access (per article)", it) }
        rows += Row("Read", "${f.records.size} records · ${f.nonEmpty.size} non-empty · ${f.method}")
        rows += Row("Stopped", f.stopReason, dim = true)
        f.select?.let { sel ->
            rows += Row("SELECT by path", sel.statusText, mono = true)
            if (sel.ok) Calypso.parseFileHeader(sel.data)?.fields?.forEach { rows += Row("  " + it.first, it.second, mono = true) }
                ?: run { if (sel.data.isNotEmpty()) rows += Row("  Response", sel.data.hex(), mono = true) }
        }
        val hex = f.records.joinToString("\n\n") { r ->
            "Record ${r.number} (${r.data.size} bytes)${if (r.data.isAllZero()) " · all zero" else ""}\n${hexDump(r.data)}"
        }.ifEmpty { null }
        return Block("${s.name}", subtitle = if (f.records.isEmpty()) "nothing read" else null, rows = rows,
            hex = hex, hexSensitive = s.sensitive)
    }

    private fun tlvRows(nodes: List<Tlv>, depth: Int): List<Row> = nodes.flatMap { n ->
        val name = Calypso.TLV_NAMES[n.tag] ?: "tag"
        val value = when {
            n.constructed -> "${n.value.size} bytes"
            n.tag == 0x84 -> "${n.value.hex()}  \"${String(n.value, Charsets.US_ASCII).filter { it.code in 0x20..0x7E }}\""
            n.tag == 0xC7 && n.value.size >= 8 -> "${n.value.hex()}  → card number ${n.value.uint(4, 4)}"
            else -> n.value.hex()
        }
        listOf(Row("${"  ".repeat(depth)}${n.tagHex} $name", value, mono = true)) + tlvRows(n.children, depth + 1)
    }

    // ---- Text export ------------------------------------------------------------------------

    fun text(d: CardDump, mask: Boolean): String = buildString {
        appendLine("Rav-Kav debug dump · ${d.time.atZone(RavKav.Zone).format(timeFmt)} (Israel time)")
        if (mask) appendLine("Personal data (ID number, birth date, environment/ID records) is hidden.")
        for (p in pages(d)) {
            appendLine()
            appendLine("==================== ${p.title.uppercase()} ====================")
            for (b in p.blocks) {
                appendLine()
                appendLine("## ${b.title}" + (b.subtitle?.let { " — $it" } ?: ""))
                b.note?.let { appendLine("   ($it)") }
                for (r in b.rows) {
                    val v = if (mask && r.sensitive) MASK else r.value
                    appendLine("${r.label}: $v")
                    r.detail?.let { if (!(mask && r.sensitive)) appendLine("      $it") }
                }
                b.hex?.let { appendLine(if (mask && b.hexSensitive) "[raw records hidden]" else it) }
            }
        }
        appendLine()
        appendLine("==================== APDU LOG ====================")
        d.log.forEachIndexed { i, e ->
            appendLine()
            appendLine("#${i + 1} ${e.step} (${e.millis} ms)")
            appendLine(">> ${e.command.hex()}")
            val resp = e.response
            when {
                resp == null -> appendLine("!! ${e.error}")
                mask && e.sensitive && e.data.isNotEmpty() -> appendLine("<< [${e.data.size} bytes hidden] ${e.statusText}")
                else -> appendLine("<< ${resp.hex()}  ·  ${e.statusText}")
            }
        }
    }
}
