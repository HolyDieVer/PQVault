# Threat model and security limits

This is an unaudited prototype. Use synthetic data only until an independent
security review covers dependencies, wire protocols, JNI, storage and Android UI.

Assets: master password, KEK, DEK, entry passwords/notes, PQC private keys, trusted
sender public-key bindings and integrity of the encrypted file.

| Threat | Prototype mitigation | Remaining limitation |
|---|---|---|
| Copied locked file | Argon2id password key, random salt/DEK, AES-256-GCM | Weak master passwords remain guessable offline |
| Edited header/ciphertext | Authenticated header/body; fail closed on IDs/versions/lengths | File deletion and denial of service remain possible |
| Malicious parameters/files | Size, KDF cost, version, ID and model bounds before expensive work | Upstream KDBX decompression has separate limits; see compatibility report |
| Harvest-now/decrypt-later sharing | Final ML-KEM-768 with authenticated transfer | Application protocol and sender key trust need independent review |
| Forged sender | ML-DSA-65 and externally pinned sender key | Trusted key provisioning and revocation are not a product workflow yet |
| Rollback to an older valid file | No automatic algorithm downgrade | No monotonic rollback protection; attacker can replay an authentic old file |
| Lost/forgotten master password | Portable password-protected file | No recovery service, escrow or hidden backdoor |
| Background or screenshots | Automatic lock, FLAG_SECURE, ten-second reveal | Accessibility services, malicious IME, OS/root compromise remain outside protection |
| Memory disclosure after lock | Zeroize native keys/model and clear byte buffers/UI | No absolute erasure guarantee across all platform and dependency copies |
| Interrupted save | Encrypted local recovery staging, digest checks, verified document writes; atomic legacy storage | External providers may partially write or race; explicit recovery/new-file export may be required |

Argon2's work memory and AES key schedules enable explicit zeroization. However,
Rust stack/register copies, compiler spills, allocator history, Serde scratch
buffers for escaped strings/partial deserialization, JNI conversions, Kotlin/Java
immutable Strings and Compose text/IME buffers may retain copies. Locking removes
reachable application state; it does not prove physical memory erasure.

Local at-rest protection is symmetric AES-256 plus password entropy. ML-KEM is
not used to claim a master-password vault is immune to quantum password guessing.
PQC affects the recipient exchange scenario. No FIPS validation certificate or
independent library/application audit is claimed.

No real passwords appear in fixtures or demo data. Logs contain no entry, master
password or key values. Standard local Rust test assertion messages use synthetic
fixtures only. There is no telemetry SDK or compulsory cloud service.

Before release: independent audit; Android device tests for lifecycle/races,
memory/IME/accessibility behavior; bounded KDBX decompression; full vector suites
and fuzzing; backup/rollback strategy; sender identity provisioning/revocation;
device-key/biometric design; migration verification and dependency security review.
