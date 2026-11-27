package com.ravkavdebug.parse

import com.ravkavdebug.parse.En1545.At
import com.ravkavdebug.parse.En1545.Bitmap
import com.ravkavdebug.parse.En1545.Field
import com.ravkavdebug.parse.En1545.Group
import com.ravkavdebug.parse.En1545.IfClear
import com.ravkavdebug.parse.En1545.Kind
import com.ravkavdebug.parse.En1545.Num
import com.ravkavdebug.parse.En1545.Repeat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Which public reverse-engineering the record layouts follow. They disagree in places. */
enum class Layout(val label: String, val source: String) {
    CARDPEEK("cardpeek", "cardpeek scripts/calypso/c376.lua (Anthony Berkow, 2013–2017)"),
    METRODROID("Metrodroid", "Metrodroid transit/ravkav"),
}

/**
 * Rav-Kav record layouts (Israeli Calypso data model) and their lookups.
 *
 * The file tree, record counts, counters file and access rights come from Tomer Hadad's Digital
 * Whisper article (issue 124, Dec 2020); field layouts from cardpeek and Metrodroid (both GPLv3).
 */
object RavKav {
    val Zone: ZoneId = ZoneId.of("Asia/Jerusalem")
    private val Epoch: LocalDate = LocalDate.of(1997, 1, 1)
    private val EpochInstant: Instant = Instant.parse("1997-01-01T00:00:00Z")

    /** 20-bit country + issuer values Metrodroid accepts as Rav-Kav (country 0x376 = Israel, BCD). */
    val NETWORKS = setOf(0x37602L, 0x37603L)

    // ---- cardpeek layouts --------------------------------------------------------------------

    private val CP_ENVIRONMENT: List<Field> = listOf(
        Num("EnvVersionNumber", 3),
        Num("EnvCountry", 12, Kind.COUNTRY_BCD),
        Num("EnvIssuer", 8, Kind.OPERATOR),
        Num("EnvIssuanceNumber", 26),
        Num("EnvApplicationIssueDate", 14, Kind.DATE),
        Num("EnvApplicationValidityEndDate", 14, Kind.DATE),
        Num("PayMethod", 3),
        Num("HolderBirthDate", 32, Kind.DATE_BCD, sensitive = true),
        Num("HolderCompany", 14, Kind.COMPANY, sensitive = true),
        Num("HolderCompanyId", 30, sensitive = true),
        Num("HolderIdNumber", 30, Kind.ID_NUMBER, sensitive = true),
        Group("Profile1", listOf(Num("HolderProfile1", 6, Kind.PROFILE, sensitive = true), Num("HolderProfile1ValidUntil", 14, Kind.DATE))),
        Group("Profile2", listOf(Num("HolderProfile2", 6, Kind.PROFILE, sensitive = true), Num("HolderProfile2ValidUntil", 14, Kind.DATE))),
    )

    private val CP_CONTRACT: List<Field> = listOf(
        Num("Version", 3),
        Num("ContractStartDate", 14, Kind.DATE_INVERTED),
        Num("ContractProvider", 8, Kind.OPERATOR),
        Num("ContractTransportAccess", 2),
        Num("ContractCounterUse", 3, Kind.COUNTER_USE),
        Num("ContractTicketType", 6, Kind.TICKET_TYPE),
        Num("ContractSaleDate", 14, Kind.DATE),
        Num("ContractSaleDevice", 12),
        Num("ContractSaleNumber", 10),
        Num("ContractInterchange", 1, Kind.FLAG),
        Bitmap("ContractValidityBitmap", listOf(
            Num("ContractValidity1", 5, Kind.HEX),
            Num("ContractRestrictCode", 5),
            Num("ContractRestrictDuration", 6, Kind.DURATION),
            Num("ContractEndDate", 14, Kind.DATE),
            Num("ContractValidMonths", 8, Kind.VALID_MONTHS),
            Num("ContractValidity5", 32, Kind.HEX),
            Num("ContractProfile", 6, Kind.PROFILE),
            Num("ContractValidity7", 32, Kind.HEX),
            Group("ContractValidity8_9", listOf(Num("ContractValidity8", 16, Kind.HEX), Num("ContractValidity9", 16, Kind.HEX))),
        )),
        Repeat("ValidityLocations", max = 7, tag = Num("ValidityType", 4, Kind.VALIDITY_TYPE), end = 15, cases = mapOf(
            0 to listOf(Num("RouteId", 10, Kind.ROUTE_SYSTEM), Num("SpatialZones", 12, Kind.ZONES)),
            1 to listOf(Num("RouteId", 10, Kind.ROUTE_SYSTEM), Num("TariffCode", 8)),
            3 to listOf(Num("RailValidity", 16), Num("OriginStation", 8, Kind.RAIL_STATION2), Num("DestinationStation", 8, Kind.RAIL_STATION2)),
            7 to listOf(Num("RouteId", 10, Kind.ROUTE_SYSTEM), Num("TariffCode", 8)),
            8 to listOf(Num("RouteId", 10, Kind.ROUTE_SYSTEM), Num("TariffCode", 8), Num("Validity8Unknown", 14, Kind.HEX)),
            9 to listOf(Num("ContractTicketTypeB", 3), Num("ContractType", 11, Kind.CONTRACT_TYPE)),
            11 to listOf(Num("Validity11", 21, Kind.HEX)),
            14 to listOf(Num("RailRouteId", 10), Num("SpatialZones", 12, Kind.ZONES)),
        )),
        At("ContractAuthenticator", 224, Num("ContractAuthenticator", 8)),
    )

    private val CP_EVENT: List<Field> = listOf(
        Num("EventVersion", 3),
        Num("EventServiceProvider", 8, Kind.OPERATOR),
        Num("EventContractPointer", 4),
        Num("EventLineType", 4, Kind.LINE_TYPE),
        Num("EventType", 4, Kind.EVENT_TYPE),
        Num("EventDateTime", 30, Kind.DATE_TIME),
        Num("EventTransferFlag", 1, Kind.FLAG),
        Num("EventFirstStampDateTime", 30, Kind.DATE_TIME),
        Group("BestContractPriorities", (1..8).map { Num("Priority$it", 4) }),
        Bitmap("EventLocationBitmap", listOf(
            Num("EventLocationId", 16, Kind.LOCATION),
            Num("EventRouteNumber", 16, Kind.ROUTE),
            Num("StopEnRoute", 8, Kind.RAIL_STATION2),
            Num("EventLocation3", 12, Kind.HEX),
            Num("EventVehicleId", 14),
            Num("EventUnknown25", 25, Kind.HEX),
            Num("EventInterchangeArea", 8, Kind.INTERCHANGE_AREA),
        )),
        IfClear("EventExtension", "EventLocationBitmap", 0x20, listOf(
            Bitmap("EventExtensionBitmap", listOf(
                Group("EventPrice", listOf(
                    Num("RouteSystem", 10, Kind.ROUTE_SYSTEM),
                    Num("FareCode", 8),
                    Num("EventPriceAmount", 16, Kind.DEBIT),
                )),
                Num("EventExtension2", 32, Kind.HEX),
                Num("EventExtension3", 32, Kind.HEX),
            )),
        )),
    )

    // ---- Metrodroid layouts ------------------------------------------------------------------

    private val MD_ENVIRONMENT: List<Field> = listOf(
        Num("EnvVersionNumber", 3),
        Num("EnvNetworkId", 20, Kind.NETWORK),
        Num("EnvUnknownA", 26, Kind.HEX),
        Num("EnvApplicationIssueDate", 14, Kind.DATE),
        Num("EnvApplicationValidityEndDate", 14, Kind.DATE),
        Num("PayMethod", 3),
        Num("HolderBirthDate", 32, Kind.DATE_BCD, sensitive = true),
        Num("EnvUnknownB", 44, Kind.HEX, sensitive = true),
        Num("HolderIdNumber", 30, Kind.ID_NUMBER, sensitive = true),
    )

    private val MD_CONTRACT: List<Field> = listOf(
        Num("Version", 3),
        Num("ContractStartDate", 14, Kind.DATE),
        Num("ContractProvider", 8, Kind.OPERATOR),
        Num("ContractTariff", 11, Kind.TARIFF),
        Num("ContractSaleDate", 14, Kind.DATE),
        Num("ContractSaleDevice", 12),
        Num("ContractSaleNumber", 10),
        Num("ContractInterchange", 1, Kind.FLAG),
        Bitmap("ContractBitmap", listOf(
            Num("ContractUnknownA", 5),
            Num("ContractRestrictCode", 5),
            Num("ContractRestrictDuration", 6),
            Num("ContractEndDate", 14, Kind.DATE),
            Num("ContractDuration", 8),
            Num("ContractUnknownB", 32, Kind.HEX),
            Num("ContractUnknownC", 6),
            Num("ContractUnknownD", 32, Kind.HEX),
            Num("ContractUnknownE", 32, Kind.HEX),
        )),
    )

    private val MD_EVENT: List<Field> = listOf(
        Num("EventVersion", 3),
        Num("EventServiceProvider", 8, Kind.OPERATOR),
        Num("EventContractPointer", 4),
        Num("EventCode", 8, Kind.EVENT_CODE),
        Num("EventDateTime", 30, Kind.DATE_TIME),
        Num("EventTransferFlag", 1, Kind.FLAG),
        Num("EventFirstStampDateTime", 30, Kind.DATE_TIME),
        Num("EventContractPrefs", 32, Kind.HEX),
        Bitmap("EventBitmap1", listOf(
            Num("EventLocationId", 16, Kind.LOCATION),
            Num("EventRouteNumber", 16, Kind.ROUTE),
            Num("StopEnRoute", 8),
            Num("EventUnknownA", 12, Kind.HEX),
            Num("EventVehicleId", 14),
            Num("EventUnknownB", 4),
            Num("EventUnknownC", 8),
        )),
        Bitmap("EventBitmap2", listOf(
            Group("EventPrice", listOf(
                Num("RouteSystem", 10),
                Num("FareCode", 8),
                Num("EventPriceAmount", 16, Kind.AGOROT),
            )),
            Num("EventUnknownD", 32, Kind.HEX),
            Num("EventUnknownE", 32, Kind.HEX),
        )),
    )

    fun environment(l: Layout) = if (l == Layout.CARDPEEK) CP_ENVIRONMENT else MD_ENVIRONMENT
    fun contract(l: Layout) = if (l == Layout.CARDPEEK) CP_CONTRACT else MD_CONTRACT
    fun event(l: Layout) = if (l == Layout.CARDPEEK) CP_EVENT else MD_EVENT

    // ---- Lookups --------------------------------------------------------------------------

    /**
     * English names by Ministry of Transport operator id (the GTFS agency_id), which Rav-Kav's
     * operator bytes match. Checked against the GTFS agency.txt of November 2026.
     */
    private val OPERATORS: Map<Int, String> = mapOf(
        2 to "Israel Railways · רכבת ישראל",
        3 to "Egged · אגד",
        4 to "Electra Afikim Transport (ex Egged Taavura) · אלקטרה אפיקים תחבורה",
        5 to "Dan · דן",
        6 to "S.A.M · ש.א.מ",
        7 to "Nazareth Travel & Tourism · נסיעות ותיירות",
        8 to "GB Tours · גי.בי.טורס",
        10 to "Eilot Regional Council · מועצה אזורית אילות",
        14 to "Nateev Express · נתיב אקספרס",
        15 to "Metropoline · מטרופולין",
        16 to "Superbus · סופרבוס",
        18 to "Kavim · קווים",
        20 to "Carmelit · כרמלית",
        21 to "Kfir (Jerusalem Light Rail) · כפיר",
        22 to "Tavlit (Tel Aviv Light Rail) · תבל",
        23 to "Galim · גלים",
        24 to "Golan Regional Council · מועצה אזורית גולן",
        25 to "Electra Afikim · אלקטרה אפיקים",
        31 to "Dan Badarom · דן בדרום",
        32 to "Dan Beer Sheva · דן באר שבע",
        33 to "Cable Express · כבל אקספרס",
        34 to "Tnufa · תנופה",
        35 to "Beit Shemesh Express · בית שמש אקספרס",
        37 to "Extra · אקסטרה",
        38 to "Extra Jerusalem · אקסטרה ירושלים",
        39 to "Dan Netivim · דן נתיבים",
        40 to "United Tours · יונייטד טורס",
        135 to "Derech Egged Otef Yerushalayim · דרך אגד עוטף ירושלים",
    )
    const val ISRAEL_RAILWAYS = 2
    const val EGGED = 3
    const val METROPOLINE = 15
    /** Metrodroid: a top-up (type 13) with provider 0x19 is the Rav-Kav top-up app. */
    const val TOPUP_APP_PROVIDER = 0x19

    /** Metrodroid's names for the high nibble of EventCode. */
    private val MD_TRANSPORT: Map<Int, String> = mapOf(
        0 to "Unspecified", 1 to "Bus", 2 to "Intercity bus", 3 to "Metro", 4 to "Light rail / tram",
        5 to "Train", 6 to "Ferry", 8 to "Parking", 9 to "Taxi", 11 to "Top-up",
    )

    /** Metrodroid: ContractTariff bits 6–8. */
    val TARIFF_USE: Map<Int, String> = mapOf(
        0 to "Counter not used",
        2 to "Trip count (counter = trips left)",
        3 to "Stored value / ערך צבור (counter = agorot)",
    )

    fun tariffUse(tariff: Long): Int = ((tariff shr 6) and 0x7).toInt()

    /** English name from [OPERATORS], else the GTFS agency name, else cardpeek's 2017 issuer table. */
    fun operator(id: Long): String = OPERATORS[id.toInt()] ?: Lookup.get("AGENCY", id)?.let(Lookup::isolate)
        ?: Lookup.name("ISSUERS", id)?.let { "$it (cardpeek 2017; not in today's GTFS)" } ?: "unknown operator"
    fun eventType(t: Long): String = Lookup.get("EVENT_TYPES", t)?.removeSuffix(" -")?.trim() ?: "type $t"
    /** Event types whose cardpeek name doesn't fit what real cards show. */
    fun eventTypeNote(t: Long): String? = when (t) {
        4L -> "cardpeek's name. On the light rail it follows an entry, sometimes later and at another stop: meaning uncertain"
        else -> null
    }

    /** The line number riders see: Egged stores 1000s on top (Metrodroid). */
    fun publicLine(provider: Long?, raw: Long): Long = if (provider?.toInt() == EGGED) raw % 1000 else raw

    /** Israeli ID check digit: Luhn over the 9 digits, weights 1,2,1,2… from the left. */
    fun isValidIsraeliId(id: Long): Boolean {
        if (id <= 0 || id > 999_999_999) return false
        val digits = "%09d".format(id)
        return digits.withIndex().sumOf { (i, c) -> (c.digitToInt() * (if (i % 2 == 0) 1 else 2)).let { it / 10 + it % 10 } } % 10 == 0
    }

    fun lineType(t: Long): String = Lookup.get("LINE_TYPES", t) ?: "line type $t"
    fun transportMd(t: Long): String = MD_TRANSPORT[t.toInt()] ?: "transport $t"
    fun ticketType(t: Long): String = Lookup.get("TICKET_TYPES", t)?.takeUnless { it == t.toString() } ?: "ticket type $t"
    fun profile(p: Long): String = Lookup.name("PROFILES", p) ?: "profile $p"

    /** "Aggregate value / Value 1 / Payment of NIS 30" from ETT_A and ETT_B. */
    fun contractDescription(ettA: Long?, ettB: Long?): String? {
        if (ettA == null) return null
        return ettB?.let { Lookup.get("CONTRACT_DESCRIPTIONS", "$ettA.$it") } ?: Lookup.get("TICKET_TYPES", ettA)?.takeUnless { it == ettA.toString() }
    }

    /** cardpeek: 12 zone bits, bit 0 = zone 1. */
    fun zones(v: Long): String = (1..12).filter { v and (1L shl (it - 1)) != 0L }.joinToString(",").ifEmpty { "none" }

    /** cardpeek: minutes = value × 5 when the restriction code is 16, else × 30. */
    fun durationMinutes(v: Long, restrictCode: Long?): Long = v * if (restrictCode == 16L) 5 else 30

    // ---- Formatting ----------------------------------------------------------------------

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val dateTimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun date(days: Long): String? = if (days == 0L) null else Epoch.plusDays(days).format(dateFmt)

    /** cardpeek: the contract start date is stored with its 14 bits inverted. */
    fun invertedDate(v: Long): String? = date(v xor 0x3FFF)

    fun dateTime(sec: Long): String? =
        if (sec == 0L) null else EpochInstant.plusSeconds(sec).atZone(Zone).format(dateTimeFmt)

    fun bcdDate(v: Long): String? {
        if (v == 0L) return null
        val s = "%08X".format(v)
        if (!s.all { it.isDigit() }) return "not BCD ($s)"
        return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
    }

    /** A read's time on the phone, Israel time. */
    fun instant(t: java.time.Instant): String =
        t.atZone(Zone).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

    fun agorot(v: Long): String = "₪%d.%02d".format(v / 100, v % 100)

    fun network(v: Long): String {
        val country = "%03X".format(v shr 8)
        val net = "%02X".format(v and 0xFF)
        val known = if (v in NETWORKS) "Rav-Kav" else "not a known Rav-Kav network"
        return "country $country${if (country == "376") " (Israel)" else ""}, network $net · $known"
    }

    /**
     * cardpeek's line-number rule: it ignores the bitmap's line field and reads the line at a
     * fixed bit offset per operator. Returns (offset, bits, value) or null when it doesn't apply.
     */
    fun cardpeekLine(r: En1545.Result): Triple<Int, Int, Long>? {
        val issuer = r["EventServiceProvider"]?.toInt() ?: return null
        val loc = r["EventLocationBitmap"] ?: 0
        val (off, len) = when {
            issuer == EGGED -> (155 + if (loc and 8 != 0L) 12 else 0) to 10
            issuer == METROPOLINE -> 123 to 32
            issuer != ISRAEL_RAILWAYS && issuer != 14 && issuer != 16 -> 145 to 10
            else -> return null
        }
        val v = Bits(r.data).get(off, len) ?: return null
        return Triple(off, len, v)
    }

    /** Fills [En1545.Decoded.text] for every field, using the other values for context. */
    fun describe(r: En1545.Result): En1545.Result {
        val provider = r["EventServiceProvider"]
        for (f in r.fields) {
            val v = f.value
            f.text = when {
                f.fixedText != null -> f.fixedText
                f.isGroup -> "${f.bits} bits"
                !f.present && f.offset < 0 -> "absent (bitmap bit clear)"
                f.cutBits > 0 && !f.present -> "cut off: only ${f.cutBits} of ${f.bits} bits are on the record · " +
                    "those bits = ${f.value} (0x${f.value!!.toString(16).uppercase()})"
                v == null -> "cut off: record ends before this field"
                f.isBitmap -> "0b${f.rawBits.replace(" ", "")} → " + presentList(r, f)
                else -> value(f, v, r, provider)
            }
        }
        return r
    }

    private fun value(f: En1545.Decoded, v: Long, r: En1545.Result, provider: Long?): String = when (f.kind) {
        Kind.NUMBER -> v.toString()
        Kind.HEX -> "0x" + v.toString(16).uppercase().padStart((f.bits + 3) / 4, '0')
        Kind.FLAG -> if (v != 0L) "yes (1)" else "no (0)"
        Kind.DATE -> date(v)?.let { "$it  ($v days since 1997-01-01)" } ?: "none (0)"
        Kind.DATE_INVERTED -> if (v == 0L || v == 0x3FFFL) "none ($v)"
            else "${invertedDate(v)}  (stored inverted: $v xor 0x3FFF = ${v xor 0x3FFF}; read plainly: ${date(v)})"
        Kind.DATE_TIME -> dateTime(v)?.let { "$it Israel time  ($v s since 1997-01-01 UTC)" } ?: "none (0)"
        Kind.DATE_BCD -> bcdDate(v) ?: "none (0)"
        Kind.COUNTRY_BCD -> "%03X".format(v).let { if (it == "376") "376 · Israel" else "$it (BCD)" }
        Kind.AGOROT -> "${agorot(v)}  ($v agorot)"
        Kind.DEBIT -> {
            val type = r["EventType"]
            val contract = r["EventContractPointer"] ?: 0
            if (v > 0 && type != 6L && contract in 1L..8L && v < 21) "$v trip(s)  (cardpeek: small debits on a contract count trips)"
            else "${agorot(v)}  ($v agorot)"
        }
        Kind.OPERATOR -> "$v · ${operator(v)}"
        Kind.COMPANY -> if (v == 0L) "0 · none" else "$v · ${Lookup.get("COMPANIES", v)?.substringAfter("] - ") ?: "unknown company"}"
        Kind.PROFILE -> "$v · ${profile(v)}"
        Kind.ID_NUMBER -> when {
            v == 0L -> "0 · anonymous card"
            isValidIsraeliId(v) -> "$v · valid Israeli ID check digit"
            else -> "$v · NOT a valid Israeli ID (check digit fails): this field may not hold the full ID number"
        }
        Kind.EVENT_CODE -> "0x%02X · %s · %s  (transport=%d, type=%d)".format(v, transportMd(v shr 4), eventType(v and 0xF), v shr 4, v and 0xF)
        Kind.EVENT_TYPE -> "$v · ${eventType(v)}" + (eventTypeNote(v)?.let { "  ($it)" } ?: "")
        Kind.LINE_TYPE -> "$v · ${lineType(v)}"
        Kind.TARIFF -> tariffUse(v).let { use -> "$v (0x${v.toString(16)}) · use=$use: ${TARIFF_USE[use] ?: "other"} · ETT_A=${v and 0x3F}: ${ticketType(v and 0x3F)}" }
        Kind.COUNTER_USE -> "$v · ${TARIFF_USE[v.toInt()] ?: "other"}"
        Kind.TICKET_TYPE -> "$v · ${ticketType(v)}"
        Kind.NETWORK -> "0x%05X · %s".format(v, network(v))
        Kind.ROUTE -> if (v == 0L) "none (0)" else {
            val line = publicLine(provider, v)
            (if (line != v) "line $line  (raw $v; Egged: raw mod 1000)" else "line $v") +
                (provider?.let { Lookup.route(it, line) }?.let { " · GTFS: $it" } ?: "")
        }
        Kind.ROUTE_SYSTEM -> "$v · ${Lookup.name("ROUTES", v) ?: "unknown cluster"}"
        Kind.LOCATION -> if (provider?.toInt() == ISRAEL_RAILWAYS) "$v · ${Lookup.get("RAIL_LOCATIONS", v) ?: "unknown station"}"
            else "$v · ${Lookup.stop(v) ?: "not a stop code in today's GTFS"}"
        Kind.RAIL_STATION2 -> "$v · ${Lookup.get("RAIL_LOCATIONS2", v) ?: "unknown station"}"
        Kind.INTERCHANGE_AREA -> "$v · ${Lookup.get("INTERCHANGE_AREAS", v) ?: "area $v"}"
        Kind.DURATION -> "$v → ${durationMinutes(v, r["ContractRestrictCode"])} minutes  (×${if (r["ContractRestrictCode"] == 16L) 5 else 30})"
        Kind.VALID_MONTHS -> when (v) {
            0L -> "0 · validity cancelled"
            1L -> "1 · until the end of the start month"
            129L -> "129 · until the end of the service day (04:30 next day)"
            else -> "$v · unknown value"
        }
        Kind.VALIDITY_TYPE -> "$v · ${Lookup.get("VALIDITY_TYPES", v) ?: "type $v"}"
        Kind.ZONES -> "0x%03X · zones %s".format(v, zones(v))
        Kind.CONTRACT_TYPE -> "$v · ${Lookup.get("CONTRACT_TYPES", v) ?: "unknown contract type"}"
    }

    private fun presentList(r: En1545.Result, bitmap: En1545.Decoded): String {
        val subs = r.fields.filter { it.depth == bitmap.depth + 1 && it.path.startsWith(bitmap.path + "/") &&
            it.path.removePrefix(bitmap.path + "/").count { c -> c == '/' } == 0 }
        val present = subs.filter { it.present }.map { it.name }
        return if (present.isEmpty()) "no optional fields" else present.joinToString(", ")
    }
}
