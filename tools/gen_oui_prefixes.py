#!/usr/bin/env python3
"""Generate the compact offline OUI -> vendor table for Hogar (C3).

Source data: the IEEE MA-L registry (public). Fetch once, then run:

    python tools/gen_oui_prefixes.py path/to/oui.csv
    # writes app/src/main/assets/lan/oui_prefixes.tsv directly

Use `--out -` to print to stdout instead. The script writes UTF-8 with LF line
endings itself: a Windows shell redirect (`>`) would produce UTF-16 and the
asset must be plain UTF-8 for `OuiVendor.parse`.

Only organizations that match the home-device vendors we want to name (TVs,
phones, network gear, smart-home chips) are kept, one short display name each,
so the asset stays small and readable instead of shipping the whole registry.
The output is a TSV `PREFIX\tVendor` sorted by prefix; the app reads it into a
map keyed by the first three MAC octets (uppercase hex, no separators).

The mapping below is the reproduction contract: change a vendor only by editing
this file and re-running it, never by hand-editing the asset.
"""

from __future__ import annotations

import csv
import sys

# Longest match first: a more specific organization string wins over a generic
# vendor prefix (e.g. "Huawei Device" before "Huawei").
# (organization substring, display vendor)
VENDORS: list[tuple[str, str]] = [
    ("LG Innotek", "LG"),
    ("LG Electronics", "LG"),
    ("LGE ", "LG"),
    ("Samsung Electronics", "Samsung"),
    ("Samsung Electro-Mechanics", "Samsung"),
    ("Xiaomi Communications", "Xiaomi"),
    ("Xiaomi Inc", "Xiaomi"),
    ("Beijing Xiaomi", "Xiaomi"),
    ("Huawei Device", "Huawei"),
    ("Huawei Technologies", "Huawei"),
    ("TP-LINK", "TP-Link"),
    ("TP-Link", "TP-Link"),
    ("Google, Inc.", "Google"),
    ("Google LLC", "Google"),
    ("Amazon Technologies", "Amazon"),
    ("Apple, Inc.", "Apple"),
    ("Apple Inc", "Apple"),
    ("Roku, Inc", "Roku"),
    ("Roku Inc", "Roku"),
    ("Sony Corporation", "Sony"),
    ("Sony Interactive", "Sony"),
    ("Signify", "Philips"),
    ("Philips Lighting", "Philips"),
    ("Philips Consumer", "Philips"),
    ("Allterco Robotics", "Shelly"),
    ("Espressif", "Espressif"),
    ("Tuya Smart", "Tuya"),
    ("Hangzhou Tuya", "Tuya"),
    ("Hisense", "Hisense"),
    ("TCL ", "TCL"),
    ("TCL Technoly", "TCL"),
    ("Realtek", "Realtek"),
    ("Broadcom", "Broadcom"),
    ("Intel Corporate", "Intel"),
    ("Intel Corporation", "Intel"),
    ("ASUSTek", "ASUS"),
    ("Ubiquiti", "Ubiquiti"),
    ("MERCUSYS", "Mercusys"),
    ("ZTE Corporation", "ZTE"),
    ("ZTE ", "ZTE"),
    ("Nintendo", "Nintendo"),
    ("Microsoft Corporation", "Microsoft"),
    ("Microsoft", "Microsoft"),
]


# Prefixes for vendors the snapshot lists under a name the filter misses or
# that are newer than the CSV. Each one is verified against its IEEE record.
CURATED_PREFIXES: dict[str, str] = {
    # Shelly Europe LTD (formerly Allterco Robotics), MA-L, registered 2026-07-28.
    "8400EC": "Shelly",
}


def vendor_for(organization: str) -> str | None:
    haystack = organization.casefold()
    for needle, name in VENDORS:
        if needle.casefold() in haystack:
            return name
    return None


def main() -> int:
    arguments = [arg for arg in sys.argv[1:] if arg != "--out"]
    out_path: str | None = None
    if "--out" in sys.argv:
        index = sys.argv.index("--out")
        if index + 1 < len(sys.argv):
            out_path = sys.argv[index + 1]
            arguments = [arg for arg in arguments if arg != out_path]
    if len(arguments) != 1:
        sys.stderr.write("usage: gen_oui_prefixes.py <oui.csv> [--out <tsv|->]\n")
        return 2
    rows: dict[str, str] = {}
    with open(arguments[0], newline="", encoding="utf-8", errors="replace") as handle:
        # IEEE CSV columns: Registry,Assignment,Organization Name,Organization Address
        reader = csv.DictReader(handle)
        for row in reader:
            assignment = (row.get("Assignment") or "").strip().upper()
            if len(assignment) != 6:
                continue
            organization = (row.get("Organization Name") or "").strip()
            if not organization:
                continue
            vendor = vendor_for(organization)
            if vendor is None:
                continue
            rows.setdefault(assignment, vendor)
    for prefix, vendor in CURATED_PREFIXES.items():
        rows.setdefault(prefix, vendor)
    text = "".join(f"{prefix}\t{rows[prefix]}\n" for prefix in sorted(rows))
    if out_path is None or out_path == "-":
        sys.stdout.reconfigure(encoding="utf-8", newline="\n")
        sys.stdout.write(text)
    else:
        with open(out_path, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(text)
    sys.stderr.write(f"{len(rows)} prefixes\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
