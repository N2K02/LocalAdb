import hashlib
import importlib.util
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("verifier", Path(__file__).with_name("verify-updater-network-apk.py"))
v = importlib.util.module_from_spec(spec); spec.loader.exec_module(v)

class VerifyUpdaterCore(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.aar = self.root / "core.aar"
        self.apk = self.root / "app.apk"
        self.old = v.EXPECTED_SHA
        self.data = {}
        for abi, (cls, machine) in v.v.ELFS.items():
            data = bytearray(120)
            data[:6] = b"\x7fELF" + bytes([cls, 1])
            struct.pack_into("<H", data, 18, machine)
            struct.pack_into("<I" if cls == 1 else "<Q", data, 28 if cls == 1 else 32, 64)
            struct.pack_into("<HH", data, 42 if cls == 1 else 54, 32 if cls == 1 else 56, 1)
            struct.pack_into("<I", data, 64, 1)
            struct.pack_into("<I" if cls == 1 else "<Q", data, 64 + (28 if cls == 1 else 48), 16384)
            data.extend(v.SLIM)
            self.data[abi] = data
        self.write(self.aar, "jni")
        v.EXPECTED_SHA = hashlib.sha256(self.aar.read_bytes()).hexdigest()

    def tearDown(self):
        v.EXPECTED_SHA = self.old
        self.tmp.cleanup()

    def write(self, path, prefix, missing=None, mutated=None, lab=False, old=False):
        with zipfile.ZipFile(path, "w") as z:
            for abi, data in self.data.items():
                if abi != missing:
                    z.writestr(f"{prefix}/{abi}/{v.NAME}", bytes(data) + (b"altered" if abi == mutated else b""))
            if lab:
                z.writestr(f"{prefix}/arm64-v8a/{v.LAB}", b"unapproved")
            if old:
                z.writestr(f"{prefix}/arm64-v8a/{v.OLD}", b"obsolete")

    def test_valid(self):
        self.write(self.apk, "lib")
        v.verify(self.apk, self.aar)

    def test_wrong_aar_digest(self):
        self.write(self.aar, "jni", mutated="x86")
        self.write(self.apk, "lib")
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.aar)

    def test_missing_abi_or_mutated_binary(self):
        self.write(self.apk, "lib", missing="x86")
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.aar)
        self.write(self.apk, "lib", mutated="arm64-v8a")
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.aar)

    def test_native_lab_never_ships(self):
        self.write(self.apk, "lib", lab=True)
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.aar)

    def test_full_or_missing_slim_export_rejected_even_with_matching_bytes(self):
        original = self.data["arm64-v8a"][:]
        for replacement in (original + v.FULL, original[:-len(v.SLIM)]):
            with self.subTest(replacement=len(replacement)):
                self.data["arm64-v8a"] = replacement
                self.write(self.aar, "jni")
                v.EXPECTED_SHA = hashlib.sha256(self.aar.read_bytes()).hexdigest()
                self.write(self.apk, "lib")
                with self.assertRaisesRegex(AssertionError, "wrong lightweight native profile"):
                    v.verify(self.apk, self.aar)

    def test_obsolete_metadata_rejected_in_both_archives(self):
        self.write(self.apk, "lib", old=True)
        with self.assertRaisesRegex(AssertionError, "obsolete updater JNI"):
            v.verify(self.apk, self.aar)
        self.write(self.aar, "jni", old=True)
        v.EXPECTED_SHA = hashlib.sha256(self.aar.read_bytes()).hexdigest()
        self.write(self.apk, "lib")
        with self.assertRaisesRegex(AssertionError, "obsolete updater JNI"):
            v.verify(self.apk, self.aar)

    def test_alignment_even_with_matching_hash(self):
        struct.pack_into("<Q", self.data["x86_64"], 112, 4096)
        self.write(self.aar, "jni")
        v.EXPECTED_SHA = hashlib.sha256(self.aar.read_bytes()).hexdigest()
        self.write(self.apk, "lib")
        with self.assertRaises(AssertionError):
            v.verify(self.apk, self.aar)

if __name__ == "__main__":
    unittest.main()
