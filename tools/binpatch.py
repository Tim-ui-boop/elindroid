#!/usr/bin/env python3
"""Binary patcher for Android GPU driver fixes (adapted from D2Android, MIT).

Only generic patches are kept; game-specific ones were removed.
"""

import hashlib
import os
import sys

PATCHES = {
    "turnip-a840v2": {
        "file": "usr/lib/libvulkan_freedreno.so (turnip-26.2.0, Mesa 26.2.0 of Winlator 11.2)",
        "before": "99fd7b22666c7b0fa4e86ef675300e05115ffd05acc1a3c178d7343daa7e4584",
        "after": "e9e1dd73e680a5925d10c85a6f7ed3a0d8a888a9dde846ea3f92cf2ac6e34197",
        "runs": [

            {"check_at": 0x71058, "check": "0304000000000000e0b155000000000050ecea0000000000", "at": 0x71060, "old": "e0", "new": "b8"},

            {"check_at": 0xDA6AC8, "check": "080000004000000040000000100000000400000000400000", "at": 0xDA6AD0, "old": "40", "new": "20"},

            {"check_at": 0xDA6B00, "check": "400000001000000000000000080000000400000000000000", "at": 0xDA6B0C, "old": "08", "new": "04"},

            {"check_at": 0xDA6B08, "check": "000000000800000004000000000000000000000000000000", "at": 0xDA6B10, "old": "04", "new": "02"},

            {"check_at": 0xDA6DB0, "check": "010101010001000101010101010101000000010100010101", "at": 0xDA6DBF, "old": "00", "new": "01"},

            {"check_at": 0xEAEC38, "check": "000000000000000041000744ffff0000e0b1550000000000", "at": 0xEAEC40, "old": "410007", "new": "210a05"},

            {"check_at": 0xEAEC40, "check": "41000744ffff0000e0b1550000000000c86ada0000000000", "at": 0xEAEC48, "old": "e0", "new": "b8"},
        ],
        "doc": "tools/patches/turnip-26.2.0-a840-2slice.patch",
    },
    "turnip-chip-ids": {
        "file": "usr/lib/libvulkan_freedreno.so (turnip-26.2.0 with turnip-a840v2)",
        "before": "e9e1dd73e680a5925d10c85a6f7ed3a0d8a888a9dde846ea3f92cf2ac6e34197",
        "after": "5fc794d274685eeaadb249757ceae31584aab99ca20375b4b0ac033d0e05ee1f",
        "runs": [

            {"check_at": 0x55B1CC, "check": "6e6f2028544d292058322d38350000000000000041647265", "at": 0x55B1D4, "old": "58322d3835", "new": "3835300000"},

            {"check_at": 0x55B1E4, "check": "6e6f2028544d292058322d3930000000000000002f746d70", "at": 0x55B1EC, "old": "58322d3930", "new": "3834350000"},

            {"check_at": 0xEAEC19, "check": "0000000000000031000744ffff0000c8b1550000000000e0", "at": 0xEAEC21, "old": "0007", "new": "1405"},

            {"check_at": 0xEAEA18, "check": "0000000000000000010c0543ffff000040b1550000000000", "at": 0xEAEA20, "old": "010c0543", "new": "30140444"},

            {"check_at": 0x70D28, "check": "030400000000000040b155000000000030eaea0000000000", "at": 0x70D30, "old": "40", "new": "e0"},

            {"check_at": 0xEAEA20, "check": "010c0543ffff000040b1550000000000b889da0000000000", "at": 0xEAEA28, "old": "40", "new": "e0"},

            {"check_at": 0x70D40, "check": "0304000000000000b889da000000000048eaea0000000000", "at": 0x70D48, "old": "b889", "new": "e06d"},

            {"check_at": 0xEAEA28, "check": "40b1550000000000b889da00000000000000000000000000", "at": 0xEAEA30, "old": "b889", "new": "e06d"},

            {"check_at": 0xEAE978, "check": "0000000000000000000c0343ffff000020b1550000000000", "at": 0xEAE980, "old": "000c", "new": "010e"},

            {"check_at": 0x70C38, "check": "030400000000000020b155000000000090e9ea0000000000", "at": 0x70C40, "old": "20", "new": "30"},

            {"check_at": 0xEAE980, "check": "000c0343ffff000020b1550000000000d08cda0000000000", "at": 0xEAE988, "old": "20", "new": "30"},

            {"check_at": 0xEAE1B0, "check": "50a4550000000000c800000000000000ff00000200000000", "at": 0xEAE1B8, "old": "c8", "new": "00"},

            {"check_at": 0xEAE1B8, "check": "c800000000000000ff0000020000000040af550000000000", "at": 0xEAE1C0, "old": "ff0000020000", "new": "01170543ffff"},

            {"check_at": 0x70098, "check": "030400000000000040af550000000000d0e1ea0000000000", "at": 0x700A0, "old": "40af", "new": "60b1"},

            {"check_at": 0xEAE1C0, "check": "ff0000020000000040af55000000000028dada0000000000", "at": 0xEAE1C8, "old": "40af", "new": "60b1"},

            {"check_at": 0x700B0, "check": "030400000000000028dada0000000000e8e1ea0000000000", "at": 0x700B8, "old": "28da", "new": "7080"},

            {"check_at": 0xEAE1C8, "check": "40af55000000000028dada0000000000c900000000000000", "at": 0xEAE1D0, "old": "28da", "new": "7080"},

            {"check_at": 0xDA70CF, "check": "010101010101010100000001010001010101010101400000", "at": 0xDA70D7, "old": "00", "new": "01"},

            {"check_at": 0xDA6EE0, "check": "009b0000003f000000000000000000000000000000000000", "at": 0xDA6EE8, "old": "0000", "new": "6089"},

            {"check_at": 0xDA6EE8, "check": "000000000000000000000000000000000000000000000000", "at": 0xDA6EF0, "old": "0000", "new": "6189"},

            {"check_at": 0xDA6EF0, "check": "000000000000000000000000000000000000000000000000", "at": 0xDA6EF8, "old": "0000", "new": "6289"},

            {"check_at": 0xDA6EF8, "check": "000000000000000000000000000000000000000000000000", "at": 0xDA6F00, "old": "0000", "new": "6389"},

            {"check_at": 0xDA6F00, "check": "000000000000000000000000000000000000000000000000", "at": 0xDA6F08, "old": "0000", "new": "6489"},

            {"check_at": 0xDA6F08, "check": "000000000000000000000000000000000000000000000000", "at": 0xDA6F10, "old": "0000", "new": "6589"},
        ],
        "doc": "tools/patches/turnip-26.2.0-chip-ids.patch",
    },
}

class PatchError(Exception):
    pass


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def runs(p):

    return p.get("runs", [p])


def apply(name, data):

    p = PATCHES.get(name)
    if p is None:
        raise PatchError("unknown patch %s (known: %s)" % (name, ", ".join(sorted(PATCHES))))
    got = sha256(data)
    if got == p["after"]:
        return data
    if got != p["before"]:
        raise PatchError("%s: %s has sha256 %s, expected %s (or the patched %s): not patched"
                         % (name, p["file"], got, p["before"], p["after"]))
    out = data
    for r in runs(p):
        check, old, new = bytes.fromhex(r["check"]), bytes.fromhex(r["old"]), bytes.fromhex(r["new"])
        rel = r["at"] - r["check_at"]
        if len(old) != len(new) or rel < 0 or rel + len(old) > len(check) or check[rel:rel + len(old)] != old:
            raise PatchError("%s: the patch table is inconsistent" % name)
        if data[r["check_at"]:r["check_at"] + len(check)] != check:
            raise PatchError("%s: bytes at 0x%X are not the expected ones: not patched" % (name, r["check_at"]))
        out = out[:r["at"]] + new + out[r["at"] + len(new):]
    if sha256(out) != p["after"]:
        raise PatchError("%s: result has sha256 %s, expected %s" % (name, sha256(out), p["after"]))
    return out


def patch_file(name, path):
    with open(path, "rb") as f:
        data = f.read()
    out = apply(name, data)
    if out is data:
        return "already patched"
    with open(path + ".tmp", "wb") as f:
        f.write(out)
    os.replace(path + ".tmp", path)
    return "patched"


def main(argv):
    if argv[1:] == ["--list"]:
        for name, p in sorted(PATCHES.items()):
            for r in runs(p):
                print("%s: %s, offset 0x%X %s -> %s (%s)" % (name, p["file"], r["at"], r["old"], r["new"], p["doc"]))
        return 0
    if len(argv) != 3:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        print("binpatch %s: %s %s" % (argv[1], argv[2], patch_file(argv[1], argv[2])))
    except (PatchError, OSError) as e:
        print("binpatch: %s" % e, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
