# Rav-Kav Debug

An Android app that reads an Israeli Rav-Kav card over NFC and shows everything on it: every
file the card lets anyone read, every field with its bit position, and every command sent.

It's **read-only**. It sends only SELECT, READ RECORD and GET CHALLENGE. It never writes, and it
never opens a secure session, which would use up one step of the card's transaction counter.

## What it shows

- **Summary:** the card number, the network, the issue and expiry dates, whether the card is
  anonymous or personal, the stored value and other contracts, and the trip and top-up history
  (operator, line, price, location, vehicle).
- **Decoded:** each record field by field, using EN1545 layouts:
  - each field's bit offset and length, its raw bits and its decoded value
  - which bitmap bits switched optional fields on or off
  - any bits left over after the last field
- **Files:** the full file map (`/0002` ICC, `/0003` ID, `/2000/20xx` Ticketing, `/2F10`
  Free), including:
  - each file's SFI, its records as hex, why reading stopped, and its header (record size and
    count, access conditions)
  - the access rights for each file
  - the application's FCI as a TLV tree, with the Calypso startup bytes
  - the NFC tag details
  - the transaction counter, from GET CHALLENGE
  - a sweep of the other SFIs (1–31), in case there are files not on the map
- **APDU log:** every command and response, with the status word explained.

**Share** exports all of this as text. The eye button hides personal data (ID number, birth
date, and the raw environment and ID records). It's on by default, and Share follows it.

## Sources

- The field layouts follow [Metrodroid](https://github.com/metrodroid/metrodroid)'s Rav-Kav
  implementation (GPLv3).
- The file tree, record counts, counters file, access rights, ATR bytes and transaction
  counter come from Tomer Hadad,
  [*The technical side of the Rav-Kav card*](https://www.digitalwhisper.co.il/files/Zines/0x7C/DW124-2-RavKavRE.pdf),
  Digital Whisper issue 124 (Dec 2020).
- The startup-byte names come from Calypso's Keyple library.

Fields named `…Unknown…` are on the card, but their meaning isn't public. Seeing them across
real cards is what this app is for.

Operator names assume Rav-Kav's operator byte uses the Ministry of Transport operator ids (the
GTFS `agency_id`). Location ids look like GTFS stop codes. Neither has been confirmed.

## Build

```bash
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. It needs a phone with NFC.
Rav-Kav cards use ISO 14443-B.
