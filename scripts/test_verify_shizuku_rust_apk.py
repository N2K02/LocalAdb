import importlib.util
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("verifier", Path(__file__).with_name("verify-shizuku-rust-apk.py"))
v = importlib.util.module_from_spec(spec); spec.loader.exec_module(v)

class VerifyPolicy(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.apk = self.root / "fixture.apk"
        self.generated = self.root / "generated"
        for abi, (cls, machine) in v.ELFS.items():
            data = bytearray(120)
            data[:6] = b"\x7fELF" + bytes([cls, 1])
            struct.pack_into("<H", data, 18, machine)
            struct.pack_into("<I" if cls == 1 else "<Q", data, 28 if cls == 1 else 32, 64)
            struct.pack_into("<HH", data, 42 if cls == 1 else 54, 32 if cls == 1 else 56, 1)
            struct.pack_into("<I", data, 64, 1)
            struct.pack_into("<I" if cls == 1 else "<Q", data, 64 + (28 if cls == 1 else 48), 16384)
            file = self.generated / abi / v.NAME
            file.parent.mkdir(parents=True)
            file.write_bytes(data)

    def tearDown(self):
        self.temp.cleanup()

    def package(self, missing=None, changed=None, duplicate=False):
        with zipfile.ZipFile(self.apk, "w") as z:
            for abi in v.ELFS:
                if abi == missing:
                    continue
                data = (self.generated / abi / v.NAME).read_bytes()
                if abi == changed:
                    data = data + b"invalid"
                z.writestr(f"lib/{abi}/{v.NAME}", data)
            if duplicate:
                z.writestr(f"rogue/{v.NAME}", b"invalid")

    def test_all_four_exact(self):
        self.package()
        v.verify(self.apk, self.generated)

    def test_missing_or_unexpected(self):
        self.package(missing="x86")
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.generated)
        self.package(duplicate=True)
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.generated)

    def test_modified_bytes(self):
        self.package(changed="arm64-v8a")
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.generated)

    def test_wrong_machine_even_matching_generated(self):
        p = self.generated / "x86_64" / v.NAME
        data = bytearray(p.read_bytes()); struct.pack_into("<H", data, 18, 183); p.write_bytes(data)
        self.package()
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.generated)

    def test_wrong_alignment_even_matching_generated(self):
        p = self.generated / "x86_64" / v.NAME
        data = bytearray(p.read_bytes()); struct.pack_into("<Q", data, 112, 4096); p.write_bytes(data)
        self.package()
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.generated)

if __name__ == "__main__":
    unittest.main()
