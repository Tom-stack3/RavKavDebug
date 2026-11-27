package com.ravkavdebug.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contactless
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ravkavdebug.NfcStatus
import com.ravkavdebug.UiState
import com.ravkavdebug.nfc.CardDump
import com.ravkavdebug.nfc.DumpStore
import com.ravkavdebug.nfc.Exchange
import com.ravkavdebug.parse.Diff
import com.ravkavdebug.parse.RavKav
import com.ravkavdebug.parse.Block
import com.ravkavdebug.parse.Layout
import com.ravkavdebug.parse.Page
import com.ravkavdebug.parse.Report
import com.ravkavdebug.parse.hex

private val Mono = FontFamily.Monospace
private val Ok = Color(0xFF2E9D5B)
private val Bad = Color(0xFFD04545)
private val Warn = Color(0xFFC98A12)

@Composable
fun MainScreen(
    state: UiState,
    onShare: () -> Unit,
    onOpenNfcSettings: () -> Unit,
    onOpenSaved: (DumpStore.Saved, compare: Boolean) -> Unit,
) {
    val dump = state.dump
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rav-Kav Debug", style = MaterialTheme.typography.titleLarge)
                Text(
                    when {
                        state.reading -> "Reading… ${state.progress} of about ${state.expected} commands · keep the card still"
                        dump == null -> "Read-only · nothing is written to the card"
                        dump.error?.startsWith("Lost the card") == true -> "Tap again to finish this read"
                        else -> "Hold another card (or this one again) to re-read"
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { state.mask = !state.mask }) {
                Icon(if (state.mask) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    if (state.mask) "Show personal data" else "Hide personal data")
            }
            if (state.history.isNotEmpty()) IconButton(onClick = { state.showHistory = !state.showHistory }) {
                Icon(Icons.Rounded.History, "Saved reads")
            }
            if (dump != null) IconButton(onClick = onShare) { Icon(Icons.Rounded.Share, "Share dump") }
        }
        if (state.reading) LinearProgressIndicator(
            progress = { (state.progress.toFloat() / state.expected.coerceAtLeast(1)).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        else Spacer(Modifier.height(4.dp))
        state.message?.let {
            Text(it, color = Bad, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        when {
            // Saved reads open without NFC.
            state.showHistory -> HistoryView(state, onOpenSaved)
            dump != null -> DumpView(dump, state)
            state.nfc == NfcStatus.MISSING -> Empty("This phone has no NFC", "A Rav-Kav can only be read over NFC.")
            state.nfc == NfcStatus.OFF -> Empty("NFC is off", "Turn it on to read the card.", "Open NFC settings", onOpenNfcSettings)
            else -> Waiting(state)
        }
    }
}

@Composable
private fun Empty(title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun Waiting(state: UiState) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (state.reading) CircularProgressIndicator(Modifier.size(56.dp))
        else Icon(Icons.Rounded.Contactless, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(if (state.reading) "Reading… keep the card still (${state.progress}/${state.expected})" else "Hold a Rav-Kav to the back of the phone",
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text("The app reads every file the card lets anyone read, shows each field with its bit position, and logs every command.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        Text("Also read", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(state.sweep, { state.sweep = !state.sweep }, { Text("Other SFIs") })
            FilterChip(state.headers, { state.headers = !state.headers }, { Text("File headers") })
            FilterChip(state.challenge, { state.challenge = !state.challenge }, { Text("Tx counter") })
        }
    }
}

@Composable
private fun DumpView(dump: CardDump, state: UiState) {
    val mask = state.mask
    val other = state.compareWith
    val pages = remember(dump, state.layout, other) {
        val p = Report.pages(dump, state.layout)
        // Compare the older read with the newer one, whichever was opened first.
        if (other == null) p
        else listOf(if (other.time <= dump.time) Diff.page(other, dump, state.layout) else Diff.page(dump, other, state.layout)) + p
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    if (tab > pages.size) tab = 0
    if (other != null) {
        InputChip(selected = true, onClick = { state.compareWith = null },
            label = { Text("Comparing with the read of ${RavKav.instant(other.time)}") },
            trailingIcon = { Icon(Icons.Rounded.Close, "Stop comparing", Modifier.size(16.dp)) },
            modifier = Modifier.padding(horizontal = 12.dp))
    }
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Layout", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Layout.entries.forEach { l ->
            FilterChip(state.layout == l, { state.layout = l }, { Text(l.label) })
        }
    }
    val titles = pages.map { it.title } + "APDU log (${dump.log.size})"
    PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
        titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
    }
    if (tab < pages.size) PageView(pages[tab], mask) else LogView(dump.log, mask)
}

@Composable
private fun HistoryView(state: UiState, onOpenSaved: (DumpStore.Saved, Boolean) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        item {
            Text("Saved reads", style = MaterialTheme.typography.titleMedium)
            Text("Every read is kept on the phone. Open one, or compare it with the read on screen to see what a tap changed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(state.history) { saved ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(RavKav.instant(saved.time), style = MaterialTheme.typography.bodyMedium)
                        val shown = state.dump?.time == saved.time
                        if (shown) Text("on screen now", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    TextButton(onClick = { onOpenSaved(saved, false) }) { Text("Open") }
                    if (state.dump != null && state.dump?.time != saved.time) {
                        OutlinedButton(onClick = { onOpenSaved(saved, true) }) { Text("Compare") }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageView(page: Page, mask: Boolean) {
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        items(page.blocks) { BlockCard(it, mask) }
    }
}

@Composable
private fun BlockCard(b: Block, mask: Boolean) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Column(Modifier.padding(14.dp)) {
                Text(b.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                b.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                b.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (b.rows.isNotEmpty()) Spacer(Modifier.height(6.dp))
                for (r in b.rows) {
                    val hidden = mask && r.sensitive
                    val alpha = if (r.dim) 0.55f else 1f
                    Column(Modifier.padding(vertical = 3.dp)) {
                        Text(r.label, style = MaterialTheme.typography.labelSmall,
                            fontFamily = if (r.mono) Mono else null,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
                        Text(if (hidden) Report.MASK else r.value, style = MaterialTheme.typography.bodyMedium,
                            fontFamily = if (r.mono) Mono else null, fontSize = if (r.mono) 13.sp else 14.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
                        if (!hidden) r.detail?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = if (r.mono) Mono else null,
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
                        }
                    }
                }
                b.hex?.let { hex ->
                    Spacer(Modifier.height(8.dp))
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                        Box(Modifier.horizontalScroll(rememberScrollState()).padding(10.dp)) {
                            Text(if (mask && b.hexSensitive) "Raw records hidden (personal data). Tap the eye to show." else hex,
                                fontFamily = Mono, fontSize = 11.sp, lineHeight = 15.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogView(log: List<Exchange>, mask: Boolean) {
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        itemsIndexed(log) { i, e ->
            val color = when {
                e.error != null -> Bad
                e.ok -> Ok
                e.sw == 0x6A83 || e.sw == 0x6A82 -> Warn
                else -> Bad
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(color, RoundedCornerShape(4.dp)))
                            Spacer(Modifier.width(8.dp))
                            Text("#${i + 1} ${e.step}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text("${e.millis} ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(">> ${e.command.hex()}", fontFamily = Mono, fontSize = 12.sp)
                        val resp = e.response
                        Text(
                            when {
                                resp == null -> "!! ${e.error}"
                                mask && e.sensitive && e.data.isNotEmpty() -> "<< [${e.data.size} bytes hidden]"
                                else -> "<< ${resp.hex()}"
                            },
                            fontFamily = Mono, fontSize = 12.sp,
                        )
                        Text(e.statusText, style = MaterialTheme.typography.bodySmall, color = color)
                    }
                }
            }
        }
    }
}
