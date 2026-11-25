"""Converts cardpeek's etc/ravkav-strings.lua (GPLv3) into app/src/main/resources/ravkav-strings.tsv.

Usage: python -I tools/cardpeek_strings.py path/to/ravkav-strings.lua > app/src/main/resources/ravkav-strings.tsv

Output lines: TABLE<TAB>KEY<TAB>VALUE. Nested tables (CONTRACT_DESCRIPTIONS: [etta] = { [ettb] = ... })
get KEY "etta.ettb". Bus stops are not in cardpeek (it says to use GTFS stops.txt).
"""
import re
import sys

KEEP = {
    "RAVKAV_ISSUERS", "RAVKAV_COMPANIES", "RAVKAV_PROFILES", "RAVKAV_ROUTES", "RAVKAV_RAIL_LOCATIONS",
    "RAVKAV_RAIL_LOCATIONS2", "RAVKAV_LINE_TYPES", "RAVKAV_EVENT_TYPES", "RAVKAV_TICKET_TYPES",
    "RAVKAV_VALIDITY_TYPES", "RAVKAV_INTERCHANGE_AREAS", "RAVKAV_METROPOLIS", "RAVKAV_CONTRACT_DESCRIPTIONS",
    "RAVKAV_CONTRACT_TYPES",
}

table_re = re.compile(r'^\s*(RAVKAV_[A-Z0-9_]+)\s*=\s*\{')
entry_re = re.compile(r'^\s*\[(\d+)\]\s*=\s*"((?:[^"\\]|\\.)*)"')
nested_re = re.compile(r'^\s*\[(\d+)\]\s*=\s*\{\s*(.*)$')


def unescape(s):
    return re.sub(r'\\(.)', r'\1', s)


def main(path):
    table = None
    outer = None
    out = sys.stdout
    with open(path, encoding="utf-8") as f:
        for raw in f:
            line = raw.split("--", 1)[0] if not raw.lstrip().startswith("[") else raw
            m = table_re.match(line)
            if m:
                table = m.group(1) if m.group(1) in KEEP else None
                outer = None
                continue
            if table is None:
                continue
            n = nested_re.match(raw)
            if n:
                outer = n.group(1)
                rest = n.group(2)
                e = entry_re.match(rest)
                if e:
                    out.write(f"{table[7:]}\t{outer}.{e.group(1)}\t{unescape(e.group(2))}\n")
                continue
            e = entry_re.match(raw)
            if e:
                key = f"{outer}.{e.group(1)}" if outer else e.group(1)
                out.write(f"{table[7:]}\t{key}\t{unescape(e.group(2))}\n")
                continue
            stripped = raw.strip()
            if stripped.startswith("}"):
                if outer is not None:
                    outer = None
                else:
                    table = None


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    main(sys.argv[1])
