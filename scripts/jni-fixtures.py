"""Extract public synthetic NIST keys for the JVM integration test; never real secrets."""
import json
from pathlib import Path

vectors = Path("crates/pqvault-pqc/tests/vectors")
destination = Path("target/jni-smoke-fixtures")
destination.mkdir(parents=True, exist_ok=True)

kem = json.loads((vectors / "nist_ml_kem_768_keygen.json").read_text())["testGroups"][0]["tests"][0]
dsa = json.loads((vectors / "nist_ml_dsa_65_keygen.json").read_text())["testGroups"][0]["tests"][0]

fixtures = {
    "kem-public.bin": kem["expected"]["ek"],
    "kem-seed.bin": kem["input"]["d"] + kem["input"]["z"],
    "signature-public.bin": dsa["expected"]["pk"],
    "signature-seed.bin": dsa["input"]["seed"],
}
for filename, value in fixtures.items():
    (destination / filename).write_bytes(bytes.fromhex(value))
