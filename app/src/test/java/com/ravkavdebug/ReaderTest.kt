package com.ravkavdebug

import com.ravkavdebug.nfc.CardReader
import com.ravkavdebug.nfc.ResumingTransport
import com.ravkavdebug.nfc.TagInfo
import com.ravkavdebug.nfc.Transport
import com.ravkavdebug.parse.Calypso.Content
import com.ravkavdebug.parse.Report
import com.ravkavdebug.parse.hex
import com.ravkavdebug.parse.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pretend Rav-Kav: answers SELECT 1TIC.ICA, insists on CLA 94, and serves records by SFI.
 * Rejects anything that would write or open a session, so the reader is checked to be read-only.
 */
class FakeCard(
    private val records: Map<Int, List<ByteArray>>,
    private val loseAfter: Int = Int.MAX_VALUE,
) : Transport {
    val sent = mutableListOf<ByteArray>()
    override fun transceive(command: ByteArray): ByteArray {
        sent += command
        if (sent.size > loseAfter) throw java.io.IOException("Tag was lost.")
        val cla = command[0].toInt() and 0xFF
        val ins = command[1].toInt() and 0xFF
        // Reads, plus the two read-only probes: VERIFY-with-no-PIN (0x20) and SELECT-by-occurrence.
        require(ins in setOf(0xA4, 0xB2, 0x84, 0x20)) { "reader sent a non-read command: ${command.hex()}" }
        return when (ins) {
            0xA4 -> when (command[2].toInt()) {
                0x04 -> if (command.copyOfRange(5, 13).contentEquals("1TIC.ICA".toByteArray())) FCI + ok else sw(0x6A82)
                0x02 -> AID_FCP + ok // SELECT-by-occurrence: like the real card, always the same EF (doesn't advance)
                else -> sw(0x6A82)
            }
            0x20 -> sw(0x63C3) // VERIFY, no PIN sent: 3 tries left
            0xB2 -> {
                if (cla != 0x94) return sw(0x6E00)
                val rec = command[2].toInt()
                val sfi = (command[3].toInt() and 0xFF) shr 3
                val file = records[sfi] ?: return sw(0x6A82)
                val le = command[4].toInt() and 0xFF
                val data = file.getOrNull(rec - 1) ?: return sw(0x6A83)
                if (le != 0 && le != data.size) sw(0x6C00 or data.size) else data + ok
            }
            0x84 -> hexToBytes("030A20C08786C4CD") + ok
            else -> sw(0x6D00)
        }
    }

    companion object {
        val ok = byteArrayOf(0x90.toByte(), 0x00)
        fun sw(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        val FCI = hexToBytes("6F 22 84 08 31544943 2E494341 A5 16 BF0C 13 C7 08 00000000075BCD15 53 07 0A3C1132140000")
        // FCP (tag 85) for the AID EF, as a real card returns it to SELECT-by-occurrence.
        val AID_FCP = hexToBytes("85 17 04 04 02 10 01 1F 12 00 00 01 01 01 01 00 00 00 00 00 00 00 20 04 00")
    }
}

private val tag = TagInfo(ByteArray(4), listOf("android.nfc.tech.IsoDep", "android.nfc.tech.NfcB"), null, null, null, null, 261, false)

class ReaderTest {
    private fun env(): ByteArray = BitWriter()
        .put(1, 3).put(0x37602, 20).put(0, 26).put(days(2019, 3, 4), 14).put(days(2029, 3, 3), 14)
        .put(0, 3).put(0, 32).put(0, 44).put(0, 30).bytes()

    private fun storedValueContract(): ByteArray = BitWriter()
        .put(0, 3).put(days(2025, 1, 1), 14).put(3, 8).put(0b011_000001, 11)
        .put(days(2025, 1, 1), 14).put(0, 12).put(0, 10).put(0, 1).put(0, 9).bytes()

    private fun card(loseAfter: Int = Int.MAX_VALUE) = FakeCard(loseAfter = loseAfter, records = mapOf(
        0x07 to listOf(env(), ByteArray(29)),
        0x09 to listOf(storedValueContract()) + List(7) { ByteArray(29) },
        0x08 to listOf(ByteArray(29)),
        0x19 to listOf(hexToBytes("000BB8 000000 000000 000000 000000 000000 000000 000000 000000")),
    ))

    @Test fun readsEverythingWithCla94() {
        val c = card()
        val d = CardReader(c, CardReader.Options(readHeaders = false, rt2 = false)).read(tag)
        assertNull(d.error)
        assertEquals(0x94, d.cla)
        assertEquals(2, d.file(Content.ENVIRONMENT).single().records.size)
        assertEquals(8, d.file(Content.CONTRACTS).first().records.size)
        assertEquals("030A20C08786C4CD", d.challenge!!.hex(""))

        val x = Report.decode(d)
        assertEquals(123456789L, x.app!!.cardNumber)
        assertEquals(3000L, x.contracts.first().counter)
        val text = Report.text(d, mask = true)
        assertTrue(text, text.contains("balance ₪30.00"))
        assertTrue(text.contains("Transaction counter: 199200"))
    }

    @Test fun wrongLeIsRetried() {
        val c = card()
        CardReader(c, CardReader.Options(sweepSfis = false, readHeaders = false, challenge = false, rt2 = false)).read(tag)
        // Counters record is 27 bytes: the reader asked for 29, got 6C1B, and asked again for 27.
        assertTrue(c.sent.any { it.hex() == "94 B2 01 CC 1B" })
    }

    @Test fun cardLostKeepsPartialDump() {
        val d = CardReader(FakeCard(mapOf(0x07 to listOf(env())), loseAfter = 4)).read(tag)
        assertNotNull(d.error)
        assertTrue(d.error!!.startsWith("Lost the card"))
        assertTrue(d.log.last().error != null)
    }

    @Test fun cardLostMidFileKeepsRecordsReadSoFar() {
        // SELECT, CLA 00 probe (refused), CLA 94 probe, env #1 answer; the card goes on env #2.
        val d = CardReader(FakeCard(mapOf(0x07 to listOf(env(), env())), loseAfter = 4)).read(tag)
        val envFile = d.files.single()
        assertEquals(1, envFile.records.size)
        assertTrue(envFile.stopReason.startsWith("card lost"))
    }

    @Test fun aSecondTapResumesAnInterruptedRead() {
        // The card goes away partway through the contracts file.
        val first = CardReader(card(loseAfter = 8), CardReader.Options(readHeaders = false, rt2 = false)).read(tag)
        assertTrue(first.error!!.startsWith("Lost the card"))
        val again = card()
        var progress = 0
        val d = CardReader(ResumingTransport(again, first), CardReader.Options(readHeaders = false, rt2 = false),
            onProgress = { progress = it }).read(tag)
        assertNull(d.error)
        assertTrue(d.reused >= 5)
        assertEquals(d.log.size, progress)
        // The card itself only saw what wasn't already read.
        assertEquals(d.log.size - d.reused, again.sent.size)
        assertEquals(8, d.file(Content.CONTRACTS).first().records.size)
    }

    @Test fun readOnlyProbesRunAndParse() {
        val c = card()
        val d = CardReader(c, CardReader.Options(sweepSfis = false, readHeaders = false, rt2 = false)).read(tag)
        assertNull(d.error)
        // VERIFY with no PIN reported the retry counter without using a try.
        assertEquals(0x63C3, d.pinStatus!!.sw)
        // The card's occurrence walk doesn't advance, so the reader stops after the first repeat
        // instead of looping: one "first" + one repeated "next".
        assertEquals(2, d.enumeration.size)
        val text = Report.text(d, mask = true)
        assertTrue(text, text.contains("PIN check: 3 tries left"))
        assertTrue(text, text.contains("keeps returning the same EF"))
        // Probes are strictly read-only: no write/verify-with-data/open-session reached the card.
        assertTrue(d.pinStatus!!.command.hex() == "94 20 00 00")
        assertTrue(c.sent.none { (it[1].toInt() and 0xFF) !in setOf(0xA4, 0xB2, 0x84, 0x20) })
    }

    @Test fun maskedTextHidesPersonalData() {
        val withId = BitWriter().put(1, 3).put(0x37602, 20).put(0, 26).put(1, 14).put(2, 14)
            .put(0, 3).put(0x19900101, 32).put(0, 44).put(987654321, 30).bytes()
        val d = CardReader(FakeCard(mapOf(0x07 to listOf(withId))), CardReader.Options(sweepSfis = false, readHeaders = false, rt2 = false)).read(tag)
        val masked = Report.text(d, mask = true)
        assertFalse(masked.contains("987654321"))
        assertFalse(masked.contains("1990-01-01"))
        assertTrue(Report.text(d, mask = false).contains("987654321"))
    }
}
