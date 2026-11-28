# Rav-Kav Debug

An Android app that reads an Israeli Rav-Kav card over NFC and shows everything on it: every
file the card lets anyone read, every field with its bit position, and every command sent.

It's **read-only**. It sends only SELECT, READ RECORD and GET CHALLENGE. It never writes, and it
never opens a secure session, which would use up one step of the card's transaction counter.

## What it shows

- **Summary:** the card number, the network, the issue and expiry dates, whether the card is
  anonymous or personal, and the stored value and other contracts.
  - **Journeys:** each entry grouped with the later stamps that point back to it, so a trip
    shows as one item: from stop, to stop, how long, what was paid.
  - **Every event:** operator, line with its GTFS route, price, stop name, vehicle.
- **Decoded:** each record field by field, using EN1545 layouts:
  - each field's bit offset and length, its raw bits and its decoded value
  - which bitmap bits switched optional fields on or off
  - any bits left over after the last field
- **Files:** the full file map (`/0002` ICC, `/0003` ID, `/2000/20xx` Ticketing, `/2F10`
  Free), including:
  - each file's SFI, its records as hex, why reading stopped, and its header (record size and
    count, access conditions)
  - the access rights for each file: as the card's header states them, decoded, next to the
    article's table
  - the application's FCI as a TLV tree, with the Calypso startup bytes
  - the NFC tag details
  - the transaction counter, from GET CHALLENGE
  - a sweep of the other SFIs (1–31), in case there are files not on the map
- **APDU log:** every command and response, with the status word explained.

**Saved reads.** Every read is kept on the phone as its raw command log (`.rkd`). The history
button opens an older read, or compares it with the one on screen: the transaction counter, the
counters, and every changed record, field by field. That shows what a tap at a validator
writes. A saved read is rebuilt by replaying its log through the same reader code, so it looks
exactly like a live read.

**Card lost mid-read?** The records read so far stay on screen. Tap again: what the first tap
already read is reused and only the rest is read from the card. The header counts the commands
as they go.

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
by `tools/cardpeek_strings.py`.

Operators, stops and lines come from the Ministry of Transport's GTFS feed: the card's operator
bytes are the GTFS `agency_id`, its location is the `stop_code`, and its line number is the
`route_short_name` (Egged adds 1000s). `tools/gtfs_tables.py` turns `agency.txt`, `stops.txt` and
`routes.txt` into `app/src/main/resources/gtfs.tsv` (34,000 stops, 2,400 lines; the November 2026
feed). Rerun it to refresh:

```bash
python -I tools/gtfs_tables.py <folder with the three files> app/src/main/resources
```

## Sources

- **File tree and card behaviour:** the file tree, record counts, counters file, access rights,
  ATR bytes, transaction counter, and CLA 0x94 come from Tomer Hadad,
  [*The technical side of the Rav-Kav card*](https://www.digitalwhisper.co.il/files/Zines/0x7C/DW124-2-RavKavRE.pdf),
  Digital Whisper issue 124 (Dec 2020).
- **Field layouts and lookups:** [cardpeek](https://github.com/L1L1/cardpeek) and
  [Metrodroid](https://github.com/metrodroid/metrodroid), both GPLv3.
- **Startup-byte names:** Calypso's Keyple library.
- **Operators, stops, lines:** the Ministry of Transport's public GTFS feed
  (`gtfs.mot.gov.il`).

Fields named `…Unknown…` or `…Validity5` are on the card, but their meaning isn't public. Seeing
them across real cards is what this app is for.

## What a real card showed

From a personal card issued in 2022, with stored value and Tel Aviv light rail trips
(`app/src/test/resources/card-2026-11.rkd`, with a made-up serial, birth date and trips;
`RealCardTest` keeps it decoding the same):

- cardpeek's layout fits: the inverted contract start date equals the sale date, and the
  contract ends where cardpeek says, with the authenticator at bit 224.
- The card accepts CLA 00. Its event log holds 6 records, special events 4. There's no RT2
  application.
- The Free file's header says SFI 05, and that update and write need the debit key. The article
  says anyone can write it.
- An unknown file at SFI 10: one 29-byte record, all zero.
- The ID field holds 43, which fails the Israeli ID check digit, so it isn't the full ID.
- Each light rail tap writes an entry and a ₪0 type 4 record ("Prevalidate" in cardpeek). One
  came 25 minutes later at another stop and points back to the entry, so it looks more like an
  exit or transfer stamp. The app marks the type as uncertain.
- Every event sets extension bit 0x02. Both layouts give that field 32 bits, but only 18 are
  left on the record, the same value in every event.

## Build

```bash
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. It needs a phone with NFC.
Rav-Kav cards use ISO 14443-B.

## License

GPLv3 (see [LICENSE](LICENSE)), the same as cardpeek and Metrodroid, whose layouts and lookup
tables this app uses.
