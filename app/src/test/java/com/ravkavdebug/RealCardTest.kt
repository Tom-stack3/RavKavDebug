package com.ravkavdebug

import com.ravkavdebug.nfc.DumpStore
import com.ravkavdebug.parse.Calypso.Content
import com.ravkavdebug.parse.Diff
import com.ravkavdebug.parse.Layout
import com.ravkavdebug.parse.RavKav
import com.ravkavdebug.parse.Report
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A real Rav-Kav read on 2026-11-27 (personal card, stored value, Tel Aviv light rail trips),
 * replayed from its command log. The serial, birth date and trips (times, stops, vehicles) are
 * made up; everything else is as the card answered.
 */
class RealCardTest {
    private val text = javaClass.getResourceAsStream("/card-2026-11.rkd")!!.bufferedReader().readText()
    private val dump = DumpStore.read(text)
    private val x = Report.decode(dump, Layout.CARDPEEK)
    /** Without the bidi isolates around Hebrew, so assertions read naturally. */
    private val report = Report.text(dump, mask = false, layout = Layout.CARDPEEK).filterNot { it == '\u2068' || it == '\u2069' }
    private fun plain(s: String) = s.filterNot { it == '\u2068' || it == '\u2069' }

    @Test fun cardAndBalance() {
        assertEquals(0x12345678L, x.app!!.cardNumber)
        assertEquals(199637L, dump.challenge!!.let { ((it[0].toLong() and 0xFF) shl 16) or ((it[1].toLong() and 0xFF) shl 8) or (it[2].toLong() and 0xFF) })
        assertEquals(0x00, dump.cla)
        val c = x.contracts.first()
        assertEquals(13520L, c.counter)
        assertEquals(200L, c.decoded["ContractType"])
        // cardpeek's inverted start date equals the sale date; read plainly it would be 2011.
        assertEquals("2026-11-20", RavKav.invertedDate(c.decoded["ContractStartDate"]!!))
        assertEquals("2026-11-20", RavKav.date(c.decoded["ContractSaleDate"]!!))
        assertTrue(report.contains("Stored value: ₪135.20"))
    }

    @Test fun contractLeftoverIsZeroOnceTheAuthenticatorIsCounted() {
        assertTrue(report, report.contains("@116 +108 leftover: 108 bits after the last field (not counting 8 bits of fixed-offset fields) · all zero"))
    }

    @Test fun idFieldFailsTheCheckDigit() {
        assertEquals(43L, x.env!!["HolderIdNumber"])
        assertTrue(report.contains("NOT a valid Israeli ID"))
    }

    @Test fun eventsGetStopAndLineNames() {
        assertEquals(6, x.events.size)
        assertTrue(report.contains("אצטדיון בלומפילד · תל אביב יפו (stop 20451)"))
        assertTrue(report.contains("GTFS line: הקוממיות-בת ים ⇄ תחנה מרכזית פתח תקווה-פתח תקווה"))
        // The 32-bit field under extension bit 0x02 only has 18 bits left on the record.
        assertTrue(report.contains("cut off: only 18 of 32 bits are on the record · those bits = 8192 (0x2000)"))
    }

    @Test fun journeysPairEntriesWithLaterStamps() {
        val j = Report.journeys(x)
        assertEquals(3, j.size)
        val middle = j[1]
        assertTrue(middle.label, plain(middle.label).startsWith("2026-11-23 17:20:05 → 17:41:33 (21 min)"))
        assertTrue(middle.value, plain(middle.value).contains("רוטשילד · בת ים (stop 36300) → ארלוזורוב"))
        assertTrue(plain(middle.value).endsWith("paid ₪8.00"))
    }

    @Test fun accessRightsComeFromTheCard() {
        assertTrue(report.contains("  decrease: secure session, key 3 (debit)"))
        assertTrue(report.contains("  increase: secure session, key 2 (load)"))
        // The ID file wants a PIN to read.
        assertTrue(report.contains("  read: PIN"))
        assertEquals(1, dump.file(Content.FREE).single().records.size)
    }

    @Test fun savedFormatRoundTrips() {
        val again = DumpStore.read(DumpStore.write(dump))
        assertEquals(dump.log.size, again.log.size)
        assertEquals(Report.text(dump, false), Report.text(again, false))
    }

    @Test fun comparingShowsWhatATapChanged() {
        // Same card after a ₪3.20 debit: counter 13520 → 13200, transaction counter one lower.
        val later = DumpStore.read(text.replace("0034D0", "003390").replace("030BD5", "030BD4"))
        val p = Diff.page(dump, later, Layout.CARDPEEK)
        val rows = p.blocks.flatMap { it.rows }
        assertTrue(rows.any { it.label == "Counter 1" && it.value == "13520 → 13200 (-320)" })
        assertTrue(rows.any { it.label == "Transaction counter" && it.value == "199637 → 199636 (-1)" })
        assertTrue(p.blocks.any { it.title == "Counters #1" && it.subtitle == "changed" })
    }

    @Test fun comparingAReadWithItselfFindsNoChanges() {
        val p = Diff.page(dump, dump, Layout.CARDPEEK)
        assertTrue(p.blocks.any { it.note == "No record changed between the two reads." })
    }
}
