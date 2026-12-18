"""Semantic APK-contract regressions; byte-level mutations also run on every APK."""
import importlib.util
import unittest
from pathlib import Path


spec = importlib.util.spec_from_file_location(
    "verify_r8_apk", Path(__file__).resolve().parents[1] / "scripts/verify-r8-apk.py"
)
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)

EXPECTED_NATIVE = {
    "pqcCreateKeys": "([B)[B", "pqcUnlockKeys": "([B[B)J",
    "pqcKeyFingerprints": "(J)[B", "pqcCloseKeys": "(J)V",
    "create": "(J)J", "unlock": "([BJ)J", "snapshot": "(J)Ljava/lang/String;",
    "upsert": "(JLjava/lang/String;)V", "remove": "(JLjava/lang/String;)V",
    "reveal": "(JLjava/lang/String;)[B", "generatePassword": "(II)[B",
    "addCategory": "(JLjava/lang/String;)Ljava/lang/String;",
    "upsertCategory": "(JLjava/lang/String;)V", "save": "(J)[B", "close": "(J)V",
    "share": "(J[B[B[B)[B", "receiveShare": "([B[B[B[BJ)J",
}


class ContractFixture:
    """Decoded methods with real Contract traversal and independent required ABI."""
    def __init__(self):
        self.refs = []
        self.methods = {}
        self.classes = {}
        self.calls = {}
        self.names = {}
        self.renamed = {}
        for name, signature in EXPECTED_NATIVE.items():
            self.add("NativeBridge", name, signature, 0x100)
        load = self.reference(("Ljava/lang/System;", "loadLibrary", "(Ljava/lang/String;)V"))
        clinit = self.add("NativeBridge", "<clinit>", "()V")
        self.calls[clinit] = [(0, 3, load)]
        self.add("VaultViewModel", "<init>", "(Landroid/app/Application;)V", 1)
        fill = self.reference(("Ljava/util/Arrays;", "fill", "([BB)V"))
        required_wipes = {cls: dict(methods) for cls, methods in verifier.WIPE.items()}
        required_wipes["VaultViewModel"].update(
            {name: "([B)V" for name in ("preparePqcKeys", "verifyPqcKeys", "unlock")}
        )
        for cls, methods in required_wipes.items():
            for name, signature in methods.items():
                index = self.add(cls, name, signature)
                self.calls[index] = [(0, 3, fill)]

    def reference(self, ref):
        self.refs.append(ref)
        return len(self.refs) - 1

    def add(self, cls, name, signature, flags=1):
        owner = "Lorg/pqvault/app/" + cls + ";"
        self.names["org.pqvault.app." + cls] = owner
        index = self.reference((owner, name, signature))
        self.methods[index] = (flags, 1, 0)
        self.classes.setdefault(owner, []).append(index)
        return index

    def invokes(self, index):
        return self.calls.get(index, [])

    def contract(self):
        return verifier.Contract([self], (self.names, self.renamed))


class ApkContractTest(unittest.TestCase):
    def test_current_abi_and_password_wipes_pass(self):
        result = ContractFixture().contract().validate()
        self.assertEqual(result["jni_methods"], 17)
        self.assertEqual(result["wipe_methods"], 13)

    def test_missing_new_unlock_rejected(self):
        fixture = ContractFixture()
        del fixture.methods[fixture.refs.index((verifier.BRIDGE, "unlock", "([BJ)J"))]
        with self.assertRaisesRegex(ValueError, "Native JNI.*unlock"):
            fixture.contract().validate()

    def test_changed_key_unlock_signature_rejected(self):
        fixture = ContractFixture()
        index = fixture.refs.index((verifier.BRIDGE, "pqcUnlockKeys", "([B[B)J"))
        fixture.refs[index] = (verifier.BRIDGE, "pqcUnlockKeys", "([BJ)J")
        with self.assertRaisesRegex(ValueError, "Native JNI.*pqcUnlockKeys"):
            fixture.contract().validate()

    def test_obsolete_password_only_native_rejected(self):
        fixture = ContractFixture()
        fixture.add("NativeBridge", "create", "([B)J", 0x100)
        with self.assertRaisesRegex(ValueError, "Unexpected native JNI"):
            fixture.contract().validate()

    def test_each_package_password_path_requires_wipe(self):
        for name in ("preparePqcKeys", "verifyPqcKeys", "unlock"):
            with self.subTest(name=name):
                fixture = ContractFixture()
                index = fixture.refs.index(("Lorg/pqvault/app/VaultViewModel;", name, "([B)V"))
                fixture.calls[index] = []
                with self.assertRaisesRegex(ValueError, "Byte-array wipe.*" + name):
                    fixture.contract().validate()

    def test_shared_test_helper_rejected_in_application(self):
        fixture = ContractFixture()
        fixture.add("PqcTestVaultNative", "create", "([B)J")
        with self.assertRaisesRegex(ValueError, "Test helper in production"):
            fixture.contract().validate()


if __name__ == "__main__":
    unittest.main()
