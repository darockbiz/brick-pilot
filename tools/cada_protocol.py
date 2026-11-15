"""
Codificările radio folosite de hub-urile CaDA / Mould King, portate din
BrickController2 (fork-ul J0EK3R, Protocols/CryptTools.cs, CaDAProtocol.cs,
MKProtocol.cs) și verificate pe vectorii de test de acolo (rulează fișierul).

Două straturi:
  * "whitening" + CRC16: pachetul BLE e construit astfel încât un receptor
    radio 2.4 GHz simplu (tip nRF24) să-l vadă ca pe un pachet propriu.
    Antetul și seed-ul sunt constante, deci primii 8 octeți nu se schimbă.
  * criptarea CaDA a celor 8 octeți de comandă (tabel de substituție + XOR +
    interschimbări de nibble), folosită de CaDA RaceCar „clasic”.
"""

from __future__ import annotations

# ---------------------------------------------------------------- whitening / CRC

HEADER = [0x71, 0x0F, 0x55]
ANDROID_HEADER_OFFSET = 15

# nume -> (seed, ctx1, ctx2)
PROFILES = {
    "mouldking": ([0xC1, 0xC2, 0xC3, 0xC4, 0xC5], 0x3F, 0x25),
    "cada": ([0x43, 0x41, 0x52], 0x3F, 0x26),
}


def rev8(v: int) -> int:
    return int(f"{v:08b}"[::-1], 2)


def rev16(v: int) -> int:
    return int(f"{v:016b}"[::-1], 2)


def _whitening_init(val: int) -> list[int]:
    return [1, (val >> 5) & 1, (val >> 4) & 1, (val >> 3) & 1, (val >> 2) & 1, (val >> 1) & 1, val & 1]


def _whitening_out(c: list[int]) -> int:
    v3, v6 = c[3], c[6]
    c[3], c[2], c[1], c[0] = c[2], c[1], c[0], c[6]
    c[6], c[5], c[4] = c[5], c[4], v3 ^ v6
    return c[0]


def _whiten(buf: list[int], start: int, n: int, ctx: list[int]):
    for i in range(n):
        b = buf[start + i]
        r = 0
        for bit in range(8):
            r |= (_whitening_out(ctx) ^ ((b >> bit) & 1)) << bit
        buf[start + i] = r


def crc16(seed: list[int], data: list[int]) -> int:
    r = 0xFFFF
    for x in list(reversed(seed)) + [rev8(d) for d in data]:
        r ^= x << 8
        for _ in range(8):
            r = ((r << 1) ^ 0x1021 if r & 0x8000 else r << 1) & 0xFFFF
    return rev16(r) ^ 0xFFFF


def rf_payload(data: bytes, profile: str, header_offset: int = ANDROID_HEADER_OFFSET) -> bytes:
    """Construiește octeții de manufacturer data pe care îi emite telefonul."""
    seed, c1, c2 = PROFILES[profile]
    hl, sl, dl = len(HEADER), len(seed), len(data)
    buf = [0] * (header_offset + hl + sl + dl + 2)
    buf[header_offset:header_offset + hl] = HEADER
    for i in range(sl):
        buf[header_offset + hl + i] = seed[sl - 1 - i]
    for i in range(hl + sl):
        buf[header_offset + i] = rev8(buf[header_offset + i])
    buf[header_offset + hl + sl:header_offset + hl + sl + dl] = list(data)
    c = crc16(seed, list(data))
    buf[-2], buf[-1] = c & 0xFF, c >> 8
    _whiten(buf, header_offset + hl, sl + dl + 2, _whitening_init(c1))
    _whiten(buf, 0, len(buf), _whitening_init(c2))
    return bytes(buf[header_offset:])


def rf_decode(payload: bytes, profile: str, header_offset: int = ANDROID_HEADER_OFFSET) -> bytes | None:
    """Inversul lui rf_payload. Întoarce datele dacă CRC-ul e corect, altfel None."""
    seed, c1, c2 = PROFILES[profile]
    hl, sl = len(HEADER), len(seed)
    if len(payload) < hl + sl + 2:
        return None
    buf = [0] * header_offset + list(payload)
    _whiten(buf, 0, len(buf), _whitening_init(c2))
    _whiten(buf, header_offset + hl, len(buf) - header_offset - hl, _whitening_init(c1))
    p = buf[header_offset:]
    if [rev8(x) for x in p[:hl]] != HEADER:
        return None
    got_seed = [rev8(x) for x in p[hl:hl + sl]][::-1]
    data = p[hl + sl:-2]
    if p[-2] | (p[-1] << 8) != crc16(got_seed, data):
        return None
    return bytes(data)


# ---------------------------------------------------------------- criptarea CaDA (8 octeți)

SWITCH_SHEET = [
    0xF4, 0xA8, 0xA0, 0x8C, 0x28, 0xEC, 0x44, 0x00, 0x6C, 0x48, 0x24, 0x98, 0xD4, 0x9C, 0x0C, 0xAC,
    0xA4, 0xBC, 0xCC, 0x80, 0x38, 0xE8, 0x5C, 0x1C, 0x94, 0xB0, 0xC8, 0x54, 0x34, 0x08, 0x74, 0xF0,
    0xDC, 0x14, 0xC4, 0xC0, 0x50, 0x18, 0x64, 0x7C, 0x70, 0x78, 0x88, 0x90, 0x58, 0x2C, 0xF8, 0x84,
    0x30, 0x68, 0x60, 0x04, 0x40, 0x4C, 0xE0, 0xB8, 0xD8, 0xFC, 0x20, 0x10, 0xE4, 0x3C, 0xD0, 0xB4,
]
_REVERSE_SHEET = [0] * 256
for _o in range(256):
    _REVERSE_SHEET[SWITCH_SHEET[_o // 4] + _o % 4] = _o


def cada_encrypt(block: bytes) -> bytes:
    d = list(block)
    f = d[0]
    if f & 0x01: b = d[2]; d[2] = (d[2] & 0xF0) | (d[6] & 0x0F); d[6] = (d[6] & 0xF0) | (b & 0x0F)
    if f & 0x02: b = d[2]; d[2] = (d[2] & 0x0F) | ((d[5] & 0x0F) << 4); d[5] = (d[5] & 0xF0) | (b >> 4)
    if f & 0x04: b = d[3]; d[3] = (d[3] & 0xF0) | (d[4] >> 4); d[4] = (d[4] & 0x0F) | ((b << 4) & 0xFF)
    if f & 0x08: b = d[3]; d[3] = (d[3] & 0x0F) | ((d[4] & 0x0F) << 4); d[4] = (d[4] & 0xF0) | (b >> 4)
    if f & 0x10: b = d[5]; d[5] = (d[5] & 0x0F) | (d[7] & 0xF0); d[7] = (d[7] & 0x0F) | (b & 0xF0)
    if f & 0x20: b = d[6]; d[6] = (d[6] & 0x0F) | ((d[7] & 0x0F) << 4); d[7] = (d[7] & 0xF0) | (b >> 4)
    if f & 0x40: b = d[2]; d[2] = (d[2] & 0xF0) | (d[3] >> 4); d[3] = (d[3] & 0x0F) | ((b << 4) & 0xFF)
    if f & 0x80: b = d[2]; d[2] = (d[2] & 0x0F) | ((d[3] & 0x0F) << 4); d[3] = (d[3] & 0xF0) | (b >> 4)
    for i in range(2, 8):
        d[i] ^= d[1] ^ 0x69
    return bytes(SWITCH_SHEET[x // 4] + x % 4 for x in d)


def cada_decrypt(block: bytes) -> bytes:
    d = [_REVERSE_SHEET[x] for x in block]
    for i in range(2, 8):
        d[i] ^= d[1] ^ 0x69
    f = d[0]
    if f & 0x80: s = d[3]; d[3] = (d[3] & 0xF0) | (d[2] >> 4); d[2] = (d[2] & 0x0F) | ((s & 0x0F) << 4)
    if f & 0x40: s = d[3]; d[3] = (d[3] & 0x0F) | ((d[2] & 0x0F) << 4); d[2] = (d[2] & 0xF0) | (s >> 4)
    if f & 0x20: s = d[7]; d[7] = (d[7] & 0xF0) | (d[6] >> 4); d[6] = (d[6] & 0x0F) | ((s & 0x0F) << 4)
    if f & 0x10: s = d[7]; d[7] = (d[7] & 0x0F) | (d[5] & 0xF0); d[5] = (d[5] & 0x0F) | (s & 0xF0)
    if f & 0x08: s = d[4]; d[4] = (d[4] & 0xF0) | (d[3] >> 4); d[3] = (d[3] & 0x0F) | ((s & 0x0F) << 4)
    if f & 0x04: s = d[4]; d[4] = (d[4] & 0x0F) | ((d[3] << 4) & 0xFF); d[3] = (d[3] & 0xF0) | (s >> 4)
    if f & 0x02: s = d[5]; d[5] = (d[5] & 0xF0) | (d[2] >> 4); d[2] = (d[2] & 0x0F) | ((s & 0x0F) << 4)
    if f & 0x01: s = d[6]; d[6] = (d[6] & 0xF0) | (d[2] & 0x0F); d[2] = (d[2] & 0xF0) | (s & 0x0F)
    return bytes(d)


# ---------------------------------------------------------------- hub-ul CaDA prin GATT (capturat din aplicația oficială)
#
# Se scrie (write without response) în caracteristica FFF2 a serviciului FFF0.
# Hub-ul confirmă fiecare comandă pe FFF1 cu 33 49 00 00 00 00 49 cc și trimite
# o dată pe secundă 33 56 64 00 00 00 ba cc. Aplicația trimite doar la schimbare.

HUB_SERVICE = "0000fff0-0000-1000-8000-00805f9b34fb"
HUB_WRITE = "0000fff2-0000-1000-8000-00805f9b34fb"
HUB_NOTIFY = "0000fff1-0000-1000-8000-00805f9b34fb"
MOTOR_STOP = 0x80


def _gatt_frame(body: list[int]) -> bytes:
    return bytes([0x33, *body, sum(body) & 0xFF, 0xCC])


# Motoarele nu se învârt sub ~60 % din valoare (zona moartă a hub-ului),
# așa că viteza cerută 0..1 se întinde peste intervalul util START..100 %.
MOTOR_START = 0.60


def motor_value(speed: float, start: float = MOTOR_START, trim: float = 1.0) -> int:
    """-1.0 .. 1.0 -> 0x00 .. 0xFF, cu 0x80 = oprit.

    start: fracția de la care motorul începe să se miște.
    trim:  0..1, frânează un motor mai rapid ca să meargă drept cu celălalt.
    """
    speed = max(-1.0, min(1.0, speed))
    if abs(speed) < 0.01:
        return MOTOR_STOP
    level = (start + (1.0 - start) * abs(speed)) * max(0.0, min(1.0, trim))
    level = max(level, start)  # trim-ul nu are voie să coboare în zona moartă
    raw = 0x80 + level * 0x7F if speed > 0 else 0x80 - level * 0x80
    return max(0, min(255, round(raw)))


def motors_command(m1: int, m2: int) -> bytes:
    """Valori brute 0x00..0xFF pentru cele două motoare (0x80 = oprit)."""
    return _gatt_frame([0x49, 0xF0, m1 & 0xFF, 0xF0, m2 & 0xFF] + [0xFF] * 8)


def lights_command(on: bool) -> bytes:
    v = 1 if on else 0
    return _gatt_frame([0x50, 0x03, 0x01, 0x00, v, 0x04, 0x01, 0x00, v])


# ---------------------------------------------------------------- auto-verificare

def _self_test():
    def check(name, got, want):
        ok = got == bytes.fromhex(want)
        print(f"{'OK  ' if ok else 'FAIL'} {name}")
        return ok

    ok = True
    ok &= check("rf_payload CaDA (Android)",
                rf_payload(bytes.fromhex("75130000000000000000808000000000"), "cada"),
                "ee1bc8af9f3ccd42fa2ab4e7d40cb62ea682c9f20e7f8223")
    ok &= check("rf_payload Mould King MK4 (Android)",
                rf_payload(bytes.fromhex("7d7ba788888888888882"), "mouldking"),
                "6db643cf7e8f471198665930d972a23c6f561126")
    ok &= check("rf_decode Mould King",
                rf_decode(bytes.fromhex("6db643cf7e8f471198665930d972a23c6f561126"), "mouldking") or b"",
                "7d7ba788888888888882")
    ok &= check("cada_encrypt", cada_encrypt(bytes.fromhex("aabb123456789abc")), "8afb50fadd7344cb")
    ok &= check("cada_decrypt", cada_decrypt(bytes.fromhex("8afb50fadd7344cb")), "aabb123456789abc")
    ok &= check("cada_encrypt lumini", cada_encrypt(bytes.fromhex("3240808003000000")), "d6a42589266d2525")
    # comenzi capturate din aplicația CaDA (btsnoop, 2026-11-05)
    ok &= check("motoare oprite", motors_command(0x80, 0x80), "3349f080f080ffffffffffffffff21cc")
    ok &= check("motor 1 maxim", motors_command(0xFF, 0x80), "3349f0fff080ffffffffffffffffa0cc")
    ok &= check("motor 2 viteză parțială", motors_command(0x80, 0xAA), "3349f080f0aaffffffffffffffff4bcc")
    ok &= check("lumini aprinse", lights_command(True), "335003010001040100015bcc")
    ok &= check("lumini stinse", lights_command(False), "3350030100000401000059cc")
    print("toate OK" if ok else "ATENȚIE: există diferențe")


if __name__ == "__main__":
    import sys
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    _self_test()
