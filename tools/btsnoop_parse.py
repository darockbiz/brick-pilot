"""
Extrage din jurnalul Bluetooth al unui telefon Android (btsnoop_hci.log) tot
ce a scris aplicația în caracteristicile GATT și ce a răspuns dispozitivul.

Primește fie fișierul btsnoop_hci.log, fie direct arhiva .zip făcută cu
`adb bugreport` (caută singur jurnalul înăuntru).

    py tools/btsnoop_parse.py bugreport.zip
    py tools/btsnoop_parse.py btsnoop_hci.log --handle 0x0016
    py tools/btsnoop_parse.py bugreport.zip --notify      # și notificările

La final afișează un rezumat: pe ce handle s-a scris cel mai mult și valorile
distincte trimise, adică exact comenzile de care avem nevoie.
"""

from __future__ import annotations

import argparse
import collections
import io
import struct
import sys
import zipfile
from datetime import datetime, timedelta, timezone

Y2K = datetime(2000, 1, 1, tzinfo=timezone.utc)
BTSNOOP_Y2K_US = 0x00DCDDB30F2F8000  # microsecunde de la anul 0 la 2000-01-01

ATT_OPS = {
    0x12: "WRITE_REQ",
    0x52: "WRITE_CMD",
    0x1B: "NOTIFY",
    0x1D: "INDICATE",
    0x0A: "READ_REQ",
    0x0B: "READ_RSP",
}


def load_snoop(path: str) -> bytes:
    if path.lower().endswith(".zip"):
        with zipfile.ZipFile(path) as z:
            names = [n for n in z.namelist() if "btsnoop" in n.lower() and not n.endswith("/")]
            if not names:
                sys.exit("Arhiva nu conține niciun btsnoop_hci.log. Verifică dacă jurnalul HCI era pornit.")
            # cel mai mare = jurnalul complet, nu cel filtrat / vechi
            names.sort(key=lambda n: z.getinfo(n).file_size, reverse=True)
            print(f"Folosesc {names[0]} din arhivă ({z.getinfo(names[0]).file_size} octeți)")
            return z.read(names[0])
    with open(path, "rb") as f:
        return f.read()


def records(data: bytes):
    """(timestamp, direcție, pachet H4) pentru fiecare înregistrare btsnoop."""
    if data[:8] != b"btsnoop\0":
        sys.exit("Fișierul nu e în format btsnoop.")
    _version, datalink = struct.unpack(">II", data[8:16])
    pos = 16
    while pos + 24 <= len(data):
        _orig, incl, flags, _drops, ts = struct.unpack(">IIIIq", data[pos:pos + 24])
        pkt = data[pos + 24:pos + 24 + incl]
        pos += 24 + incl
        received = bool(flags & 1)  # 0 = trimis de telefon, 1 = primit
        if datalink == 1001:  # HCI fără octetul de tip H4
            kind = 0x04 if flags & 2 else 0x02
            pkt = bytes([kind]) + pkt
        yield Y2K + timedelta(microseconds=ts - BTSNOOP_Y2K_US), received, pkt


def att_packets(data: bytes):
    """Reasamblează L2CAP pe canalul ATT (CID 4) și întoarce pachetele ATT."""
    partial: dict[tuple[int, bool], bytearray] = {}
    expected: dict[tuple[int, bool], int] = {}
    for ts, received, pkt in records(data):
        if not pkt or pkt[0] != 0x02 or len(pkt) < 5:
            continue
        hdr, length = struct.unpack("<HH", pkt[1:5])
        conn, pb = hdr & 0x0FFF, (hdr >> 12) & 0x3
        payload = pkt[5:5 + length]
        key = (conn, received)
        if pb in (0x0, 0x2):  # început de pachet L2CAP
            if len(payload) < 4:
                continue
            l2len, cid = struct.unpack("<HH", payload[:4])
            if cid != 0x0004:
                partial.pop(key, None)
                continue
            partial[key] = bytearray(payload[4:])
            expected[key] = l2len
        elif pb == 0x1 and key in partial:  # continuare
            partial[key] += payload
        else:
            continue
        if key in partial and len(partial[key]) >= expected[key]:
            yield ts, received, conn, bytes(partial.pop(key)[:expected[key]])


def main():
    p = argparse.ArgumentParser(description="Scrierile GATT dintr-un jurnal btsnoop Android")
    p.add_argument("file", help="btsnoop_hci.log sau arhiva .zip de la adb bugreport")
    p.add_argument("--handle", help="doar acest handle, ex. 0x0016")
    p.add_argument("--notify", action="store_true", help="arată și notificările primite")
    args = p.parse_args()
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")

    want = int(args.handle, 16) if args.handle else None
    data = load_snoop(args.file)
    writes: dict[int, collections.Counter] = collections.defaultdict(collections.Counter)
    shown = 0
    for ts, received, conn, att in att_packets(data):
        op = att[0]
        if op not in ATT_OPS or len(att) < 3:
            continue
        name = ATT_OPS[op]
        handle = struct.unpack("<H", att[1:3])[0]
        value = att[3:]
        if want is not None and handle != want:
            continue
        if name in ("NOTIFY", "INDICATE") and not args.notify:
            continue
        if name in ("READ_REQ", "READ_RSP"):
            continue
        if name.startswith("WRITE"):
            writes[handle][value] += 1
        arrow = "<-" if received else "->"
        local = ts.astimezone().strftime("%H:%M:%S.%f")[:-3]
        print(f"{local} {arrow} conn {conn:03x} {name:<9} handle 0x{handle:04X}: {value.hex(' ')}")
        shown += 1

    print(f"\n{shown} pachete afișate.")
    if not writes:
        print("Nicio scriere GATT. Verifică dacă jurnalul HCI era pornit ÎNAINTE de a deschide aplicația CaDA.")
        return
    print("\nRezumat scrieri (handle: număr total, valori distincte):")
    for handle, counter in sorted(writes.items(), key=lambda kv: -sum(kv[1].values())):
        print(f"  handle 0x{handle:04X}: {sum(counter.values())} scrieri, {len(counter)} valori distincte")
        for value, n in counter.most_common(25):
            print(f"      {n:>5} x  {value.hex(' ')}")


if __name__ == "__main__":
    main()
