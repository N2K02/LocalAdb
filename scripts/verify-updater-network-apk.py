#!/usr/bin/env python3
"""Only the immutable approved lightweight NetworkCore native payload in app APK."""
import hashlib
import importlib.util
from pathlib import Path
import sys
import zipfile

EXPECTED_SHA = "298842d3409e41eabb88a9b21e39bf59fed641d81588f48f4f8a75f93d39d8ed"
NAME = "libn2k02_network_jni.so"
LAB = "libn2k02_native_tls_lab.so"
OLD = "libn2k02_updater_metadata.so"
FULL = b"Java_dev_n2k02_networkcore_ArnePassiveNative_sampleNative\0"
SLIM = b"Java_dev_n2k02_networkcore_RustCore_validate\0"
spec = importlib.util.spec_from_file_location("elf_verifier", Path(__file__).with_name("verify-shizuku-rust-apk.py"))
v = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v)

def verify(apk, aar):
    assert hashlib.sha256(aar.read_bytes()).hexdigest() == EXPECTED_SHA, "unverified NetworkCore AAR"
    with zipfile.ZipFile(aar) as source, zipfile.ZipFile(apk) as package:
        for archive, prefix in [(source, "jni"), (package, "lib")]:
            names = archive.namelist()
            assert not any(name.endswith("/" + LAB) for name in names), "native TLS lab must not ship"
            assert not any(name.rsplit("/", 1)[-1] == OLD for name in names), "obsolete updater JNI must not ship"
            found = [name for name in names if name.endswith("/" + NAME)]
            expected = [f"{prefix}/{abi}/{NAME}" for abi in v.ELFS]
            assert sorted(found) == sorted(expected), f"NetworkCore ABI mismatch: {found}"
        for abi in v.ELFS:
            source_bytes = source.read(f"jni/{abi}/{NAME}")
            data = package.read(f"lib/{abi}/{NAME}")
            assert data == source_bytes, f"{abi}: lightweight NetworkCore bytes changed"
            assert SLIM in data and FULL not in data, f"{abi}: wrong lightweight native profile"
            loads = v.verify_elf(data, abi)
            print(f"Verified approved NetworkCore ABI {abi}, {len(data)} bytes, {loads} 16KiB LOADs sha256={hashlib.sha256(data).hexdigest()}")

if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: verify-updater-network-apk.py APK VERIFIED_NETWORKCORE_AAR")
    verify(Path(sys.argv[1]), Path(sys.argv[2]))
