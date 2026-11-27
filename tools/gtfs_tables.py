"""Builds the app's GTFS lookup tables from the Ministry of Transport feed.

Download https://gtfs.mot.gov.il/gtfsfiles/israel-public-transportation.zip, extract
agency.txt, stops.txt and routes.txt into a folder, then run:

    python -I tools/gtfs_tables.py <folder> app/src/main/resources

Writes gtfs.tsv with three tables (TABLE<TAB>KEY<TAB>VALUE):
  AGENCY  agency_id                 -> agency name (Hebrew)
  STOP    stop_code                 -> "name · city"
  ROUTE   agency_id.route_short_name -> "first route_long_name (+N variants)"
"""
import csv
import os
import re
import sys
from collections import OrderedDict


def rows(folder, name):
    with open(os.path.join(folder, name), encoding="utf-8-sig", newline="") as f:
        yield from csv.DictReader(f)


def clean(s):
    return re.sub(r"\s+", " ", s.replace("\t", " ")).strip()


def main(folder, out_dir):
    out = []

    for r in rows(folder, "agency.txt"):
        out.append(("AGENCY", r["agency_id"], clean(r["agency_name"])))

    stops = OrderedDict()
    for r in rows(folder, "stops.txt"):
        code = r["stop_code"].strip()
        if not code:
            continue
        city = re.search(r"עיר:\s*(.*?)\s*(רציף:|$)", r["stop_desc"])
        name = clean(r["stop_name"]) + (" · " + clean(city.group(1)) if city and city.group(1).strip() else "")
        # Stations (location_type 1) name the whole place; platforms share the code.
        if code not in stops or r["location_type"] == "1":
            stops[code] = name
    out += [("STOP", k, v) for k, v in sorted(stops.items(), key=lambda kv: int(kv[0]) if kv[0].isdigit() else 0)]

    routes = OrderedDict()
    for r in rows(folder, "routes.txt"):
        key = f'{r["agency_id"]}.{r["route_short_name"].strip()}'
        # "A-city<->B-city-10" -> "A-city ⇄ B-city"; the trailing -NN is the direction/variant.
        name = re.sub(r"-[0-9A-Z#]+$", "", clean(r["route_long_name"])).replace("<->", " ⇄ ")
        routes.setdefault(key, []).append(name)
    for key, names in routes.items():
        # The two directions of one route are the same line: count "A ⇄ B" and "B ⇄ A" once.
        uniq = list(OrderedDict((frozenset(n.split(" ⇄ ")), n) for n in names).values())
        extra = f" (+{len(uniq) - 1} more variants)" if len(uniq) > 1 else ""
        out.append(("ROUTE", key, uniq[0] + extra))

    with open(os.path.join(out_dir, "gtfs.tsv"), "w", encoding="utf-8", newline="\n") as f:
        for t, k, v in out:
            f.write(f"{t}\t{k}\t{v}\n")
    print(f"{sum(1 for o in out if o[0] == 'AGENCY')} agencies, {len(stops)} stops, {len(routes)} routes")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
