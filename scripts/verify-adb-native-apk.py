#!/usr/bin/env python3
"""Reject missing/extra, altered, or incorrectly aligned experimental scanner libraries."""
import hashlib
import struct
import sys
import zipfile

# Exact individual ELF digests from immutable reviewed Maven AAR 0.1.0-exp-c99288d07829.
ELFS = {
    "arm64-v8a": (2, 183, "5eb81d11376868187a35a387e3cb353f22fedeb7020b9df07f4f3211af11a68c"),
    "armeabi-v7a": (1, 40, "ff558685bdb4388100747e0c6c0a85884987f97c2110fbb849a11e934c667c67"),
    "x86": (1, 3, "e2f4d6a5ed975e0fff3c08a6ee47d10ba8f8d77f439e37a01c485f32daefe13c"),
    "x86_64": (2, 62, "058ab10d07520913adce0c834439e607118696edc3f2472acc422e7f20d0b48e"),
}

def verify(path, expected):
    with zipfile.ZipFile(path) as apk:
        scanner = [n for n in apk.namelist() if n.endswith("/libadb_frame_scan.so")]
        assert sorted(scanner) == sorted(f"lib/{abi}/libadb_frame_scan.so" for abi in expected), f"Unexpected scanner ABI coverage: {scanner}"
        for abi in expected:
            data = apk.read(f"lib/{abi}/libadb_frame_scan.so")
            cls, machine, known = ELFS[abi]
            assert hashlib.sha256(data).hexdigest() == known, f"{abi}: native bytes differ from validated AAR"
            assert data[:4] == b"\x7fELF" and data[4] == cls and data[5] == 1
            assert struct.unpack_from("<H", data, 18)[0] == machine
            off = struct.unpack_from("<I" if cls == 1 else "<Q", data, 28 if cls == 1 else 32)[0]
            entsize, num = struct.unpack_from("<HH", data, 42 if cls == 1 else 54)
            assert entsize >= (32 if cls == 1 else 56) and off + num * entsize <= len(data)
            loads = 0
            for i in range(num):
                p = off + i * entsize
                if struct.unpack_from("<I", data, p)[0] != 1:
                    continue
                loads += 1
                poff, vaddr = struct.unpack_from("<II" if cls == 1 else "<QQ", data, p + (4 if cls == 1 else 8))
                align = struct.unpack_from("<I" if cls == 1 else "<Q", data, p + (28 if cls == 1 else 48))[0]
                assert align == 16384 and poff % align == vaddr % align, f"{abi}: PT_LOAD not 16 KiB aligned"
            assert loads > 0
            print(f"Verified adb-frame JNI {abi}: exact bytes and {loads} 16KiB LOAD segments")
if __name__ == "__main__":
    if len(sys.argv) < 3 or any(abi not in ELFS for abi in sys.argv[2:]):
        raise SystemExit("usage: verify-adb-native-apk.py APK ABI [ABI...]")
    verify(sys.argv[1], sys.argv[2:])
