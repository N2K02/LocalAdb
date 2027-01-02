#!/usr/bin/env python3
"""Require the exact four generated policy ELF files in the APK; all 16KiB-aligned."""
from pathlib import Path
import hashlib
import struct
import sys
import zipfile

NAME = "liblocaladb_shizuku_lifecycle.so"
ELFS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}

def verify_elf(data, abi):
    cls, machine = ELFS[abi]
    assert len(data) >= (52 if cls == 1 else 64), "short ELF"
    assert data[:4] == b"\x7fELF" and data[4] == cls and data[5] == 1
    assert struct.unpack_from("<H", data, 18)[0] == machine, "wrong machine"
    phoff = struct.unpack_from("<I" if cls == 1 else "<Q", data, 28 if cls == 1 else 32)[0]
    entsize, num = struct.unpack_from("<HH", data, 42 if cls == 1 else 54)
    assert entsize >= (32 if cls == 1 else 56) and phoff + num * entsize <= len(data)
    count = 0
    for i in range(num):
        p = phoff + i * entsize
        if struct.unpack_from("<I", data, p)[0] != 1:
            continue
        count += 1
        offset, address = struct.unpack_from("<II" if cls == 1 else "<QQ", data, p + (4 if cls == 1 else 8))
        align = struct.unpack_from("<I" if cls == 1 else "<Q", data, p + (28 if cls == 1 else 48))[0]
        assert align == 16384 and offset % align == address % align, "PT_LOAD not 16KiB aligned"
    assert count > 0, "no loadable segment"
    return count

def verify(apk, generated):
    with zipfile.ZipFile(apk) as z:
        found = [n for n in z.namelist() if n.endswith("/" + NAME)]
        assert sorted(found) == sorted(f"lib/{abi}/{NAME}" for abi in ELFS), f"missing or duplicate ABI: {found}"
        for abi in ELFS:
            data = z.read(f"lib/{abi}/{NAME}")
            assert data == (generated / abi / NAME).read_bytes(), f"{abi}: native bytes mismatch"
            loads = verify_elf(data, abi)
            print(f"Verified LocalADB Rust Shizuku lifecycle {abi}, {len(data)} bytes, {loads} 16KiB LOAD segments sha256={hashlib.sha256(data).hexdigest()}")

if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: verify-shizuku-rust-apk.py APK GENERATED_JNI_DIR")
    verify(sys.argv[1], Path(sys.argv[2]))
