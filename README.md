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
date, profiles, company, and the raw environment and ID records). It's on by default, and Share follows it.

## Two layouts, side by side

The Rav-Kav data model is classified, so there are two public reverse-engineered layouts, and
they disagree in places. The **Layout** switch decodes the same bits either way:

- **cardpeek** (the default). This is cardpeek's `scripts/calypso/c376.lua` by Anthony Berkow
  (2013–2017). It's the more complete of the two:
  - **Environment:** the holder's company and company ID, and up to two discount profiles
    (student, senior…), each with a valid-until date.
  - **Contracts:** the start date is stored inverted (XOR 0x3FFF). The 11-bit tariff splits into
    transport access, counter use and ticket type (ETT_A). There are "valid months" rules and a
    contract profile. A list of validity locations follows (route clusters, zones, rail origin
    and destination, contract type). A contract authenticator sits at bit 224.
  - **Events:** a line type and an event type, 8 contract priorities, an interchange area, and
    a 25-bit field under bitmap bit 0x20. The price extension only exists when that bit is clear.
  - **Line numbers:** cardpeek reads the line at a fixed bit offset per operator. That reading is
    shown next to the line field from the bitmap.
- **Metrodroid.** This is Metrodroid's `transit/ravkav`, which leaves more fields as unknowns.

The lookup tables (operators, profiles, companies, line and event types, ticket and contract
types, 558 predefined contract types, rail stations, route clusters, interchange areas) are
converted from cardpeek's `etc/ravkav-strings.lua` into `app/src/main/resources/ravkav-strings.tsv`
by `tools/cardpeek_strings.py`. Current operator names come from the Ministry of Transport ids
(the GTFS `agency_id`). For ids that list doesn't have, the app falls back to cardpeek's older
issuer table. Bus stops aren't in cardpeek, which says to use GTFS `stops.txt`, so the app shows
each stop's stop code.

## Sources

- **File tree and card behaviour:** the file tree, record counts, counters file, access rights,
  ATR bytes, transaction counter, and CLA 0x94 come from Tomer Hadad,
  [*The technical side of the Rav-Kav card*](https://www.digitalwhisper.co.il/files/Zines/0x7C/DW124-2-RavKavRE.pdf),
  Digital Whisper issue 124 (Dec 2020).
- **Field layouts and lookups:** [cardpeek](https://github.com/L1L1/cardpeek) and
  [Metrodroid](https://github.com/metrodroid/metrodroid), both GPLv3.
- **Startup-byte names:** Calypso's Keyple library.

Fields named `…Unknown…` or `…Validity5` are on the card, but their meaning isn't public. Seeing
them across real cards is what this app is for.

## Build

```bash
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. It needs a phone with NFC.
Rav-Kav cards use ISO 14443-B.
