#!/usr/bin/env python3
"""Verify exact original four-ABI signed assets and pinned upstream digests."""
import hashlib
import importlib.util
from pathlib import Path
import re
import struct
import sys
import zipfile

ABIS = {"arm64-v8a": "arm64", "armeabi-v7a": "arm", "x86": "x86", "x86_64": "x86_64"}
NAME = "localadb-shizuku-supervisor"
ROOT = Path(__file__).resolve().parents[1]
source = ROOT / "native/shizuku-supervisor/src/lib.rs"
verifier = importlib.util.spec_from_file_location("elf_verifier", Path(__file__).with_name("verify-shizuku-rust-apk.py"))
v = importlib.util.module_from_spec(verifier)
verifier.loader.exec_module(v)

def sha(data): return hashlib.sha256(data).hexdigest()

def manifest(data, upstream, abi):
    rust = source.read_text()
    base = sha(upstream.read_bytes())
    assert re.search(r'BASE_SHA:\s*&str\s*=\s*"' + base + '"', rust), "pinned upstream changed"
    with zipfile.ZipFile(upstream) as z:
        starter = sha(z.read(f"lib/{abi}/libshizuku.so"))
        rish = sha(z.read(f"lib/{abi}/librish.so"))
    assert re.search(r'short:\s*"' + ABIS[abi] + r'",\s*starter:\s*"' + starter + r'",\s*rish:\s*"' + rish + r'"', rust), "Rust ABI pins do not match exact upstream archive"
    v.verify_elf(data, abi)
    assert struct.unpack_from("<H", data, 16)[0] == 3, "supervisor must be PIE"
    cls,_ = v.ELFS[abi]
    phoff = struct.unpack_from("<I" if cls == 1 else "<Q", data, 28 if cls == 1 else 32)[0]
    entsize, num = struct.unpack_from("<HH", data, 42 if cls == 1 else 54)
    interpreters=[]
    for i in range(num):
        p=phoff+i*entsize
        if struct.unpack_from("<I",data,p)[0]==3:
            offset=struct.unpack_from("<I" if cls==1 else "<Q",data,p+(4 if cls==1 else 8))[0]
            length=struct.unpack_from("<I" if cls==1 else "<Q",data,p+(16 if cls==1 else 32))[0]
            assert 0<length<=128 and offset+length<=len(data), "invalid PIE interpreter"
            interpreters.append(data[offset:offset+length])
    assert interpreters==[b"/system/bin/linker\0" if cls==1 else b"/system/bin/linker64\0"], "not Android PIE"
    return f"supervisor={sha(data)}\nbase={base}\nstarter={starter}\nrish={rish}\n".encode()

def prepare(output, upstream):
    for abi in ABIS:
        directory = output / "shizuku-supervisor" / abi
        data = (directory / NAME).read_bytes()
        payload = manifest(data, upstream, abi)
        (directory / "pins.txt").write_bytes(payload)
        print(f"Verified original supervisor {abi}, {len(data)} bytes sha256={sha(data)}")

def verify(package, output, upstream):
    expected = {f"assets/shizuku-supervisor/{abi}/{name}" for abi in ABIS for name in (NAME,"pins.txt")}
    with zipfile.ZipFile(package) as z:
        actual = [n for n in z.namelist() if n.startswith("assets/shizuku-supervisor/") and not n.endswith("/")]
        assert sorted(actual) == sorted(expected), "+ missing, unexpected or duplicate supervisor asset"
        for abi in ABIS:
            relative = f"shizuku-supervisor/{abi}"
            data = z.read(f"assets/{relative}/{NAME}")
            assert data == (output / relative / NAME).read_bytes(), f"{abi}: exact supervisor bytes changed"
            pins = manifest(data, upstream, abi)
            assert z.read(f"assets/{relative}/pins.txt") == pins == (output / relative / "pins.txt").read_bytes(), f"{abi}: pins mismatch"
            print(f"Verified packaged supervisor {abi}, {len(data)} bytes sha256={sha(data)}")

if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "prepare": prepare(Path(sys.argv[2]), Path(sys.argv[3]))
    elif len(sys.argv) == 5 and sys.argv[1] == "verify": verify(Path(sys.argv[2]),Path(sys.argv[3]),Path(sys.argv[4]))
    else: raise SystemExit("usage: prepare OUTPUT UPSTREAM | verify APK OUTPUT UPSTREAM")
