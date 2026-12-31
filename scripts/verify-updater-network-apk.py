#!/usr/bin/env python3
"""Only the immutable, regular approved NetworkCore native payload in app APK."""
import hashlib
import importlib.util
from pathlib import Path
import sys
import zipfile

EXPECTED_SHA = "274d5549e4918b3be87618b368bcd51a68c9b189e5e4a87ead7b5eaf1c52bcb7"
NAME = "libn2k02_network_jni.so"
LAB = "libn2k02_native_tls_lab.so"
spec = importlib.util.spec_from_file_location("elf_verifier", Path(__file__).with_name("verify-shizuku-rust-apk.py"))
v = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v)

def verify(apk, aar):
    assert hashlib.sha256(aar.read_bytes()).hexdigest() == EXPECTED_SHA, "unverified NetworkCore AAR"
    with zipfile.ZipFile(aar) as source, zipfile.ZipFile(apk) as package:
        for archive, prefix in [(source, "jni"), (package, "lib")]:
            names = archive.namelist()
            assert not any(name.endswith("/" + LAB) for name in names), "native TLS lab must not ship"
            found = [name for name in names if name.endswith("/" + NAME)]
            expected = [f"{prefix}/{abi}/{NAME}" for abi in v.ELFS]
            assert sorted(found) == sorted(expected), f"NetworkCore ABI mismatch: {found}"
        for abi in v.ELFS:
            source_bytes = source.read(f"jni/{abi}/{NAME}")
            data = package.read(f"lib/{abi}/{NAME}")
            assert data == source_bytes, f"{abi}: regular NetworkCore bytes changed"
            loads = v.verify_elf(data, abi)
            print(f"Verified approved NetworkCore ABI {abi}, {len(data)} bytes, {loads} 16KiB LOADs sha256={hashlib.sha256(data).hexdigest()}")

if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: verify-updater-network-apk.py APK VERIFIED_NETWORKCORE_AAR")
    verify(Path(sys.argv[1]), Path(sys.argv[2]))
