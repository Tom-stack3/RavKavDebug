package com.ravkavdebug

import com.ravkavdebug.parse.Bits
import com.ravkavdebug.parse.Calypso
import com.ravkavdebug.parse.En1545
import com.ravkavdebug.parse.Layout
import com.ravkavdebug.parse.Lookup
import com.ravkavdebug.parse.RavKav
import com.ravkavdebug.parse.Tlv
import com.ravkavdebug.parse.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** Packs values MSB-first, the way the card stores them. */
class BitWriter {
    private val bits = StringBuilder()
    fun put(value: Long, len: Int) = apply { for (i in len - 1 downTo 0) bits.append(((value shr i) and 1).toString()) }
    fun bytes(size: Int = 29): ByteArray {
        val s = bits.toString().padEnd(size * 8, '0')
        return ByteArray(size) { s.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
    }
}

fun days(y: Int, m: Int, d: Int) = ChronoUnit.DAYS.between(LocalDate.of(1997, 1, 1), LocalDate.of(y, m, d))
fun secs(iso: String) = ChronoUnit.SECONDS.between(ZonedDateTime.parse("1997-01-01T00:00:00Z"), ZonedDateTime.parse(iso))

class DecodeTest {

    @Test fun bitsReadMsbFirst() {
        val b = Bits(byteArrayOf(0b1010_0000.toByte(), 0x0F))
        assertEquals(0b101L, b.get(0, 3))
        assertEquals(0x0FL, b.get(8, 8))
        assertEquals(0L, b.get(4, 5))
        assertEquals(0b00001L, b.get(8, 5))
        assertNull(b.get(10, 7))
        assertEquals("1010 0000 0000 1111", b.bitString(0, 16))
    }

    @Test fun environment() {
        val rec = BitWriter()
            .put(1, 3).put(0x37602, 20).put(0x1234567, 26)
            .put(days(2019, 3, 4), 14).put(days(2029, 3, 3), 14)
            .put(2, 3).put(0x19850615, 32).put(0, 44).put(123456782, 30)
            .bytes()
        val r = RavKav.describe(En1545.decode(RavKav.environment(Layout.METRODROID), rec))
        assertEquals(0x37602L, r["EnvNetworkId"])
        assertEquals("2019-03-04", RavKav.date(r["EnvApplicationIssueDate"]!!))
        assertEquals("2029-03-03", RavKav.date(r["EnvApplicationValidityEndDate"]!!))
        assertEquals("1985-06-15", RavKav.bcdDate(r["HolderBirthDate"]!!))
        assertEquals(123456782L, r["HolderIdNumber"])
        assertEquals(186, r.endBit)
        assertEquals(29 * 8 - 186, r.leftoverBits)
        assertTrue(r.fields.first { it.name == "EnvNetworkId" }.text.contains("Israel"))
        assertTrue(r.fields.first { it.name == "HolderIdNumber" }.sensitive)
        // Offsets are what the debug view shows.
        assertEquals(23, r.fields.first { it.name == "EnvUnknownA" }.offset)
    }

    @Test fun contractBitmapGatesOptionalFields() {
        // Bitmap 0b000001000: only ContractEndDate (index 3) present.
        val rec = BitWriter()
            .put(0, 3).put(days(2025, 1, 1), 14).put(3, 8).put(0b011_000001, 11)
            .put(days(2025, 1, 1), 14).put(77, 12).put(5, 10).put(1, 1)
            .put(0b000001000, 9).put(days(2025, 1, 31), 14)
            .bytes()
        val r = RavKav.describe(En1545.decode(RavKav.contract(Layout.METRODROID), rec))
        assertEquals(3, RavKav.tariffUse(r["ContractTariff"]!!))
        assertEquals("2025-01-31", RavKav.date(r["ContractEndDate"]!!))
        assertNull(r["ContractDuration"])
        val absent = r.fields.first { it.name == "ContractUnknownA" }
        assertFalse(absent.present)
        assertEquals("absent (bitmap bit clear)", absent.text)
        assertEquals(73 + 9 + 14, r.endBit)
        assertTrue(r.fields.first { it.name == "ContractBitmap" }.text.endsWith("ContractEndDate"))
    }

    @Test fun eventWithRouteAndPrice() {
        val rec = BitWriter()
            .put(0, 3).put(RavKav.EGGED.toLong(), 8).put(1, 4).put(0x11, 8) // bus, board
            .put(secs("2026-11-20T06:30:00Z"), 30).put(0, 1).put(secs("2026-11-20T06:30:00Z"), 30).put(0, 32)
            .put(0b0000011, 7).put(12345, 16).put(10480, 16) // location + route
            .put(0b001, 3).put(1, 10).put(2, 8).put(600, 16) // price group
            .bytes()
        val r = RavKav.describe(En1545.decode(RavKav.event(Layout.METRODROID), rec))
        assertEquals("2026-11-20 08:30:00", RavKav.dateTime(r["EventDateTime"]!!))
        assertEquals(12345L, r["EventLocationId"])
        assertEquals(600L, r["EventPriceAmount"])
        assertTrue(r.fields.first { it.name == "EventRouteNumber" }.text.startsWith("line 480"))
        assertTrue(r.fields.first { it.name == "EventCode" }.text.contains("Bus · Entry"))
        assertFalse(r.truncated)
    }

    @Test fun fciSerialGivesCardNumber() {
        // 6F { 84 "1TIC.ICA", A5 { BF0C { C7 serial, 53 startup } } }
        val fci = hexToBytes("6F 22 84 08 31544943 2E494341 A5 16 BF0C 13 C7 08 0000000012345678 53 07 0A3C1132140000")
        val app = Calypso.parseFci(fci)
        assertEquals("1TIC.ICA", String(app.dfName!!))
        assertEquals(0x12345678L, app.cardNumber)
        assertEquals(7, app.startup!!.size)
        assertEquals(1, Tlv.parse(fci).size)
    }

    @Test fun articleHistoricalBytes() {
        val h = hexToBytes("80 5A 0A 07 06 20 04 2C 02 73 BF DA 82 90 00")
        val f = Calypso.parseHistorical(h).toMap()
        assertTrue(f.getValue("Chip type").contains("ST16RF52"))
        assertEquals("0x06", f["File structure"])
        assertTrue(f.getValue("Serial (low 4 bytes)").endsWith(" = ${0x0273BFDAL}"))
    }

    @Test fun fileHeader() {
        val h = Calypso.parseFileHeader(hexToBytes("85 17 09 04 02 1D 08 1F 1F 1F 1F 01 02 03 03 00 00 00 00 00 00 00 00 20 20"))!!
        assertEquals(8, h.records)
        assertEquals(29, h.recordSize)
        assertEquals("linear records", h.fields.toMap()["EF type"])
    }
}
