package com.ravkavdebug.parse

import com.ravkavdebug.nfc.CardDump
import com.ravkavdebug.parse.Calypso.Content

/**
 * What changed on the card between two reads: transaction counter, counters, and every record
 * that differs, field by field. This is how to see what a tap at a validator writes.
 */
object Diff {
    private val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private fun at(t: java.time.Instant) = t.atZone(RavKav.Zone).format(fmt)

    fun page(old: CardDump, new: CardDump, layout: Layout): Page {
        val blocks = mutableListOf<Block>()
        val oldApp = old.fci?.let(Calypso::parseFci)
        val newApp = new.fci?.let(Calypso::parseFci)
        val head = mutableListOf(
            Row("Compared", "${at(old.time)} → ${at(new.time)}"),
        )
        val sameCard = oldApp?.serial?.contentEquals(newApp?.serial ?: ByteArray(0)) == true
        if (!sameCard) {
            head += Row("Warning", "These are different cards (application serials differ)")
        } else {
            // Same card: did its radio-layer UID change between taps? A changing UID is an
            // anti-tracking measure — undone by the application serial, which is identical here
            // and readable by anyone, so the card stays uniquely identifiable either way.
            val uidChanged = !old.tag.uid.contentEquals(new.tag.uid)
            head += Row("Radio UID", "${old.tag.uid.hex().ifEmpty { "—" }} → ${new.tag.uid.hex().ifEmpty { "—" }}", mono = true,
                detail = if (uidChanged)
                    "Changed between reads: the card randomizes its UID per tap (anti-tracking). But the application serial is identical and world-readable, so the card is still uniquely trackable."
                else
                    "Identical across both reads: the UID did not change, so on its own it already identifies this card tap to tap.")
        }
        val oc = old.challenge?.takeIf { it.size >= 3 }?.uint(0, 3)
        val nc = new.challenge?.takeIf { it.size >= 3 }?.uint(0, 3)
        if (oc != null && nc != null) head += Row("Transaction counter", "$oc → $nc" + if (oc == nc) " (no change)" else " (${nc - oc})",
            detail = if (oc != nc) "Each secure session (a validator tap or a load) uses one." else null)
        blocks += Block("Between the two reads", rows = head)

        val ox = Report.decode(old, layout)
        val nx = Report.decode(new, layout)
        val counters = (0 until maxOf(ox.counters.size, nx.counters.size)).mapNotNull { i ->
            val a = ox.counters.getOrNull(i)
            val b = nx.counters.getOrNull(i)
            if (a == b) null else Row("Counter ${i + 1}", "$a → $b" + if (a != null && b != null) " (${b - a})" else "", mono = true)
        }
        if (counters.isNotEmpty()) blocks += Block("Counters", rows = counters)

        var changes = 0
        for (nf in new.files + new.sweep) {
            val of = (old.files + old.sweep).firstOrNull { it.spec.name == nf.spec.name } ?: continue
            val numbers = (of.records.map { it.number } + nf.records.map { it.number }).distinct().sorted()
            for (n in numbers) {
                val a = of.records.firstOrNull { it.number == n }?.data
                val b = nf.records.firstOrNull { it.number == n }?.data
                if (a != null && b != null && a.contentEquals(b)) continue
                changes++
                blocks += Block("${nf.spec.name} #$n", subtitle = when {
                    a == null -> "new record"; b == null -> "record gone"; else -> "changed"
                }, rows = fieldChanges(nf.spec.content, a, b, layout),
                    hex = listOfNotNull(a?.let { "before\n${hexDump(it)}" }, b?.let { "after\n${hexDump(it)}" }).joinToString("\n\n"),
                    hexSensitive = nf.spec.sensitive)
            }
        }
        if (changes == 0) blocks += Block("Records", note = "No record changed between the two reads.")
        else blocks += Block("Note", note = "The event log is cyclic: a new trip shifts every record down by one, so most records show as changed.")
        return Page("Changes", blocks)
    }

    private fun fieldChanges(content: Content, a: ByteArray?, b: ByteArray?, layout: Layout): List<Row> {
        val fields = when (content) {
            Content.ENVIRONMENT -> RavKav.environment(layout)
            Content.CONTRACTS -> RavKav.contract(layout)
            Content.EVENTS, Content.SPECIAL_EVENTS -> RavKav.event(layout)
            else -> return emptyList()
        }
        fun dec(d: ByteArray?) = d?.let { RavKav.describe(En1545.decode(fields, it)).fields.filter { f -> f.present && !f.isGroup } }
            ?.associateBy { it.path } ?: emptyMap()
        val before = dec(a)
        val after = dec(b)
        return (before.keys + after.keys).distinct().mapNotNull { k ->
            val x = before[k]
            val y = after[k]
            if (x?.value == y?.value) null
            else Row((y ?: x)!!.name, "${x?.text ?: "—"}  →  ${y?.text ?: "—"}", sensitive = (y ?: x)!!.sensitive, mono = true)
        }
    }
}
