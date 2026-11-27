package com.ravkavdebug

import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.NfcA
import android.nfc.tech.NfcB
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ravkavdebug.nfc.CardDump
import com.ravkavdebug.nfc.CardReader
import com.ravkavdebug.nfc.DumpStore
import com.ravkavdebug.nfc.ResumingTransport
import com.ravkavdebug.nfc.TagInfo
import com.ravkavdebug.parse.Layout
import com.ravkavdebug.parse.Report
import com.ravkavdebug.parse.hex
import com.ravkavdebug.ui.MainScreen

/** What the screen shows. Plain Compose state: one activity, no navigation. */
class UiState {
    var nfc by mutableStateOf(NfcStatus.ON)
    var reading by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var dump by mutableStateOf<CardDump?>(null)
    var mask by mutableStateOf(true)
    var sweep by mutableStateOf(true)
    var headers by mutableStateOf(true)
    var challenge by mutableStateOf(true)
    var layout by mutableStateOf(Layout.CARDPEEK)
    /** Commands sent so far in the current read, and how many a full read took last time. */
    var progress by mutableIntStateOf(0)
    var expected by mutableIntStateOf(70)
    /** Saved reads, newest first, and whether the list is open. */
    var history by mutableStateOf<List<DumpStore.Saved>>(emptyList())
    var showHistory by mutableStateOf(false)
    /** An earlier read to compare the shown one with. */
    var compareWith by mutableStateOf<CardDump?>(null)
}

enum class NfcStatus { ON, OFF, MISSING }

class MainActivity : ComponentActivity(), NfcAdapter.ReaderCallback {
    private val state = UiState()
    private val nfc: NfcAdapter? by lazy { NfcAdapter.getDefaultAdapter(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            val ctx = LocalContext.current
            val colors = when {
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                MainScreen(state, onShare = ::share, onOpenNfcSettings = {
                    startActivity(Intent(android.provider.Settings.ACTION_NFC_SETTINGS))
                }, onOpenSaved = ::openSaved)
            }
        }
    }

    private val dumpDir by lazy { java.io.File(filesDir, "dumps") }

    private fun refreshHistory() {
        state.history = try { DumpStore.list(dumpDir) } catch (_: Exception) { emptyList() }
    }

    /** Opens a saved read; with [compare], keeps the shown read and compares it with this one. */
    private fun openSaved(saved: DumpStore.Saved, compare: Boolean) {
        val d = try { DumpStore.load(saved.file) } catch (e: Exception) {
            state.message = "Couldn't open that read: ${e.message}"; return
        }
        state.showHistory = false
        if (compare) state.compareWith = d else { state.dump = d; state.compareWith = null }
    }

    override fun onResume() {
        super.onResume()
        refreshHistory()
        val a = nfc
        state.nfc = when {
            a == null -> NfcStatus.MISSING
            !a.isEnabled -> NfcStatus.OFF
            else -> NfcStatus.ON
        }
        // Reader mode: this app gets the card instead of the system's tag dispatch, and only
        // while it's in front. Rav-Kav answers on ISO 14443-B; A is kept for other Calypso cards.
        a?.enableReaderMode(this, this,
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
            Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000) })
    }

    override fun onPause() {
        super.onPause()
        nfc?.disableReaderMode(this)
    }

    /** Runs on an NFC binder thread: blocking I/O is fine here. */
    override fun onTagDiscovered(tag: Tag) {
        val iso = IsoDep.get(tag)
        if (iso == null) {
            runOnUiThread {
                state.message = "That card doesn't speak ISO 7816 (IsoDep). Technologies: " +
                    tag.techList.joinToString { it.substringAfterLast('.') }
            }
            return
        }
        // The last read was cut short: reuse what it got, read the rest from the card.
        val previous = state.dump?.takeIf { it.error?.startsWith("Lost the card") == true }
        runOnUiThread { state.reading = true; state.message = null; state.progress = 0 }
        val dump = try {
            iso.connect()
            iso.timeout = 3000
            val info = TagInfo(
                uid = tag.id ?: ByteArray(0),
                techs = tag.techList.toList(),
                historicalBytes = iso.historicalBytes,
                hiLayerResponse = iso.hiLayerResponse,
                nfcA = NfcA.get(tag)?.let { "ATQA ${it.atqa.hex()} · SAK %02X".format(it.sak.toInt() and 0xFF) },
                nfcB = NfcB.get(tag)?.let { "Application data ${it.applicationData.hex()} · Protocol info ${it.protocolInfo.hex()}" },
                maxTransceive = iso.maxTransceiveLength,
                extendedLength = iso.isExtendedLengthApduSupported,
            )
            val card = com.ravkavdebug.nfc.Transport { iso.transceive(it) }
            CardReader(previous?.let { ResumingTransport(card, it) } ?: card, CardReader.Options(
                sweepSfis = state.sweep, readHeaders = state.headers, challenge = state.challenge,
            ), onProgress = { n -> runOnUiThread { state.progress = n } }).read(info)
        } catch (e: Exception) {
            runOnUiThread { state.reading = false; state.message = "Couldn't talk to the card: ${e.message ?: e.javaClass.simpleName}" }
            return
        } finally {
            try { iso.close() } catch (_: Exception) {}
        }
        save(dump)
        runOnUiThread {
            state.reading = false
            state.dump = dump
            state.compareWith = null
            if (dump.error == null) state.expected = dump.log.size
            if (dump.reused > 0) state.message = "Resumed: ${dump.reused} reads reused from the previous tap."
            refreshHistory()
        }
    }

    /**
     * Keeps every read in app-private storage: the raw log (.rkd, which History opens and
     * compares) and the unmasked text in both layouts, so a read can be pulled over adb
     * (`run-as com.ravkavdebug`). Other apps can't read it.
     */
    private fun save(d: CardDump) {
        try {
            DumpStore.save(dumpDir, d)
            val stamp = DumpStore.stamp(d.time)
            for (l in Layout.entries) {
                java.io.File(dumpDir, "$stamp-${l.name.lowercase()}.txt").writeText(Report.text(d, false, l))
            }
        } catch (_: Exception) {
            // Saving is a convenience; the screen still shows the read.
        }
    }

    private fun share() {
        val d = state.dump ?: return
        val text = Report.text(d, state.mask, state.layout)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Rav-Kav dump")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "Share dump"))
    }
}
