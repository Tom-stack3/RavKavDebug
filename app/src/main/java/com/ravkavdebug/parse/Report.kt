package com.ravkavdebug.parse

import com.ravkavdebug.nfc.CardDump
import com.ravkavdebug.nfc.Exchange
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
        val layout: Layout,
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

    fun decode(d: CardDump, layout: Layout = Layout.CARDPEEK): Decoded {
        val env = d.file(Content.ENVIRONMENT).flatMap { f ->
            f.records.filterNot { it.data.isAllZero() }.map { it.number to RavKav.describe(En1545.decode(RavKav.environment(layout), it.data)) }
        }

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
                Contract(index, r.number, f.spec.name, RavKav.describe(En1545.decode(RavKav.contract(layout), r.data)),
                    counters.getOrNull(index - 1))
            }
        }
        fun events(c: Content) = d.file(c).flatMap { f ->
            f.records.filterNot { it.data.isAllZero() }.map { Event(it.number, f.spec.name, RavKav.describe(En1545.decode(RavKav.event(layout), it.data))) }
        }
        return Decoded(layout, d.fci?.let(Calypso::parseFci), env, contracts, events(Content.EVENTS), events(Content.SPECIAL_EVENTS),
            counters, counterSource)
    }

    // ---- Layout-independent accessors ---------------------------------------------------------

    /** 2 = trips, 3 = money (agorot). */
    private fun counterUse(r: En1545.Result): Int? = r["ContractCounterUse"]?.toInt() ?: r["ContractTariff"]?.let(RavKav::tariffUse)
    private fun ettA(r: En1545.Result): Long? = r["ContractTicketType"] ?: r["ContractTariff"]?.and(0x3F)
    private fun isMoney(r: En1545.Result) = counterUse(r) == 3 || ettA(r) == 6L
    private fun isTrips(r: En1545.Result) = counterUse(r) == 2 || ettA(r) in setOf(1L, 7L)
    private fun startDate(x: Decoded, r: En1545.Result): String? = r["ContractStartDate"]?.let {
        if (x.layout == Layout.CARDPEEK) RavKav.invertedDate(it) else RavKav.date(it)
    }
    private fun eventType(r: En1545.Result): Long? = r["EventType"] ?: r["EventCode"]?.and(0xF)
    private fun transport(r: En1545.Result): String? =
        r["EventLineType"]?.let(RavKav::lineType) ?: r["EventCode"]?.let { RavKav.transportMd(it shr 4) }

    // ---- Pages --------------------------------------------------------------------------------

    fun pages(d: CardDump, layout: Layout = Layout.CARDPEEK): List<Page> {
        val x = decode(d, layout)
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
            env["EnvIssuer"]?.let { card += Row("Issuer", "$it · ${RavKav.operator(it)}",
                detail = env["EnvCountry"]?.let { c -> "country %03X".format(c) + if (c == 0x376L) " · Israel" else "" }) }
            env["EnvIssuanceNumber"]?.let { card += Row("Issuance number", it.toString(), mono = true) }
            env["EnvApplicationIssueDate"]?.let { card += Row("Issued", RavKav.date(it) ?: "—") }
            env["EnvApplicationValidityEndDate"]?.let { card += Row("Valid until", RavKav.date(it) ?: "—") }
            val id = env["HolderIdNumber"]
            card += Row("Card type", if (id == null || id == 0L) "Anonymous" else "Personal")
            if (id != null && id != 0L) card += Row("Holder ID field", id.toString(), sensitive = true, mono = true,
                detail = if (RavKav.isValidIsraeliId(id)) "Valid Israeli ID check digit"
                    else "Not a valid Israeli ID (check digit fails): the card may not store the full ID number here")
            env["HolderBirthDate"]?.let { b -> RavKav.bcdDate(b)?.let { card += Row("Holder birth date", it, sensitive = true) } }
            env["HolderCompany"]?.takeIf { it != 0L }?.let {
                card += Row("Company", "$it · ${Lookup.get("COMPANIES", it)?.substringAfter("] - ") ?: "unknown"}", sensitive = true)
            }
            env["HolderCompanyId"]?.takeIf { it != 0L }?.let { card += Row("Company ID", it.toString(), sensitive = true, mono = true) }
            for (n in 1..2) env["HolderProfile$n"]?.let { p ->
                val until = env["HolderProfile${n}ValidUntil"]?.let(RavKav::date)
                if (p != 0L || until != null) card += Row("Profile $n", RavKav.profile(p) + (until?.let { " · until $it" } ?: ""), sensitive = true)
            }
            env["PayMethod"]?.let { card += Row("Pay method code", it.toString()) }
        }
        d.challenge?.takeIf { it.size >= 3 }?.let {
            card += Row("Transaction counter", "${it.uint(0, 3)}", detail = "Secure sessions left before the card locks; drops by 1 on every Open Secure Session (first 3 bytes of GET CHALLENGE).")
        }
        card += Row("Read at", d.time.atZone(RavKav.Zone).format(timeFmt))
        blocks += Block("Card", rows = card)

        val contractRows = x.contracts.filterNot { it.decoded.data.isAllZero() }.map { contractRow(x, it) }
        val balance = x.contracts.filter { isMoney(it.decoded) }.mapNotNull { it.counter }.sum()
        blocks += Block("Contracts", subtitle = if (balance > 0) "Stored value: ${RavKav.agorot(balance)}" else null,
            rows = contractRows.ifEmpty { listOf(Row("—", "No contracts on the card", dim = true)) })

        journeys(x).takeIf { it.isNotEmpty() }?.let {
            blocks += Block("Journeys", subtitle = "Newest first", rows = it,
                note = "Events grouped by their first-stamp time: a later stamp that points back to an entry belongs to the same journey.")
        }
        blocks += Block("Trips and loads", subtitle = "Every event, newest first",
            rows = x.events.sortedByDescending { it.decoded["EventDateTime"] ?: 0 }.map { eventRow(x, it) }
                .ifEmpty { listOf(Row("—", "No events", dim = true)) })
        if (x.specialEvents.isNotEmpty()) blocks += Block("Special events", rows = x.specialEvents.map { eventRow(x, it) },
            note = "Same layout as events (cardpeek parses them identically).")
        return Page("Summary", blocks)
    }

    private fun contractRow(x: Decoded, c: Contract): Row {
        val r = c.decoded
        val counter = c.counter
        val what = when {
            counter == null -> "no counter"
            isMoney(r) -> "balance ${RavKav.agorot(counter)}"
            isTrips(r) -> "$counter trips left"
            else -> "counter $counter"
        }
        val desc = RavKav.contractDescription(ettA(r), r["ContractTicketTypeB"])
            ?: RavKav.TARIFF_USE[counterUse(r) ?: -1]?.substringBefore(" (") ?: "contract"
        val validity = buildList {
            startDate(x, r)?.let { add("from $it") }
            r["ContractEndDate"]?.let(RavKav::date)?.let { add("until $it") }
            r["ContractValidMonths"]?.let { add(when (it) { 1L -> "until month end"; 129L -> "until end of service day"; 0L -> "cancelled"; else -> "valid months $it" }) }
        }
        val locations = r.fields.filter { it.present && it.value != null && it.path.startsWith("ValidityLocations/") }.mapNotNull { f ->
            when (f.name) {
                "RouteId" -> "cluster ${f.value} ${Lookup.name("ROUTES", f.value!!) ?: ""}".trim()
                "SpatialZones" -> "zones ${RavKav.zones(f.value!!)}"
                "OriginStation" -> "from ${Lookup.get("RAIL_LOCATIONS2", f.value!!) ?: f.value}"
                "DestinationStation" -> "to ${Lookup.get("RAIL_LOCATIONS2", f.value!!) ?: f.value}"
                else -> null
            }
        }
        return Row(
            "Contract ${c.index}  (${c.file} #${c.record})",
            "$what · $desc",
            detail = listOfNotNull(
                r["ContractType"]?.let { "type $it: ${Lookup.get("CONTRACT_TYPES", it) ?: "unknown"}" },
                r["ContractProvider"]?.let { "operator $it · ${RavKav.operator(it)}" },
                r["ContractProfile"]?.let { "profile ${RavKav.profile(it)}" },
                validity.joinToString(" ").ifEmpty { null },
                r["ContractRestrictDuration"]?.takeIf { x.layout == Layout.CARDPEEK }?.let { "transfers for ${RavKav.durationMinutes(it, r["ContractRestrictCode"])} min" },
                locations.joinToString(", ").ifEmpty { null },
                r["ContractSaleDate"]?.let(RavKav::date)?.let { "sold $it" },
                r["ContractSaleDevice"]?.takeIf { it != 0L }?.let { "device $it" },
            ).joinToString(" · "),
        )
    }

    private fun eventRow(x: Decoded, e: Event): Row {
        val r = e.decoded
        val type = eventType(r) ?: 0
        val op = r["EventServiceProvider"]
        val opName = if (type == 13L && op?.toInt() == RavKav.TOPUP_APP_PROVIDER) "Rav-Kav top-up app" else op?.let(RavKav::operator)
        val route = r["EventRouteNumber"]?.takeIf { it != 0L }?.let { RavKav.publicLine(op, it) }
        val cpLine = if (x.layout == Layout.CARDPEEK) RavKav.cardpeekLine(r)?.third else null
        val title = listOfNotNull(transport(r), route?.let { "line $it" }).joinToString(" · ")
        val loc = place(r)?.let { "at $it" }
        val price = r["EventPriceAmount"]?.let { v ->
            val contract = r["EventContractPointer"] ?: 0
            if (x.layout == Layout.CARDPEEK && v in 1L..20L && type != 6L && contract in 1L..8L) "debit $v trip(s)" else "price ${RavKav.agorot(v)}"
        }
        return Row(
            r["EventDateTime"]?.let(RavKav::dateTime) ?: "no time",
            "$title · ${RavKav.eventType(type)}" + (RavKav.eventTypeNote(type)?.let { " (?)" } ?: ""),
            detail = listOfNotNull(
                opName?.let { "operator $op · $it" },
                route?.let { op?.let { o -> Lookup.route(o, it) } }?.let { "GTFS line: $it" },
                price,
                loc,
                r["EventVehicleId"]?.takeIf { it != 0L }?.let { "vehicle $it" },
                r["EventInterchangeArea"]?.let { "interchange ${Lookup.get("INTERCHANGE_AREAS", it) ?: it}" },
                r["EventContractPointer"]?.let { "contract $it" },
                r["EventTransferFlag"]?.takeIf { it != 0L }?.let { "transfer" },
                r["EventFirstStampDateTime"]?.takeIf { it != r["EventDateTime"] }?.let(RavKav::dateTime)?.let { "first stamp $it" },
                cpLine?.takeIf { it != route }?.let { "cardpeek's fixed-offset rule reads line $it" },
                "${e.file} #${e.record}",
            ).joinToString(" · "),
        )
    }

    /** "יהודית · תל אביב יפו (stop 20707)", or the rail station, or null. */
    private fun place(r: En1545.Result): String? {
        val op = r["EventServiceProvider"]
        return r["EventLocationId"]?.takeIf { it != 0L }?.let {
            if (op?.toInt() == RavKav.ISRAEL_RAILWAYS) "station ${Lookup.get("RAIL_LOCATIONS", it) ?: it}"
            else Lookup.stop(it)?.let { name -> "$name (stop $it)" } ?: "stop code $it"
        }
    }

    private fun clock(t: Long?): String = t?.let(RavKav::dateTime)?.substringAfter(' ') ?: "?"

    /**
     * Events grouped into journeys by first-stamp time (falls back to the event's own time), so an
     * entry and the later stamps that point back to it read as one trip: from, to, how long, paid.
     */
    fun journeys(x: Decoded): List<Row> {
        val groups = x.events.filter { it.decoded["EventDateTime"] != null }
            .groupBy { it.decoded["EventFirstStampDateTime"]?.takeIf { f -> f != 0L } ?: it.decoded["EventDateTime"]!! }
        return groups.entries.sortedByDescending { it.key }.map { (start, evs) ->
            val sorted = evs.sortedBy { it.decoded["EventDateTime"] }
            val first = sorted.first().decoded
            val last = sorted.last().decoded
            val op = first["EventServiceProvider"]
            val line = first["EventRouteNumber"]?.takeIf { it != 0L }?.let { RavKav.publicLine(op, it) }
            val from = place(first)
            val to = place(last)?.takeIf { last["EventLocationId"] != first["EventLocationId"] }
            val minutes = ((last["EventDateTime"] ?: start) - start) / 60
            val paid = sorted.mapNotNull { it.decoded["EventPriceAmount"] }.sum()
            Row(
                (RavKav.dateTime(start) ?: "?") + if (minutes > 0) " → ${clock(last["EventDateTime"])} ($minutes min)" else "",
                listOfNotNull(transport(first), line?.let { "line $it" }).joinToString(" · ") +
                    ": ${from ?: "?"}" + (to?.let { " → $it" } ?: "") + " · paid ${RavKav.agorot(paid)}",
                detail = sorted.joinToString("\n") { e ->
                    val r = e.decoded
                    val t = eventType(r) ?: 0
                    "${clock(r["EventDateTime"])} ${RavKav.eventType(t)}${if (RavKav.eventTypeNote(t) != null) " (type $t, meaning uncertain)" else ""}" +
                        " · ${place(r) ?: "no location"}" + (r["EventPriceAmount"]?.let { " · ${RavKav.agorot(it)}" } ?: "") +
                        " · ${e.file} #${e.record}"
                },
            )
        }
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
        if (r.leftoverBits > 0) {
            val tail = Bits(r.data)
            // Fixed-offset fields past the end (the contract authenticator at bit 224) aren't leftovers.
            val fixed = r.fields.filter { it.present && !it.isGroup && it.offset >= r.endBit }
                .map { it.offset until it.offset + it.bits }
            val free = (r.endBit until r.totalBits).filter { b -> fixed.none { b in it } }
            val nonZero = free.any { tail.get(it, 1) == 1L }
            val note = if (fixed.isEmpty()) "" else " (not counting ${fixed.sumOf { it.count() }} bits of fixed-offset fields)"
            rows += Row("@%3d +%-2d leftover".format(r.endBit, free.size),
                "${free.size} bits after the last field$note" + if (nonZero) " · NOT all zero" else " · all zero",
                mono = true, dim = !nonZero)
        }
        return rows
    }

    private fun decodedPage(x: Decoded): Page {
        val blocks = mutableListOf<Block>()
        blocks += Block("Layout: ${x.layout.label}", note = "Field layout from ${x.layout.source}. Switch layouts above to compare the same bits read the other way.")
        x.environment.forEach { (n, r) ->
            blocks += Block("Environment #$n", subtitle = "Ticketing environment and holder", rows = fieldRows(r))
        }
        x.contracts.filterNot { it.decoded.data.isAllZero() }.forEach { c ->
            blocks += Block("Contract ${c.index} · ${c.file} #${c.record}",
                subtitle = c.counter?.let { "Counter ${c.index}: $it (0x%06X)".format(it) },
                rows = fieldRows(c.decoded))
        }
        val empty = x.contracts.count { it.decoded.data.isAllZero() }
        if (empty > 0) blocks += Block("Empty contract records", note = "$empty all-zero records not shown here; see Files.")
        if (x.counters.isNotEmpty()) blocks += Block("Counters", subtitle = x.counterSource,
            rows = x.counters.mapIndexed { i, v ->
                val c = x.contracts.firstOrNull { it.index == i + 1 }?.takeUnless { it.decoded.data.isAllZero() }
                val money = c?.decoded?.let(::isMoney) == true
                val trips = c?.decoded?.let(::isTrips) == true
                Row("Counter ${i + 1}", "$v (0x%06X)".format(v) + when {
                    money -> " · ${RavKav.agorot(v)}"; trips -> " · $v trips"; else -> ""
                }, mono = true, detail = c?.let { "contract ${it.index}" } ?: "no contract at this index")
            })
        x.events.forEach { e -> blocks += Block("Event · ${e.file} #${e.record}", rows = fieldRows(e.decoded) + cardpeekLineRow(x, e)) }
        x.specialEvents.forEach { e -> blocks += Block("Special event #${e.record}", rows = fieldRows(e.decoded) + cardpeekLineRow(x, e)) }
        return Page("Decoded", blocks)
    }

    private fun cardpeekLineRow(x: Decoded, e: Event): List<Row> {
        if (x.layout != Layout.CARDPEEK) return emptyList()
        val (off, len, v) = RavKav.cardpeekLine(e.decoded) ?: return emptyList()
        return listOf(Row("@%3d +%-2d (derived) line".format(off, len), "$v · cardpeek's per-operator fixed-offset line rule", mono = true,
            detail = "bits ${Bits(e.decoded.data).bitString(off, len)}"))
    }

    private fun filesPage(d: CardDump, x: Decoded): Page {
        val blocks = mutableListOf<Block>()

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
            Row("CLA used", "0x%02X".format(d.cla) + if (d.cla == 0x94) " (Calypso rev 1/2; cardpeek and the article use 94)" else " (ISO)"),
        ))
        (t.historicalBytes ?: t.hiLayerResponse)?.let { h ->
            val parsed = Calypso.parseHistorical(h)
            if (parsed.isNotEmpty()) blocks += Block("Calypso startup bytes (ATR)", rows = parsed.map { Row(it.first, it.second, mono = true) },
                note = "Meanings per the Digital Whisper article; CD21 cards in CD97 compatibility mode report CD97 values.")
        }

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

        for (f in d.files) blocks += fileBlock(f)
        if (d.sweep.isNotEmpty()) for (f in d.sweep) blocks += fileBlock(f)
        else blocks += Block("SFI sweep", note = "No other SFI (1–31) answered.")

        d.rt2Fci?.let { blocks += Block("Application 2TIC.ICA (RT2) · FCI", rows = tlvRows(Tlv.parse(it), 0), hex = hexDump(it)) }
        blocks += probeBlocks(d)
        return Page("Files", blocks)
    }

    /** Read-only probes: file-directory enumeration and the PIN retry counter. */
    private fun probeBlocks(d: CardDump): List<Block> {
        val out = mutableListOf<Block>()
        if (d.enumeration.isNotEmpty()) {
            val oks = d.enumeration.filter { it.ok }
            val distinct = oks.distinctBy { it.data.hex("") }
            fun headerRows(ex: Exchange) = Calypso.parseFileHeader(ex.data)?.fields?.map { Row("  " + it.first, it.second, mono = true) }
                ?: listOf(Row("  Response", ex.data.hex(), mono = true))
            out += when {
                oks.isEmpty() -> Block("Probe · File directory walk", note =
                    "Listing files without a key is not supported here (first SELECT-by-occurrence → ${d.enumeration.first().statusText}). " +
                        "So the undocumented SFI 01 / SFI 10 files' access conditions can't be read without a secure session — not a hole, but worth noting.")
                distinct.size == 1 && oks.size > 1 -> Block("Probe · File directory walk", subtitle = "not usable on this card",
                    rows = headerRows(distinct.first()),
                    note = "The card answers SELECT-by-occurrence but keeps returning the same EF (the one shown) instead of advancing, so it can't walk the directory. The undocumented SFI 01 / SFI 10 files' access conditions therefore stay unknown without a secure session.")
                else -> Block("Probe · File directory walk", subtitle = "${distinct.size} files listed without a key",
                    rows = distinct.flatMapIndexed { i, ex ->
                        listOf(Row("File ${i + 1}", "FCP ${ex.data.size} bytes", mono = true)) + headerRows(ex)
                    },
                    note = "Every EF the card lists to an unauthenticated reader (SELECT by occurrence). Compare against the known file map above: a file here that isn't on the map is undocumented, and its access-condition bytes show whether it can be written without a key.")
            }
        }
        d.pinStatus?.let { p ->
            out += Block("Probe · PIN retry counter", rows = listOf(Row("VERIFY, no PIN sent", p.statusText, mono = true)),
                note = "Asks the PIN-protected ID file how many tries remain, without sending a PIN or using a try. " +
                    "63Cx = x tries left; 9000 = no PIN set / not required; 6A88 / 6D00 / 6700 / 6985 = the card doesn't answer this query.")
        }
        return out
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
        return Block(s.name, subtitle = if (f.records.isEmpty()) "nothing read" else null, rows = rows,
            hex = hex, hexSensitive = s.sensitive)
    }

    private fun tlvRows(nodes: List<Tlv>, depth: Int): List<Row> = nodes.flatMap { n ->
        val name = Calypso.TLV_NAMES[n.tag] ?: "tag"
        val value = when {
            n.constructed -> "${n.value.size} bytes"
            n.tag == 0x84 -> "${n.value.hex()}  \"${String(n.value, Charsets.US_ASCII).filter { it.code in 0x20..0x7E }}\""
            n.tag == 0xC7 && n.value.size >= 8 ->
                "${n.value.hex()}  → card number ${n.value.uint(4, 4)} (low 4 bytes, Metrodroid) · ${"%010d".format(n.value.uint(0, 8))} (all 8, cardpeek)"
            else -> n.value.hex()
        }
        listOf(Row("${"  ".repeat(depth)}${n.tagHex} $name", value, mono = true)) + tlvRows(n.children, depth + 1)
    }

    // ---- Text export ------------------------------------------------------------------------

    fun text(d: CardDump, mask: Boolean, layout: Layout = Layout.CARDPEEK): String = buildString {
        appendLine("Rav-Kav debug dump · ${d.time.atZone(RavKav.Zone).format(timeFmt)} (Israel time) · layout: ${layout.label}")
        if (mask) appendLine("Personal data (ID number, birth date, profiles, company, environment/ID records) is hidden.")
        for (p in pages(d, layout)) {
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
