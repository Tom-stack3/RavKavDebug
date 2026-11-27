package com.ravkavdebug

import com.ravkavdebug.parse.En1545
import com.ravkavdebug.parse.Layout
import com.ravkavdebug.parse.Lookup
import com.ravkavdebug.parse.RavKav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardpeekLayoutTest {
    private fun decode(layout: List<En1545.Field>, rec: ByteArray) = RavKav.describe(En1545.decode(layout, rec))
    private fun text(r: En1545.Result, name: String) = r.fields.first { it.name == name }.text

    @Test fun lookupTablesLoad() {
        assertEquals(558, Lookup.size("CONTRACT_TYPES"))
        assertEquals("Egged", Lookup.get("ISSUERS", 3))
        assertEquals("Aggregate value / Flexible aggregate value", Lookup.get("CONTRACT_DESCRIPTIONS", "6.5"))
        assertEquals("Standard Student", RavKav.profile(19))
        // Unknown in our MOT table, so cardpeek's issuer name is used.
        assertEquals("Israel Defence Forces (cardpeek 2017; not in today's GTFS)", RavKav.operator(250))
        // GTFS agencies the English table lacks.
        assertEquals("\u2068מוניות מטרו קו\u2069", RavKav.operator(91))
    }

    @Test fun environmentWithProfiles() {
        val rec = BitWriter()
            .put(1, 3).put(0x376, 12).put(2, 8).put(4242, 26)
            .put(days(2019, 3, 4), 14).put(days(2029, 3, 3), 14).put(0, 3)
            .put(0x20000101, 32).put(0, 14).put(0, 30).put(123456782, 30)
            .put(19, 6).put(days(2026, 9, 30), 14) // Standard Student until 2026-09-30
            .put(0, 6).put(0, 14)
            .bytes()
        val r = decode(RavKav.environment(Layout.CARDPEEK), rec)
        assertEquals("376 · Israel", text(r, "EnvCountry"))
        assertEquals(2L, r["EnvIssuer"])
        assertEquals(19L, r["HolderProfile1"])
        assertEquals("2026-09-30", RavKav.date(r["HolderProfile1ValidUntil"]!!))
        assertEquals(226, r.endBit)
        assertTrue(r.fields.first { it.name == "HolderProfile1" }.sensitive)
        // Same bits as Metrodroid's 20-bit network id 0x37602.
        assertEquals(0x37602L, decode(RavKav.environment(Layout.METRODROID), rec)["EnvNetworkId"])
    }

    @Test fun storedValueContractWithValidityList() {
        val start = days(2025, 11, 1)
        val rec = BitWriter()
            .put(0, 3).put(start xor 0x3FFF, 14).put(3, 8)  // inverted start date, Egged
            .put(0, 2).put(3, 3).put(6, 6)                   // counter = money, ETT_A 6 aggregate value
            .put(days(2025, 11, 1), 14).put(77, 12).put(5, 10).put(1, 1)
            .put(0b000010000, 9).put(129, 8)                 // only "valid months" = end of service day
            .put(9, 4).put(5, 3).put(7, 11)                  // validity location: predefined, ETT_B 5, contract type 7
            .put(15, 4)                                      // end of list
            .bytes()
        rec[28] = 0x5A                                       // authenticator byte at bit 224
        val r = decode(RavKav.contract(Layout.CARDPEEK), rec)
        assertEquals("2025-11-01", RavKav.invertedDate(r["ContractStartDate"]!!))
        assertTrue(text(r, "ContractStartDate").startsWith("2025-11-01"))
        assertEquals(3L, r["ContractCounterUse"])
        assertEquals("Aggregate value / Flexible aggregate value", RavKav.contractDescription(r["ContractTicketType"], r["ContractTicketTypeB"]))
        assertTrue(text(r, "ContractType").contains("Entire country"))
        assertTrue(text(r, "ContractValidMonths").contains("end of the service day"))
        assertEquals(0x5AL, r["ContractAuthenticator"])
        assertFalse(r.truncated)
        // Metrodroid reads the same 11 bits as one tariff: counter use 3 → stored value too.
        val md = decode(RavKav.contract(Layout.METRODROID), rec)
        assertEquals(3, RavKav.tariffUse(md["ContractTariff"]!!))
    }

    @Test fun unknownValidityTypeStopsTheList() {
        val rec = BitWriter().put(0, 3).put(0, 14).put(5, 8).put(0, 11).put(0, 14).put(0, 12).put(0, 10).put(0, 1)
            .put(0, 9).put(4, 4).bytes()
        val r = decode(RavKav.contract(Layout.CARDPEEK), rec)
        assertTrue(r.fields.any { it.name == "(stop)" && it.text.contains("unknown type 4") })
    }

    private fun eventHead(issuer: Int, type: Int, lineType: Int) = BitWriter()
        .put(0, 3).put(issuer.toLong(), 8).put(1, 4).put(lineType.toLong(), 4).put(type.toLong(), 4)
        .put(secs("2026-11-20T06:30:00Z"), 30).put(0, 1).put(secs("2026-11-20T06:30:00Z"), 30)
        .put(0x12345678, 32) // 8 priorities

    @Test fun eventExtensionOnlyWhenBit20Clear() {
        // Bitmap 0x01 | 0x10 | 0x40: location, vehicle, interchange area; then extension with a price.
        val rec = eventHead(issuer = 5, type = 1, lineType = 1)
            .put(0b1010001, 7).put(20001, 16).put(4321, 14).put(1, 8)
            .put(0b001, 3).put(11, 10).put(2, 8).put(800, 16)
            .bytes()
        val r = decode(RavKav.event(Layout.CARDPEEK), rec)
        assertEquals("1 · Urban", text(r, "EventLineType"))
        assertEquals("1 · Entry", text(r, "EventType"))
        assertEquals(8L, r["Priority8"])
        assertTrue(text(r, "EventLocationId").startsWith("20001 · \u2068ת. רכבת תל אביב"))
        assertTrue(text(r, "EventInterchangeArea").contains("Intercity"))
        assertTrue(text(r, "RouteSystem").contains("Dan Region - Tel-Aviv"))
        assertEquals(800L, r["EventPriceAmount"])
        assertTrue(text(r, "EventPriceAmount").startsWith("₪8.00"))

        // With bit 0x20 set there is a 25-bit field and no extension.
        val withUnknown = eventHead(5, 1, 1).put(0b0100000, 7).put(0x1ABCDEF, 25).bytes()
        val u = decode(RavKav.event(Layout.CARDPEEK), withUnknown)
        assertEquals(0x1ABCDEFL, u["EventUnknown25"])
        assertNull(u["EventPriceAmount"])
        assertTrue(text(u, "EventExtension").contains("bit 0x20 is set"))
    }

    @Test fun railLocationAndSmallDebits() {
        val rec = eventHead(issuer = RavKav.ISRAEL_RAILWAYS, type = 1, lineType = 5)
            .put(0b0000001, 7).put(1, 16)
            .put(0b001, 3).put(0, 10).put(0, 8).put(2, 16)
            .bytes()
        val r = decode(RavKav.event(Layout.CARDPEEK), rec)
        assertTrue(text(r, "EventLocationId").contains("Tel Aviv Center - Savidor"))
        assertTrue(text(r, "EventPriceAmount").startsWith("2 trip(s)"))
    }

    @Test fun cardpeekLineRule() {
        // Egged reads the line at bit 155, 10 bits. Put 480 there.
        val w = eventHead(issuer = RavKav.EGGED, type = 1, lineType = 1).put(0b0000011, 7).put(1, 16)
        val head = 3 + 8 + 4 + 4 + 4 + 30 + 1 + 30 + 32 + 7 + 16 // 139
        w.put(0, 155 - head).put(480, 10)
        val r = decode(RavKav.event(Layout.CARDPEEK), w.bytes())
        assertEquals(Triple(155, 10, 480L), RavKav.cardpeekLine(r))
    }
}
