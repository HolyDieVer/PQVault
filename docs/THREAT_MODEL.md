# Threat model and security limits — local PQC v2

Unaudited Android 0.7.0-pqc-prototype/versionCode=12; synthetic data only. Independent
review of dependencies, framing, composition, JNI, storage and Android UI is
required before real passwords. No FIPS module validation is claimed.

Assets: master password, package KEK/DEK, owner KEM/signing seeds and private keys,
plaintext model/entry secrets, trusted sender bindings and file integrity.

| Threat | Implemented mitigation | Remaining limitation |
|---|---|---|
| Stolen locked `.pqv` alone | Mandatory ML-KEM-768 envelope and AES-256-GCM; private key absent from file | Security also depends on libraries, RNG and protocol implementation |
| Stolen `.pqv` plus encrypted owner package | Argon2id 64 MiB/3/1 default protects separate 320-byte packet | Weak master permits offline guessing; no extra password-independent factor once package is compromised |
| Modified header/envelope/ciphertext | ML-DSA-65 signed context plus authenticated header/body and expected owner keys | Deletion and denial of service remain possible; file fingerprints alone are untrusted |
| Malicious format/parameters | Exact bounded v2 framing,16MiB model cap, bounded key parser/KDF before work; no v1/unknown fallback | Upstream KDBX decompression has separate limitations |
| Stolen static owner private keys | No password-wrapped DEK bypass in main file | Previously captured matching files can decrypt; static KEM has no forward secrecy |
| Authentic old file replay | Unknown algorithms/old development v1 reject | Authentic v2 rollback remains possible; random generation_id is not monotonic protection |
| Lost phone/key package or deleted app data | Files stay encrypted; copies require corresponding keys | No key export/import, key-loss recovery, escrow or backdoor; file plus master alone is insufficient |
| Lost master | Package remains encrypted | No master recovery; strong master required when package can be stolen |
| OS/root or open-memory compromise | Android sandbox, short-lived inputs, Rust-owned keys, lock cleanup | Unlocked model/private keys reside in process; malicious OS/IME/accessibility can capture secrets |
| Background/screenshot disclosure | FLAG_SECURE, immediate reveal/editor cleanup; elapsedRealtime grace deadline | Established session remains in memory for 0–300seconds (default 30); suspension can delay physical cleanup |
| Memory after lock | Native zeroization, array fills, epoch invalidation and key/vault close | Stack/register/spill/allocator, JNI, Serde, JVM/Compose/IME and library copies lack absolute erasure guarantees |
| Copied/generated password | Sensitive clipboard hint, unique ownership marker,30-second cleanup/focus retry | Process death/background restrictions and non-atomic clipboard access can prevent cleanup |
| Interrupted or raced SAF save | Encrypted v2 pending/previous staging, baseline digest and verified read-back | No universal atomic write/CAS/cancel; partial target writes or already-started writes after lock remain possible |
| Forged transfer sender | ML-DSA-65 and caller-trusted public key | Identity enrollment/revocation/replay tracking and sharing UI are absent |

## What the extra key factor means

A stolen `.pqv` v2 alone is insufficient for password guessing against the file:
it has no password slot and needs the external private ML-KEM key. If both file
and package are stolen, the package master remains an offline attack target.
Putting seeds inside the same password vault would remove this separation.
A KDBX database with a separate keyfile has an analogous additional factor;
there is no blanket claim that PQVault is superior or unbreakable. AES-256-GCM
encrypts the data in this KEM–DEM scheme; PQC does not remove symmetric crypto
or make a weak master safe. Final NIST vectors are tests, not an audit.

## Package, lifecycle and recovery boundaries

Only encrypted 320-byte owner packages persist under `noBackupFilesDir/pqc/`.
Rust owns seeds/private keys; Kotlin sees public fingerprints/ciphertext/handles.
Create requires a fresh repeated master and verified atomic package persistence.
Open authenticates package, expected keys, signature, AEAD and model before
admitting a candidate; no missing/wrong-key fallback exists. Main biometric unlock
is unavailable; retained standalone biometric classes do not authorize v2.

Sessions hold plaintext models and owner keys without permanent master copies.
Manual lock/current-operation failure closes ownership; stale epochs discard late
results. Stable unlocked sessions deliberately remain during background grace;
pending create/unlock/save locks immediately. Native/JCA/provider work already
running can finish before physical cleanup. No keys/passwords are persisted to
resume grace after process death. See [AUTO_LOCK.md](AUTO_LOCK.md).

After successful save, a copied file opens with the same matching local private
key and package master. Ciphertext recovery preserves data after provider failure,
not keys after phone/app-data loss. No plaintext, private package or intermediate
v1 ciphertext enters `.pqv` copies/recovery. A late SAF write may complete with
ciphertext but cannot admit stale state; a write not yet started is epoch-gated.

Logs/fixtures use no real passwords or key values. No telemetry SDK, mandatory
cloud or INTERNET permission is present; selected providers may be remote.

## Evidence and outstanding acceptance

[PQC_V2_VERIFICATION.md](PQC_V2_VERIFICATION.md) records fresh host Rust/NIST/JNI,
JVM, build/lint and optimized static APK evidence. Instrumentation is compiled
only; it and optimized release runtime have not run on an attached test device.
Device lifecycle/provider/IME/memory behavior and professional review remain open.
Historical biometric/release reports describe their old formats, not v2 acceptance.
