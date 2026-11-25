package com.ravkavdebug.parse

import com.ravkavdebug.parse.En1545.Bitmap
import com.ravkavdebug.parse.En1545.Field
import com.ravkavdebug.parse.En1545.Group
import com.ravkavdebug.parse.En1545.Kind
import com.ravkavdebug.parse.En1545.Num
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Rav-Kav record layouts (Israeli Calypso data model, "c376n3").
 *
 * Field order and widths follow Metrodroid's RavKav implementation (GPLv3); the file tree,
 * record counts and counter file come from Tomer Hadad's Digital Whisper article
 * (issue 124, Dec 2020). Fields named "Unknown…" are on the card but undocumented publicly.
 */
object RavKav {
    val Zone: ZoneId = ZoneId.of("Asia/Jerusalem")
    private val Epoch: LocalDate = LocalDate.of(1997, 1, 1)
    private val EpochInstant: Instant = Instant.parse("1997-01-01T00:00:00Z")

    /** 20-bit EnvNetworkId values Metrodroid accepts as Rav-Kav (country 0x376 = Israel, BCD). */
    val NETWORKS = setOf(0x37602L, 0x37603L)

    val ENVIRONMENT: List<Field> = listOf(
        Num("EnvVersionNumber", 3),
        Num("EnvNetworkId", 20, Kind.NETWORK),
        Num("EnvUnknownA", 26, Kind.HEX),
        Num("EnvApplicationIssueDate", 14, Kind.DATE),
        Num("EnvApplicationValidityEndDate", 14, Kind.DATE),
        Num("PayMethod", 3),
        Num("HolderBirthDate", 32, Kind.DATE_BCD, sensitive = true),
        Num("EnvUnknownB", 44, Kind.HEX),
        Num("HolderIdNumber", 30, Kind.ID_NUMBER, sensitive = true),
    )

    val CONTRACT: List<Field> = listOf(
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

    val EVENT: List<Field> = listOf(
        Num("EventVersion", 3),
        Num("EventServiceProvider", 8, Kind.OPERATOR),
        Num("EventContractPointer", 4),
        Num("EventCode", 8, Kind.EVENT_CODE),
        Num("EventDateTime", 30, Kind.DATE_TIME),
        Num("EventTransferFlag", 1, Kind.FLAG),
        Num("EventFirstStampDateTime", 30, Kind.DATE_TIME),
        Num("EventContractPrefs", 32, Kind.HEX),
        Bitmap("EventBitmap1", listOf(
            Num("EventLocationId", 16),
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

    // ---- Lookups --------------------------------------------------------------------------

    /**
     * Operator codes. Rav-Kav's service-provider byte appears to use the Ministry of Transport
     * operator ids (the same as the MOT GTFS agency_id); not confirmed against an official table.
     */
    val OPERATORS: Map<Int, String> = mapOf(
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
        21 to "Jerusalem Light Rail (CityPass / Kfir) · הרכבת הקלה ירושלים",
        22 to "Tel Aviv Light Rail (Tavlit) · הרכבת הקלה תל אביב",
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
        135 to "Derech Egged · דרך אגד",
    )
    const val EGGED = 3
    /** Metrodroid: a top-up (type 13) with provider 0x19 is the Rav-Kav top-up app. */
    const val TOPUP_APP_PROVIDER = 0x19

    val EVENT_TYPES: Map<Int, String> = mapOf(
        1 to "Board (tap on)",
        2 to "Exit (tap off)",
        6 to "Board, transfer",
        7 to "Exit, transfer",
        9 to "Cancelled",
        13 to "Top-up / contract load",
    )

    val TRANSPORT: Map<Int, String> = mapOf(
        0 to "Unspecified",
        1 to "Bus",
        2 to "Intercity bus",
        3 to "Metro",
        4 to "Light rail / tram",
        5 to "Train",
        6 to "Ferry",
        8 to "Parking",
        9 to "Taxi",
        11 to "Top-up",
    )

    /** ContractTariff bits 6–8 (3 bits): what the contract's counter means. */
    val TARIFF_USE: Map<Int, String> = mapOf(
        2 to "Trip count (counter = trips left)",
        3 to "Stored value / ערך צבור (counter = agorot)",
    )

    /** Tariffs Metrodroid names. */
    val TARIFF_NAMES: Map<Int, String> = mapOf(641 to "Generic trips")

    fun tariffUse(tariff: Long): Int = ((tariff shr 6) and 0x7).toInt()

    // ---- Formatting ----------------------------------------------------------------------

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val dateTimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun date(days: Long): String? = if (days == 0L) null else Epoch.plusDays(days).format(dateFmt)

    fun dateTime(sec: Long): String? =
        if (sec == 0L) null else EpochInstant.plusSeconds(sec).atZone(Zone).format(dateTimeFmt)

    fun instant(sec: Long): Instant? = if (sec == 0L) null else EpochInstant.plusSeconds(sec)

    fun bcdDate(v: Long): String? {
        if (v == 0L) return null
        val s = "%08X".format(v)
        if (!s.all { it.isDigit() }) return "not BCD ($s)"
        return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
    }

    fun agorot(v: Long): String = "₪%d.%02d".format(v / 100, v % 100)

    fun operator(id: Long): String = OPERATORS[id.toInt()]?.let { "$it" } ?: "unknown operator"

    fun eventCode(code: Long): String {
        val transport = (code shr 4).toInt()
        val type = (code and 0xF).toInt()
        return "${TRANSPORT[transport] ?: "transport $transport"} · ${EVENT_TYPES[type] ?: "type $type"}" +
            "  (transport=$transport, type=$type)"
    }

    fun network(v: Long): String {
        val country = "%03X".format(v shr 8)
        val net = "%02X".format(v and 0xFF)
        val known = if (v in NETWORKS) "Rav-Kav" else "not a known Rav-Kav network"
        return "country $country${if (country == "376") " (Israel)" else ""}, network $net · $known"
    }

    /** Fills [En1545.Decoded.text] for every field, using the other values for context. */
    fun describe(r: En1545.Result): En1545.Result {
        val provider = r["EventServiceProvider"]
        for (f in r.fields) {
            val v = f.value
            f.text = when {
                f.isGroup -> "${f.bits} bits"
                !f.present && f.offset < 0 -> "absent (bitmap bit clear)"
                v == null -> "cut off: record ends before this field"
                f.isBitmap -> "0b${f.rawBits.replace(" ", "")} → " + presentList(r, f)
                else -> when (f.kind) {
                    Kind.NUMBER -> v.toString()
                    Kind.HEX -> "0x" + v.toString(16).uppercase().padStart((f.bits + 3) / 4, '0')
                    Kind.FLAG -> if (v != 0L) "yes (1)" else "no (0)"
                    Kind.DATE -> date(v)?.let { "$it  ($v days since 1997-01-01)" } ?: "none (0)"
                    Kind.DATE_TIME -> dateTime(v)?.let { "$it Israel time  ($v s since 1997-01-01 UTC)" } ?: "none (0)"
                    Kind.DATE_BCD -> bcdDate(v) ?: "none (0)"
                    Kind.AGOROT -> "${agorot(v)}  ($v agorot)"
                    Kind.OPERATOR -> "$v · ${operator(v)}"
                    Kind.EVENT_CODE -> "0x%02X · %s".format(v, eventCode(v))
                    Kind.NETWORK -> "0x%05X · %s".format(v, network(v))
                    Kind.TARIFF -> {
                        val use = tariffUse(v)
                        "$v (0x${v.toString(16)}) · use=$use: ${TARIFF_USE[use] ?: "other"}" +
                            (TARIFF_NAMES[v.toInt()]?.let { " · $it" } ?: "")
                    }
                    Kind.ROUTE -> if (v == 0L) "none (0)"
                        else if (provider?.toInt() == EGGED) "line ${v % 1000}  (raw $v; Egged: raw mod 1000)"
                        else "line $v"
                    Kind.ID_NUMBER -> if (v == 0L) "0 · anonymous card" else "$v · personal card"
                }
            }
        }
        return r
    }

    private fun presentList(r: En1545.Result, bitmap: En1545.Decoded): String {
        val subs = r.fields.filter { it.depth == bitmap.depth + 1 && it.path.startsWith(bitmap.path + "/") &&
            it.path.removePrefix(bitmap.path + "/").count { c -> c == '/' } == 0 }
        val present = subs.filter { it.present }.map { it.name }
        return if (present.isEmpty()) "no optional fields" else present.joinToString(", ")
    }
}
