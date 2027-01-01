#!/usr/bin/env python3
"""Exercise exact actual four-ABI payload against synthetic package tampering."""
import importlib.util
from pathlib import Path
import tempfile
import unittest
import warnings
import zipfile

spec=importlib.util.spec_from_file_location("supervisor",Path(__file__).with_name("verify-shizuku-supervisor.py"))
v=importlib.util.module_from_spec(spec);spec.loader.exec_module(v)
ASSETS=v.ROOT/"app/build/generated/shizuku-supervisor-assets"
UPSTREAM=v.ROOT/"app/src/main/assets/embedded-shizuku-server.apk"

class VerifySupervisor(unittest.TestCase):
    def package(self,path,mutator=lambda entries: entries):
        entries=[("assets/"+str(p.relative_to(ASSETS)),p.read_bytes())
                 for p in (ASSETS/"shizuku-supervisor").rglob("*") if p.is_file()]
        with warnings.catch_warnings():
            warnings.simplefilter("ignore",UserWarning)
            with zipfile.ZipFile(path,"w") as z:
                for name,data in mutator(entries): z.writestr(name,data)
    def test_exact_all_four(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/"synthetic.apk";self.package(p);v.verify(p,ASSETS,UPSTREAM)
    def test_missing_or_duplicate_asset_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/"synthetic.apk"
            for f in (lambda e:e[:-1], lambda e:e+[e[0]]):
                self.package(p,f)
                with self.assertRaises(AssertionError):v.verify(p,ASSETS,UPSTREAM)
    def test_bad_byte_or_pin_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/"synthetic.apk"
            for name in (v.NAME,"pins.txt"):
                self.package(p,lambda e:[(k,b+b"X" if k.endswith(name) and "/arm64-v8a/" in k else b) for k,b in e])
                with self.assertRaises(AssertionError):v.verify(p,ASSETS,UPSTREAM)
    def test_wrong_machine_rejected(self):
        data=(ASSETS/"shizuku-supervisor/arm64-v8a"/v.NAME).read_bytes()
        with self.assertRaises(AssertionError): v.manifest(data,UPSTREAM,"x86_64")

if __name__=="__main__":unittest.main()
