"""
Descoperirea protocolului Bluetooth al hub-ului CaDA (CaDA bot / CaDA hub cu 2 motoare).

Hub-urile CaDA (și altele asemănătoare, ex. Mould King) pot funcționa în două feluri:
  A) GATT: telefonul se CONECTEAZĂ la hub și scrie într-o caracteristică
     (ca la LEGO Technic Hub, pe care îl folosește deja aplicația).
  B) Fără conexiune (advertising): telefonul / telecomanda doar EMIT pachete
     BLE de advertising cu "manufacturer data" care conțin comenzile,
     iar hub-ul le ascultă. Laptopul le poate vedea pe toate.

Scriptul are patru comenzi:

  scan    Listează tot ce emite BLE în jur, 15 s, și marchează candidații.
              py tools/cada_discover.py scan
              py tools/cada_discover.py scan --time 30 --all

  sniff   Ascultă continuu și afișează DOAR pachetele care se schimbă, cu octeții
          modificați marcați. Pornește hub-ul și telecomanda lângă laptop, apoi
          apasă pe rând fiecare buton (înainte, înapoi, stânga, dreapta, lumini).
          Dacă telecomanda e BLE, vezi aici exact octeții fiecărei comenzi.
          Merge la fel cu aplicația oficială CaDA pe telefon.
              py tools/cada_discover.py sniff --min-rssi -60
              py tools/cada_discover.py sniff --address AA:BB:CC:DD:EE:FF

  gatt    Se conectează la un dispozitiv și listează serviciile, caracteristicile
          (read / write / notify), citește ce se poate citi și ascultă notificările.
              py tools/cada_discover.py gatt AA:BB:CC:DD:EE:FF

  write   Trimite octeți brut într-o caracteristică, pentru experimente.
              py tools/cada_discover.py write AA:BB:CC:DD:EE:FF <uuid-caracteristica> "01 02 ff"

Tot ce se vede se salvează și în tools/logs/*.jsonl pentru analiză ulterioară.

Necesită: py -m pip install bleak
"""

from __future__ import annotations

import argparse
import asyncio
import json
import re
import sys
import time
from datetime import datetime
from pathlib import Path

from bleak import BleakClient, BleakScanner
from bleak.backends.device import BLEDevice
from bleak.backends.scanner import AdvertisementData

sys.path.insert(0, str(Path(__file__).resolve().parent))
from cada_protocol import cada_decrypt, rf_decode  # noqa: E402

LOG_DIR = Path(__file__).resolve().parent / "logs"

# Producători comuni care nu ne interesează (telefoane, laptopuri, căști)
KNOWN_COMPANIES = {
    0x004C: "Apple",
    0x0006: "Microsoft",
    0x0075: "Samsung",
    0x00E0: "Google",
    0x0087: "Garmin",
    0x0157: "Huawei",
    0x038F: "Xiaomi",
    0x0397: "LEGO",
}

# Nume care sugerează un hub de jucărie / telecomandă
CANDIDATE_NAME = re.compile(r"cada|c5\d|c6\d|c7\d|mould|\bmk\b|hub|rc|car|bot|brick|toy|remote", re.I)


def hexs(data: bytes) -> str:
    return data.hex(" ")


def company_name(cid: int) -> str:
    return KNOWN_COMPANIES.get(cid, "necunoscut")


def is_candidate(dev: BLEDevice, adv: AdvertisementData) -> bool:
    name = adv.local_name or dev.name or ""
    if name and CANDIDATE_NAME.search(name):
        return True
    # Producător necunoscut în manufacturer data = posibil hub chinezesc
    return any(cid not in KNOWN_COMPANIES for cid in adv.manufacturer_data)


def adv_signature(adv: AdvertisementData) -> dict:
    return {
        "name": adv.local_name,
        "mfr": {f"0x{cid:04X}": d.hex() for cid, d in sorted(adv.manufacturer_data.items())},
        "svc_data": {u: d.hex() for u, d in sorted(adv.service_data.items())},
        "svc_uuids": sorted(adv.service_uuids),
        "tx": adv.tx_power,
    }


class JsonlLog:
    def __init__(self, kind: str):
        LOG_DIR.mkdir(parents=True, exist_ok=True)
        self.path = LOG_DIR / f"{kind}_{datetime.now():%Y%m%d_%H%M%S}.jsonl"
        self.f = self.path.open("w", encoding="utf-8")

    def write(self, **rec):
        rec["t"] = round(time.time(), 3)
        self.f.write(json.dumps(rec, ensure_ascii=False) + "\n")
        self.f.flush()

    def close(self):
        self.f.close()


def print_device(dev: BLEDevice, adv: AdvertisementData, mark: str = ""):
    name = adv.local_name or dev.name or "(fără nume)"
    print(f"{mark}{dev.address}  RSSI {adv.rssi:>4}  {name}")
    for cid, data in adv.manufacturer_data.items():
        print(f"      manufacturer 0x{cid:04X} ({company_name(cid)}) [{len(data)} B]: {hexs(data)}")
    for uuid, data in adv.service_data.items():
        print(f"      service data {uuid}: {hexs(data)}")
    if adv.service_uuids:
        print(f"      servicii: {', '.join(adv.service_uuids)}")


# ---------------------------------------------------------------- scan

async def cmd_scan(args):
    print(f"Scanez {args.time} s ... (ține hub-ul pornit și aproape de laptop)\n")
    found = await BleakScanner.discover(timeout=args.time, return_adv=True, scanning_mode="active")
    log = JsonlLog("scan")
    items = sorted(found.values(), key=lambda p: p[1].rssi, reverse=True)
    cands = 0
    for dev, adv in items:
        cand = is_candidate(dev, adv)
        log.write(address=dev.address, rssi=adv.rssi, candidate=cand, **adv_signature(adv))
        if not cand and not args.all:
            continue
        cands += cand
        print_device(dev, adv, "* " if cand else "  ")
        print()
    log.close()
    print(f"{len(items)} dispozitive, {cands} candidați (marcați cu *). Log: {log.path}")
    if not args.all:
        print("Folosește --all ca să vezi tot.")
    print("\nPas următor: rulează 'sniff' și apasă butoanele telecomenzii,")
    print("apoi 'gatt <adresă>' pe candidatul care pare a fi hub-ul.")


# ---------------------------------------------------------------- sniff

def diff_hex(old: bytes | None, new: bytes) -> str:
    """Hex cu octeții schimbați față de pachetul anterior puși între [ ]."""
    out = []
    for i, b in enumerate(new):
        changed = old is None or i >= len(old) or old[i] != b
        out.append(f"[{b:02x}]" if changed and old is not None else f"{b:02x}")
    return " ".join(out)


async def cmd_sniff(args):
    want = args.address.upper() if args.address else None
    last: dict[tuple[str, str], bytes] = {}
    seen_names: dict[str, str] = {}
    log = JsonlLog("sniff")
    count = 0

    def on_adv(dev: BLEDevice, adv: AdvertisementData):
        nonlocal count
        if want and dev.address.upper() != want:
            return
        if adv.rssi < args.min_rssi:
            return
        if not want and not args.all and not is_candidate(dev, adv):
            return
        name = adv.local_name or dev.name
        if name:
            seen_names[dev.address] = name
        name = seen_names.get(dev.address, "?")

        fields = [(f"mfr 0x{cid:04X}", d) for cid, d in adv.manufacturer_data.items()]
        fields += [(f"svc {u[4:8]}", d) for u, d in adv.service_data.items()]
        for label, data in fields:
            key = (dev.address, label)
            old = last.get(key)
            if old == data:
                continue
            last[key] = data
            count += 1
            ts = datetime.now().strftime("%H:%M:%S.%f")[:-3]
            tag = "NOU " if old is None else "SCHIMB"
            print(f"{ts} {tag} {dev.address} {name:<14} RSSI {adv.rssi:>4} {label} [{len(data)}]: {diff_hex(old, data)}")
            log.write(address=dev.address, name=name, rssi=adv.rssi, field=label, data=data.hex())

    print("Ascult pachetele BLE. Apasă câte un buton pe telecomandă, cu pauză între ele.")
    print("Octeții schimbați apar între [ ]. Ctrl+C pentru oprire.\n")
    scanner = BleakScanner(detection_callback=on_adv, scanning_mode="active")
    await scanner.start()
    try:
        if args.time:
            await asyncio.sleep(args.time)
        else:
            while True:
                await asyncio.sleep(1)
    except (asyncio.CancelledError, KeyboardInterrupt):
        pass
    finally:
        await scanner.stop()
        log.close()
        print(f"\n{count} pachete diferite salvate în {log.path}")


# ---------------------------------------------------------------- gatt

async def cmd_gatt(args):
    print(f"Mă conectez la {args.address} ...")
    log = JsonlLog("gatt")

    def on_notify(char, data: bytearray):
        ts = datetime.now().strftime("%H:%M:%S.%f")[:-3]
        print(f"  {ts} NOTIFY {char.uuid}: {hexs(bytes(data))}")
        log.write(kind="notify", char=char.uuid, data=bytes(data).hex())

    async with BleakClient(args.address, timeout=20) as client:
        print(f"Conectat. MTU {client.mtu_size}\n")
        notify_chars = []
        for svc in client.services:
            print(f"SERVICIU {svc.uuid}  {svc.description}")
            log.write(kind="service", uuid=svc.uuid, desc=svc.description)
            for ch in svc.characteristics:
                props = ",".join(ch.properties)
                print(f"  caracteristică {ch.uuid}  handle 0x{ch.handle:04X}  [{props}]  {ch.description}")
                rec = dict(kind="char", service=svc.uuid, uuid=ch.uuid, handle=ch.handle, props=ch.properties)
                if "read" in ch.properties:
                    try:
                        val = bytes(await client.read_gatt_char(ch))
                        text = val.decode("utf-8", "ignore") if all(32 <= b < 127 for b in val) and val else ""
                        print(f"      valoare: {hexs(val)}  {repr(text) if text else ''}")
                        rec["value"] = val.hex()
                    except Exception as e:  # noqa: BLE001
                        print(f"      citire eșuată: {e}")
                for d in ch.descriptors:
                    print(f"      descriptor {d.uuid}  handle 0x{d.handle:04X}")
                log.write(**rec)
                if "notify" in ch.properties or "indicate" in ch.properties:
                    notify_chars.append(ch)
            print()

        for ch in notify_chars:
            try:
                await client.start_notify(ch, on_notify)
                print(f"Abonat la notificări: {ch.uuid}")
            except Exception as e:  # noqa: BLE001
                print(f"Nu mă pot abona la {ch.uuid}: {e}")

        if notify_chars:
            print(f"\nAscult notificările {args.listen} s (mișcă hub-ul / apasă butonul lui) ...")
            await asyncio.sleep(args.listen)
    log.close()
    print(f"\nLog: {log.path}")
    print("Caracteristicile cu 'write' / 'write-without-response' sunt cele prin care probabil se comandă motoarele.")


# ---------------------------------------------------------------- write

async def cmd_write(args):
    data = bytes.fromhex(args.hex.replace(" ", "").replace(":", ""))
    async with BleakClient(args.address, timeout=20) as client:
        ch = client.services.get_characteristic(args.char)
        if ch is None:
            sys.exit(f"Caracteristica {args.char} nu există pe dispozitiv.")
        response = "write" in ch.properties and not args.no_response

        def on_notify(c, d: bytearray):
            print(f"  NOTIFY {c.uuid}: {hexs(bytes(d))}")

        for c in client.services.characteristics.values():
            if "notify" in c.properties:
                try:
                    await client.start_notify(c, on_notify)
                except Exception:  # noqa: BLE001
                    pass

        for i in range(args.repeat):
            await client.write_gatt_char(ch, data, response=response)
            print(f"Trimis {hexs(data)} -> {ch.uuid} ({'cu' if response else 'fără'} răspuns)")
            await asyncio.sleep(args.interval)
        await asyncio.sleep(args.wait)


# ---------------------------------------------------------------- decode / record

def describe(data: bytes) -> str:
    """Interpretarea unui manufacturer data 0xFFF0 (CaDA / Mould King)."""
    for profile in ("mouldking", "cada"):
        plain = rf_decode(data, profile)
        if plain is not None:
            return f"radio {profile}, CRC ok: {hexs(plain)}"
    if len(data) == 16 and data[0] == 0x75:
        return (f"CaDA simplu: stare {data[1]:02x}  adresă {hexs(data[2:5])}  id {hexs(data[5:8])}"
                f"  | criptat {hexs(data[8:])} -> {hexs(cada_decrypt(data[8:]))}")
    return "format necunoscut"


def cmd_decode(args):
    files = [Path(f) for f in args.files] or sorted(LOG_DIR.glob("*.jsonl"))
    for path in files:
        print(f"== {path.name}")
        for line in path.open(encoding="utf-8"):
            r = json.loads(line)
            if r.get("field") != "mfr 0xFFF0":
                continue
            label = f"[{r['label']}] " if r.get("label") else ""
            print(f"{label}{r['address']}  {describe(bytes.fromhex(r['data']))}")


# Telecomandă de șenilată: fiecare motor are comanda lui, înainte / înapoi
RECORD_STEPS = [
    "NIMIC apăsat (telecomanda pornită, în repaus)",
    "motor STÂNGA ÎNAINTE, doar el, ținut apăsat",
    "motor STÂNGA ÎNAPOI, doar el, ținut apăsat",
    "motor DREAPTA ÎNAINTE, doar el, ținut apăsat",
    "motor DREAPTA ÎNAPOI, doar el, ținut apăsat",
    "AMÂNDOUĂ ÎNAINTE, ținute apăsat",
    "AMÂNDOUĂ ÎNAPOI, ținute apăsat",
    "STÂNGA ÎNAINTE + DREAPTA ÎNAPOI, ținute apăsat",
    "STÂNGA ÎNAPOI + DREAPTA ÎNAINTE, ținute apăsat",
    "LUMINI: apasă o dată (aprinde)",
    "LUMINI: apasă încă o dată (stinge)",
    "NIMIC apăsat din nou",
]


async def cmd_record(args):
    """Captură ghidată: fiecare pachet primește eticheta butonului apăsat."""
    log = JsonlLog("record")
    current = {"label": None}
    seen: dict[str, set] = {}

    def on_adv(dev: BLEDevice, adv: AdvertisementData):
        if current["label"] is None or adv.rssi < args.min_rssi:
            return
        data = adv.manufacturer_data.get(0xFFF0)
        if data is None:
            return
        key = f"{current['label']}|{dev.address}"
        bucket = seen.setdefault(key, set())
        if data in bucket:
            return
        bucket.add(data)
        log.write(label=current["label"], address=dev.address, name=adv.local_name, rssi=adv.rssi,
                  field="mfr 0xFFF0", data=data.hex())
        print(f"    {dev.address}  {hexs(data)}")

    scanner = BleakScanner(detection_callback=on_adv, scanning_mode="active")
    await scanner.start()
    loop = asyncio.get_running_loop()
    try:
        for i, step in enumerate(RECORD_STEPS, 1):
            await loop.run_in_executor(None, input, f"\n[{i}/{len(RECORD_STEPS)}] Pregătește: {step}. Apasă Enter și începe ...")
            current["label"] = step
            print(f"  înregistrez {args.time:.0f} s ...")
            await asyncio.sleep(args.time)
            current["label"] = None
            n = sum(len(v) for k, v in seen.items() if k.startswith(step + "|"))
            print(f"  gata: {n} pachete diferite. Poți elibera butonul.")
    finally:
        await scanner.stop()
        log.close()
    print(f'\nSalvat în {log.path}\nTrimite-mi fișierul sau rulează: py tools/cada_discover.py decode "{log.path}"')


# ---------------------------------------------------------------- probe (comenzi pe ghicite în FFF2)

HUB_ADDRESS = "DC:CA:11:23:01:FF"
FFF1 = "0000fff1-0000-1000-8000-00805f9b34fb"
FFF2 = "0000fff2-0000-1000-8000-00805f9b34fb"
FFF3 = "0000fff3-0000-1000-8000-00805f9b34fb"
HEARTBEAT = bytes.fromhex("335664000000bacc")


def frame(cmd: int, params: list[int]) -> bytes:
    """Formatul dedus din notificarea hub-ului: cmd, 5 parametri, suma parametrilor, 0xCC."""
    p = (params + [0] * 5)[:5]
    return bytes([cmd, *p, sum(p) & 0xFF, 0xCC])


async def cmd_probe(args):
    params = [int(x, 16) for x in args.params.split()]
    cmds = list(range(int(args.first, 16), int(args.last, 16) + 1))
    log = JsonlLog("probe")
    answers: list[str] = []

    def on_notify(char, data: bytearray):
        data = bytes(data)
        if data == HEARTBEAT:
            return
        msg = f"NOTIFY {char.uuid[4:8]}: {hexs(data)}"
        answers.append(msg)
        print(f"      <<< {msg}")
        log.write(kind="notify", char=char.uuid, data=data.hex())

    loop = asyncio.get_running_loop()
    print(f"Mă conectez la hub {args.address} ...")
    async with BleakClient(args.address, timeout=20) as client:
        for uuid in (FFF1, FFF3):
            try:
                await client.start_notify(uuid, on_notify)
            except Exception:  # noqa: BLE001
                pass
        print("Conectat. Ține mașina cu roțile în aer.\n")
        for g in range(0, len(cmds), args.group):
            group = cmds[g:g + args.group]
            print(f"Grupul {group[0]:02X}..{group[-1]:02X}:")
            for c in group:
                data = frame(c, params)
                answers.clear()
                for _ in range(args.repeat):
                    await client.write_gatt_char(args.char, data, response=False)
                    await asyncio.sleep(0.05)
                log.write(kind="write", char=args.char, data=data.hex(), answered=bool(answers))
                print(f"   {c:02X}: {hexs(data)}{'   <-- a răspuns' if answers else ''}")
            moved = (await loop.run_in_executor(None, input, "   S-a mișcat / aprins ceva? (d = da, Enter = nu, q = stop) ")).strip().lower()
            log.write(kind="answer", group=[group[0], group[-1]], moved=moved)
            if moved == "q":
                break
            if moved == "d":
                print(f"\n>>> Ceva s-a întâmplat în grupul {group[0]:02X}..{group[-1]:02X}. Notează-l și spune-mi.\n")
    log.close()
    print(f"\nDeconectat. Log: {log.path}")


# ---------------------------------------------------------------- drive (protocolul capturat din aplicația CaDA)

async def cmd_route(args):
    """Traseu de probă pe podea, cu valorile aplicației (Speed 100 %, Turn 100 %)."""
    from cada_protocol import HUB_WRITE, MOTOR_STOP, motors_command

    fwd = int(args.fwd, 16)
    pivot = int(args.pivot, 16)
    rev = 0x100 - pivot
    pl, pr = (rev, pivot), (pivot, rev)  # (stânga, dreapta): rotire la stânga, rotire la dreapta
    t, f = args.turn_time, args.fwd_time
    steps = [
        ("ÎNAINTE", fwd, fwd, f),
        ("STÂNGA pe loc", *pl, t),
        ("ÎNAINTE", fwd, fwd, f),
        ("DREAPTA pe loc", *pr, t),
        ("ÎNAINTE", fwd, fwd, f),
        ("DREAPTA pe loc", *pr, t),
        ("ÎNAINTE", fwd, fwd, f),
        ("STÂNGA pe loc", *pl, t),
    ]
    stop = motors_command(MOTOR_STOP, MOTOR_STOP)
    print(f"Mă conectez la hub {args.address} (telecomanda oprită) ...")
    async with BleakClient(args.address, timeout=20) as client:
        for i in range(args.delay, 0, -1):
            print(f"Pornesc în {i} s. Pune mașina pe podea, cu loc în jur. Ctrl+C oprește.", flush=True)
            await asyncio.sleep(1)
        try:
            for i, (name, m1, m2, secs) in enumerate(steps, 1):
                print(f"  {i}/{len(steps)} {name}: stânga {m1:02X}, dreapta {m2:02X}, {secs:.1f} s", flush=True)
                end = time.monotonic() + secs
                while time.monotonic() < end:
                    await client.write_gatt_char(HUB_WRITE, motors_command(m1, m2), response=False)
                    await asyncio.sleep(0.1)
                await client.write_gatt_char(HUB_WRITE, stop, response=False)
                await asyncio.sleep(args.pause)
        finally:
            await client.write_gatt_char(HUB_WRITE, stop, response=False)
            await asyncio.sleep(0.2)
    print("\nGata, motoarele oprite.")


async def cmd_spin(args):
    """Rotire pe loc: șenilele în sensuri opuse, ca la virajul aplicației."""
    from cada_protocol import HUB_WRITE, MOTOR_STOP, motors_command

    tests = [
        ("STÂNGA, cum trimite aplicația (84 %)", 0x15, 0xEA),
        ("DREAPTA, cum trimite aplicația (84 %)", 0xEA, 0x15),
        ("STÂNGA la maxim", 0x00, 0xFF),
        ("DREAPTA la maxim", 0xFF, 0x00),
    ]
    stop = motors_command(MOTOR_STOP, MOTOR_STOP)
    print(f"Mă conectez la hub {args.address} (aplicațiile de pe telefon închise) ...")
    async with BleakClient(args.address, timeout=20) as client:
        print("Conectat. Șenilele în aer!\n")
        try:
            for i, (name, m1, m2) in enumerate(tests, 1):
                cmd = motors_command(m1, m2)
                print(f"  {i}. {name}: stânga {m1:02X}, dreapta {m2:02X}")
                await client.write_gatt_char(HUB_WRITE, cmd, response=False)
                await asyncio.sleep(args.time)
                await client.write_gatt_char(HUB_WRITE, stop, response=False)
                await asyncio.sleep(1.5)
        finally:
            await client.write_gatt_char(HUB_WRITE, stop, response=False)
            await asyncio.sleep(0.2)
    print("\nGata.")


async def cmd_drive(args):
    from cada_protocol import HUB_NOTIFY, HUB_WRITE, MOTOR_STOP, lights_command, motor_value, motors_command

    def left(s):
        return motor_value(s, trim=args.trim_left)

    def right(s):
        return motor_value(s, trim=args.trim_right)

    # (descriere, motor1 = stânga, motor2 = dreapta, lumini)
    tests = [
        ("amândouă înainte, încet", left(0.1), right(0.1), None),
        ("amândouă înainte, la jumătate", left(0.5), right(0.5), None),
        ("amândouă înainte, maxim", left(1.0), right(1.0), None),
        ("amândouă înapoi, la jumătate", left(-0.5), right(-0.5), None),
        ("lumini aprinse", None, None, True),
        ("lumini stinse", None, None, False),
    ]
    stop = motors_command(MOTOR_STOP, MOTOR_STOP)

    def on_notify(_c, data: bytearray):
        if bytes(data) != HEARTBEAT:
            print(f"      hub: {hexs(bytes(data))}")

    print(f"Mă conectez la hub {args.address} (aplicația CaDA de pe telefon trebuie închisă) ...")
    async with BleakClient(args.address, timeout=20) as client:
        await client.start_notify(HUB_NOTIFY, on_notify)
        print("Conectat. Roțile în aer!\n")
        try:
            for name, m1, m2, lights in tests:
                cmd = lights_command(lights) if lights is not None else motors_command(m1, m2)
                print(f"  {name}: {hexs(cmd)}")
                await client.write_gatt_char(HUB_WRITE, cmd, response=False)
                await asyncio.sleep(args.time)
                if lights is None:
                    await client.write_gatt_char(HUB_WRITE, stop, response=False)
                await asyncio.sleep(1.0)
        finally:
            await client.write_gatt_char(HUB_WRITE, stop, response=False)
            await asyncio.sleep(0.2)
    print("\nGata, motoarele oprite.")


async def cmd_sweep(args):
    """Rampă lentă pe un motor, cu valoarea afișată, ca să vedem curba de viteză."""
    from cada_protocol import HUB_WRITE, MOTOR_STOP, motors_command

    def send(v):
        return motors_command(v, MOTOR_STOP) if args.motor == 1 else motors_command(MOTOR_STOP, v)

    ramps = [("ÎNAINTE", range(0x80, 0x100, args.step)), ("ÎNAPOI", range(0x80, -1, -args.step))]
    print(f"Mă conectez la hub {args.address} ...")
    async with BleakClient(args.address, timeout=20) as client:
        print(f"Conectat. Rampă pe motorul {args.motor} ({'stânga' if args.motor == 1 else 'dreapta'}).")
        print("Notează valoarea la care PORNEȘTE și pe cea de la care NU MAI CREȘTE viteza.\n")
        try:
            for name, values in ramps:
                print(f"  {name}:")
                for v in values:
                    print(f"    {v:02X}  ({(v - 0x80) * 100 // 0x80:+d} %)", flush=True)
                    await client.write_gatt_char(HUB_WRITE, send(v), response=False)
                    await asyncio.sleep(args.dwell)
                await client.write_gatt_char(HUB_WRITE, send(MOTOR_STOP), response=False)
                await asyncio.sleep(1.5)
        finally:
            await client.write_gatt_char(HUB_WRITE, send(MOTOR_STOP), response=False)
            await asyncio.sleep(0.2)
    print("\nGata, motorul oprit.")


# ---------------------------------------------------------------- replay (retransmite pachetele telecomenzii)

REMOTE_PREFIX = "73:52:41:43"


async def cmd_replay(args):
    path = Path(args.log) if args.log else sorted(LOG_DIR.glob("record_*.jsonl"), key=lambda p: p.stat().st_size)[-1]
    packets: list[bytes] = []
    labels: list[str] = []
    for line in path.open(encoding="utf-8"):
        r = json.loads(line)
        if not r["address"].startswith(REMOTE_PREFIX):
            continue
        if r["label"] not in labels:
            labels.append(r["label"])
        if args.step and len(labels) >= args.step and r["label"] == labels[args.step - 1]:
            packets.append(bytes.fromhex(r["data"]))
    if not args.step or not packets:
        print(f"Pași în {path.name}:")
        for i, lab in enumerate(labels, 1):
            print(f"  {i:>2}. {lab}")
        print("\nAlege unul cu --step N")
        return

    print(f"Retransmit pasul {args.step}: {labels[args.step - 1]}  ({len(packets)} pachete, {args.time:.0f} s)")
    print("Telecomanda OPRITĂ, hub-ul pornit, roțile în aer.\n")
    adv = Advertiser(0xFFF0)
    end = time.monotonic() + args.time
    try:
        while time.monotonic() < end:
            for data in packets:
                adv.set(data)
                await asyncio.sleep(args.interval)
    finally:
        adv.stop()
    print("Gata, am oprit emisia.")


# ---------------------------------------------------------------- pair (protocol CaDA din BrickController2)

CADA_COMPANY_ID = 0xC200


class Advertiser:
    """Emite manufacturer data prin Windows (WinRT BluetoothLEAdvertisementPublisher)."""

    def __init__(self, company_id: int):
        from winrt.windows.devices.bluetooth.advertisement import (
            BluetoothLEAdvertisementPublisher, BluetoothLEManufacturerData)
        self._md_cls = BluetoothLEManufacturerData
        self.company_id = company_id
        self.pub = BluetoothLEAdvertisementPublisher()

    def set(self, payload: bytes):
        from winrt.windows.storage.streams import DataWriter
        was_running = self.pub.status == 2  # STARTED
        if was_running:
            self.pub.stop()
        md = self._md_cls()
        md.company_id = self.company_id
        w = DataWriter()
        w.write_bytes(bytes(payload))
        md.data = w.detach_buffer()
        self.pub.advertisement.manufacturer_data.clear()
        self.pub.advertisement.manufacturer_data.append(md)
        self.pub.start()

    def stop(self):
        self.pub.stop()

    @property
    def status(self) -> str:
        return str(self.pub.status)


async def cmd_pair(args):
    from cada_protocol import rf_payload

    app_id = bytes.fromhex(args.app_id)
    scan_data = bytes([0x75, 0x10, 0, 0, 0, *app_id, 0, 0, 0x80, 0x80, 0, 0, 0, 0])
    payload = rf_payload(scan_data, "cada")
    log = JsonlLog("pair")
    found: dict[str, bytes] = {}

    def on_adv(dev: BLEDevice, adv: AdvertisementData):
        data = adv.manufacturer_data.get(0xFFF0)
        if not data or data[0] != 0x75 or len(data) < 8:
            return
        ours = data[5:8] == app_id
        key = (dev.address, data[:8])
        if key in found:
            return
        found[key] = data
        log.write(address=dev.address, rssi=adv.rssi, field="mfr 0xFFF0", data=data.hex(), ours=ours)
        mark = ">>> RĂSPUNS CU ID-UL NOSTRU" if ours else "   "
        print(f"{mark} {dev.address}  stare {data[1]:02x}  adresă {hexs(data[2:5])}  id {hexs(data[5:8])}  [{hexs(data)}]")

    adv = Advertiser(CADA_COMPANY_ID)
    print(f"ID aplicație: {hexs(app_id)}")
    print(f"Emit cererea de împerechere CaDA (0x{CADA_COMPANY_ID:04X}): {hexs(payload)}")
    scanner = BleakScanner(detection_callback=on_adv, scanning_mode="active")
    await scanner.start()
    try:
        adv.set(payload)
        await asyncio.sleep(0.5)
        print(f"Stare emițător: {adv.status}")
        print(f"Ascult {args.time:.0f} s. Pornește ACUM hub-ul (cu telecomanda oprită) ...\n")
        await asyncio.sleep(args.time)
    finally:
        adv.stop()
        await scanner.stop()
        log.close()
    hits = [k for k, v in found.items() if v[5:8] == app_id]
    print(f"\n{'HUB-UL A RĂSPUNS' if hits else 'Niciun răspuns cu ID-ul nostru.'}  Log: {log.path}")


# ---------------------------------------------------------------- main

def main():
    p = argparse.ArgumentParser(description="Descoperă cum se comandă hub-ul CaDA prin Bluetooth")
    sub = p.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("scan", help="listează dispozitivele BLE din jur")
    s.add_argument("--time", type=float, default=15)
    s.add_argument("--all", action="store_true", help="arată și dispozitivele care nu par hub-uri")

    s = sub.add_parser("sniff", help="afișează pachetele de advertising care se schimbă")
    s.add_argument("--address", help="doar acest dispozitiv")
    s.add_argument("--min-rssi", type=int, default=-75, help="ignoră ce e departe (implicit -75)")
    s.add_argument("--all", action="store_true", help="nu filtra după candidați")
    s.add_argument("--time", type=float, default=0, help="secunde; 0 = până la Ctrl+C")

    s = sub.add_parser("gatt", help="conectare și listare servicii / caracteristici")
    s.add_argument("address")
    s.add_argument("--listen", type=float, default=15, help="cât timp ascultă notificările")

    s = sub.add_parser("write", help="scrie octeți brut într-o caracteristică")
    s.add_argument("address")
    s.add_argument("char", help="UUID-ul caracteristicii")
    s.add_argument("hex", help='octeți în hex, ex. "01 02 ff"')
    s.add_argument("--repeat", type=int, default=1)
    s.add_argument("--interval", type=float, default=0.1)
    s.add_argument("--wait", type=float, default=2, help="ascultă notificări după trimitere")
    s.add_argument("--no-response", action="store_true")

    # Consola Windows folosește implicit cp1252, care nu are ș / ț
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")

    s = sub.add_parser("record", help="captură ghidată, buton cu buton, cu etichete")
    s.add_argument("--time", type=float, default=4, help="secunde per pas")
    s.add_argument("--min-rssi", type=int, default=-70)

    s = sub.add_parser("probe", help="trimite comenzi pe ghicite în FFF2, pe grupuri")
    s.add_argument("--address", default=HUB_ADDRESS)
    s.add_argument("--char", default=FFF2)
    s.add_argument("--first", default="00", help="primul octet de comandă, hex")
    s.add_argument("--last", default="ff", help="ultimul octet de comandă, hex")
    s.add_argument("--params", default="64 64 00 00 00", help="cei 5 parametri, hex")
    s.add_argument("--group", type=int, default=16)
    s.add_argument("--repeat", type=int, default=6, help="de câte ori se trimite fiecare comandă")

    s = sub.add_parser("drive", help="test motoare și lumini cu protocolul aplicației CaDA")
    s.add_argument("--address", default=HUB_ADDRESS)
    s.add_argument("--time", type=float, default=2.0, help="secunde per test")
    s.add_argument("--trim-left", type=float, default=1.0, help="0..1, frânează motorul stâng")
    s.add_argument("--trim-right", type=float, default=1.0, help="0..1, frânează motorul drept")

    s = sub.add_parser("route", help="traseu de probă pe podea: înainte, stânga, înainte, dreapta ...")
    s.add_argument("--address", default=HUB_ADDRESS)
    s.add_argument("--turn-time", type=float, default=0.6, help="secunde pentru o rotire")
    s.add_argument("--fwd-time", type=float, default=0.4, help="secunde de mers înainte")
    s.add_argument("--fwd", default="CC", help="octetul pentru mers înainte, hex")
    s.add_argument("--pivot", default="E0", help="octetul șenilei care merge înainte la rotire, hex")
    s.add_argument("--pause", type=float, default=1.5, help="pauză între pași, secunde")
    s.add_argument("--delay", type=int, default=5, help="secunde de așteptare înainte de pornire")

    s = sub.add_parser("spin", help="rotire pe loc, șenilele în sensuri opuse")
    s.add_argument("--address", default=HUB_ADDRESS)
    s.add_argument("--time", type=float, default=2.5)

    s = sub.add_parser("sweep", help="rampă lentă de viteză pe un motor")
    s.add_argument("--address", default=HUB_ADDRESS)
    s.add_argument("--motor", type=int, choices=(1, 2), default=1)
    s.add_argument("--step", type=int, default=8, help="pasul valorii, implicit 8")
    s.add_argument("--dwell", type=float, default=0.6, help="secunde pe fiecare valoare")

    s = sub.add_parser("replay", help="retransmite pachetele înregistrate de la telecomandă")
    s.add_argument("--log", help="fișierul record_*.jsonl; implicit cel mai mare")
    s.add_argument("--step", type=int, default=0, help="numărul pasului din înregistrare")
    s.add_argument("--time", type=float, default=8)
    s.add_argument("--interval", type=float, default=0.1)

    s = sub.add_parser("pair", help="emite cererea de împerechere CaDA și ascultă răspunsul hub-ului")
    s.add_argument("--time", type=float, default=30)
    s.add_argument("--app-id", default="a1b2c3", help="3 octeți hex care identifică laptopul")

    s = sub.add_parser("decode", help="decodează pachetele 0xFFF0 din log-uri")
    s.add_argument("files", nargs="*", help="fișiere .jsonl; implicit toate din tools/logs")

    args = p.parse_args()
    if args.cmd == "decode":
        cmd_decode(args)
        return
    handler = {"scan": cmd_scan, "sniff": cmd_sniff, "gatt": cmd_gatt, "write": cmd_write,
               "record": cmd_record, "pair": cmd_pair, "probe": cmd_probe,
               "replay": cmd_replay, "drive": cmd_drive,
               "sweep": cmd_sweep, "spin": cmd_spin, "route": cmd_route}[args.cmd]
    try:
        asyncio.run(handler(args))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
